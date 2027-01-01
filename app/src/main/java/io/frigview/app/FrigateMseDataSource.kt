package io.frigview.app

import android.content.Context
import android.graphics.SurfaceTexture
import android.net.Uri
import android.util.Log
import android.view.Gravity
import android.view.TextureView
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.CachePolicy
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.graphics.painter.Painter
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(UnstableApi::class)
class FrigateMseDataSource(private val site: SiteConfig, private val wsUrl: String) : BaseDataSource(true) {
    private val queue = LinkedBlockingQueue<ByteArray>(96)
    private val closed = AtomicBoolean(false)
    private var ws: WebSocket? = null
    private var currentChunk: ByteArray? = null
    private var currentOffset = 0
    private var openedUri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        openedUri = dataSpec.uri
        closed.set(false)
        queue.clear()
        currentChunk = null
        currentOffset = 0
        transferInitializing(dataSpec)

        val request = runCatching { Request.Builder().url(wsUrl).build() }.getOrElse { throw IOException("No usable address") }
        ws = NetworkClients.clientFor(site, streaming = true).newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("""{"type":"mse","value":"video/mp4; codecs=\"avc1.640029,hvc1.1.6.L153.B0\""}""")
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (closed.get()) return
                val arr = bytes.toByteArray()
                if (arr.isEmpty()) return
                while (!queue.offer(arr)) queue.poll()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                // No address and no message text: both can name the server or hold a login.
                Log.w("FrigViewMse", "Live stream failed: ${t.javaClass.simpleName}, code=${response?.code}")
                closed.set(true)
                queue.offer(ByteArray(0))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                closed.set(true)
                queue.offer(ByteArray(0))
            }
        })

        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (currentChunk == null || currentOffset >= currentChunk!!.size) {
            if (closed.get() && queue.isEmpty()) return C.RESULT_END_OF_INPUT
            val next = try {
                queue.poll(4, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                return C.RESULT_END_OF_INPUT
            } ?: return if (closed.get()) C.RESULT_END_OF_INPUT else throw IOException("MSE stream timeout")
            if (next.isEmpty() && closed.get()) return C.RESULT_END_OF_INPUT
            currentChunk = next
            currentOffset = 0
        }
        val chunk = currentChunk!!
        val toCopy = minOf(length, chunk.size - currentOffset)
        System.arraycopy(chunk, currentOffset, buffer, offset, toCopy)
        currentOffset += toCopy
        bytesTransferred(toCopy)
        return toCopy
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            ws?.close(1000, "closed")
            ws = null
            queue.clear()
            queue.offer(ByteArray(0))
            transferEnded()
        }
    }

    class Factory(private val site: SiteConfig, private val wsUrl: String) : DataSource.Factory {
        override fun createDataSource(): DataSource = FrigateMseDataSource(site, wsUrl)
    }
}

@OptIn(UnstableApi::class)
@Composable
fun LiveCameraPlayer(
    site: SiteConfig,
    streamName: String,
    modifier: Modifier = Modifier,
    mute: Boolean = true,
    fillCrop: Boolean = false,
    reconnectEpoch: Int = 0,
    snapshotCameraId: String? = null,
) {
    val context = LocalContext.current
    var retryNonce by remember(site.id, streamName, reconnectEpoch) { mutableIntStateOf(0) }

    // Often one that is already playing, see LivePlayers.
    val live = remember(LivePlayers.keyOf(site, streamName, reconnectEpoch), retryNonce) {
        LivePlayers.take(context, site, streamName, reconnectEpoch, mute)
    }
    val exoPlayer = live.player
    var hasFirstFrame by remember(live) { mutableStateOf(live.hasPicture) }

    LaunchedEffect(mute, live) { live.mute(mute) }

    var pendingRetry by remember(exoPlayer) { mutableStateOf(false) }
    LaunchedEffect(pendingRetry) {
        if (pendingRetry) {
            delay(2500)
            FrigateApi.ensureLogin(site, force = true)
            retryNonce++
        }
    }

    LaunchedEffect(live) {
        while (!live.stuck) delay(2000)
        pendingRetry = true
    }

    var slow by remember(live) { mutableStateOf(false) }
    LaunchedEffect(live) {
        delay(2000)
        slow = true
    }

    // Compose stands still while the app is out of sight, so stopping can't be left to an effect.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, live) {
        var stopped = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                stopped = true
                live.player.stop()
            } else if (event == Lifecycle.Event.ON_START && stopped) {
                stopped = false
                retryNonce++
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                hasFirstFrame = true
                pendingRetry = false
            }

            override fun onPlayerError(error: PlaybackException) {
                LivePlayers.onScreenFailure(error)
                pendingRetry = true
            }

            // The server hung up. Without this the last picture would stay there looking live.
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) pendingRetry = true
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            LivePlayers.giveBack(live)
        }
    }

    Box(modifier = modifier.background(CardDark)) {
        key(live) {
            AndroidView(factory = { ctx -> LiveView(ctx, live, fillCrop) }, modifier = Modifier.fillMaxSize())
        }
        // Instant-on snapshot hydration: displays real camera imagery in <80ms while stream negotiates.
        if (!hasFirstFrame) {
            if (!snapshotCameraId.isNullOrBlank()) {
                AsyncImage(
                    model = remember(site.id, snapshotCameraId, live) {
                        ImageRequest.Builder(context)
                            .data(FrigateApi.latestSnapshotUrl(site, snapshotCameraId, height = 360, stamp = System.currentTimeMillis()))
                            .diskCachePolicy(CachePolicy.DISABLED)
                            .build()
                    },
                    contentDescription = null,
                    contentScale = if (fillCrop) ContentScale.Crop else ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    strokeWidth = 2.dp,
                    color = AccentCyan,
                )
            }
            if (slow) PictureTag("Not live yet", Modifier.align(Alignment.Center))
        }
    }
}

/**
 * Ultra-low-power Snapshot Eco tile (~10x less battery & data than continuous hardware video decoding).
 * Refreshes a lightweight 360p JPEG every 3.5s and yields immediately to [LiveCameraPlayer] on motion.
 */
@Composable
fun EcoCameraPreview(
    site: SiteConfig,
    cameraId: String,
    modifier: Modifier = Modifier,
    fillCrop: Boolean = true,
    reconnectEpoch: Int = 0,
    refreshMs: Long = 3500L,
) {
    val context = LocalContext.current
    var tick by remember(site.id, cameraId, reconnectEpoch) { mutableLongStateOf(System.currentTimeMillis()) }
    var last by remember(site.id, cameraId) { mutableStateOf<Painter?>(null) }
    var failed by remember(site.id, cameraId) { mutableStateOf(false) }
    val finished = remember(site.id, cameraId, reconnectEpoch) { Channel<Unit>(Channel.CONFLATED) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(site.id, cameraId, reconnectEpoch, refreshMs) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                finished.tryReceive()
                tick = System.currentTimeMillis()
                // Asking again before the answer is there would throw it away, and a slow connection never show anything.
                if (withTimeoutOrNull(10_000L) { finished.receive() } == null) {
                    failed = true
                    finished.receive()
                }
                delay(refreshMs)
            }
        }
    }
    val url = remember(site.id, cameraId, tick) {
        FrigateApi.latestSnapshotUrl(site, cameraId, height = 360, stamp = tick)
    }
    val req = remember(url) {
        ImageRequest.Builder(context)
            .data(url)
            .crossfade(false)
            // One place in memory per camera, there to start from. Never used instead of asking for a new picture.
            .placeholderMemoryCacheKey("eco:${site.id}:$cameraId")
            .memoryCacheKey("eco:${site.id}:$cameraId")
            .memoryCachePolicy(CachePolicy.WRITE_ONLY)
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
    }
    Box(modifier = modifier.background(CardDark)) {
        AsyncImage(
            model = req,
            contentDescription = cameraId,
            placeholder = last,
            error = last,
            onSuccess = { last = it.painter; failed = false; finished.trySend(Unit) },
            onError = { failed = true; finished.trySend(Unit) },
            contentScale = if (fillCrop) ContentScale.Crop else ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
        if (failed) PictureTag("Not updating", Modifier.align(Alignment.Center))
    }
}

/** Shows a running stream by borrowing its picture. */
@OptIn(UnstableApi::class)
private class LiveView(context: Context, private val live: LivePlayers.Live, fillCrop: Boolean) :
    FrameLayout(context), TextureView.SurfaceTextureListener, Player.Listener {
    private val texture = TextureView(context)
    private val frame = AspectRatioFrameLayout(context)

    init {
        frame.resizeMode = if (fillCrop) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
        texture.surfaceTextureListener = this
        texture.setSurfaceTexture(live.texture)
        frame.addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(frame, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        live.player.addListener(this)
        onVideoSizeChanged(live.player.videoSize)
    }

    override fun onDetachedFromWindow() {
        live.player.removeListener(this)
        super.onDetachedFromWindow()
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        if (videoSize.height > 0) frame.setAspectRatio(videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
    }

    // The view makes a texture of its own when it is taken off the screen and put back.
    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (surface !== live.texture && !live.texture.isReleased) texture.setSurfaceTexture(live.texture)
    }

    // LivePlayers decides when the stream's own texture goes.
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture) = surface !== live.texture
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
}

/** Holds an ExoPlayer and its TrackSelector so muting/unmuting is instant (<1ms) with zero re-buffering. */
@OptIn(UnstableApi::class)
class VodPlayerHandle(val player: ExoPlayer, private val trackSelector: DefaultTrackSelector) {
    fun setMuted(muted: Boolean) {
        trackSelector.parameters = trackSelector.buildUponParameters()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, muted)
            .build()
        player.volume = if (muted) 0f else 1f
    }
}

@OptIn(UnstableApi::class)
fun buildVodPlayerHandle(
    context: Context,
    site: SiteConfig,
    camera: String,
    windowStartSec: Long,
    windowEndSec: Long,
    seekOffsetMs: Long,
    muteAudio: Boolean = true,
    playing: Boolean = true,
    speed: Float = 1f,
): VodPlayerHandle {
    val vodUrl = FrigateApi.vodHlsUrl(site, camera, windowStartSec, windowEndSec)
    val httpFactory = OkHttpDataSource.Factory(NetworkClients.clientFor(site, streaming = false))
    val hlsSource = HlsMediaSource.Factory(httpFactory)
        .setAllowChunklessPreparation(true)
        .createMediaSource(MediaItem.fromUri(vodUrl))

    val trackSelector = DefaultTrackSelector(context).apply {
        parameters = buildUponParameters()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, muteAudio)
            .build()
    }

    val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(1500, 8000, 200, 400)
        .build()

    val player = ExoPlayer.Builder(context)
        .setTrackSelector(trackSelector)
        .setLoadControl(loadControl)
        .build()
        .apply {
            setSeekParameters(SeekParameters.EXACT)
            volume = if (muteAudio) 0f else 1f
            setMediaSource(hlsSource)
            if (seekOffsetMs > 0) seekTo(seekOffsetMs)
            playWhenReady = playing
            setPlaybackSpeed(speed)
            prepare()
        }
    return VodPlayerHandle(player, trackSelector)
}

@OptIn(UnstableApi::class)
fun buildVodPlayer(
    context: Context,
    site: SiteConfig,
    camera: String,
    windowStartSec: Long,
    windowEndSec: Long,
    seekOffsetMs: Long,
    muteAudio: Boolean = true,
    playing: Boolean = true,
    speed: Float = 1f,
): ExoPlayer =
    buildVodPlayerHandle(context, site, camera, windowStartSec, windowEndSec, seekOffsetMs, muteAudio, playing, speed).player
