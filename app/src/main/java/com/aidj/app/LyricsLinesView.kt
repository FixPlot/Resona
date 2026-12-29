package com.aidj.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private class CascadePulse(
    val startNs: Long,
    val originIndex: Int,
    val direction: Int,
    var scrolledSoFarPx: Float = 0f,
    var scrollDone: Boolean = false,
    var abortStartNs: Long = 0L
)

private class CascadeWaveState {
    val pulses = ArrayList<CascadePulse>(4)
    val frameNs = mutableLongStateOf(0L)
    val activeSignal = mutableIntStateOf(0)

    fun startPulse(originIndex: Int, deltaPx: Float): CascadePulse {
        val now = System.nanoTime()
        val p = CascadePulse(
            startNs = now,
            originIndex = originIndex,
            direction = if (deltaPx >= 0f) 1 else -1
        )
        pulses.add(p)
        if (pulses.size > 5) pulses.removeAt(0)
        frameNs.longValue = now
        activeSignal.intValue += 1
        return p
    }

    fun abortAll() {
        val now = System.nanoTime()
        for (p in pulses) {
            if (p.abortStartNs == 0L) p.abortStartNs = now
            p.scrollDone = true
        }
    }

    fun clear() {
        pulses.clear()
        frameNs.longValue = System.nanoTime()
    }

    fun stepFrame(nowNs: Long): Boolean {
        frameNs.longValue = nowNs
        val it = pulses.iterator()
        while (it.hasNext()) {
            val p = it.next()
            val ageMs = (nowNs - p.startNs) / 1_000_000f
            val abortedDone = p.abortStartNs > 0L && (nowNs - p.abortStartNs) > 160_000_000L
            if (abortedDone || (p.scrollDone && ageMs > 1050f)) {
                it.remove()
            }
        }
        return pulses.isNotEmpty()
    }

    fun offsetForRow(rowIndex: Int, maxWavePx: Float): Float {
        val nowNs = frameNs.longValue
        if (pulses.isEmpty()) return 0f
        var total = 0f
        for (i in 0 until pulses.size) {
            val p = pulses[i]
            val scrolled = p.scrolledSoFarPx
            if (abs(scrolled) < 0.5f) continue
            val step = if (p.direction >= 0) {
                (rowIndex - p.originIndex).coerceIn(0, 9)
            } else {
                (p.originIndex - rowIndex).coerceIn(0, 9)
            }
            if (step <= 0) continue

            val ageMs = ((nowNs - p.startNs) / 1_000_000f).coerceAtLeast(0f)
            val delayMs = step * 52f
            val durMs = 380f + step * 20f
            val u = ((ageMs - delayMs) / durMs).coerceIn(0f, 1f)
            val inv = 1f - u
            val eased = 1f - inv * inv * inv
            var rem = 1f - eased

            if (p.abortStartNs > 0L) {
                val ab = ((nowNs - p.abortStartNs) / 150_000_000f).coerceIn(0f, 1f)
                rem *= (1f - ab) * (1f - ab)
            }
            if (rem > 0.001f) {
                total += scrolled.coerceIn(-maxWavePx, maxWavePx) * rem
            }
        }
        return total
    }
}

private val blurLevelsPx = intArrayOf(0, 2, 5, 8, 12, 16)
private val blurEffectPool: Array<RenderEffect?> by lazy {
    if (Build.VERSION.SDK_INT >= 31) {
        Array(blurLevelsPx.size) { i ->
            val px = blurLevelsPx[i]
            if (px <= 0) null else BlurEffect(px.toFloat(), px.toFloat(), TileMode.Decal)
        }
    } else arrayOfNulls(blurLevelsPx.size)
}

private class LyricsClockState(initialMs: Long) {
    val posMs = mutableLongStateOf(initialMs)
    var anchorPosMs: Long = initialMs
    var anchorNs: Long = System.nanoTime()

    fun snap(ms: Long) {
        val safe = ms.coerceAtLeast(0L)
        posMs.longValue = safe
        anchorPosMs = safe
        anchorNs = System.nanoTime()
    }
}

private fun currentActiveLyricsPosMs(): Long {
    val conn = PhoneConnectManager.state.value
    if (!JamManager.state.value.isActive && conn.controlPcMode && conn.pcConnected) {
        val lc = PhoneConnectManager.liveClock.value
        val useLive = lc.syncedAtMs > 0L && (PhoneConnectManager.isStreamActive || lc.syncedAtMs >= conn.pcState.syncedAtMs)
        val basePos = if (useLive) lc.posMs else conn.pcState.posMs
        val dur = if (useLive) lc.durMs else conn.pcState.durMs
        val playing = if (useLive) lc.isPlaying else conn.pcState.isPlaying
        val syncMs = if (useLive) lc.syncedAtMs else conn.pcState.syncedAtMs
        val hwLat = if (useLive) lc.hwLatencyMs else conn.pcState.hwLatencyMs
        val elapsed = if (playing && syncMs > 0L) (System.currentTimeMillis() - syncMs).coerceIn(0L, 4000L) else 0L
        val pos = basePos + elapsed - hwLat
        return if (dur > 0L) pos.coerceIn(0L, dur) else pos.coerceAtLeast(0L)
    }
    return DjEngine.currentPositionMs()
}

@Composable
private fun rememberLyricsClock(
    trackId: Long,
    isPlaying: Boolean,
    isSynced: Boolean,
    isRichSynced: Boolean,
    offsetMs: Long
): LyricsClockState {
    val curOffset by rememberUpdatedState(offsetMs)
    val pcModeOn by remember {
        PhoneConnectManager.state.map { it.controlPcMode && it.pcConnected }.distinctUntilChanged()
    }.collectAsState(initial = PhoneConnectManager.state.value.let { it.controlPcMode && it.pcConnected })
    val jamOn by remember {
        JamManager.state.map { it.isActive }.distinctUntilChanged()
    }.collectAsState(initial = JamManager.state.value.isActive)
    val isPcRemote = !jamOn && pcModeOn

    val clock = remember(trackId, isPcRemote) {
        LyricsClockState((currentActiveLyricsPosMs() - curOffset).coerceAtLeast(0L))
    }
    val playingState by rememberUpdatedState(isPlaying)

    LaunchedEffect(trackId, offsetMs, isPcRemote) {
        clock.snap((currentActiveLyricsPosMs() - offsetMs).coerceAtLeast(0L))
    }

    LaunchedEffect(trackId, isSynced, isPcRemote) {
        if (!isSynced) return@LaunchedEffect
        clock.snap((currentActiveLyricsPosMs() - curOffset).coerceAtLeast(0L))

        if (isPcRemote) {
            PhoneConnectManager.liveClock.collect { lc ->
                if (lc.syncedAtMs <= 0L) return@collect
                val el = if (lc.isPlaying) (System.currentTimeMillis() - lc.syncedAtMs).coerceIn(0L, 4000L) else 0L
                val rawPos = (lc.posMs + el - lc.hwLatencyMs).let {
                    if (lc.durMs > 0L) it.coerceIn(0L, lc.durMs) else it.coerceAtLeast(0L)
                }
                val targetPos = (rawPos - curOffset).coerceAtLeast(0L)
                val diff = targetPos - clock.posMs.longValue
                if (!playingState || abs(diff) > 140L) {
                    clock.snap(targetPos)
                } else if (abs(diff) > 16L) {
                    clock.anchorPosMs = clock.posMs.longValue + (diff * 0.58f).toLong()
                    clock.anchorNs = System.nanoTime()
                }
            }
        } else {
            DjEngine.playbackPosMs.collect { enginePos ->
                val targetPos = (enginePos - curOffset).coerceAtLeast(0L)
                val diff = targetPos - clock.posMs.longValue
                if (!playingState || abs(diff) > 220L) {
                    clock.snap(targetPos)
                } else if (abs(diff) > 16L) {
                    clock.anchorPosMs = clock.posMs.longValue + (diff * 0.42f).toLong()
                    clock.anchorNs = System.nanoTime()
                }
            }
        }
    }

    LaunchedEffect(trackId, isPlaying, isSynced, isRichSynced, isPcRemote) {
        if (!isPlaying || !isSynced) return@LaunchedEffect
        clock.anchorPosMs = clock.posMs.longValue
        clock.anchorNs = System.nanoTime()
        if (isRichSynced) {
            while (isActive) {
                withFrameNanos { now ->
                    val elapsed = ((now - clock.anchorNs) / 1_000_000L).coerceAtLeast(0L)
                    clock.posMs.longValue = (clock.anchorPosMs + elapsed).coerceAtLeast(0L)
                }
            }
        } else {
            while (isActive) {
                delay(50L)
                val elapsed = ((System.nanoTime() - clock.anchorNs) / 1_000_000L).coerceAtLeast(0L)
                clock.posMs.longValue = (clock.anchorPosMs + elapsed).coerceAtLeast(0L)
            }
        }
    }
    return clock
}

@Composable
internal fun SpicyLyricsLinesView(
    trackId: Long,
    lyrics: TrackLyrics,
    theme: ThemeConfig,
    translation: TrackLyricsTranslation?,
    isTranslating: Boolean,
    isPlaying: Boolean,
    accent: Color,
    onSeek: (Long) -> Unit,
    horizontalPadding: Dp = 22.dp,
    topPadding: Dp = 46.dp,
    bottomPadding: Dp = 190.dp,
    activeViewportFraction: Float = 0.27f,
    showFooter: Boolean = true
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val listState = rememberLazyListState()
    val textMeasurer = rememberTextMeasurer(cacheSize = 256)
    val spectrumDelayMs by remember { EqStore.config.map { it.spectrumDelayMs }.distinctUntilChanged() }
        .collectAsState(initial = EqStore.config.value.spectrumDelayMs)
    val trCfg by LyricsTranslateStore.config.collectAsState()
    val pcOffOn by remember {
        PhoneConnectManager.state.map { it.controlPcMode && it.pcConnected }.distinctUntilChanged()
    }.collectAsState(initial = PhoneConnectManager.state.value.let { it.controlPcMode && it.pcConnected })
    val jamOffOn by remember {
        JamManager.state.map { it.isActive }.distinctUntilChanged()
    }.collectAsState(initial = JamManager.state.value.isActive)
    val totalOffsetMs = (if (!jamOffOn && pcOffOn) 0L else spectrumDelayMs.toLong().coerceIn(-400L, 600L)) + theme.lyricsOffsetMs.toLong()
    val clock = rememberLyricsClock(trackId, isPlaying, lyrics.isSynced, lyrics.isRichSynced, totalOffsetMs)
    val smoothPos = clock.posMs
    val waveState = remember(trackId) { CascadeWaveState() }
    val maxCascadePx = remember(density) { with(density) { 185.dp.toPx() } }
    val scrollEasing = remember { CubicBezierEasing(0.20f, 0.92f, 0.30f, 1.0f) }
    var isUserDragging by remember { mutableStateOf(false) }
    var resumeAutoScrollAt by remember { mutableLongStateOf(0L) }
    var userBrowsing by remember { mutableStateOf(false) }
    var didInitialScroll by remember(trackId) { mutableStateOf(false) }

    LaunchedEffect(waveState.activeSignal.intValue) {
        if (waveState.pulses.isEmpty()) return@LaunchedEffect
        while (isActive) {
            var keepGoing = false
            withFrameNanos { now ->
                keepGoing = waveState.stepFrame(now)
            }
            if (!keepGoing) break
        }
    }

    LaunchedEffect(listState.interactionSource) {
        listState.interactionSource.interactions.collect { inter ->
            when (inter) {
                is DragInteraction.Start -> {
                    isUserDragging = true
                    userBrowsing = true
                    waveState.abortAll()
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    isUserDragging = false
                    resumeAutoScrollAt = System.currentTimeMillis() + 2600L
                }
            }
        }
    }

    LaunchedEffect(resumeAutoScrollAt, isUserDragging) {
        if (!isUserDragging && resumeAutoScrollAt > 0L) {
            val wait = resumeAutoScrollAt - System.currentTimeMillis()
            if (wait > 0L) delay(wait)
            while (!isUserDragging && listState.isScrollInProgress) {
                delay(100L)
            }
            if (!isUserDragging) userBrowsing = false
        }
    }

    val activeIndex by remember(trackId, lyrics) {
        derivedStateOf {
            if (!lyrics.isSynced || lyrics.lines.isEmpty()) -1
            else {
                val p = smoothPos.longValue
                val lines = lyrics.lines
                var lo = 0
                var hi = lines.lastIndex
                var ans = -1
                while (lo <= hi) {
                    val mid = (lo + hi) ushr 1
                    if (lines[mid].startMs <= p) {
                        ans = mid
                        lo = mid + 1
                    } else {
                        hi = mid - 1
                    }
                }
                ans
            }
        }
    }

    val activeIsInterlude = activeIndex in lyrics.lines.indices && lyrics.lines[activeIndex].isInterlude
    val activeStartMs = if (activeIndex in lyrics.lines.indices) lyrics.lines[activeIndex].startMs else -1L
    val clearAllBlur = userBrowsing

    LaunchedEffect(activeIndex, lyrics.isSynced, userBrowsing, theme.lyricsFocusPos) {
        if (!lyrics.isSynced || activeIndex < 0) return@LaunchedEffect
        if (isUserDragging || userBrowsing) return@LaunchedEffect
        var viewportH = listState.layoutInfo.viewportSize.height
        if (viewportH <= 0) {
            delay(40L)
            viewportH = listState.layoutInfo.viewportSize.height
        }
        if (viewportH <= 0) return@LaunchedEffect

        val effFrac = if (theme.lyricsFocusPos == LyricsFocusPos.CENTER) 0.45f else activeViewportFraction
        val targetY = (viewportH * effFrac).toInt()
        if (!didInitialScroll) {
            didInitialScroll = true
            listState.scrollToItem(activeIndex, -targetY)
            return@LaunchedEffect
        }
        val itemInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == activeIndex }
        if (itemInfo != null) {
            val delta = (itemInfo.offset - targetY).toFloat()
            if (abs(delta) > 6f) {
                if (theme.lyricsCascadeScroll) {
                    val pulse = waveState.startPulse(activeIndex, delta)
                    try {
                        listState.scroll {
                            var prev = 0f
                            animate(
                                initialValue = 0f,
                                targetValue = delta,
                                animationSpec = tween(durationMillis = 320, easing = scrollEasing)
                            ) { value, _ ->
                                val consumed = scrollBy(value - prev)
                                prev += consumed
                                pulse.scrolledSoFarPx = prev
                                waveState.frameNs.longValue = System.nanoTime()
                            }
                        }
                    } finally {
                        pulse.scrollDone = true
                    }
                } else {
                    listState.animateScrollBy(
                        value = delta,
                        animationSpec = spring(dampingRatio = 0.88f, stiffness = 230f)
                    )
                }
            }
        } else {
            waveState.clear()
            listState.animateScrollToItem(activeIndex, -targetY)
        }
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = horizontalPadding, end = horizontalPadding, top = topPadding, bottom = bottomPadding),
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithCache {
                val fadeBrush = Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.09f to Color.Black,
                    0.84f to Color.Black,
                    1f to Color.Transparent
                )
                onDrawWithContent {
                    drawContent()
                    drawRect(brush = fadeBrush, blendMode = BlendMode.DstIn)
                }
            }
    ) {
        itemsIndexed(lyrics.lines, key = { idx, ln -> "${idx}_${ln.startMs}_${ln.isInterlude}" }, contentType = { _, ln -> if (ln.isInterlude) "interlude" else "line" }) { idx, line ->
            val isActive = lyrics.isSynced && (idx == activeIndex || (activeIndex >= 0 && !line.isInterlude && !activeIsInterlude && line.startMs >= 0L && line.startMs == activeStartMs && abs(idx - activeIndex) <= 2))
            val isPreStart = lyrics.isSynced && activeIndex < 0
            val dist = when {
                activeIndex >= 0 -> abs(idx - activeIndex)
                else -> idx
            }

            if (line.isInterlude) {
                AnimatedVisibility(
                    visible = isActive,
                    enter = expandVertically(tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(240)),
                    exit = shrinkVertically(tween(280, easing = FastOutSlowInEasing)) + fadeOut(tween(200))
                ) {
                    InterludeDotsRow(line = line, posState = smoothPos, theme = theme)
                }
            } else {
                SpicyLyricRow(
                    rowIndex = idx,
                    cascadeWave = waveState,
                    maxCascadePx = maxCascadePx,
                    line = line,
                    translated = translation?.lines?.get(idx),
                    trCfg = trCfg,
                    showTranslationShimmer = isTranslating && isActive,
                    theme = theme,
                    accent = accent,
                    textMeasurer = textMeasurer,
                    isSynced = lyrics.isSynced,
                    isActive = isActive,
                    isPreStart = isPreStart,
                    isUpcomingAfterInterlude = activeIsInterlude && idx == activeIndex + 1,
                    isPast = lyrics.isSynced && activeIndex >= 0 && idx < activeIndex,
                    distance = dist,
                    clearBlur = clearAllBlur,
                    posState = smoothPos,
                    onClick = {
                        val mixingNow = if (PlaybackRouter.isPcRemote()) PhoneConnectManager.state.value.pcState.isMixing else DjEngine.state.value.isMixing
                        if (lyrics.isSynced && line.startMs >= 0L && !mixingNow) {
                            Haptics.tick(ctx, view)
                            userBrowsing = false
                            resumeAutoScrollAt = 0L
                            clock.snap(line.startMs)
                            onSeek(line.startMs)
                        }
                    }
                )
            }
        }

        // Source & Credits footer
        if (showFooter) {
            item(key = "lyrics_footer") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            translationY = waveState.offsetForRow(lyrics.lines.size, maxCascadePx)
                        }
                        .padding(top = 26.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (lyrics.credits.isNotBlank()) {
                        Text(
                            text = lyrics.credits,
                            color = Color.White.copy(alpha = 0.42f),
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                    val srcLine = buildString {
                        append(
                            when (lyrics.syncType) {
                                LyricSyncType.SYLLABLE -> "Syllable Sync"
                                LyricSyncType.WORD -> "Word Sync"
                                LyricSyncType.LINE -> "Line Sync"
                                LyricSyncType.UNSYNCED -> "Unsynced Lyrics"
                            }
                        )
                        if (lyrics.source.isNotBlank()) append(" · ${lyrics.source}")
                        if (translation != null) append(" · " + translation.providerLabel.ifBlank { "AI" } + " " + translation.targetLang.uppercase())
                    }
                    Text(
                        text = srcLine,
                        color = accent.copy(alpha = 0.62f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.4.sp
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpicyLyricRow(
    rowIndex: Int,
    cascadeWave: CascadeWaveState,
    maxCascadePx: Float,
    line: LyricLine,
    translated: TranslatedLine?,
    trCfg: LyricsTranslateConfig,
    showTranslationShimmer: Boolean,
    theme: ThemeConfig,
    accent: Color,
    textMeasurer: TextMeasurer,
    isSynced: Boolean,
    isActive: Boolean,
    isPreStart: Boolean,
    isUpcomingAfterInterlude: Boolean,
    isPast: Boolean,
    distance: Int,
    clearBlur: Boolean,
    posState: LongState,
    onClick: () -> Unit
) {
    val isRight = theme.lyricsDuetSplit && line.alignment == LyricAlign.RIGHT
    val isCenter = !isRight && theme.lyricsAlignMode == LyricsAlignMode.CENTER
    val colAlign = when { isRight -> Alignment.End; isCenter -> Alignment.CenterHorizontally; else -> Alignment.Start }
    val txtAlign = when { isRight -> TextAlign.End; isCenter -> TextAlign.Center; else -> TextAlign.Start }
    val fontSpec = theme.lyricsFontSize
    val fontFam = theme.lyricsFontFamily
    val customFont by CustomLyricsFontStore.fontFamily.collectAsState()
    val resolvedFontFam = if (fontFam == LyricsFontFamily.CUSTOM) (customFont ?: FontFamily.Default) else fontFam.composeFamily
    val leadEndMs = remember(line) {
        val raw = maxOf(line.endMs, line.syllables.lastOrNull()?.endMs ?: line.endMs)
        if (line.startMs >= 0L) raw.coerceIn(line.startMs, line.startMs + 15_000L) else raw
    }

    val leadPhase by remember(line, isSynced, isActive, isPast, leadEndMs) {
        derivedStateOf {
            when {
                !isSynced -> VocalPhase.SUNG
                isActive -> {
                    if (line.syllables.isEmpty()) VocalPhase.ACTIVE
                    else if (posState.longValue <= leadEndMs + 320L) VocalPhase.ACTIVE
                    else VocalPhase.SUNG
                }
                isPast -> {
                    if (line.syllables.isEmpty()) VocalPhase.SUNG
                    else if (posState.longValue in line.startMs..(leadEndMs + 280L)) VocalPhase.ACTIVE
                    else VocalPhase.SUNG
                }
                else -> VocalPhase.NOT_SUNG
            }
        }
    }

    val anyBgActive by remember(line, isSynced, distance) {
        derivedStateOf {
            if (!isSynced || line.bgVocals.isEmpty() || distance > 2) false
            else {
                val p = posState.longValue
                line.bgVocals.any { bg ->
                    val bStart = bg.startMs.takeIf { it >= 0L } ?: line.startMs
                    val bEnd = maxOf(bg.endMs, bg.syllables.lastOrNull()?.endMs ?: bg.endMs)
                        .coerceIn(bStart, bStart + 15_000L)
                    p in bStart..(bEnd + 340L)
                }
            }
        }
    }

    val isLeadLive = leadPhase == VocalPhase.ACTIVE
    val rowFocused = isActive || isLeadLive || anyBgActive

    val targetAlpha = when {
        !isSynced -> 0.94f
        rowFocused -> 1.0f
        clearBlur -> 0.76f
        isPreStart && distance == 0 -> 0.86f
        isUpcomingAfterInterlude -> 0.68f
        distance == 1 -> if (isPast) 0.40f else 0.52f
        distance == 2 -> 0.34f
        else -> 0.22f
    }
    val targetScale = when {
        !isSynced || isActive || isLeadLive -> 1.0f
        anyBgActive -> 0.97f
        isPreStart && distance == 0 -> 0.98f
        else -> 0.95f
    }
    val blurMult = theme.lyricsBlurLevel.mult
    val targetBlurDp = when {
        blurMult <= 0f || !isSynced || rowFocused || clearBlur -> 0f
        isPreStart && distance == 0 -> 0f
        isUpcomingAfterInterlude -> 0.45f * blurMult
        distance == 1 -> 1.05f * blurMult
        distance == 2 -> 1.85f * blurMult
        else -> 2.55f * blurMult
    }
    val targetLeadAlpha = when {
        !isSynced -> 1.0f
        isLeadLive -> 1.0f
        isActive && anyBgActive -> 0.78f
        isActive -> 1.0f
        anyBgActive -> 0.46f
        else -> 1.0f
    }

    val animAlphaState = animateFloatAsState(targetAlpha, tween(300, easing = FastOutSlowInEasing), label = "rowA")
    val animScaleState = animateFloatAsState(targetScale, spring(dampingRatio = 0.82f, stiffness = 280f), label = "rowS")
    val animBlurDpState = animateFloatAsState(targetBlurDp, tween(200, easing = FastOutSlowInEasing), label = "rowB")
    val animLeadAlpha by animateFloatAsState(targetLeadAlpha, tween(280, easing = FastOutSlowInEasing), label = "leadA")

    Column(
        horizontalAlignment = colAlign,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = animAlphaState.value
                val sc = animScaleState.value
                scaleX = sc
                scaleY = sc
                translationY = cascadeWave.offsetForRow(rowIndex, maxCascadePx)
                transformOrigin = TransformOrigin(if (isRight) 1f else if (isCenter) 0.5f else 0f, 0.5f)
                if (Build.VERSION.SDK_INT >= 31) {
                    val rawPx = animBlurDpState.value * density
                    val bucket = when {
                        rawPx < 1.0f -> 0
                        rawPx < 3.5f -> 1
                        rawPx < 6.5f -> 2
                        rawPx < 10.0f -> 3
                        rawPx < 14.0f -> 4
                        else -> 5
                    }
                    renderEffect = blurEffectPool[bucket]
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = isSynced && line.startMs >= 0L,
                onClick = onClick
            )
            .padding(vertical = 12.dp)
    ) {
        val plainActiveCol = when (theme.lyricsHighlightStyle) {
            LyricsHighlightStyle.WHITE -> Color.White
            LyricsHighlightStyle.ACCENT -> lerp(accent, Color.White, 0.18f)
            LyricsHighlightStyle.GRADIENT -> lerp(Color.White, accent, 0.45f)
        }
        val glow = theme.lyricsGlowLevel
        val replaceWithTr = translated != null && translated.translation.isNotBlank() && trCfg.displayMode == TranslateDisplayMode.REPLACE
        if (replaceWithTr) {
            val mainCol = (if (trCfg.accentTint) accent else if (isLeadLive) plainActiveCol else Color.White).copy(alpha = animLeadAlpha)
            val activeStyle = remember(isLeadLive, animLeadAlpha, fontSpec, fontFam, mainCol, glow) {
                TextStyle(
                    fontSize = fontSpec.mainSp.sp, lineHeight = fontSpec.lineSp.sp,
                    fontFamily = resolvedFontFam, fontWeight = fontFam.weight, letterSpacing = fontFam.letterSpacingSp.sp,
                    color = mainCol,
                    shadow = if (isLeadLive && glow != LyricsGlowLevel.OFF) Shadow(mainCol.copy(alpha = glow.alphaMult * animLeadAlpha), Offset.Zero, glow.blurRadius) else null
                )
            }
            Text(translated!!.translation, style = activeStyle, textAlign = txtAlign, modifier = Modifier.fillMaxWidth())
        } else if (line.syllables.isNotEmpty()) {
            SyllableCanvasLine(
                syllables = line.syllables, textMeasurer = textMeasurer, phase = leadPhase,
                isParentHighlighted = rowFocused, isRight = isRight, isCenter = isCenter,
                fontSize = fontSpec.mainSp.sp, lineHeight = fontSpec.lineSp.sp,
                fontFamily = resolvedFontFam, fontWeight = fontFam.weight, letterSpacing = fontFam.letterSpacingSp.sp,
                highlightStyle = theme.lyricsHighlightStyle, accent = accent, glowLevel = glow, bounce = theme.lyricsSyllableBounce,
                contentAlpha = animLeadAlpha, posState = posState
            )
        } else {
            val lineCol = (if (isLeadLive) plainActiveCol else Color.White).copy(alpha = animLeadAlpha)
            val activeStyle = remember(isLeadLive, animLeadAlpha, fontSpec, fontFam, lineCol, glow) {
                TextStyle(
                    fontSize = fontSpec.mainSp.sp, lineHeight = fontSpec.lineSp.sp,
                    fontFamily = resolvedFontFam, fontWeight = fontFam.weight, letterSpacing = fontFam.letterSpacingSp.sp,
                    color = lineCol,
                    shadow = if (isLeadLive && glow != LyricsGlowLevel.OFF) Shadow(lineCol.copy(alpha = glow.alphaMult * animLeadAlpha), Offset.Zero, glow.blurRadius) else null
                )
            }
            Text(line.text, style = activeStyle, textAlign = txtAlign, modifier = Modifier.fillMaxWidth())
        }

        // Background vocals (independent Spicy-style timing & overlap)
        if (line.bgVocals.isNotEmpty()) {
            Spacer(Modifier.height(5.dp))
            line.bgVocals.forEach { bg ->
                val bgPhase by remember(bg, line.startMs, isSynced) {
                    derivedStateOf {
                        if (!isSynced) VocalPhase.SUNG
                        else {
                            val p = posState.longValue
                            val bStart = bg.startMs.takeIf { it >= 0L } ?: line.startMs
                            val bEnd = maxOf(bg.endMs, bg.syllables.lastOrNull()?.endMs ?: bg.endMs)
                                .coerceIn(bStart, bStart + 15_000L)
                            when {
                                p < bStart -> VocalPhase.NOT_SUNG
                                p <= bEnd + 340L -> VocalPhase.ACTIVE
                                else -> VocalPhase.SUNG
                            }
                        }
                    }
                }
                if (bg.syllables.isNotEmpty()) {
                    val bgDim = if (bgPhase == VocalPhase.ACTIVE) 0.36f else 0.32f
                    val bgBright = if (bgPhase == VocalPhase.ACTIVE) 0.92f else 0.68f
                    SyllableCanvasLine(
                        syllables = bg.syllables, textMeasurer = textMeasurer, phase = bgPhase,
                        isParentHighlighted = rowFocused, isRight = isRight, isCenter = isCenter,
                        fontSize = fontSpec.bgSp.sp, lineHeight = (fontSpec.bgSp + 6f).sp,
                        fontFamily = resolvedFontFam, fontWeight = fontFam.weight, letterSpacing = fontFam.letterSpacingSp.sp,
                        highlightStyle = theme.lyricsHighlightStyle, accent = accent, glowLevel = glow, bounce = theme.lyricsSyllableBounce,
                        baseDimAlpha = bgDim, brightAlpha = bgBright, posState = posState
                    )
                } else {
                    val bgLive = bgPhase == VocalPhase.ACTIVE
                    val bgAlpha by animateFloatAsState(
                        when {
                            bgLive -> 0.90f
                            rowFocused && bgPhase == VocalPhase.SUNG -> 0.60f
                            rowFocused -> 0.36f
                            else -> 0.56f
                        },
                        tween(240), label = "bgPlainA"
                    )
                    Text(
                        text = bg.text,
                        style = TextStyle(
                            color = Color.White.copy(alpha = bgAlpha),
                            fontSize = fontSpec.bgSp.sp,
                            lineHeight = (fontSpec.bgSp + 6f).sp,
                            fontWeight = FontWeight.Bold,
                            shadow = if (bgLive) Shadow(Color.White.copy(alpha = 0.28f), Offset.Zero, 12f) else null
                        ),
                        textAlign = txtAlign,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Loading shimmer bar under active line while AI translates
        AnimatedVisibility(
            visible = showTranslationShimmer,
            enter = expandVertically(tween(200)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180)) + fadeOut(tween(140))
        ) {
            TranslationLineShimmer(isRight = isRight, isCenter = isCenter)
        }

        // Translated line + Spicy word-by-word gloss chips on active line
        AnimatedVisibility(
            visible = translated != null && translated.translation.isNotBlank(),
            enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(200)),
            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(130))
        ) {
            val tr = translated ?: return@AnimatedVisibility
            Column(
                horizontalAlignment = colAlign,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
            ) {
                if (trCfg.displayMode != TranslateDisplayMode.REPLACE) {
                    val trBaseCol = if (trCfg.accentTint) accent else Color.White
                    val trAlpha = if (isActive) trCfg.opacity else (trCfg.opacity * 0.76f * animLeadAlpha).coerceIn(0.15f, 1f)
                    val trSp = fontSpec.trSp * trCfg.fontScale
                    Text(
                        text = tr.translation,
                        color = trBaseCol.copy(alpha = trAlpha),
                        fontSize = trSp.sp,
                        lineHeight = (trSp + 5.5f).sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = txtAlign,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                val showWords = trCfg.wordBreakdown && (isActive || !isSynced) && tr.words.isNotEmpty()
                AnimatedVisibility(
                    visible = showWords,
                    enter = expandVertically(tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
                    exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(130))
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp, colAlign),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        tr.words.forEach { wg ->
                            Column(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White.copy(alpha = 0.10f))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
                                    .padding(horizontal = 9.dp, vertical = 5.dp),
                                horizontalAlignment = Alignment.Start
                            ) {
                                Text(
                                    text = wg.orig,
                                    color = Color.White.copy(alpha = 0.94f),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    lineHeight = 14.sp
                                )
                                Text(
                                    text = wg.tr,
                                    color = accent.copy(alpha = 0.92f),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    lineHeight = 14.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TranslationLineShimmer(isRight: Boolean, isCenter: Boolean = false) {
    val inf = rememberInfiniteTransition(label = "trShim")
    val shift by inf.animateFloat(
        initialValue = -0.3f, targetValue = 1.3f,
        animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Restart),
        label = "ts"
    )
    val brush = Brush.horizontalGradient(
        colorStops = arrayOf(
            (shift - 0.35f).coerceIn(0f, 1f) to Color.White.copy(alpha = 0.08f),
            shift.coerceIn(0f, 1f) to Color.White.copy(alpha = 0.24f),
            (shift + 0.35f).coerceIn(0f, 1f) to Color.White.copy(alpha = 0.08f)
        )
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = if (isRight) Arrangement.End else if (isCenter) Arrangement.Center else Arrangement.Start
    ) {
        Box(Modifier.fillMaxWidth(0.62f).height(14.dp).clip(RoundedCornerShape(6.dp)).background(brush))
    }
}

@Composable
private fun InterludeDotsRow(line: LyricLine, posState: LongState, theme: ThemeConfig = ThemeConfig()) {
    val isRight = theme.lyricsDuetSplit && line.alignment == LyricAlign.RIGHT
    val isCenter = !isRight && theme.lyricsAlignMode == LyricsAlignMode.CENTER
    val totalDur = (line.endMs - line.startMs).coerceAtLeast(600L).toFloat()

    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalArrangement = if (isRight) Arrangement.End else if (isCenter) Arrangement.Center else Arrangement.Start
    ) {
        Canvas(modifier = Modifier.width(66.dp).height(20.dp)) {
            val now = posState.longValue
            val p = ((now - line.startMs).toFloat() / totalDur).coerceIn(0f, 1f)
            val tailMs = (line.endMs - now).coerceAtLeast(0L)
            val exitScale = if (tailMs < 420L) (tailMs / 420f).coerceIn(0f, 1f) else 1f
            val baseR = 5.4.dp.toPx()
            val spacing = 20.dp.toPx()
            val cy = size.height / 2f

            for (i in 0 until 3) {
                val segStart = i * 0.31f
                val segEnd = segStart + 0.31f
                val fill = ((p - segStart) / (segEnd - segStart)).coerceIn(0f, 1f)
                val breath = 0.90f + 0.14f * sin((now / 260.0) + i * 0.9).toFloat()
                val r = baseR * (0.82f + 0.26f * fill) * breath * exitScale
                val alpha = (0.28f + 0.72f * fill) * exitScale
                val cx = baseR + i * spacing
                drawCircle(Color.White.copy(alpha = alpha), radius = r, center = Offset(cx, cy))
            }
        }
    }
}

@Composable
internal fun SpicyLyricsSkeleton(onSwipeClose: () -> Unit) {
    val inf = rememberInfiniteTransition(label = "skel")
    val shift by inf.animateFloat(
        initialValue = -0.4f, targetValue = 1.4f,
        animationSpec = infiniteRepeatable(tween(1350, easing = FastOutSlowInEasing), RepeatMode.Restart),
        label = "sh"
    )
    val widths = remember { listOf(0.76f, 0.58f, 0.86f, 0.64f, 0.72f, 0.48f, 0.80f) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 22.dp, vertical = 42.dp)
            .pointerInput(Unit) {
                var dy = 0f
                detectVerticalDragGestures(
                    onDragStart = { dy = 0f },
                    onVerticalDrag = { _, a -> dy += a },
                    onDragEnd = { if (dy > 75f) onSwipeClose() }
                )
            },
        verticalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        widths.forEachIndexed { i, frac ->
            val brush = Brush.horizontalGradient(
                colorStops = arrayOf(
                    (shift - 0.35f).coerceIn(0f, 1f) to Color.White.copy(alpha = 0.08f),
                    shift.coerceIn(0f, 1f) to Color.White.copy(alpha = 0.22f),
                    (shift + 0.35f).coerceIn(0f, 1f) to Color.White.copy(alpha = 0.08f)
                )
            )
            Box(
                Modifier
                    .fillMaxWidth(frac)
                    .height(if (i == 0) 26.dp else 22.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(brush)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LyricsEmptyState(
    onOpenEditor: () -> Unit = {},
    title: String,
    artist: String,
    accent: Color,
    onImportLrc: () -> Unit,
    onRefresh: () -> Unit,
    onSwipeClose: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                var dy = 0f
                detectVerticalDragGestures(
                    onDragStart = { dy = 0f },
                    onVerticalDrag = { _, a -> dy += a },
                    onDragEnd = { if (dy > 75f) onSwipeClose() }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 24.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(0.7.dp, Color.White.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center
            ) { IconLyrics(Color.White.copy(alpha = 0.72f), 24.dp) }

            Spacer(Modifier.height(16.dp))
            Text(
                text = if (en) "No lyrics found" else "Текст не найден",
                color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (en) "Try online search or import a local .lrc / .ttml file"
                else "Попробуй найти онлайн или импортируй .lrc / .ttml файл",
                color = Color.White.copy(alpha = 0.56f), fontSize = 12.5.sp, textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(20.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onRefresh,
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(if (en) "Retry online" else "Искать снова", color = Color.White.copy(alpha = 0.9f), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = onImportLrc,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(if (en) "Import .lrc" else "Выбрать .lrc", color = Color(0xFF0A0B0F), fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onOpenEditor,
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(if (en) "Create" else "Создать", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (en) "Search in browser →" else "Найти в браузере →",
                color = accent.copy(alpha = 0.85f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable {
                    val q = URLEncoder.encode("$artist $title lyrics", "UTF-8")
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https" + "://www." + "google.com/search?q=$q"))) }
                }.padding(vertical = 6.dp)
            )
        }
    }
}
