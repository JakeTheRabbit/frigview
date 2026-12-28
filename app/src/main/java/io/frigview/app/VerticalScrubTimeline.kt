package io.frigview.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Zoom levels for the UniFi Protect-style Vertical Timeline.
 * Span = total milliseconds visible across the vertical height of the timeline viewport.
 */
val VERTICAL_ZOOM_SPANS_MS = listOf(
    3_600_000L to "1h",
    1_200_000L to "20m",
    300_000L to "5m",
    60_000L to "1m",
    15_000L to "15s",
    5_000L to "5s",
)

private val rulerTimeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
private val rulerSecFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

/**
 * Authentic UniFi Protect-style Vertical Scrolling Timeline (styled in shadcn Dark Zinc):
 * - Newer time at TOP, older time scrolling smoothly DOWN (just swipe UP with one thumb to go backwards!)
 * - Left vertical tick ruler with crisp timestamps
 * - Continuous vertical recording spine with bright detection dots & duration pills
 * - Horizontal connector lines -> Detection icon (Person / Vehicle / Plate / Motion) -> Live thumbnail card
 * - Pinned horizontal playhead line at 26% height with live timestamp badge; active event scales up under needle
 * - Supports vertical 1-finger scrub, 2-finger pinch-to-zoom, and 1-tap event selection for instant export
 */
@Composable
fun VerticalScrubTimeline(
    site: SiteConfig,
    currentEpochMs: Long,
    zoomIndex: Int,
    segments: List<RecordingSegment>,
    events: List<FrigateEvent>,
    selectionStartMs: Long?,
    selectionEndMs: Long?,
    onScrubToMs: (epochMs: Long, isDrag: Boolean) -> Unit,
    onSelectEvent: (FrigateEvent) -> Unit,
    onPinchZoom: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val viewSpanMs = VERTICAL_ZOOM_SPANS_MS[zoomIndex.coerceIn(0, VERTICAL_ZOOM_SPANS_MS.lastIndex)].first
    val showMillis = viewSpanMs <= 15_000L
    val playheadFrac = 0.26f

    // Remembered latest values for smooth continuous pointer gesture handling
    val latestCurrentMs by rememberUpdatedState(currentEpochMs)
    // The gesture below outlives the footage it started with, and must not go by what was loaded then.
    val latestOnScrub by rememberUpdatedState(onScrubToMs)
    val latestOnPinch by rememberUpdatedState(onPinchZoom)
    val latestSpanMs by rememberUpdatedState(viewSpanMs)
    var heightPx by remember { mutableIntStateOf(1) }

    // Top of viewport is slightly newer than playhead; bottom is older (past) footage!
    val topEpochMs = currentEpochMs + (viewSpanMs * playheadFrac).toLong()
    val bottomEpochMs = topEpochMs - viewSpanMs

    // Filter events within viewport (with small padding) and de-overlap thumbnail Y slots cleanly
    val visibleEvents = remember(events, topEpochMs, bottomEpochMs, heightPx) {
        val padMs = (viewSpanMs * 0.12f).toLong()
        val inView = events
            .filter {
                val ms = (it.startTime * 1000.0).toLong()
                ms in (bottomEpochMs - padMs)..(topEpochMs + padMs)
            }
            .sortedByDescending { it.startTime }

        val minThumbGapPx = with(density) { 56.dp.toPx() }
        val placed = mutableListOf<Pair<FrigateEvent, Float>>()
        var lastThumbY = -1000f
        for (ev in inView) {
            val evMs = (ev.startTime * 1000.0).toLong()
            val rawY = ((topEpochMs - evMs).toFloat() / viewSpanMs.coerceAtLeast(1000L).toFloat()) * heightPx
            if (placed.size < 18 && rawY - lastThumbY >= minThumbGapPx) {
                placed.add(ev to rawY)
                lastThumbY = rawY
            }
        }
        placed
    }

    val rulerTextPaint = remember(density) {
        android.graphics.Paint().apply {
            isAntiAlias = true
            color = android.graphics.Color.argb(175, 161, 161, 161)
            textSize = with(density) { 11.sp.toPx() }
            typeface = android.graphics.Typeface.SANS_SERIF
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(BgDark)
            .border(BorderStroke(1.dp, UniFiHairline))
            .onSizeChanged { heightPx = it.height.coerceAtLeast(1) }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var startDragY = down.position.y
                    var baseEpochMs = latestCurrentMs
                    var lastEpochMs = baseEpochMs
                    var moved = false
                    var pinched = false

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break

                        if (pressed.size >= 2) {
                            val zoom = event.calculateZoom()
                            if (abs(zoom - 1f) > 0.04f) {
                                pinched = true
                                latestOnPinch(zoom)
                            }
                            pressed.forEach { it.consume() }
                            continue
                        }

                        if (!pinched) {
                            val change = pressed.first()
                            val dy = change.position.y - startDragY
                            if (abs(dy) > 4f) moved = true
                            if (moved) {
                                // Swipe UP (dy < 0) pulls older past footage UP under the playhead!
                                // Swipe DOWN (dy > 0) moves forward toward LIVE!
                                val h = size.height.toFloat().coerceAtLeast(1f)
                                val deltaMs = ((dy / h) * latestSpanMs).toLong()
                                val raw = baseEpochMs + deltaMs
                                val snapped = if (latestSpanMs <= 15_000L) (raw / 33L) * 33L else raw
                                lastEpochMs = snapped
                                latestOnScrub(snapped, true)
                                change.consume()
                            }
                        }
                    }

                    if (moved && !pinched) {
                        latestOnScrub(lastEpochMs, false)
                    }
                }
            }
    ) {
        // 1. Vertical Tick Ruler + Continuous Recording Spine + Event Dots + Selection Band + Connector Lines
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val span = viewSpanMs.coerceAtLeast(1000L).toFloat()
            fun yOf(ms: Long): Float = ((topEpochMs - ms).toFloat() / span) * h

            val spineX = w * 0.34f
            val iconCenterX = w * 0.50f
            val thumbLeftX = w * 0.62f

            // Major & minor ruler steps scaled by zoom
            val majorStepMs = when {
                viewSpanMs <= 5_000L -> 1_000L
                viewSpanMs <= 15_000L -> 2_000L
                viewSpanMs <= 60_000L -> 10_000L
                viewSpanMs <= 300_000L -> 60_000L
                viewSpanMs <= 1_200_000L -> 180_000L
                else -> 600_000L
            }
            val minorStepMs = majorStepMs / 5L

            // Draw minor tick marks on left edge
            var tMinor = ((bottomEpochMs / minorStepMs) + 1) * minorStepMs
            while (tMinor <= topEpochMs) {
                val ty = yOf(tMinor)
                if (ty in 0f..h) {
                    val isMajor = (tMinor % majorStepMs) == 0L
                    drawLine(
                        color = if (isMajor) Color(0xFF525252) else Color(0xFF262626),
                        start = Offset(0f, ty),
                        end = Offset(if (isMajor) 14.dp.toPx() else 7.dp.toPx(), ty),
                        strokeWidth = if (isMajor) 1.5f else 1f,
                    )
                    if (isMajor) {
                        val label = if (viewSpanMs <= 60_000L) {
                            rulerSecFmt.format(Date(tMinor))
                        } else {
                            rulerTimeFmt.format(Date(tMinor))
                        }
                        drawContext.canvas.nativeCanvas.drawText(
                            label,
                            18.dp.toPx(),
                            ty + 4.dp.toPx(),
                            rulerTextPaint,
                        )
                    }
                }
                tMinor += minorStepMs
            }

            // Spine track background
            val spineW = 6.dp.toPx()
            drawRoundRect(
                color = CardDark,
                topLeft = Offset(spineX - spineW / 2f, 0f),
                size = Size(spineW, h),
                cornerRadius = CornerRadius(spineW / 2f, spineW / 2f),
            )

            // Recorded segments along spine
            for (seg in segments) {
                val sMs = seg.startMs
                val eMs = seg.endMs
                if (eMs < bottomEpochMs || sMs > topEpochMs) continue
                val yTop = yOf(eMs).coerceIn(0f, h)
                val yBot = yOf(sMs).coerceIn(0f, h)
                if (yBot > yTop) {
                    drawRect(
                        color = Color(0xFF404040),
                        topLeft = Offset(spineX - spineW / 2f, yTop),
                        size = Size(spineW, (yBot - yTop).coerceAtLeast(2f)),
                    )
                }
            }

            // Selected [IN .. OUT] export range band on spine & canvas
            if (selectionStartMs != null && selectionEndMs != null) {
                val lo = minOf(selectionStartMs, selectionEndMs)
                val hi = maxOf(selectionStartMs, selectionEndMs)
                if (hi >= bottomEpochMs && lo <= topEpochMs) {
                    val yTop = yOf(hi).coerceIn(0f, h)
                    val yBot = yOf(lo).coerceIn(0f, h)
                    drawRect(
                        color = AccentCyan.copy(alpha = 0.08f),
                        topLeft = Offset(0f, yTop),
                        size = Size(w, (yBot - yTop).coerceAtLeast(4f)),
                    )
                    drawLine(WarnAmber, Offset(0f, yTop), Offset(w, yTop), strokeWidth = 2f)
                    drawLine(LiveGreen, Offset(0f, yBot), Offset(w, yBot), strokeWidth = 2f)
                }
            }

            // All event dots / duration pills on the spine
            for (ev in events) {
                val sMs = (ev.startTime * 1000.0).toLong()
                val eMs = ((ev.endTime ?: (ev.startTime + 8.0)) * 1000.0).toLong()
                if (eMs < bottomEpochMs || sMs > topEpochMs) continue
                val yTop = yOf(eMs).coerceIn(0f, h)
                val yBot = yOf(sMs).coerceIn(0f, h)
                val dotColor = when {
                    ev.label == "person" -> AlarmRed
                    ev.plate != null -> LiveGreen
                    ev.label in setOf("car", "truck", "motorcycle") -> WarnAmber
                    else -> Color(0xFFE5E5E5)
                }
                val pillH = (yBot - yTop).coerceAtLeast(8.dp.toPx())
                drawRoundRect(
                    color = dotColor,
                    topLeft = Offset(spineX - 4.dp.toPx(), yBot - pillH),
                    size = Size(8.dp.toPx(), pillH),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                )
            }

            // Horizontal connector hairlines from spine -> icon -> thumbnail for placed events
            for ((_, evY) in visibleEvents) {
                if (evY in 0f..h) {
                    drawLine(
                        color = Color(0xFF404040),
                        start = Offset(spineX + 5.dp.toPx(), evY),
                        end = Offset(thumbLeftX - 4.dp.toPx(), evY),
                        strokeWidth = 1.5f,
                    )
                }
            }

            // Pinned horizontal playhead line
            val py = h * playheadFrac
            drawLine(
                color = AlarmRed,
                start = Offset(0f, py),
                end = Offset(w, py),
                strokeWidth = 2.dp.toPx(),
            )
            // Center playhead ring on spine
            drawCircle(
                color = AlarmRed,
                radius = 5.5.dp.toPx(),
                center = Offset(spineX, py),
            )
            drawCircle(
                color = BgDark,
                radius = 2.5.dp.toPx(),
                center = Offset(spineX, py),
            )
        }

        // 2. Event Detection Icon Badges + Live Thumbnail Cards along the right side
        val playheadY = heightPx * playheadFrac
        visibleEvents.forEach { (ev, rawY) ->
            val isNearPlayhead = abs(rawY - playheadY) <= with(density) { 26.dp.toPx() }
            val isSelectedRange = selectionStartMs != null && selectionEndMs != null &&
                ((ev.startTime * 1000.0).toLong() in minOf(selectionStartMs, selectionEndMs)..maxOf(selectionStartMs, selectionEndMs))

            val thumbH = if (isNearPlayhead) 58.dp else 48.dp
            val thumbW = if (isNearPlayhead) 88.dp else 72.dp
            val halfThumbPx = with(density) { (thumbH / 2).roundToPx() }
            val rowTopPx = (rawY - halfThumbPx).roundToInt()

            val iconVec = when {
                ev.label == "person" -> Icons.Default.DirectionsWalk
                ev.plate != null -> Icons.Default.Badge
                ev.label in setOf("car", "truck", "motorcycle") -> Icons.Default.DirectionsCar
                ev.label == "dog" || ev.label == "cat" -> Icons.Default.Pets
                else -> Icons.Default.MotionPhotosOn
            }
            val iconTint = when {
                ev.label == "person" -> AlarmRed
                ev.plate != null -> LiveGreen
                ev.label in setOf("car", "truck", "motorcycle") -> WarnAmber
                else -> TextBright
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(0, rowTopPx) }
                    .height(thumbH),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.fillMaxWidth(0.45f))
                // Small shadcn icon chip on connector line
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isNearPlayhead) ShadcnAccent else CardDark)
                        .border(1.dp, if (isNearPlayhead) AccentCyan else UniFiHairline, RoundedCornerShape(6.dp))
                        .clickable { onSelectEvent(ev) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(iconVec, contentDescription = ev.label, tint = iconTint, modifier = Modifier.size(15.dp))
                }
                Spacer(Modifier.width(12.dp))
                // Crisp event thumbnail card (scales up under playhead!)
                Box(
                    modifier = Modifier
                        .size(thumbW, thumbH)
                        .clip(RoundedCornerShape(7.dp))
                        .background(CardDark)
                        .border(
                            width = if (isNearPlayhead || isSelectedRange) 1.5.dp else 1.dp,
                            color = when {
                                isNearPlayhead -> AccentCyan
                                isSelectedRange -> LiveGreen
                                else -> UniFiHairline
                            },
                            shape = RoundedCornerShape(7.dp),
                        )
                        .clickable { onSelectEvent(ev) }
                ) {
                    AsyncImage(
                        model = FrigateApi.thumbnailUrl(site, ev.id),
                        contentDescription = ev.label,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Text(
                        text = ev.plate ?: ev.label.replaceFirstChar { it.uppercase() },
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .background(Color(0xB809090B))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }

        // 3. Pinned Playhead Timestamp Badge on left 
        val badgeOffsetY = (heightPx * playheadFrac).roundToInt() - with(density) { 12.dp.roundToPx() }
        Box(
            modifier = Modifier
                .offset { IntOffset(with(density) { 6.dp.roundToPx() }, badgeOffsetY.coerceAtLeast(2)) }
                .clip(RoundedCornerShape(6.dp))
                .background(AlarmRed)
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = formatPreciseTime(currentEpochMs, showMillis),
                color = PrimaryFg,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        // 4. Subtle empty-state helper if no events in this window
        if (events.isEmpty() && segments.isEmpty()) {
            Text(
                text = "Swipe up to go back in time",
                color = TextMuted,
                fontSize = 13.sp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(PanelDark)
                    .border(1.dp, UniFiHairline, RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}
