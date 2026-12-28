package io.frigview.app

import android.content.Context
import android.graphics.SurfaceTexture
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import kotlinx.coroutines.delay

/**
 * Live streams that keep playing while no screen shows them, so the camera wall is there at once when
 * you come back to it. Main thread only.
 */
@OptIn(UnstableApi::class)
object LivePlayers {
    /**
     * Phones have a limited number of video decoders, often 16, shared by every app. This counts the ones on
     * screen too, and leaves some over.
     */
    private const val MAX_PLAYERS = 12
    /** A recording is full size, up to 4K, and takes as much as several of the small live streams. */
    private const val MAX_BESIDE_RECORDING = 6
    private const val RETRY_AFTER_MS = 30_000L
    private const val STUCK_AFTER_MS = 8_000L

    /**
     * The picture is drawn into [texture], which screens borrow in turn. Handing a running decoder a new
     * surface instead can leave it showing old, black buffers.
     */
    class Live(val key: List<Any?>, val player: ExoPlayer, private val tracks: DefaultTrackSelector) {
        val texture = SurfaceTexture(false)
        private val surface = Surface(texture).also { player.setVideoSurface(it) }
        var hasPicture = false
        var stateSince = SystemClock.elapsedRealtime()

        /** Waiting for far longer than the stream itself takes to give up, so it won't recover alone. */
        val stuck get() = player.playbackState == Player.STATE_BUFFERING && SystemClock.elapsedRealtime() - stateSince > STUCK_AFTER_MS
        val healthy get() = !stuck && player.playerError == null && player.playbackState in setOf(Player.STATE_BUFFERING, Player.STATE_READY)

        fun mute(mute: Boolean) {
            tracks.parameters = tracks.buildUponParameters().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, mute).build()
            player.volume = if (mute) 0f else 1f
        }

        /** A moment later, once the view that was showing it is gone. */
        fun release() {
            Handler(Looper.getMainLooper()).post {
                player.release()
                surface.release()
                texture.release()
            }
        }
    }

    private val inUse = mutableListOf<Live>()
    private val parked = mutableListOf<Live>()
    private var wanted = emptySet<List<Any?>>()
    private val failedAt = mutableMapOf<List<Any?>, Long>()
    private var recordings = 0
    private var ranOut = false
    private val limit get() = if (recordings == 0) MAX_PLAYERS else if (ranOut) 0 else MAX_BESIDE_RECORDING

    private fun keyOf(site: SiteConfig, stream: String, epoch: Int) = listOf(
        site.id, site.baseUrl, site.externalUrl, site.rtspBaseUrl, site.clientCertPath, site.customHeaders, stream, epoch,
    )

    fun take(context: Context, site: SiteConfig, stream: String, epoch: Int, mute: Boolean): Live {
        val key = keyOf(site, stream, epoch)
        val ready = parked.firstOrNull { it.key == key && it.healthy }
        if (ready != null) {
            parked -= ready
        } else {
            while (parked.isNotEmpty() && parked.size + inUse.size >= limit) parked.removeAt(0).release()
        }
        return (ready ?: build(context, site, stream, key, mute)).also { inUse += it }
    }

    /** Keeps the stream running for next time if it belongs on the camera wall, or else ends it. */
    fun giveBack(live: Live) {
        inUse -= live
        if (live.healthy && live.key in wanted && inUse.size + parked.size < limit && parked.none { it.key == live.key }) {
            live.mute(true)
            parked += live
        } else {
            live.release()
        }
    }

    /** Runs until cancelled: starts these streams one by one and replaces any that drop out. */
    suspend fun keepReady(context: Context, site: SiteConfig, streams: List<String>, epoch: Int) {
        val keys = streams.associateBy { keyOf(site, it, epoch) }
        wanted = keys.keys
        failedAt.clear()
        val network = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        while (true) {
            parked.filter { !it.healthy || it.key !in wanted }.forEach {
                if (!it.healthy) failedAt[it.key] = SystemClock.elapsedRealtime()
                parked -= it
                it.release()
            }
            // On mobile data only what you have already looked at stays on.
            if (!network.isActiveNetworkMetered) {
                for ((key, stream) in keys) {
                    if (inUse.size + parked.size >= limit) break
                    if (inUse.any { it.key == key } || parked.any { it.key == key }) continue
                    if (SystemClock.elapsedRealtime() - (failedAt[key] ?: -RETRY_AFTER_MS) < RETRY_AFTER_MS) continue
                    parked += build(context, site, stream, key, mute = true)
                    delay(200)
                }
            }
            delay(1000)
        }
    }

    /** Call before a recording starts to play, and [recordingClosed] after it is released. */
    fun recordingOpened() {
        recordings++
        while (parked.isNotEmpty() && parked.size + inUse.size > limit) parked.removeAt(parked.lastIndex).release()
    }

    fun recordingClosed() {
        recordings--
        if (recordings == 0) ranOut = false
    }

    /** True if that was about decoders. Everything kept ready then makes way until the recording is closed. */
    fun onRecordingFailure(error: PlaybackException): Boolean {
        if (!isAboutDecoders(error)) return false
        ranOut = true
        dropParked()
        return true
    }

    private fun isAboutDecoders(error: PlaybackException) =
        error.errorCode in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED

    /** A picture on screen that can't get a decoder matters more than one kept ready. */
    fun onScreenFailure(error: PlaybackException) {
        if (isAboutDecoders(error)) dropParked()
    }

    fun stopAll() {
        wanted = emptySet()
        dropParked()
    }

    private fun dropParked() {
        parked.forEach { it.release() }
        parked.clear()
    }

    private fun build(context: Context, site: SiteConfig, streamName: String, key: List<Any?>, mute: Boolean): Live {
        val tracks = DefaultTrackSelector(context.applicationContext)
        // Equal limits, so loading never pauses. A decoder can sit on several frames until it gets the next
        // one, and with few frames a second a pause in between left the picture stuck for good.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(5000, 5000, 100, 250)
            .build()
        val player = ExoPlayer.Builder(context.applicationContext)
            .setTrackSelector(tracks)
            .setLoadControl(loadControl)
            .build()
        val live = Live(key, player, tracks)
        live.mute(mute)
        player.playWhenReady = true
        val useDirectRtsp = site.rtspBaseUrl.isNotBlank() && !FrigateApi.isUsingExternalProxy(site)
        player.setMediaSource(
            if (useDirectRtsp) {
                RtspMediaSource.Factory()
                    .setForceUseRtpTcp(true)
                    .setTimeoutMs(6000)
                    .createMediaSource(MediaItem.fromUri("${site.rtspBaseUrl.trim().trimEnd('/')}/$streamName"))
            } else {
                ProgressiveMediaSource.Factory(
                    FrigateMseDataSource.Factory(site, FrigateApi.mseWsUrl(site, streamName)),
                    ExtractorsFactory { arrayOf(FragmentedMp4Extractor()) },
                ).createMediaSource(MediaItem.fromUri("mse://$streamName"))
            }
        )
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                live.stateSince = SystemClock.elapsedRealtime()
            }

            override fun onRenderedFirstFrame() {
                live.hasPicture = true
            }
        })
        player.prepare()
        return live
    }
}
