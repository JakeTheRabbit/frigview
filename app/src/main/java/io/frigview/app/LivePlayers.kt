package io.frigview.app

import android.content.Context
import android.graphics.SurfaceTexture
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

/**
 * Battery-conscious live stream pool.
 *
 * Unlike eager pre-warming (which spun up to 12 hardware video decoders in the background),
 * this only allocates decoders for cameras actively on screen plus a tiny 2-slot LRU warm cache
 * for instant handoff into Scrub or Full Screen, and immediately releases everything on background.
 * Main thread only.
 */
@OptIn(UnstableApi::class)
object LivePlayers {
    private const val MAX_PLAYERS = 8
    private const val MAX_PARKED = 2
    private const val MAX_BESIDE_RECORDING = 4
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

        val stuck get() = player.playbackState == Player.STATE_BUFFERING && SystemClock.elapsedRealtime() - stateSince > STUCK_AFTER_MS
        val healthy get() = !stuck && player.playerError == null && player.playbackState in setOf(Player.STATE_BUFFERING, Player.STATE_READY)

        fun mute(mute: Boolean) {
            tracks.parameters = tracks.buildUponParameters().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, mute).build()
            player.volume = if (mute) 0f else 1f
        }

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
    private var recordings = 0
    private var ranOut = false
    private val limit get() = if (recordings == 0) MAX_PLAYERS else if (ranOut) 0 else MAX_BESIDE_RECORDING

    /** Everything a connection depends on. With any of it changed, a running one no longer fits. */
    fun keyOf(site: SiteConfig, stream: String, epoch: Int): List<Any?> = listOf(
        site.id, site.baseUrl, site.externalUrl, site.rtspBaseUrl, site.username, site.password, site.customHeaders,
        site.proxyBasicUser, site.proxyBasicPass, site.clientCertPath, site.clientCertPassword, site.trustedCerts, site.allowHttp,
        stream, epoch,
    )

    fun take(context: Context, site: SiteConfig, stream: String, epoch: Int, mute: Boolean): Live {
        val key = keyOf(site, stream, epoch)
        val ready = parked.firstOrNull { it.key == key && it.healthy }
        if (ready != null) {
            parked -= ready
            ready.player.playWhenReady = true
        } else {
            while (parked.isNotEmpty() && parked.size + inUse.size >= limit) parked.removeAt(0).release()
        }
        return (ready ?: build(context, site, stream, key, mute)).also { inUse += it }
    }

    /** Keeps at most [MAX_PARKED] healthy recently-used streams warm for instant Scrub/Fullscreen handoff. */
    fun giveBack(live: Live) {
        inUse -= live
        if (live.healthy && recordings == 0 && parked.none { it.key == live.key } && inUse.size + parked.size < limit) {
            live.mute(true)
            parked += live
            while (parked.size > MAX_PARKED) parked.removeAt(0).release()
        } else {
            live.release()
        }
    }

    /** Call before a recording starts to play, and [recordingClosed] after it is released. */
    fun recordingOpened() {
        recordings++
        while (parked.isNotEmpty() && parked.size + inUse.size > limit) parked.removeAt(parked.lastIndex).release()
    }

    fun recordingClosed() {
        recordings = (recordings - 1).coerceAtLeast(0)
        if (recordings == 0) ranOut = false
    }

    fun onRecordingFailure(error: PlaybackException): Boolean {
        if (!isAboutDecoders(error)) return false
        ranOut = true
        dropParked()
        return true
    }

    private fun isAboutDecoders(error: PlaybackException) =
        error.errorCode in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED

    fun onScreenFailure(error: PlaybackException) {
        if (isAboutDecoders(error)) dropParked()
    }

    fun stopAll() {
        dropParked()
    }

    private fun dropParked() {
        parked.forEach { it.release() }
        parked.clear()
    }

    private val fmp4Extractors = ExtractorsFactory { arrayOf(FragmentedMp4Extractor()) }

    private fun build(context: Context, site: SiteConfig, streamName: String, key: List<Any?>, mute: Boolean): Live {
        val tracks = DefaultTrackSelector(context.applicationContext)
        // Tight low-latency buffer: faster first frame and lower RAM pressure per live tile.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1500, 3000, 80, 200)
            .build()
        val player = ExoPlayer.Builder(context.applicationContext)
            .setTrackSelector(tracks)
            .setLoadControl(loadControl)
            .build()
        val live = Live(key, player, tracks)
        live.mute(mute)
        player.playWhenReady = true
        val rtspBase = normalizeRtspUrl(site.rtspBaseUrl)
        val useDirectRtsp = rtspBase.isNotBlank() && !FrigateApi.isUsingExternalProxy(site)
        player.setMediaSource(
            if (useDirectRtsp) {
                RtspMediaSource.Factory()
                    .setForceUseRtpTcp(true)
                    .setTimeoutMs(5000)
                    .createMediaSource(MediaItem.fromUri("$rtspBase/$streamName"))
            } else {
                ProgressiveMediaSource.Factory(
                    FrigateMseDataSource.Factory(site, FrigateApi.mseWsUrl(site, streamName)),
                    fmp4Extractors,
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
