package io.frigview.app

import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

data class CameraLogin(val user: String, val password: String)

/** The camera answered and said no, so there is no point trying another way in. */
class TalkRefused(message: String) : Exception(message)

/**
 * Talks through a Reolink camera the way Reolink's own app does, on port 9000. Many Reolink cameras
 * have a speaker but never offer it over RTSP, so go2rtc can't reach it.
 *
 * Protocol facts come from the neolink, reolink_aio and go2rtc projects. Message bodies must match
 * Reolink's layout line for line or the camera answers 400.
 */
class ReolinkTalk(address: String, port: Int = 9000) : Closeable {
    private class Message(val id: Int, val channel: Int, val code: Int, val body: ByteArray)

    private val socket = Socket().apply {
        tcpNoDelay = true
        soTimeout = 5000
        try {
            connect(InetSocketAddress(address, port), 3000)
        } catch (t: Throwable) {
            close()
            throw t
        }
    }
    private val input = DataInputStream(socket.getInputStream().buffered())
    private val out = socket.getOutputStream()
    private var number = 0
    private var key: ByteArray? = null
    private var audioNumber = 0
    private var audioExtension = ByteArray(0)
    private var drain: Thread? = null
    @Volatile private var lost = false

    /** Logs in and opens the speaker. Returns how many samples each [send] takes. */
    fun open(login: CameraLogin): Int {
        out.write(NONCE_REQUEST)
        val hello = read()
        val nonce = tag(String(reolinkXor(hello.body, hello.channel)), "nonce") ?: error("not a Reolink camera")
        number = 1
        write(MSG_LOGIN, HOST, ByteArray(0), reolinkXor(loginXml(login, nonce).toByteArray(), HOST))
        when (val code = await(MSG_LOGIN).code) {
            200 -> Unit
            401 -> throw TalkRefused("the camera didn't accept its login")
            else -> throw TalkRefused("the camera refused the login ($code)")
        }
        key = reolinkHash("$nonce-${login.password}").take(16).toByteArray()

        // Cameras without a speaker still accept talk audio, so ask first.
        if (tag(text(call(MSG_SUPPORT, HOST)), "audioTalk") == "0") throw TalkRefused("it has no speaker")

        val ability = text(call(MSG_TALK_ABILITY, CHANNEL, CHANNEL_XML))
        val samples = tag(ability, "lengthPerEncoder")?.toIntOrNull() ?: throw TalkRefused("it has no speaker")
        val rate = tag(ability, "sampleRate")?.toIntOrNull() ?: SAMPLE_RATE
        if (rate != SAMPLE_RATE || samples !in 64..8192) throw TalkRefused("its sound format isn't supported")
        val config = talkXml(tag(ability, "duplex") ?: "FDX", samples)
        var code = call(MSG_TALK_CONFIG, CHANNEL, CHANNEL_XML, config).code
        if (code == 421 || code == 422) {
            // Usually left over from a talk that was cut off. If someone really is talking it stays busy.
            call(MSG_TALK_STOP, CHANNEL, CHANNEL_XML)
            code = call(MSG_TALK_CONFIG, CHANNEL, CHANNEL_XML, config).code
        }
        if (code == 421 || code == 422) throw TalkRefused("someone else is talking through it")
        if (code != 200) throw TalkRefused("the camera refused ($code)")

        audioNumber = ++number
        audioExtension = aes(BINARY_XML.toByteArray(), encrypt = true)
        // The camera answers every block. Unread answers would fill up and stall the connection.
        socket.soTimeout = 0
        drain = thread(isDaemon = true, name = "reolink-talk") {
            try {
                while (true) read()
            } catch (_: Exception) {
                lost = true
            }
        }
        return samples
    }

    fun send(block: ByteArray) {
        if (lost) error("the camera hung up")
        write(MSG_TALK, CHANNEL, audioExtension, block, audioNumber)
    }

    fun keepAlive() = write(MSG_PING, HOST)

    override fun close() {
        runCatching {
            if (drain != null) {
                write(MSG_TALK_STOP, CHANNEL, aes(CHANNEL_XML.toByteArray(), encrypt = true))
                write(MSG_LOGOUT, HOST, ByteArray(0), aes(LOGOUT_XML.toByteArray(), encrypt = true))
                // Closing with answers still unread can drop the stop message.
                socket.shutdownOutput()
                drain?.join(1000)
            }
        }
        runCatching { socket.close() }
    }

    private fun call(id: Int, channel: Int, extension: String = "", body: String = ""): Message {
        fun seal(s: String) = if (s.isEmpty()) ByteArray(0) else aes(s.toByteArray(), encrypt = true)
        write(id, channel, seal(extension), seal(body))
        return await(id)
    }

    private fun await(id: Int): Message {
        while (true) read().let { if (it.id == id) return it }
    }

    private fun write(id: Int, channel: Int, extension: ByteArray = ByteArray(0), body: ByteArray = ByteArray(0), num: Int = ++number) {
        val b = ByteBuffer.allocate(24 + extension.size + body.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(MAGIC).putInt(id).putInt(extension.size + body.size)
        b.put(channel.toByte()).put(0).putShort(num.toShort())
        b.putShort(0).putShort(0x6414).putInt(extension.size)
        b.put(extension).put(body)
        out.write(b.array())
    }

    private fun read(): Message {
        val head = ByteArray(20).also(input::readFully)
        val h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        if (h.getInt(0) != MAGIC) error("not a Reolink camera")
        val size = h.getInt(8)
        if (size !in 0..MAX_BODY) throw EOFException("bad message")
        val kind = h.getShort(18).toInt() and 0xFFFF
        val skip = if (kind == 0x6414 || kind == 0) Integer.reverseBytes(input.readInt()) else 0
        val body = ByteArray(size).also(input::readFully)
        return Message(h.getInt(4), head[12].toInt() and 0xFF, h.getShort(16).toInt() and 0xFFFF, body.copyOfRange(skip.coerceIn(0, size), size))
    }

    private fun text(m: Message): String {
        if (m.body.isEmpty()) return ""
        val plain = String(aes(m.body, encrypt = false))
        return if (plain.startsWith("<?xml")) plain else String(reolinkXor(m.body, m.channel))
    }

    private fun aes(data: ByteArray, encrypt: Boolean): ByteArray = Cipher.getInstance("AES/CFB/NoPadding").run {
        init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key!!, "AES"), IvParameterSpec("0123456789abcdef".toByteArray()))
        doFinal(data)
    }

    companion object {
        const val SAMPLE_RATE = 16000
        private const val MAGIC = 0x0ABCDEF0
        private const val MAX_BODY = 1 shl 20
        private const val HOST = 250
        private const val CHANNEL = 1
        private const val MSG_LOGIN = 1
        private const val MSG_LOGOUT = 2
        private const val MSG_TALK_ABILITY = 10
        private const val MSG_TALK_STOP = 11
        private const val MSG_PING = 93
        private const val MSG_SUPPORT = 199
        private const val MSG_TALK_CONFIG = 201
        private const val MSG_TALK = 202

        private val NONCE_REQUEST = byteArrayOf(
            0xF0.toByte(), 0xDE.toByte(), 0xBC.toByte(), 0x0A, 1, 0, 0, 0, 0, 0, 0, 0,
            HOST.toByte(), 1, 0, 0, 0x12, 0xDC.toByte(), 0x14, 0x65,
        )
        private const val XML = "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n"
        private const val CHANNEL_XML = "$XML<Extension version=\"1.1\">\n<channelId>0</channelId>\n</Extension>\n"
        private const val BINARY_XML = "$XML<Extension version=\"1.1\">\n<binaryData>1</binaryData>\n<channelId>0</channelId>\n</Extension>\n"
        private const val LOGOUT_XML = "$XML<body>\n<LoginUser version=\"1.1\">\n<userVer>1</userVer>\n</LoginUser>\n</body>\n"

        private fun loginXml(login: CameraLogin, nonce: String) =
            "$XML<body>\n<LoginUser version=\"1.1\">\n<userName>${reolinkHash(login.user + nonce)}</userName>\n" +
                "<password>${reolinkHash(login.password + nonce)}</password>\n<userVer>1</userVer>\n</LoginUser>\n" +
                "<LoginNet version=\"1.1\">\n<type>LAN</type>\n<udpPort>0</udpPort>\n</LoginNet>\n</body>\n"

        private fun talkXml(duplex: String, samples: Int) =
            "$XML<body>\n<TalkConfig version=\"1.1\">\n<channelId>0</channelId>\n<duplex>$duplex</duplex>\n" +
                "<audioStreamMode>followVideoStream</audioStreamMode>\n<audioConfig>\n<audioType>adpcm</audioType>\n" +
                "<sampleRate>$SAMPLE_RATE</sampleRate>\n<samplePrecision>16</samplePrecision>\n" +
                "<lengthPerEncoder>$samples</lengthPerEncoder>\n<soundTrack>mono</soundTrack>\n</audioConfig>\n</TalkConfig>\n</body>\n"

        private fun tag(xml: String, name: String) = Regex("<$name>([^<]*)</$name>").find(xml)?.groupValues?.get(1)?.trim()
    }
}

private val XOR_KEY = intArrayOf(0x1F, 0x2D, 0x3C, 0x4B, 0x5A, 0x69, 0x78, 0xFF)

fun reolinkXor(data: ByteArray, offset: Int) =
    ByteArray(data.size) { (data[it].toInt() xor XOR_KEY[(offset + it) % 8] xor offset).toByte() }

fun reolinkHash(s: String): String =
    MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02X".format(it) }.take(31)

internal val STEPS = intArrayOf(
    7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
    130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166,
    1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845,
    8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
)
private val STEP_MOVE = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)

/** Packs sound into the 4-bit blocks Reolink cameras play. The first sample goes in the high half of each byte. */
class ReolinkAdpcm {
    private var last = 0
    private var step = 0

    fun block(pcm: ShortArray): ByteArray {
        val half = pcm.size / 2
        val b = ByteBuffer.allocate(16 + half).order(ByteOrder.LITTLE_ENDIAN)
        // Counts the sound, its 4-byte start values and the 4 bytes just before those.
        b.put("01wb".toByteArray()).putShort((half + 8).toShort()).putShort((half + 8).toShort())
        // Projects disagree on this last field. Half the block is what plays cleanly on the RLC-833A.
        b.putShort(0x0100).putShort(half.toShort())
        b.putShort(last.toShort()).put(step.toByte()).put(0)
        for (i in 0 until half) b.put((encode(pcm[2 * i].toInt()) shl 4 or encode(pcm[2 * i + 1].toInt())).toByte())
        return b.array()
    }

    private fun encode(sample: Int): Int {
        val size = STEPS[step]
        var diff = sample - last
        var code = 0
        if (diff < 0) {
            code = 8
            diff = -diff
        }
        var moved = size shr 3
        for ((bit, part) in intArrayOf(size, size shr 1, size shr 2).withIndex()) {
            if (diff >= part) {
                code = code or (4 shr bit)
                diff -= part
                moved += part
            }
        }
        last = (if (code and 8 != 0) last - moved else last + moved).coerceIn(-32768, 32767)
        step = (step + STEP_MOVE[code and 7]).coerceIn(0, STEPS.lastIndex)
        return code
    }
}
