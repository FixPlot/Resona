package com.aidj.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sin

internal fun fmtTime(ms: Long): String {
    val t = (ms / 1000L).coerceAtLeast(0L)
    return "${t / 60}:${(t % 60).toString().padStart(2, '0')}"
}

internal fun synthBars(trackId: Long, n: Int): FloatArray {
    var s = (trackId xor 0x5DEECE66DL).coerceAtLeast(1L)
    return FloatArray(n) { i ->
        s = (s * 1103515245L + 12345L) and 0x7fffffffL
        val r = (s % 1000L) / 1000f
        val p = i.toFloat() / (n - 1)
        val env = (0.30f + 0.70f * sin(p * Math.PI).toFloat()) * (0.65f + 0.35f * abs(sin(p * 11f)))
        (env * (0.28f + 0.72f * abs(sin(i * 0.42f + r * 3.1f)))).coerceIn(0.10f, 1.0f)
    }
}

internal fun decodeBars(trackId: Long, peaks: String, n: Int): FloatArray {
    if (peaks.length < 16) return synthBars(trackId, n)
    val isV2 = peaks.length >= 200
    val raw = FloatArray(peaks.length) { i ->
        val ch = peaks[i]
        val v = when (ch) {
            in '0'..'9' -> ch - '0'
            in 'a'..'z' -> 10 + (ch - 'a')
            in 'A'..'Z' -> 10 + (ch - 'A')
            else -> 12
        }
        (v / 35f).coerceIn(0.025f, 1.0f)
    }
    val src = if (isV2) {
        raw
    } else {
        var hi = 0.25f; var lo = 1.0f
        for (v in raw) {
            if (v > hi) hi = v
            if (v > 0.08f && v < lo) lo = v
        }
        val span = (hi - lo).coerceAtLeast(0.12f)
        FloatArray(raw.size) { i ->
            val v = raw[i]
            if (v <= 0.08f) 0.03f
            else {
                val u = ((v - lo) / span).coerceIn(0f, 1f)
                (0.14f + 0.86f * u * u).coerceIn(0.03f, 1.0f)
            }
        }
    }
    if (src.size == n) return src
    return FloatArray(n) { i -> src[(i.toFloat() / n * src.size).toInt().coerceIn(0, src.lastIndex)] }
}

/**
 * Single persistent MutableLongState driven at native refresh rate (60/120Hz).
 * Never causes recomposition of the parent waveform composable!
 */
@Composable
private fun rememberSmoothPosMs(
    trackId: Long,
    durationMs: Long,
    isPlaying: Boolean,
    isScrubbing: Boolean,
    highRefresh: Boolean = true,
    isUiActive: Boolean = true,
    externalPosMs: Long? = null,
    externalSyncedAtMs: Long = 0L
): MutableLongState {
    val initPos = externalPosMs ?: DjEngine.currentPositionMs()
    val smooth = remember { mutableLongStateOf(initPos) }
    val anchor = remember { longArrayOf(initPos, System.nanoTime()) }
    val lastExtTrack = remember { longArrayOf(Long.MIN_VALUE) }
    val playingState = rememberUpdatedState(isPlaying)
    val scrubbingState = rememberUpdatedState(isScrubbing)
    val isExternalMode = externalPosMs != null
    val curExternal by rememberUpdatedState(isExternalMode)

    LaunchedEffect(trackId, isExternalMode) {
        if (!isExternalMode) {
            lastExtTrack[0] = Long.MIN_VALUE
            val cur = DjEngine.currentPositionMs()
            smooth.longValue = cur
            anchor[0] = cur
            anchor[1] = System.nanoTime()
        }
    }

    LaunchedEffect(trackId, externalPosMs, externalSyncedAtMs, isPlaying, durationMs) {
        if (externalPosMs != null && !scrubbingState.value) {
            val elapsed = if (isPlaying && externalSyncedAtMs > 0L) {
                (System.currentTimeMillis() - externalSyncedAtMs).coerceIn(0L, 4000L)
            } else 0L
            val est = if (durationMs > 0L) (externalPosMs + elapsed).coerceIn(0L, durationMs) else (externalPosMs + elapsed)
            val diff = est - smooth.longValue
            val trackChanged = lastExtTrack[0] != trackId
            lastExtTrack[0] = trackId
            if (!isPlaying || trackChanged || abs(diff) > 350L) {
                smooth.longValue = est
                anchor[0] = est
                anchor[1] = System.nanoTime()
            } else if (abs(diff) > 25L) {
                anchor[0] = smooth.longValue + (diff * 0.35f).toLong()
                anchor[1] = System.nanoTime()
            }
        }
    }

    LaunchedEffect(Unit) {
        DjEngine.playbackPosMs.collect { enginePos ->
            if (scrubbingState.value || curExternal) return@collect
            val diff = enginePos - smooth.longValue
            if (!playingState.value || abs(diff) > 260L) {
                smooth.longValue = enginePos
                anchor[0] = enginePos
                anchor[1] = System.nanoTime()
            } else if (abs(diff) > 20L) {
                anchor[0] = smooth.longValue + (diff * 0.35f).toLong()
                anchor[1] = System.nanoTime()
            }
        }
    }

    LaunchedEffect(isPlaying, trackId, durationMs, isScrubbing, highRefresh, isUiActive, isExternalMode) {
        if (!isPlaying || isScrubbing || !isUiActive) return@LaunchedEffect
        anchor[0] = smooth.longValue
        anchor[1] = System.nanoTime()
        if (highRefresh) {
            while (isActive) {
                withFrameNanos { now ->
                    val elapsed = ((now - anchor[1]) / 1_000_000L).coerceAtLeast(0L)
                    val next = anchor[0] + elapsed
                    smooth.longValue = if (durationMs > 0L) next.coerceAtMost(durationMs) else next
                }
            }
        } else {
            while (isActive) {
                delay(100L)
                val elapsed = ((System.nanoTime() - anchor[1]) / 1_000_000L).coerceAtLeast(0L)
                val next = anchor[0] + elapsed
                smooth.longValue = if (durationMs > 0L) next.coerceAtMost(durationMs) else next
            }
        }
    }
    return smooth
}

@Composable
private fun LiveTimeText(
    posState: LongState,
    dragState: State<Long?>,
    durationMs: Long,
    isRight: Boolean,
    showRemaining: Boolean,
    color: Color = Color.White,
    fontWeight: FontWeight = FontWeight.Bold
) {
    val text by remember(posState, dragState, durationMs, isRight, showRemaining) {
        derivedStateOf {
            val ms = dragState.value ?: posState.longValue
            val secMs = (ms / 1000L).coerceAtLeast(0L) * 1000L
            if (!isRight) fmtTime(secMs)
            else if (durationMs <= 0L) "0:00"
            else if (showRemaining) "-${fmtTime((durationMs - secMs).coerceAtLeast(0L))}"
            else fmtTime(durationMs)
        }
    }
    Text(text, color = color, fontSize = 11.sp, fontWeight = fontWeight)
}

@Composable
fun PowerampTapeWaveform(
    trackId: Long, peaks: String = "", durationMs: Long, isPlaying: Boolean,
    isMixing: Boolean, accent: Color, showRemaining: Boolean,
    mixMarkerMs: Long = 0L,
    heightDp: Dp = 138.dp,
    isUiActive: Boolean = true,
    externalPosMs: Long? = null,
    externalSyncedAtMs: Long = 0L,
    onToggle: () -> Unit, onPrev: () -> Unit, onNext: () -> Unit, onSeek: (Long) -> Unit
) {
    val bars = remember(trackId, peaks) { decodeBars(trackId, peaks, 220) }
    val dragState = remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(trackId) { dragState.value = null }
    val isScrubbing = dragState.value != null
    val smoothPosState = rememberSmoothPosMs(
        trackId, durationMs, isPlaying, isScrubbing,
        isUiActive = isUiActive, externalPosMs = externalPosMs, externalSyncedAtMs = externalSyncedAtMs
    )

    val curDur by rememberUpdatedState(durationMs)
    val curSeek by rememberUpdatedState(onSeek)
    val curMixing by rememberUpdatedState(isMixing)
    val curMarker by rememberUpdatedState(mixMarkerMs)

    val ovAlpha by animateFloatAsState(if (isScrubbing) 0f else 1f, tween(150), label = "oa")
    val ovScale by animateFloatAsState(if (isScrubbing) 0.86f else 1f, tween(150), label = "os")
    val scrubAlpha by animateFloatAsState(if (isScrubbing) 1f else 0f, tween(140), label = "sa")

    Box(Modifier.fillMaxWidth().height(heightDp), contentAlignment = Alignment.Center) {
        // Pure 120Hz Canvas — zero recompositions while playing
        Canvas(
            modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { if (!curMixing && curDur > 0L) dragState.value = smoothPosState.longValue },
                    onHorizontalDrag = { ch, dx ->
                        ch.consume()
                        val d = curDur; if (!curMixing && d > 0L) {
                            val totalW = 220 * 6.2.dp.toPx()
                            val base = dragState.value ?: smoothPosState.longValue
                            dragState.value = (base - (dx / totalW) * d).toLong().coerceIn(0L, d)
                        }
                    },
                    onDragEnd = {
                        dragState.value?.let { target ->
                            smoothPosState.longValue = target
                            curSeek(target)
                        }
                        dragState.value = null
                    },
                    onDragCancel = { dragState.value = null }
                )
            }
        ) {
            val step = 6.2.dp.toPx(); val barW = 3.2.dp.toPx()
            val totalW = bars.size * step; val cx = size.width / 2f; val cy = size.height / 2f
            val pos = dragState.value ?: smoothPosState.longValue
            val frac = if (curDur > 0L) (pos.toFloat() / curDur).coerceIn(0f, 1f) else 0f
            val headX = frac * totalW
            val upcomingCol = if (isMixing) accent else Color.White

            for (i in bars.indices) {
                val x = cx + (i * step - headX)
                if (x < -barW || x > size.width + barW) continue
                val edge = (minOf(x, size.width - x) / (size.width * 0.14f)).coerceIn(0.10f, 1f)
                val h = (size.height * 0.84f * bars[i]).coerceAtLeast(barW)
                val col = if (x <= cx) Color.White.copy(alpha = 0.24f * edge) else upcomingCol.copy(alpha = 0.88f * edge)
                drawRoundRect(col, Offset(x - barW / 2f, cy - h / 2f), Size(barW, h), CornerRadius(barW / 2f, barW / 2f))
            }
            if (curMarker in 1L until curDur) {
                val mX = cx + ((curMarker.toFloat() / curDur) * totalW - headX)
                if (mX in -4f..(size.width + 4f)) {
                    val mEdge = (minOf(mX, size.width - mX) / (size.width * 0.14f)).coerceIn(0.15f, 1f)
                    val topY = 10.dp.toPx()
                    val botY = size.height - 10.dp.toPx()
                    drawLine(
                        accent.copy(alpha = 0.88f * mEdge),
                        Offset(mX, topY), Offset(mX, botY),
                        strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round
                    )
                    drawCircle(accent.copy(alpha = 0.96f * mEdge), radius = 3.2.dp.toPx(), center = Offset(mX, topY))
                }
            }
            if (scrubAlpha > 0.02f) {
                drawLine(
                    Color.White.copy(alpha = 0.95f * scrubAlpha),
                    Offset(cx, 12.dp.toPx()), Offset(cx, size.height - 12.dp.toPx()),
                    strokeWidth = 2.4.dp.toPx(), cap = StrokeCap.Round
                )
            }
        }

        // Poweramp-style scrub overlay: [0:16]  |  [2:59]
        if (scrubAlpha > 0.02f) {
            Row(
                modifier = Modifier.alpha(scrubAlpha),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(26.dp)
            ) {
                TimePillBox { LiveTimeText(smoothPosState, dragState, durationMs, isRight = false, showRemaining = false) }
                TimePillBox { LiveTimeText(smoothPosState, dragState, durationMs, isRight = true, showRemaining = showRemaining) }
            }
        }

        // Sleek edge Prev / Next buttons (lightweight, no muddy circles)
        Box(
            Modifier.align(Alignment.CenterStart).padding(start = 10.dp).alpha(ovAlpha * 0.78f)
                .size(40.dp).clip(CircleShape).clickable(enabled = !isScrubbing) { onPrev() },
            contentAlignment = Alignment.Center
        ) { IconPrev(Color.White, 19.dp) }

        Box(
            Modifier.align(Alignment.CenterEnd).padding(end = 10.dp).alpha(ovAlpha * 0.78f)
                .size(40.dp).clip(CircleShape).clickable(enabled = !isScrubbing) { onNext() },
            contentAlignment = Alignment.Center
        ) { IconNext(Color.White, 19.dp) }

        // Crisp Play <-> Pause pill morph (zero overlap)
        Box(Modifier.alpha(ovAlpha).scale(ovScale), contentAlignment = Alignment.Center) {
            AnimatedContent(
                targetState = isPlaying,
                transitionSpec = {
                    (fadeIn(tween(150, delayMillis = 60)) + scaleIn(spring(stiffness = Spring.StiffnessMedium), initialScale = 0.90f)) togetherWith
                        (fadeOut(tween(80)) + scaleOut(tween(80), targetScale = 0.92f))
                },
                label = "playmorph"
            ) { playing ->
                if (playing) {
                    Row(
                        modifier = Modifier
                            .shadow(10.dp, RoundedCornerShape(50))
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.92f))
                            .clickable(enabled = !isScrubbing) { onToggle() }
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        LiveTimeText(smoothPosState, dragState, durationMs, isRight = false, showRemaining = false)
                        IconPause(Color.White, 16.dp)
                        LiveTimeText(smoothPosState, dragState, durationMs, isRight = true, showRemaining = showRemaining)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TimePillBox { LiveTimeText(smoothPosState, dragState, durationMs, isRight = false, showRemaining = false) }
                        Box(
                            modifier = Modifier.size(66.dp).shadow(12.dp, CircleShape).clip(CircleShape)
                                .background(Color.Black).clickable(enabled = !isScrubbing) { onToggle() },
                            contentAlignment = Alignment.Center
                        ) { IconPlay(Color.White, 27.dp) }
                        TimePillBox { LiveTimeText(smoothPosState, dragState, durationMs, isRight = true, showRemaining = showRemaining) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TimePillBox(content: @Composable () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.88f)).padding(horizontal = 10.dp, vertical = 5.dp)) {
        content()
    }
}

@Composable
fun StaticWaveformControls(
    trackId: Long, peaks: String = "", durationMs: Long, isPlaying: Boolean,
    isMixing: Boolean, accent: Color, showRemaining: Boolean,
    mixMarkerMs: Long = 0L,
    isUiActive: Boolean = true,
    externalPosMs: Long? = null,
    externalSyncedAtMs: Long = 0L,
    onToggle: () -> Unit, onPrev: () -> Unit, onNext: () -> Unit, onSeek: (Long) -> Unit
) {
    val bars = remember(trackId, peaks) { decodeBars(trackId, peaks, 64) }
    var widthPx by remember { mutableFloatStateOf(1f) }
    val dragMsState = remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(trackId) { dragMsState.value = null }
    val smoothPosState = rememberSmoothPosMs(
        trackId, durationMs, isPlaying, dragMsState.value != null,
        highRefresh = false, isUiActive = isUiActive,
        externalPosMs = externalPosMs, externalSyncedAtMs = externalSyncedAtMs
    )
    val curDur by rememberUpdatedState(durationMs); val curSeek by rememberUpdatedState(onSeek); val curMixing by rememberUpdatedState(isMixing)
    val curMarker by rememberUpdatedState(mixMarkerMs)

    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Canvas(
            modifier = Modifier.fillMaxWidth().height(50.dp).onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(Unit) {
                    detectTapGestures { off ->
                        if (!curMixing && curDur > 0L) {
                            val target = ((off.x / widthPx).coerceIn(0f, 1f) * curDur).toLong()
                            smoothPosState.longValue = target; curSeek(target)
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { off -> if (!curMixing && curDur > 0L) dragMsState.value = ((off.x / widthPx).coerceIn(0f, 1f) * curDur).toLong() },
                        onHorizontalDrag = { ch, _ -> ch.consume(); if (!curMixing && curDur > 0L) dragMsState.value = ((ch.position.x / widthPx).coerceIn(0f, 1f) * curDur).toLong() },
                        onDragEnd = {
                            dragMsState.value?.let { smoothPosState.longValue = it; curSeek(it) }
                            dragMsState.value = null
                        },
                        onDragCancel = { dragMsState.value = null }
                    )
                }
        ) {
            val pos = dragMsState.value ?: smoothPosState.longValue
            val frac = if (curDur > 0L) (pos.toFloat() / curDur).coerceIn(0f, 1f) else 0f
            val slot = size.width / bars.size; val barW = (slot * 0.56f).coerceAtLeast(2f); val cy = size.height / 2f
            val actCol = if (isMixing) accent else Color.White; val inactCol = Color.White.copy(alpha = 0.28f)
            for (i in bars.indices) {
                val h = (size.height * bars[i]).coerceAtLeast(barW); val x = i * slot + (slot - barW) / 2f
                drawRoundRect(if ((i + 0.5f) / bars.size <= frac) actCol else inactCol, Offset(x, cy - h / 2f), Size(barW, h), CornerRadius(barW / 2f, barW / 2f))
            }
            if (curMarker in 1L until curDur) {
                val mX = (curMarker.toFloat() / curDur).coerceIn(0f, 1f) * size.width
                drawLine(
                    accent.copy(alpha = 0.92f),
                    Offset(mX, 2.dp.toPx()), Offset(mX, size.height - 2.dp.toPx()),
                    strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round
                )
                drawCircle(accent, radius = 2.6.dp.toPx(), center = Offset(mX, 2.dp.toPx()))
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            LiveTimeText(smoothPosState, dragMsState, durationMs, isRight = false, showRemaining = false, color = Color.White.copy(alpha = 0.78f), fontWeight = FontWeight.Medium)
            LiveTimeText(smoothPosState, dragMsState, durationMs, isRight = true, showRemaining = showRemaining, color = Color.White.copy(alpha = 0.65f), fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
            IconButton(onClick = onPrev, modifier = Modifier.size(48.dp)) { IconPrev(Color.White, 26.dp) }
            Box(Modifier.size(64.dp).shadow(12.dp, CircleShape).clip(CircleShape).background(Color.White).clickable { onToggle() }, contentAlignment = Alignment.Center) {
                if (isPlaying) IconPause(Color(0xFF0A0B0F), 28.dp) else IconPlay(Color(0xFF0A0B0F), 28.dp)
            }
            IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) { IconNext(Color.White, 26.dp) }
        }
    }
}
