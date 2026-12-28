package io.frigview.app

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.*
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-Kotlin Two-Way Audio. Reolink cameras are reached directly, see [ReolinkTalk]. Everything
 * else goes through the RTSP ONVIF / go2rtc backchannel.
 *
 * Captures 8 kHz mono PCM from the Android microphone, encodes 20 ms frames to
 * G.711 μ-law (PCMU) or A-law (PCMA) depending on the camera's SDP `sendonly`
 * backchannel track, and streams RTP-over-RTSP-TCP interleaved packets straight
 * to the camera's speaker via Frigate/go2rtc.
 */
class TwoWayTalkSession {
    private val running = AtomicBoolean(false)
    private var job: Job? = null

    val isActive: Boolean get() = running.get()

    @SuppressLint("MissingPermission")
    fun start(
        scope: CoroutineScope,
        site: SiteConfig,
        camera: CameraInfo,
        onStatus: (String) -> Unit,
        onEnded: () -> Unit,
    ) {
        if (!running.compareAndSet(false, true)) return
        job = scope.launch(Dispatchers.IO) {
            var socket: Socket? = null
            var recorder: AudioRecord? = null
            try {
                if (talkNatively(site, camera, onStatus)) return@launch
                val rtspUrl = resolveRtspUrl(site, camera)
                if (rtspUrl == null) {
                    withContext(Dispatchers.Main) {
                        onStatus("Add the address for talking in Settings, for example rtsp://192.168.1.50:8554")
                    }
                    return@launch
                }

                val uri = URI(rtspUrl)
                val host = uri.host ?: error("Invalid RTSP host")
                val port = if (uri.port > 0) uri.port else 8554

                socket = Socket().apply {
                    connect(InetSocketAddress(host, port), 5000)
                    soTimeout = 5000
                    tcpNoDelay = true
                }
                val input = BufferedInputStream(socket.getInputStream())
                val out = socket.getOutputStream()
                var cseq = 1

                // 1. DESCRIBE with ONVIF backchannel header
                val descResp = rtspRequest(
                    out, input,
                    "DESCRIBE $rtspUrl RTSP/1.0\r\n" +
                        "CSeq: ${cseq++}\r\n" +
                        "Accept: application/sdp\r\n" +
                        "Require: www.onvif.org/ver20/backchannel\r\n" +
                        "User-Agent: FrigView/1.1\r\n\r\n"
                )
                if (!descResp.statusLine.contains("200")) {
                    error("Camera/go2rtc rejected backchannel (${descResp.statusLine})")
                }

                val track = parseBackchannelTrack(descResp.body, rtspUrl)
                    ?: error("it doesn't offer a way to talk")

                // 2. SETUP backchannel audio track over TCP interleaved (ch 0-1)
                val setupResp = rtspRequest(
                    out, input,
                    "SETUP ${track.controlUrl} RTSP/1.0\r\n" +
                        "CSeq: ${cseq++}\r\n" +
                        "Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n" +
                        "Require: www.onvif.org/ver20/backchannel\r\n" +
                        "User-Agent: FrigView/1.1\r\n\r\n"
                )
                if (!setupResp.statusLine.contains("200")) {
                    error("Backchannel SETUP failed (${setupResp.statusLine})")
                }
                val session = setupResp.headers["session"]?.substringBefore(';')?.trim()
                    ?: error("Missing RTSP Session header")
                val interleavedCh = parseInterleavedChannel(setupResp.headers["transport"])

                // 3. PLAY to start backchannel reception
                val playResp = rtspRequest(
                    out, input,
                    "PLAY $rtspUrl RTSP/1.0\r\n" +
                        "CSeq: ${cseq++}\r\n" +
                        "Session: $session\r\n" +
                        "Require: www.onvif.org/ver20/backchannel\r\n" +
                        "User-Agent: FrigView/1.1\r\n\r\n"
                )
                if (!playResp.statusLine.contains("200")) {
                    error("Backchannel PLAY failed (${playResp.statusLine})")
                }

                // 4. Open Android Microphone (8kHz mono 16-bit PCM)
                val sampleRate = 8000
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(1600)

                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2,
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    error("Microphone failed to initialize")
                }
                recorder.startRecording()

                withContext(Dispatchers.Main) { onStatus("Talking through ${camera.label}") }

                // 5. Stream 20 ms G.711 frames (160 samples = 160 bytes)
                val pcmFrame = ShortArray(160)
                val encoded = ByteArray(160)
                val packet = ByteArray(4 + 12 + 160)
                var rtpSeq = 1
                var rtpTs = 0
                val ssrc = (System.currentTimeMillis() and 0x7FFFFFFF).toInt()

                while (running.get() && currentCoroutineContext().isActive) {
                    val read = recorder.read(pcmFrame, 0, pcmFrame.size)
                    if (read <= 0) continue
                    for (i in 0 until read) {
                        encoded[i] = if (track.useAlaw) linearToAlaw(pcmFrame[i]) else linearToUlaw(pcmFrame[i])
                    }
                    val rtpLen = 12 + read
                    packet[0] = '$'.code.toByte()
                    packet[1] = interleavedCh.toByte()
                    packet[2] = ((rtpLen shr 8) and 0xFF).toByte()
                    packet[3] = (rtpLen and 0xFF).toByte()

                    // RTP Header (12 bytes)
                    packet[4] = 0x80.toByte() // V=2
                    packet[5] = (track.payloadType and 0x7F).toByte()
                    packet[6] = ((rtpSeq shr 8) and 0xFF).toByte()
                    packet[7] = (rtpSeq and 0xFF).toByte()
                    ByteBuffer.wrap(packet, 8, 4).putInt(rtpTs)
                    ByteBuffer.wrap(packet, 12, 4).putInt(ssrc)
                    System.arraycopy(encoded, 0, packet, 16, read)

                    out.write(packet, 0, 4 + rtpLen)
                    out.flush()
                    rtpSeq = (rtpSeq + 1) and 0xFFFF
                    rtpTs += read
                }

                // Graceful TEARDOWN
                runCatching {
                    val td = "TEARDOWN $rtspUrl RTSP/1.0\r\nCSeq: ${cseq++}\r\nSession: $session\r\n\r\n"
                    out.write(td.toByteArray(Charsets.US_ASCII))
                    out.flush()
                }
            } catch (t: Throwable) {
                Log.w("FrigViewTalk", "Two-way talk error: ${t.message}")
                withContext(Dispatchers.Main) {
                    onStatus("Couldn't talk through this camera: ${t.message ?: "no answer"}")
                }
            } finally {
                running.set(false)
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
                runCatching { socket?.close() }
                withContext(Dispatchers.Main) { onEnded() }
            }
        }
    }

    fun stop() {
        running.set(false)
        job?.cancel()
        job = null
    }

    /** Returns false when this isn't a Reolink camera we can reach, so the standard way gets its turn. */
    @SuppressLint("MissingPermission")
    private suspend fun talkNatively(site: SiteConfig, camera: CameraInfo, onStatus: (String) -> Unit): Boolean {
        if (camera.address.isBlank()) return false
        val talk = runCatching { ReolinkTalk(camera.address) }.getOrElse { return false }
        var recorder: AudioRecord? = null
        try {
            val raw = FrigateApi.rawConfig(site) ?: throw TalkRefused("Frigate only gives camera logins to an admin")
            val login = cameraLoginFrom(raw, camera.address, site.cameraPasswords) ?: throw TalkRefused("Frigate has no login for it")
            val pcm = ShortArray(talk.open(login))
            val rate = ReolinkTalk.SAMPLE_RATE
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf * 2, pcm.size * 4),
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) throw TalkRefused("the microphone didn't start")
            recorder.startRecording()
            withContext(Dispatchers.Main) { onStatus("Talking through ${camera.label}") }

            val packer = ReolinkAdpcm()
            var lastPing = System.nanoTime()
            // The microphone fills blocks at exactly the speed the camera plays them, so it sets the pace.
            while (running.get() && currentCoroutineContext().isActive) {
                val read = recorder.read(pcm, 0, pcm.size)
                if (read < 0) throw TalkRefused("the microphone stopped")
                if (read < pcm.size) continue
                talk.send(packer.block(pcm))
                if (System.nanoTime() - lastPing > 10_000_000_000L) {
                    talk.keepAlive()
                    lastPing = System.nanoTime()
                }
            }
            return true
        } finally {
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            talk.close()
        }
    }

    private fun resolveRtspUrl(site: SiteConfig, camera: CameraInfo): String? {
        if (site.rtspBaseUrl.isNotBlank()) {
            return "${site.rtspBaseUrl.trim().trimEnd('/')}/${camera.mainStream}"
        }
        // Fallback: try standard go2rtc port 8554 on the Frigate host
        val host = runCatching { URI(site.baseUrl.trim()).host }.getOrNull() ?: return null
        return "rtsp://$host:8554/${camera.mainStream}"
    }

    private data class RtspResponse(val statusLine: String, val headers: Map<String, String>, val body: String)
    private data class BackchannelTrack(val controlUrl: String, val payloadType: Int, val useAlaw: Boolean)

    private fun rtspRequest(out: OutputStream, input: BufferedInputStream, req: String): RtspResponse {
        out.write(req.toByteArray(Charsets.US_ASCII))
        out.flush()
        val headerBuf = StringBuilder()
        var prev = 0
        while (true) {
            val b = input.read()
            if (b == -1) break
            headerBuf.append(b.toChar())
            val len = headerBuf.length
            if (len >= 4 && headerBuf[len - 4] == '\r' && headerBuf[len - 3] == '\n' &&
                headerBuf[len - 2] == '\r' && headerBuf[len - 1] == '\n'
            ) break
            prev = b
        }
        val lines = headerBuf.toString().split("\r\n").filter { it.isNotEmpty() }
        val status = lines.firstOrNull() ?: ""
        val headers = mutableMapOf<String, String>()
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
        val bodyBytes = ByteArray(contentLen)
        var read = 0
        while (read < contentLen) {
            val r = input.read(bodyBytes, read, contentLen - read)
            if (r <= 0) break
            read += r
        }
        return RtspResponse(status, headers, String(bodyBytes, 0, read, Charsets.UTF_8))
    }

    private fun parseBackchannelTrack(sdp: String, baseUrl: String): BackchannelTrack? {
        val sections = sdp.split("\nm=", "\r\nm=")
        for (sec in sections.drop(1)) {
            if (!sec.startsWith("audio")) continue
            if (!sec.contains("a=sendonly")) continue
            val lines = sec.lines()
            var control = ""
            var pt = 0
            var alaw = false
            for (l in lines) {
                val t = l.trim()
                if (t.startsWith("a=control:")) control = t.removePrefix("a=control:").trim()
                if (t.startsWith("a=rtpmap:") && t.contains("PCMA", ignoreCase = true)) {
                    pt = t.removePrefix("a=rtpmap:").substringBefore(' ').toIntOrNull() ?: 8
                    alaw = true
                } else if (t.startsWith("a=rtpmap:") && t.contains("PCMU", ignoreCase = true)) {
                    pt = t.removePrefix("a=rtpmap:").substringBefore(' ').toIntOrNull() ?: 0
                    alaw = false
                }
            }
            if (control.isNotBlank()) {
                val fullControl = if (control.startsWith("rtsp://")) control
                else "${baseUrl.trimEnd('/')}/${control.trimStart('/')}"
                return BackchannelTrack(fullControl, pt, alaw)
            }
        }
        return null
    }

    private fun parseInterleavedChannel(transport: String?): Int {
        if (transport == null) return 0
        val marker = "interleaved="
        val idx = transport.indexOf(marker)
        if (idx < 0) return 0
        return transport.substring(idx + marker.length).substringBefore('-').substringBefore(';').trim().toIntOrNull() ?: 0
    }

    // Standard ITU-T G.711 μ-law encoder
    private fun linearToUlaw(pcm: Short): Byte {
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
    private fun linearToAlaw(pcm: Short): Byte {
        var sample = pcm.toInt()
        val sign = if (sample >= 0) 0x80 else {
            sample = -sample - 1
            0x00
        }
        if (sample > 32767) sample = 32767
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
}
