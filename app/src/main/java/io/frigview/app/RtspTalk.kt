package io.frigview.app

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.ByteBuffer
import java.util.Base64

/** A camera's speaker, open and waiting for sound. */
interface Speaker : Closeable {
    /** Samples per second, one channel. */
    val rate: Int

    /** How many samples each [send] takes. */
    val samples: Int

    fun send(pcm: ShortArray)
}

/**
 * Talks through go2rtc, the stream server inside Frigate, or anything else that takes sound over RTSP.
 * [address] is the stream's address and may have a login in it.
 */
class RtspTalk(address: String) : Speaker {
    private class Response(val status: String, val headers: Map<String, String>, val body: String)

    private val url: String
    private val login: String?
    private val socket = Socket()
    private val input by lazy { BufferedInputStream(socket.getInputStream()) }
    private val track: TalkTrack
    private val session: String
    private val channel: Int
    private val packet: ByteBuffer
    private var requests = 0
    private var number = 0
    private var time = 0
    private val source = System.nanoTime().toInt()

    override val rate get() = track.rate
    override val samples get() = track.rate / 50

    init {
        // The error for a bad address quotes the address, login and all.
        val uri = runCatching { URI(address) }.getOrNull()
        val host = uri?.host ?: throw TalkRefused("the address for talking in Settings can't be right")
        if (uri.userInfo != null && !isLanHost(host)) throw TalkRefused("the address for talking has a password in it, which would cross the internet without encryption")
        login = uri.userInfo?.let { "Basic " + Base64.getEncoder().encodeToString(it.toByteArray()) }
        url = if (uri.rawUserInfo == null) address else address.replaceFirst(uri.rawUserInfo + "@", "")
        try {
            socket.tcpNoDelay = true
            // go2rtc may have to reach the camera before it answers.
            socket.soTimeout = 10_000
            try {
                socket.connect(InetSocketAddress(host, if (uri.port > 0) uri.port else 8554), 5000)
            } catch (_: IOException) {
                throw TalkRefused("this phone can't reach the camera, or port 8554 of Frigate. Talking needs the camera's own network or a VPN to it")
            }

            // go2rtc only offers the speaker when the address asks for it. Cameras go by the Require line.
            val offer = ask("DESCRIBE", "$url?backchannel=1", "Accept: application/sdp")
            if (code(offer) != "200") throw TalkRefused("Frigate's stream server refused (${code(offer)})")
            track = talkTrack(offer.body, url)

            val setup = ask("SETUP", track.controlUrl, "Transport: RTP/AVP/TCP;unicast;interleaved=0-1")
            if (code(setup) != "200") throw TalkRefused("it refused the connection (${code(setup)})")
            session = setup.headers["session"]?.substringBefore(';')?.trim()
                ?: throw TalkRefused("it gave an answer FrigView doesn't understand")
            channel = setup.headers["transport"]?.let { INTERLEAVED.find(it) }?.groupValues?.get(1)?.toInt() ?: 0

            val play = ask("PLAY", url, "Session: $session")
            if (code(play) != "200") throw TalkRefused("it refused to start (${code(play)})")
            packet = ByteBuffer.allocate(16 + samples * 2)
        } catch (t: Throwable) {
            socket.close()
            throw t
        }
    }

    override fun send(pcm: ShortArray) {
        packet.clear()
        packet.position(16)
        track.format.pack(pcm, packet)
        val end = packet.position()
        packet.put(0, '$'.code.toByte()).put(1, channel.toByte()).putShort(2, (end - 4).toShort())
        packet.put(4, 0x80.toByte()).put(5, track.payloadType.toByte()).putShort(6, (++number).toShort())
        packet.putInt(8, time).putInt(12, source)
        time += pcm.size
        socket.getOutputStream().write(packet.array(), 0, end)
    }

    override fun close() {
        runCatching { write("TEARDOWN", url, "Session: $session") }
        runCatching { socket.close() }
    }

    private fun write(method: String, target: String, extra: String) {
        val lines = listOfNotNull(
            "$method $target RTSP/1.0", "CSeq: ${++requests}", extra, login?.let { "Authorization: $it" },
            "Require: www.onvif.org/ver20/backchannel", "User-Agent: FrigView/1.1",
        )
        socket.getOutputStream().write((lines.joinToString("\r\n") + "\r\n\r\n").toByteArray(Charsets.US_ASCII))
    }

    private fun ask(method: String, target: String, extra: String): Response {
        write(method, target, extra)
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b < 0 || head.length > MAX_ANSWER) throw IOException("no answer")
            head.append(b.toChar())
        }
        val lines = head.trim().lines()
        val headers = lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val body = ByteArray((headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, MAX_ANSWER))
        java.io.DataInputStream(input).readFully(body)
        return Response(lines.first(), headers, String(body))
    }

    /** The number out of "RTSP/1.0 401 Unauthorized". The rest is whatever the other side likes to say. */
    private fun code(r: Response) = Regex("\\b\\d{3}\\b").find(r.status)?.value ?: "no answer"

    private companion object {
        const val MAX_ANSWER = 256 * 1024
        val INTERLEAVED = Regex("""interleaved=(\d{1,3})""")
    }
}

internal enum class TalkFormat {
    ULAW, ALAW, L16;

    fun pack(pcm: ShortArray, out: ByteBuffer) = pcm.forEach {
        when (this) {
            ULAW -> out.put(linearToUlaw(it))
            ALAW -> out.put(linearToAlaw(it))
            L16 -> out.putShort(it)
        }
    }
}

internal data class TalkTrack(val controlUrl: String, val payloadType: Int, val format: TalkFormat, val rate: Int)

private val RTPMAP = Regex("""a=rtpmap:(\d+) ([^/\s]+/\S+)""")

/** The first speaker in a stream's description that FrigView can feed. Guessing the format would play loud noise. */
internal fun talkTrack(sdp: String, url: String): TalkTrack {
    var speaker = false
    for (section in sdp.replace("\r\n", "\n").split("\nm=").drop(1)) {
        val lines = section.lines().map { it.trim() }
        if (!lines[0].startsWith("audio ") || "a=sendonly" !in lines) continue
        speaker = true
        val control = lines.firstOrNull { it.startsWith("a=control:") }?.removePrefix("a=control:")?.trim() ?: continue
        val named = lines.mapNotNull(RTPMAP::matchEntire).associate { it.groupValues[1].toInt() to it.groupValues[2].uppercase() }
        // These two numbers have a fixed meaning when they come without a name. go2rtc uses 0 for everything.
        val formats = mapOf(0 to "PCMU/8000", 8 to "PCMA/8000") + named
        for (type in lines[0].split(' ').drop(3).mapNotNull { it.toIntOrNull() }) {
            val (name, rate) = formats[type]?.removeSuffix("/1")?.split('/', limit = 2) ?: continue
            val format = when (name) {
                "PCMU" -> TalkFormat.ULAW
                "PCMA" -> TalkFormat.ALAW
                "L16" -> TalkFormat.L16
                else -> continue
            }
            if (type !in 0..127 || rate != "8000" && rate != "16000") continue
            val target = if (control.startsWith("rtsp://")) control else "${url.trimEnd('/')}/${control.trimStart('/')}"
            return TalkTrack(target, type, format, rate.toInt())
        }
    }
    throw TalkRefused(if (speaker) "its sound format isn't supported" else "it doesn't offer a way to talk")
}

// Standard ITU-T G.711 μ-law encoder
internal fun linearToUlaw(pcm: Short): Byte {
    var sample = pcm.toInt()
    val sign = if (sample < 0) {
        sample = -sample
        0x80
    } else 0
    if (sample > 32635) sample = 32635
    sample += 0x84
    var exp = 7
    var mask = 0x4000
    while (exp > 0 && (sample and mask) == 0) {
        exp--
        mask = mask shr 1
    }
    val mantissa = (sample shr (exp + 3)) and 0x0F
    return ((sign or (exp shl 4) or mantissa).inv() and 0xFF).toByte()
}

// Standard ITU-T G.711 A-law encoder
internal fun linearToAlaw(pcm: Short): Byte {
    var sample = pcm.toInt()
    val sign = if (sample >= 0) 0x80 else {
        sample = -sample - 1
        0x00
    }
    val comp = if (sample >= 256) {
        var exp = 7
        var mask = 0x4000
        while (exp > 1 && (sample and mask) == 0) {
            exp--
            mask = mask shr 1
        }
        val mant = (sample shr (exp + 3)) and 0x0F
        (exp shl 4) or mant
    } else {
        sample shr 4
    }
    return ((sign or comp) xor 0x55).toByte()
}
