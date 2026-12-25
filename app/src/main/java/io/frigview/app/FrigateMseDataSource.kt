package io.frigview.app

import android.content.Context
import android.net.Uri
import android.util.Log
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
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
class FrigateMseDataSource(private val wsUrl: String) : BaseDataSource(true) {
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

        val rb = Request.Builder().url(wsUrl)
        val cookieHeader = NetworkClients.cookieHeaderFor(wsUrl)
        if (cookieHeader.isNotBlank()) rb.header("Cookie", cookieHeader)
        NetworkClients.frigateTokenFor(wsUrl)?.let { rb.header("Authorization", "Bearer $it") }

        ws = NetworkClients.streamOkHttp.newWebSocket(rb.build(), object : WebSocketListener() {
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
                Log.w("FrigViewMse", "WS failure ($wsUrl) code=${response?.code}: ${t.message}")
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

    class Factory(private val wsUrl: String) : DataSource.Factory {
        override fun createDataSource(): DataSource = FrigateMseDataSource(wsUrl)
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
) {
    val context = LocalContext.current
    var hasFirstFrame by remember(site.id, streamName, reconnectEpoch) { mutableStateOf(false) }
    var retryNonce by remember(site.id, streamName, reconnectEpoch) { mutableIntStateOf(0) }

    val exoPlayer = remember(site.id, site.baseUrl, site.rtspBaseUrl, streamName, reconnectEpoch, retryNonce) {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(300, 1200, 100, 250)
            .build()

        ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .build()
            .apply {
                volume = if (mute) 0f else 1f
                playWhenReady = true
                val source = if (site.rtspBaseUrl.isNotBlank()) {
                    val rtspUrl = "${site.rtspBaseUrl.trim().trimEnd('/')}/$streamName"
                    RtspMediaSource.Factory()
                        .setForceUseRtpTcp(true)
                        .setTimeoutMs(6000)
                        .createMediaSource(MediaItem.fromUri(rtspUrl))
                } else {
                    val wsUrl = FrigateApi.mseWsUrl(site, streamName)
                    val fmp4Factory = ExtractorsFactory { arrayOf(FragmentedMp4Extractor()) }
                    ProgressiveMediaSource.Factory(
                        FrigateMseDataSource.Factory(wsUrl),
                        fmp4Factory,
                    ).createMediaSource(MediaItem.fromUri("mse://$streamName"))
                }
                setMediaSource(source)
                prepare()
            }
    }

    LaunchedEffect(mute, exoPlayer) { exoPlayer.volume = if (mute) 0f else 1f }

    var pendingRetry by remember(exoPlayer) { mutableStateOf(false) }
    LaunchedEffect(pendingRetry) {
        if (pendingRetry) {
            delay(2500)
            FrigateApi.ensureLogin(site, force = true)
            retryNonce++
        }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                hasFirstFrame = true
                pendingRetry = false
            }

            override fun onPlayerError(error: PlaybackException) {
                pendingRetry = true
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    Box(modifier = modifier.background(Color(0xFF0E1117))) {
        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(R.layout.player_texture_view, null) as PlayerView).apply {
                    useController = false
                    resizeMode = if (fillCrop) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                    player = exoPlayer
                }
            },
            update = { if (it.player !== exoPlayer) it.player = exoPlayer },
            modifier = Modifier.fillMaxSize(),
        )
        if (!hasFirstFrame) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                strokeWidth = 2.dp,
                color = Color(0xFF38BDF8),
            )
        }
    }
}

@OptIn(UnstableApi::class)
fun buildVodPlayer(
    context: Context,
    site: SiteConfig,
    camera: String,
    windowStartSec: Long,
    windowEndSec: Long,
    seekOffsetMs: Long,
): ExoPlayer {
    val vodUrl = FrigateApi.vodHlsUrl(site, camera, windowStartSec, windowEndSec)
    val httpFactory = OkHttpDataSource.Factory(NetworkClients.okHttp)
    val hlsSource = HlsMediaSource.Factory(httpFactory)
        .setAllowChunklessPreparation(true)
        .createMediaSource(MediaItem.fromUri(vodUrl))

    return ExoPlayer.Builder(context).build().apply {
        setMediaSource(hlsSource)
        if (seekOffsetMs > 0) seekTo(seekOffsetMs)
        playWhenReady = true
        prepare()
    }
}
