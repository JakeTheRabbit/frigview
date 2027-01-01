package io.frigview.app

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class TalkTest {
    private val servers = mutableListOf<ServerSocket>()
    private val packets = LinkedBlockingQueue<ByteArray>()
    private val requests = LinkedBlockingQueue<String>()

    @After fun stop() = servers.forEach { it.close() }

    private fun serve(talk: (Socket) -> Unit): Int {
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).also(servers::add)
        thread(isDaemon = true) {
            while (true) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { s.use(talk) } }
            }
        }
        return server.localPort
    }

    /** Answers like go2rtc 1.9.14, which Frigate 0.18 has: internal/rtsp/rtsp.go and pkg/rtsp/server.go. */
    private fun go2rtc(sound: String = "0 PCMU/8000", login: String? = null): Int = serve { s ->
        val input = DataInputStream(s.getInputStream().buffered())
        while (true) {
            val first = input.readUnsignedByte()
            if (first == '$'.code) {
                val channel = input.readUnsignedByte()
                val data = ByteArray(input.readUnsignedShort()).also(input::readFully)
                if (channel == 4) packets.add(data)
                continue
            }
            val head = StringBuilder().append(first.toChar())
            while (!head.endsWith("\r\n\r\n")) head.append(input.readUnsignedByte().toChar())
            requests.add(head.toString())
            val (method, url) = head.split(' ')
            val wanted = login?.let { "Authorization: Basic " + Base64.getEncoder().encodeToString(it.toByteArray()) }
            val lines = mutableListOf("CSeq: 1")
            var status = "200 OK"
            var body = ""
            when {
                wanted != null && wanted !in head -> status = "401 Unauthorized"
                method == "DESCRIBE" -> {
                    body = "v=0\r\ns=go2rtc\r\nt=0 0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\na=recvonly\r\na=control:trackID=0\r\n" +
                        "m=audio 0 RTP/AVP 97\r\na=rtpmap:97 PCMA/8000\r\na=recvonly\r\na=control:trackID=1\r\n"
                    if (url.substringAfter('?', "") == "backchannel=1") {
                        body += "m=audio 0 RTP/AVP ${sound.substringBefore(' ')}\r\na=rtpmap:$sound\r\na=sendonly\r\na=control:trackID=2\r\n"
                    }
                    lines += "Content-Length: ${body.length}"
                }
                method == "SETUP" -> {
                    val track = url.substringAfterLast('=').toInt()
                    lines += "Transport: RTP/AVP/TCP;unicast;interleaved=${track * 2}-${track * 2 + 1}"
                    lines += "Session: abc;timeout=60"
                }
            }
            s.getOutputStream().write("RTSP/1.0 $status\r\n${lines.joinToString("\r\n")}\r\n\r\n$body".toByteArray())
        }
    }

    /** A Reolink that answers the call to start talking with [answer]. 422 is "busy". */
    private fun reolink(answer: Int): Int = serve { s ->
        val input = DataInputStream(s.getInputStream().buffered())
        val out = s.getOutputStream()
        fun reply(id: Int, code: Int, xml: String = "") {
            val body = reolinkXor(xml.toByteArray(), 250)
            out.write(
                ByteBuffer.allocate(24 + body.size).order(ByteOrder.LITTLE_ENDIAN).putInt(0x0ABCDEF0).putInt(id).putInt(body.size)
                    .put(250.toByte()).put(0).putShort(0).putShort(code.toShort()).putShort(0x6414).putInt(0).put(body).array()
            )
        }
        input.readFully(ByteArray(20))
        reply(1, 0, "<?xml?><nonce>n</nonce>")
        while (true) {
            val h = ByteBuffer.wrap(ByteArray(24).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
            val body = ByteArray(h.getInt(8)).also(input::readFully)
            when (val id = h.getInt(4)) {
                199 -> reply(id, 200, "<?xml?><audioTalk>1</audioTalk>")
                10 -> reply(id, 200, "<?xml?><duplex>FDX</duplex><sampleRate>16000</sampleRate><lengthPerEncoder>1024</lengthPerEncoder>")
                201 -> reply(id, answer)
                202 -> packets.add(body)
                else -> reply(id, 200)
            }
        }
    }

    private fun site(port: Int) = SiteConfig("s", "Work", rtspBaseUrl = "rtsp://127.0.0.1:$port")
    private val cam = CameraInfo("tl", "Tool room", "tl_sub", "tl", false, address = "127.0.0.1")
    private val config = "tl:\n  - rtsp://admin:pw@127.0.0.1:554/main"
    private fun closedPort() = ServerSocket(0).use { it.localPort }
    private fun refusal(block: () -> Unit) = runCatching(block).exceptionOrNull().let { (it as? TalkRefused)?.message ?: "not refused: $it" }
    private fun packet() = packets.poll(5, TimeUnit.SECONDS)!!

    // ---- through go2rtc

    @Test fun go2rtcPlaysWhatIsSaid() {
        RtspTalk("rtsp://127.0.0.1:${go2rtc()}/tl").use { talk ->
            assertEquals(8000 to 160, talk.rate to talk.samples)
            talk.send(ShortArray(160) { 1000 })
            talk.send(ShortArray(160))
            val first = packet()
            val second = packet()
            assertEquals(12 + 160, first.size)
            assertEquals(listOf(0x80, 0), first.take(2).map { it.toInt() and 0xFF })
            assertEquals(linearToUlaw(1000), first[12])
            assertEquals(1, ByteBuffer.wrap(second).getShort(2) - ByteBuffer.wrap(first).getShort(2))
            assertEquals(160, ByteBuffer.wrap(second).getInt(4) - ByteBuffer.wrap(first).getInt(4))
        }
        assertTrue(generateSequence { requests.poll(5, TimeUnit.SECONDS) }.take(4).last().startsWith("TEARDOWN"))
    }

    @Test fun soundIsPackedTheWayTheCameraAsksFor() {
        RtspTalk("rtsp://127.0.0.1:${go2rtc("0 PCMA/8000")}/tl").use { talk ->
            talk.send(ShortArray(160) { -500 })
            assertEquals(linearToAlaw(-500), packet()[12])
        }
        RtspTalk("rtsp://127.0.0.1:${go2rtc("0 L16/16000")}/tl").use { talk ->
            assertEquals(16000 to 320, talk.rate to talk.samples)
            talk.send(ShortArray(320) { 0x1234 })
            assertArrayEquals(byteArrayOf(0x12, 0x34), packet().copyOfRange(12, 14))
        }
        assertEquals("its sound format isn't supported", refusal { RtspTalk("rtsp://127.0.0.1:${go2rtc("0 OPUS/48000/2")}/tl") })
    }

    @Test fun aStreamServerWithALoginGetsItInAHeaderOnly() {
        val port = go2rtc(login = "me:p@ss")
        RtspTalk("rtsp://me:p%40ss@127.0.0.1:$port/tl").use { it.send(ShortArray(160)) }
        packet()
        requests.forEach { assertTrue(it, "ss@" !in it) }
        assertEquals("Frigate's stream server refused (401)", refusal { RtspTalk("rtsp://127.0.0.1:$port/tl") })
    }

    // ---- choosing the way

    @Test fun aReolinkIsReachedDirectly() = runBlocking {
        openSpeaker(site(closedPort()), cam, reolink(200)) { config }.use { speaker ->
            assertEquals(16000 to 1024, speaker.rate to speaker.samples)
            speaker.send(ShortArray(1024))
            assertTrue(packet().size > 528)
        }
    }

    @Test fun whenTheCameraSaysNoFrigateGetsATry() = runBlocking {
        val frigate = site(go2rtc())
        val none: suspend () -> String? = { null }
        val all: suspend () -> String? = { config }
        // Busy, no admin login, not a Reolink at all, and nothing there.
        for ((port, raw) in listOf(reolink(422) to all, reolink(200) to none, serve { it.getOutputStream().write(ByteArray(64) { 7 }) } to all, closedPort() to all)) {
            openSpeaker(frigate, cam, port, raw).use {
                it.send(ShortArray(it.samples))
                assertEquals(12 + 160, packet().size)
            }
        }
    }

    @Test fun whenBothFailTheCamerasOwnReasonIsShown() {
        val dead = site(closedPort())
        assertEquals("someone else is talking through it", refusal { runBlocking { openSpeaker(dead, cam, reolink(422)) { config } } })
        assertTrue(refusal { runBlocking { openSpeaker(dead, cam, closedPort()) { config } } }.startsWith("this phone can't reach the camera"))
        assertTrue(refusal { runBlocking { openSpeaker(SiteConfig("s", "Work"), cam.copy(address = "")) { null } } }.startsWith("add the address for talking"))
    }
}
