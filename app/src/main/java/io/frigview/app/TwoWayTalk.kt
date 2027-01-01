package io.frigview.app

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.io.IOException

/**
 * A way to talk that never outlives the screen it is on. Going to another app, to the floating video or
 * to the lock screen closes the microphone, and coming back doesn't open it again.
 */
@Composable
fun rememberTalkSession(vararg keys: Any?, onStopped: () -> Unit): TwoWayTalkSession {
    val session = remember(*keys) { TwoWayTalkSession() }
    val latestOnStopped by rememberUpdatedState(onStopped)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(session, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                session.stop()
                latestOnStopped()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            session.stop()
        }
    }
    return session
}

/** Words for the user. Other errors can quote an address or a login, so their own text is never shown. */
fun whyNoTalk(e: Throwable): String = when (e) {
    is TalkRefused -> e.message.orEmpty()
    is IOException -> "no answer"
    else -> "something went wrong"
}

/**
 * Two-way audio. There are two ways to a camera's speaker and [openSpeaker] picks one: straight to a
 * Reolink camera ([ReolinkTalk]), or through Frigate's stream server ([RtspTalk]).
 */
class TwoWayTalkSession {
    private var job: Job? = null
    private var mic: AudioRecord? = null

    fun start(
        scope: CoroutineScope,
        site: SiteConfig,
        camera: CameraInfo,
        onStatus: (String) -> Unit,
        onEnded: () -> Unit,
    ) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            var speaker: Speaker? = null
            var recorder: AudioRecord? = null
            try {
                speaker = openSpeaker(site, camera)
                val pcm = ShortArray(speaker.samples)
                val minBuf = AudioRecord.getMinBufferSize(speaker.rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                recorder = openMic(currentCoroutineContext().job, speaker.rate, maxOf(minBuf * 2, pcm.size * 4))
                withContext(Dispatchers.Main) { onStatus("Talking through ${camera.label}") }

                // The microphone fills blocks at exactly the speed the camera plays them, so it sets the pace.
                while (currentCoroutineContext().isActive) {
                    val read = recorder.read(pcm, 0, pcm.size)
                    if (read < 0) throw TalkRefused("the microphone stopped")
                    if (read == pcm.size) speaker.send(pcm)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Stopping closes the microphone, which can surface here as an error. That is no news.
                currentCoroutineContext().ensureActive()
                // Only the kind of error. Its text can hold the address, and with that a login.
                Log.w("FrigViewTalk", "Two-way talk error: ${t.javaClass.simpleName}")
                withContext(Dispatchers.Main) { onStatus("Couldn't talk through this camera: ${whyNoTalk(t)}") }
            } finally {
                recorder?.let(::closeMic)
                speaker?.close()
                // Whoever stopped it knows already.
                if (currentCoroutineContext().isActive) withContext(Dispatchers.Main) { onEnded() }
            }
        }
    }

    /** Closes the microphone at once, even while the camera is slow to take what was said. */
    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        mic?.let { runCatching { it.stop() } }
        mic = null
    }

    /** Opens the microphone, unless [stop] came first: connecting to a camera can take seconds. */
    @SuppressLint("MissingPermission")
    @Synchronized
    private fun openMic(owner: Job, rate: Int, bufferBytes: Int): AudioRecord {
        owner.ensureActive()
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw TalkRefused("the microphone didn't start")
        }
        recorder.startRecording()
        mic = recorder
        return recorder
    }

    @Synchronized
    private fun closeMic(recorder: AudioRecord) {
        if (mic === recorder) mic = null
        runCatching { recorder.stop() }
        recorder.release()
    }
}

/**
 * Opens the camera's speaker, straight to the camera if it is a Reolink and otherwise through Frigate's
 * stream server. That one has the camera's login already, and can get through when the camera itself
 * says no, so every refusal gets a second try there.
 */
internal suspend fun openSpeaker(
    site: SiteConfig,
    camera: CameraInfo,
    reolinkPort: Int = 9000,
    rawConfig: suspend () -> String? = { FrigateApi.rawConfig(site) },
): Speaker {
    val direct = try {
        // Not there, or not a Reolink. That says nothing about why talking fails.
        camera.address.ifBlank { null }?.let { runCatching { ReolinkTalk(it, reolinkPort) }.getOrNull() }?.let { talk ->
            try {
                val raw = rawConfig() ?: throw TalkRefused("Frigate only gives camera logins to an admin")
                val login = cameraLoginFrom(raw, camera.address, site.cameraPasswords) ?: throw TalkRefused("Frigate has no login for it")
                return ReolinkSpeaker(talk, talk.open(login))
            } catch (t: Throwable) {
                talk.close()
                throw t
            }
        }
        null
    } catch (e: TalkRefused) {
        e
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    currentCoroutineContext().ensureActive()
    try {
        val base = normalizeRtspUrl(site.rtspBaseUrl).ifBlank { hostOf(site.baseUrl)?.let { "rtsp://$it:8554" } }
            ?: throw TalkRefused("add the address for talking in Settings, for example rtsp://192.168.1.50:8554")
        return RtspTalk("$base/${camera.mainStream}")
    } catch (e: Exception) {
        // What the camera itself said is the better clue.
        throw direct ?: e
    }
}

private class ReolinkSpeaker(private val talk: ReolinkTalk, override val samples: Int) : Speaker {
    override val rate = ReolinkTalk.SAMPLE_RATE
    private val packer = ReolinkAdpcm()
    private var lastPing = System.nanoTime()

    override fun send(pcm: ShortArray) {
        talk.send(packer.block(pcm))
        if (System.nanoTime() - lastPing > 10_000_000_000L) {
            talk.keepAlive()
            lastPing = System.nanoTime()
        }
    }

    override fun close() = talk.close()
}
