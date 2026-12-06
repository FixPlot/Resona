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
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class LyricsStageKind { LOADING, EMPTY, READY }

@Immutable
private data class LyricsStageKey(
    val trackId: Long,
    val kind: LyricsStageKind
)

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

private val blurLevelsPx = intArrayOf(0, 2, 5, 8, 11)
private val blurEffectPool: Array<RenderEffect?> by lazy {
    if (Build.VERSION.SDK_INT >= 31) {
        Array(blurLevelsPx.size) { i ->
            val px = blurLevelsPx[i]
            if (px <= 0) null else BlurEffect(px.toFloat(), px.toFloat(), TileMode.Decal)
        }
    } else arrayOfNulls(blurLevelsPx.size)
}

@Composable
fun LyricsOverlay(
    track: Track,
    visuals: TrackVisuals,
    lyrics: TrackLyrics?,
    theme: ThemeConfig,
    isPlaying: Boolean,
    bgTop: Color,
    bgMid: Color,
    accent: Color,
    isUiActive: Boolean = true,
    onSeek: (Long) -> Unit,
    onImportLrc: () -> Unit,
    onRefresh: () -> Unit,
    onHardRefresh: () -> Unit = onRefresh,
    onOpenEditor: () -> Unit = {},
    onClose: () -> Unit
) {
    val curClose by rememberUpdatedState(onClose)
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val stageKind = when {
        lyrics == null -> LyricsStageKind.LOADING
        !lyrics.hasLyrics -> LyricsStageKind.EMPTY
        else -> LyricsStageKind.READY
    }
    val stageKey = remember(track.id, stageKind) { LyricsStageKey(track.id, stageKind) }

    val trCfg by LyricsTranslateStore.config.collectAsState()
    val targetLang = remember(lyrics, trCfg.targetLang) {
        if (lyrics != null && lyrics.hasLyrics) LyricsTranslator.resolveTargetLang(lyrics, trCfg.targetLang)
        else "ru"
    }
    val lyricsHash = remember(lyrics) { lyrics?.takeIf { it.hasLyrics }?.let { LyricsTranslator.contentHash(it) } }
    var translateOn by remember(track.id, lyricsHash) { mutableStateOf(trCfg.autoTranslate) }
    var isTranslating by remember(track.id) { mutableStateOf(false) }
    var translation by remember(track.id, targetLang, lyricsHash) {
        mutableStateOf(LyricsTranslator.getCached(ctx, track.id, targetLang, lyricsHash))
    }
    var hasCachedTr by remember(track.id, targetLang, lyricsHash, translation) {
        mutableStateOf(translation != null || LyricsTranslator.hasDiskCache(ctx, track.id, targetLang, lyricsHash))
    }
    var trJob by remember { mutableStateOf<Job?>(null) }
    var pendingRefreshToast by remember(track.id) { mutableStateOf(false) }

    fun showQuickToast(msg: String, isError: Boolean = false) {
        AppToast.show(msg, isError = isError, durationMs = if (isError) 3400L else 2200L)
    }

    DisposableEffect(Unit) {
        onDispose { trJob?.cancel() }
    }

    LaunchedEffect(track.id) {
        trJob?.cancel()
        trJob = null
        isTranslating = false
    }

    LaunchedEffect(lyrics, pendingRefreshToast) {
        if (pendingRefreshToast && lyrics != null) {
            pendingRefreshToast = false
            val msg = if (lyrics.hasLyrics) {
                val base = "${lyrics.syncType.name} · ${lyrics.source.ifBlank { "Local" }}"
                val diag = RichLyricsFetcher.lastDiagnostic
                if (diag.isNotBlank() && (!lyrics.isRichSynced || diag.startsWith("kept"))) {
                    "$base ($diag)"
                } else base
            } else {
                val diag = RichLyricsFetcher.lastDiagnostic
                if (diag.isNotBlank()) "No lyrics ($diag)" else "No lyrics"
            }
            showQuickToast(msg, isError = !lyrics.hasLyrics)
        }
    }

    fun triggerTranslate(forceRefresh: Boolean, autoTriggered: Boolean = false) {
        val lyr = lyrics ?: return
        if (!lyr.hasLyrics) return
        if (!autoTriggered && !forceRefresh && translateOn && !isTranslating) {
            translateOn = false
            return
        }
        translateOn = true
        if (!forceRefresh && translation != null) return

        trJob?.cancel()
        isTranslating = true
        trJob = scope.launch {
            val res = LyricsTranslator.translate(ctx, track, lyr, targetLang, forceRefresh = forceRefresh)
            isTranslating = false
            res.onSuccess { data ->
                translation = data
                hasCachedTr = true
            }.onFailure { err ->
                translateOn = false
                val msg = err.message?.takeIf { it.isNotBlank() } ?: AppStrings.current().errGeminiGeneric
                showQuickToast(msg, isError = true)
            }
        }
    }

    LaunchedEffect(track.id, lyricsHash, trCfg.autoTranslate, targetLang) {
        if (trCfg.autoTranslate && lyrics != null && lyrics.hasLyrics) {
            if (translation == null && !isTranslating) {
                triggerTranslate(forceRefresh = false, autoTriggered = true)
            } else {
                translateOn = true
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 1. Lightweight GPU-friendly Fluid Background (pre-saturated 64x64 blur, pauses when paused)
        if (theme.lyricsFluidBg) {
            FluidLyricsBackground(
                trackId = track.id,
                visuals = visuals,
                isPlaying = isPlaying && isUiActive,
                bgTop = bgTop,
                bgMid = bgMid,
                accent = accent
            )
        } else {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.42f)))
        }

        val isLand = isLandscapeLayout()
        val doRefresh: (Boolean) -> Unit = { hard ->
            if (hard) Haptics.snap(ctx, view) else Haptics.tick(ctx, view)
            pendingRefreshToast = true
            translateOn = false
            LyricsTranslator.invalidate(ctx, track.id, targetLang)
            translation = null
            hasCachedTr = false
            if (hard) onHardRefresh() else onRefresh()
        }
        val lyricsStage: @Composable (Modifier) -> Unit = { mod ->
            AnimatedContent(
                targetState = stageKey,
                transitionSpec = {
                    (fadeIn(tween(220, easing = FastOutSlowInEasing)) +
                        slideInVertically(tween(220, easing = FastOutSlowInEasing)) { it / 32 }) togetherWith
                        fadeOut(tween(140, easing = FastOutSlowInEasing))
                },
                modifier = mod,
                label = "spicyLyricsStage"
            ) { sk ->
                when (sk.kind) {
                    LyricsStageKind.LOADING -> SpicyLyricsSkeleton(onSwipeClose = curClose)
                    LyricsStageKind.EMPTY -> LyricsEmptyState(
                        title = track.title, artist = track.artist, accent = accent,
                        onImportLrc = onImportLrc, onOpenEditor = onOpenEditor,
                        onRefresh = { pendingRefreshToast = true; onRefresh() }, onSwipeClose = curClose
                    )
                    LyricsStageKind.READY -> {
                        val readyLyr = lyrics
                        if (readyLyr != null && readyLyr.hasLyrics) {
                            SpicyLyricsLinesView(
                                trackId = sk.trackId, lyrics = readyLyr, theme = theme,
                                translation = if (translateOn) translation else null,
                                isTranslating = translateOn && isTranslating,
                                isPlaying = isPlaying && isUiActive, accent = accent, onSeek = onSeek
                            )
                        }
                    }
                }
            }
        }

        if (isLand) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.navigationBars).only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            ) {
                SpicyLyricsLandscapeSidebar(
                    track = track, visuals = visuals, lyrics = lyrics, accent = accent,
                    translateOn = translateOn, isTranslating = isTranslating, hasCachedTranslation = hasCachedTr,
                    onToggleTranslate = { Haptics.tick(ctx, view); triggerTranslate(forceRefresh = false) },
                    onForceRetranslate = { Haptics.snap(ctx, view); triggerTranslate(forceRefresh = true) },
                    onRefresh = { doRefresh(false) },
                    onHardRefresh = { doRefresh(true) },
                    onOpenEditor = onOpenEditor,
                    onClose = { Haptics.tick(ctx, view); curClose() }
                )
                Box(Modifier.fillMaxHeight().padding(vertical = 18.dp).width(0.6.dp).background(Color.White.copy(alpha = 0.12f)))
                lyricsStage(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
                SpicyLyricsHeader(
                    onOpenEditor = onOpenEditor,
                    track = track, visuals = visuals, lyrics = lyrics, accent = accent,
                    translateOn = translateOn, isTranslating = isTranslating, hasCachedTranslation = hasCachedTr,
                    onToggleTranslate = { Haptics.tick(ctx, view); triggerTranslate(forceRefresh = false) },
                    onForceRetranslate = { Haptics.snap(ctx, view); triggerTranslate(forceRefresh = true) },
                    onRefresh = { doRefresh(false) },
                    onHardRefresh = { doRefresh(true) },
                    onClose = { Haptics.tick(ctx, view); curClose() }
                )
                lyricsStage(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun FluidLyricsBackground(
    trackId: Long,
    visuals: TrackVisuals,
    isPlaying: Boolean,
    bgTop: Color,
    bgMid: Color,
    accent: Color
) {
    val safeSrc = if (visuals.trackId == trackId) visuals.bgBitmap else ArtworkLoader.getCached(trackId)?.bgBitmap
    val fluidImg by produceState(
        initialValue = ArtworkLoader.getCachedFluidBg(trackId) ?: (if (visuals.trackId == trackId) visuals.defaultBlurBg else null),
        keys = arrayOf(trackId, safeSrc)
    ) {
        val src = safeSrc ?: run { value = null; return@produceState }
        val cached = ArtworkLoader.getCachedFluidBg(trackId)
        value = cached ?: withContext(Dispatchers.Default) { ArtworkLoader.getFluidLyricsBg(trackId, src) }
    }

    val rotDeg = remember(trackId) { mutableFloatStateOf(0f) }
    val phase = remember(trackId) { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying, trackId) {
        if (!isPlaying) return@LaunchedEffect
        var lastNs = 0L
        while (isActive) {
            withFrameNanos { now ->
                if (lastNs == 0L) {
                    lastNs = now
                } else if (now - lastNs >= 32_000_000L) {
                    val dt = ((now - lastNs) / 1_000_000_000f).coerceIn(0f, 0.1f)
                    rotDeg.floatValue = (rotDeg.floatValue + dt * 5.8f) % 360f
                    phase.floatValue = (phase.floatValue + dt * 0.20f) % (2f * PI.toFloat())
                    lastNs = now
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().clipToBounds().background(bgMid)) {
        val img = fluidImg
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Low,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val minSide = minOf(size.width, size.height).coerceAtLeast(1f)
                    val drift = 30f
                    val safeScale = ((hypot(size.width, size.height) + drift * 2f) / minSide) * 1.08f
                    scaleX = safeScale
                    scaleY = safeScale
                    rotationZ = rotDeg.floatValue
                    translationX = sin(phase.floatValue) * drift
                    translationY = cos(phase.floatValue) * drift
                    alpha = 0.92f
                }
            )
            Image(
                bitmap = img,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Low,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val minSide = minOf(size.width, size.height).coerceAtLeast(1f)
                    val drift = 24f
                    val safeScale = ((hypot(size.width, size.height) + drift * 2f) / minSide) * 1.12f
                    scaleX = safeScale
                    scaleY = safeScale
                    rotationZ = (-rotDeg.floatValue * 0.65f + 145f) % 360f
                    translationX = cos(phase.floatValue * 0.8f) * drift
                    translationY = -sin(phase.floatValue * 0.8f) * drift
                    alpha = 0.44f
                }
            )
        } else {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = 0.34f), bgTop, Color(0xFF0A0C12)),
                        radius = 1200f
                    )
                )
            )
        }

        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.50f),
                    0.18f to Color.Black.copy(alpha = 0.32f),
                    0.78f to Color.Black.copy(alpha = 0.36f),
                    1f to Color.Black.copy(alpha = 0.64f)
                )
            )
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpicyLyricsHeader(
    onOpenEditor: () -> Unit = {},
    track: Track,
    visuals: TrackVisuals,
    lyrics: TrackLyrics?,
    accent: Color,
    translateOn: Boolean,
    isTranslating: Boolean,
    hasCachedTranslation: Boolean,
    onToggleTranslate: () -> Unit,
    onForceRetranslate: () -> Unit,
    onRefresh: () -> Unit,
    onHardRefresh: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                var dy = 0f
                detectVerticalDragGestures(
                    onDragStart = { dy = 0f },
                    onVerticalDrag = { _, a -> dy += a },
                    onDragEnd = { if (dy > 55f) onClose() }
                )
            }
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().height(22.dp).clickable { onClose() },
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier.width(38.dp).height(4.dp).clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.30f))
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            val img = visuals.imageBitmap
            Box(
                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.10f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else IconLyrics(Color.White.copy(alpha = 0.7f), 18.dp)
            }

            Column(Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = track.artist,
                        color = Color.White.copy(alpha = 0.68f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (lyrics != null && lyrics.hasLyrics) {
                        val badge = when (lyrics.syncType) {
                            LyricSyncType.SYLLABLE -> "SYLLABLE"
                            LyricSyncType.WORD -> "WORD"
                            LyricSyncType.LINE -> "SYNC"
                            LyricSyncType.UNSYNCED -> "TEXT"
                        }
                        Box(
                            Modifier.clip(RoundedCornerShape(50))
                                .background(if (lyrics.isRichSynced) accent.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.12f))
                                .padding(horizontal = 6.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = badge,
                                color = if (lyrics.isRichSynced) accent else Color.White.copy(alpha = 0.72f),
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.6.sp
                            )
                        }
                    }
                }
            }

            if (lyrics != null && lyrics.hasLyrics) {
                val trBg by animateColorAsState(
                    if (translateOn) accent else Color.White.copy(alpha = 0.10f),
                    tween(200), label = "trBg"
                )
                val trTint by animateColorAsState(
                    if (translateOn) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.90f),
                    tween(200), label = "trTint"
                )
                Box(
                    modifier = Modifier.size(34.dp).clip(CircleShape)
                        .background(trBg)
                        .combinedClickable(
                            onClick = onToggleTranslate,
                            onLongClick = onForceRetranslate
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isTranslating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = trTint
                        )
                    } else {
                        IconTranslate(trTint, 17.dp)
                        if (hasCachedTranslation && !translateOn) {
                            Box(
                                Modifier.align(Alignment.TopEnd).padding(6.dp).size(5.dp)
                                    .clip(CircleShape).background(accent)
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier.size(34.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .combinedClickable(onClick = onRefresh, onLongClick = onHardRefresh),
                contentAlignment = Alignment.Center
            ) { IconRefresh(Color.White.copy(alpha = 0.88f), 16.dp) }

            Box(
                modifier = Modifier.size(34.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .clickable { onOpenEditor() },
                contentAlignment = Alignment.Center
            ) { IconEdit(Color.White.copy(alpha = 0.88f), 16.dp) }

            Box(
                modifier = Modifier.size(34.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .clickable { onClose() },
                contentAlignment = Alignment.Center
            ) { IconClose(Color.White.copy(alpha = 0.88f), 14.dp) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpicyLyricsLandscapeSidebar(
    track: Track,
    visuals: TrackVisuals,
    lyrics: TrackLyrics?,
    accent: Color,
    translateOn: Boolean,
    isTranslating: Boolean,
    hasCachedTranslation: Boolean,
    onToggleTranslate: () -> Unit,
    onForceRetranslate: () -> Unit,
    onRefresh: () -> Unit,
    onHardRefresh: () -> Unit,
    onOpenEditor: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(232.dp)
            .fillMaxHeight()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(34.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable { onClose() },
                contentAlignment = Alignment.Center
            ) { IconBack(Color.White.copy(alpha = 0.90f), 18.dp) }

            if (lyrics != null && lyrics.hasLyrics) {
                val badge = when (lyrics.syncType) {
                    LyricSyncType.SYLLABLE -> "SYLLABLE"
                    LyricSyncType.WORD -> "WORD"
                    LyricSyncType.LINE -> "SYNC"
                    LyricSyncType.UNSYNCED -> "TEXT"
                }
                Box(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(if (lyrics.isRichSynced) accent.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.12f))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(badge, color = if (lyrics.isRichSynced) accent else Color.White.copy(alpha = 0.78f), fontSize = 9.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.6.sp)
                }
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val img = visuals.imageBitmap
            Box(
                modifier = Modifier.size(134.dp).clip(RoundedCornerShape(18.dp))
                    .background(Color.White.copy(alpha = 0.10f))
                    .border(0.7.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else IconLyrics(Color.White.copy(alpha = 0.7f), 32.dp)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(track.title, color = Color.White, fontSize = 15.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                Text(track.artist, color = Color.White.copy(alpha = 0.68f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (lyrics != null && lyrics.hasLyrics) {
                val trBg by animateColorAsState(if (translateOn) accent else Color.White.copy(alpha = 0.12f), tween(200), label = "trBgL")
                val trTint by animateColorAsState(if (translateOn) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.90f), tween(200), label = "trTintL")
                Box(
                    modifier = Modifier.size(38.dp).clip(CircleShape).background(trBg)
                        .combinedClickable(onClick = onToggleTranslate, onLongClick = onForceRetranslate),
                    contentAlignment = Alignment.Center
                ) {
                    if (isTranslating) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = trTint)
                    else {
                        IconTranslate(trTint, 18.dp)
                        if (hasCachedTranslation && !translateOn) Box(Modifier.align(Alignment.TopEnd).padding(7.dp).size(5.dp).clip(CircleShape).background(accent))
                    }
                }
            }
            Box(
                modifier = Modifier.size(38.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.12f))
                    .combinedClickable(onClick = onRefresh, onLongClick = onHardRefresh),
                contentAlignment = Alignment.Center
            ) { IconRefresh(Color.White.copy(alpha = 0.90f), 17.dp) }
            Box(
                modifier = Modifier.size(38.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.12f))
                    .clickable { onOpenEditor() },
                contentAlignment = Alignment.Center
            ) { IconEdit(Color.White.copy(alpha = 0.90f), 17.dp) }
        }
    }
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

@Composable
private fun rememberLyricsClock(
    trackId: Long,
    isPlaying: Boolean,
    isSynced: Boolean,
    isRichSynced: Boolean,
    offsetMs: Long
): LyricsClockState {
    val curOffset by rememberUpdatedState(offsetMs)
    val clock = remember(trackId) {
        LyricsClockState((DjEngine.currentPositionMs() - curOffset).coerceAtLeast(0L))
    }
    val playingState by rememberUpdatedState(isPlaying)

    LaunchedEffect(trackId, offsetMs) {
        clock.snap((DjEngine.currentPositionMs() - offsetMs).coerceAtLeast(0L))
    }

    LaunchedEffect(trackId, isSynced) {
        if (!isSynced) return@LaunchedEffect
        clock.snap((DjEngine.currentPositionMs() - curOffset).coerceAtLeast(0L))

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

    LaunchedEffect(trackId, isPlaying, isSynced, isRichSynced) {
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
    val eqCfg by EqStore.config.collectAsState()
    val trCfg by LyricsTranslateStore.config.collectAsState()
    val totalOffsetMs = eqCfg.spectrumDelayMs.toLong().coerceIn(-400L, 600L) + theme.lyricsOffsetMs.toLong()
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
    val clearAllBlur = userBrowsing

    LaunchedEffect(activeIndex, lyrics.isSynced, userBrowsing) {
        if (!lyrics.isSynced || activeIndex < 0) return@LaunchedEffect
        if (isUserDragging || userBrowsing) return@LaunchedEffect
        var viewportH = listState.layoutInfo.viewportSize.height
        if (viewportH <= 0) {
            delay(40L)
            viewportH = listState.layoutInfo.viewportSize.height
        }
        if (viewportH <= 0) return@LaunchedEffect

        val targetY = (viewportH * activeViewportFraction).toInt()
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
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.09f to Color.Black,
                        0.84f to Color.Black,
                        1f to Color.Transparent
                    ),
                    blendMode = BlendMode.DstIn
                )
            }
    ) {
        itemsIndexed(lyrics.lines, key = { idx, ln -> "${idx}_${ln.startMs}_${ln.isInterlude}" }) { idx, line ->
            val isActive = lyrics.isSynced && idx == activeIndex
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
                    InterludeDotsRow(line = line, posState = smoothPos)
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
                        if (lyrics.isSynced && line.startMs >= 0L && !DjEngine.state.value.isMixing) {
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

private enum class VocalPhase { NOT_SUNG, ACTIVE, SUNG }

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
    val isRight = line.alignment == LyricAlign.RIGHT
    val fontSpec = theme.lyricsFontSize
    val leadEndMs = remember(line) {
        val raw = maxOf(line.endMs, line.syllables.lastOrNull()?.endMs ?: line.endMs)
        if (line.startMs >= 0L) raw.coerceIn(line.startMs, line.startMs + 15_000L) else raw
    }

    val leadPhase by remember(line, isSynced, isActive, isPast, leadEndMs) {
        derivedStateOf {
            if (!isSynced) VocalPhase.SUNG
            else {
                val p = posState.longValue
                when {
                    isActive -> {
                        if (line.syllables.isEmpty() || p <= leadEndMs + 320L) VocalPhase.ACTIVE
                        else VocalPhase.SUNG
                    }
                    isPast && line.syllables.isNotEmpty() && p in line.startMs..(leadEndMs + 280L) -> VocalPhase.ACTIVE
                    isPast -> VocalPhase.SUNG
                    else -> VocalPhase.NOT_SUNG
                }
            }
        }
    }

    val anyBgActive by remember(line, isSynced) {
        derivedStateOf {
            if (!isSynced || line.bgVocals.isEmpty()) false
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
    val targetBlurDp = when {
        !theme.lyricsBlurInactive || !isSynced || rowFocused || clearBlur -> 0f
        isPreStart && distance == 0 -> 0f
        isUpcomingAfterInterlude -> 0.45f
        distance == 1 -> 0.95f
        distance == 2 -> 1.65f
        else -> 2.20f
    }
    val targetLeadAlpha = when {
        !isSynced -> 1.0f
        isLeadLive -> 1.0f
        isActive && anyBgActive -> 0.78f
        isActive -> 1.0f
        anyBgActive -> 0.46f
        else -> 1.0f
    }

    val animAlpha by animateFloatAsState(targetAlpha, tween(300, easing = FastOutSlowInEasing), label = "rowA")
    val animScale by animateFloatAsState(targetScale, spring(dampingRatio = 0.82f, stiffness = 280f), label = "rowS")
    val animBlurDp by animateFloatAsState(targetBlurDp, tween(200, easing = FastOutSlowInEasing), label = "rowB")
    val animLeadAlpha by animateFloatAsState(targetLeadAlpha, tween(280, easing = FastOutSlowInEasing), label = "leadA")

    Column(
        horizontalAlignment = if (isRight) Alignment.End else Alignment.Start,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = animAlpha
                scaleX = animScale
                scaleY = animScale
                translationY = cascadeWave.offsetForRow(rowIndex, maxCascadePx)
                transformOrigin = TransformOrigin(if (isRight) 1f else 0f, 0.5f)
                if (Build.VERSION.SDK_INT >= 31) {
                    val rawPx = animBlurDp * density
                    val bucket = when {
                        rawPx < 1.0f -> 0
                        rawPx < 3.5f -> 1
                        rawPx < 6.5f -> 2
                        rawPx < 9.5f -> 3
                        else -> 4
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
        val replaceWithTr = translated != null && translated.translation.isNotBlank() && trCfg.displayMode == TranslateDisplayMode.REPLACE
        if (replaceWithTr) {
            val mainCol = (if (trCfg.accentTint) accent else Color.White).copy(alpha = animLeadAlpha)
            val activeStyle = remember(isLeadLive, animLeadAlpha, fontSpec, trCfg.accentTint, accent) {
                TextStyle(
                    fontSize = fontSpec.mainSp.sp,
                    lineHeight = fontSpec.lineSp.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = mainCol,
                    shadow = if (isLeadLive) Shadow(mainCol.copy(alpha = 0.36f * animLeadAlpha), Offset.Zero, 16f) else null
                )
            }
            Text(
                text = translated!!.translation,
                style = activeStyle,
                textAlign = if (isRight) TextAlign.End else TextAlign.Start,
                modifier = Modifier.fillMaxWidth()
            )
        } else if (line.syllables.isNotEmpty()) {
            SyllableCanvasLine(
                syllables = line.syllables,
                textMeasurer = textMeasurer,
                phase = leadPhase,
                isParentHighlighted = rowFocused,
                isRight = isRight,
                fontSize = fontSpec.mainSp.sp,
                lineHeight = fontSpec.lineSp.sp,
                contentAlpha = animLeadAlpha,
                posState = posState
            )
        } else {
            val activeStyle = remember(isLeadLive, animLeadAlpha, fontSpec) {
                TextStyle(
                    fontSize = fontSpec.mainSp.sp,
                    lineHeight = fontSpec.lineSp.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White.copy(alpha = animLeadAlpha),
                    shadow = if (isLeadLive) Shadow(Color.White.copy(alpha = 0.36f * animLeadAlpha), Offset.Zero, 16f) else null
                )
            }
            Text(
                text = line.text,
                style = activeStyle,
                textAlign = if (isRight) TextAlign.End else TextAlign.Start,
                modifier = Modifier.fillMaxWidth()
            )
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
                        syllables = bg.syllables,
                        textMeasurer = textMeasurer,
                        phase = bgPhase,
                        isParentHighlighted = rowFocused,
                        isRight = isRight,
                        fontSize = fontSpec.bgSp.sp,
                        lineHeight = (fontSpec.bgSp + 6f).sp,
                        baseDimAlpha = bgDim,
                        brightAlpha = bgBright,
                        posState = posState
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
                        textAlign = if (isRight) TextAlign.End else TextAlign.Start,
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
            TranslationLineShimmer(isRight = isRight)
        }

        // Translated line + Spicy word-by-word gloss chips on active line
        AnimatedVisibility(
            visible = translated != null && translated.translation.isNotBlank(),
            enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(200)),
            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(130))
        ) {
            val tr = translated ?: return@AnimatedVisibility
            Column(
                horizontalAlignment = if (isRight) Alignment.End else Alignment.Start,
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
                        textAlign = if (isRight) TextAlign.End else TextAlign.Start,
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
                        horizontalArrangement = Arrangement.spacedBy(6.dp, if (isRight) Alignment.End else Alignment.Start),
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

@Immutable
private data class PositionedSyl(
    val syl: LyricSyllable,
    val layout: TextLayoutResult,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float
)

@Immutable
private data class PositionedWord(
    val startMs: Long,
    val endMs: Long,
    val centerX: Float,
    val centerY: Float,
    val items: List<PositionedSyl>
)

@Immutable
private data class MeasuredSyllableBlock(
    val words: List<PositionedWord>,
    val totalHeightPx: Float
)

private class TempWord(
    val startMs: Long,
    val endMs: Long,
    val syls: List<Pair<LyricSyllable, TextLayoutResult>>,
    val width: Float
)

@Composable
private fun SyllableCanvasLine(
    syllables: List<LyricSyllable>,
    textMeasurer: TextMeasurer,
    phase: VocalPhase,
    isParentHighlighted: Boolean,
    isRight: Boolean,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    baseDimAlpha: Float = 0.36f,
    brightAlpha: Float = 1.0f,
    contentAlpha: Float = 1.0f,
    posState: LongState
) {
    val density = LocalDensity.current
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val maxWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(64f)
        val lineStepPx = with(density) { maxOf(lineHeight.toPx(), fontSize.toPx() * 1.24f) }
        val minSpacePx = with(density) { fontSize.toPx() * 0.25f }

        val block = remember(syllables, maxWidthPx.roundToInt(), fontSize, lineHeight, isRight) {
            val style = TextStyle(
                fontSize = fontSize,
                lineHeight = lineHeight,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White
            )
            val unbounded = Constraints()
            val spaceW = textMeasurer.measure(" ", style = style, maxLines = 1, constraints = unbounded)
                .size.width.toFloat().coerceAtLeast(minSpacePx)

            fun measureOrSplit(s: LyricSyllable): List<Pair<LyricSyllable, TextLayoutResult>> {
                val full = textMeasurer.measure(s.text, style = style, maxLines = 1, constraints = unbounded)
                if (full.size.width <= maxWidthPx || s.text.length <= 2) return listOf(s to full)
                val out = ArrayList<Pair<LyricSyllable, TextLayoutResult>>()
                val totalLen = s.text.length
                val totalDur = (s.endMs - s.startMs).coerceAtLeast(0L)
                var pos = 0
                while (pos < totalLen) {
                    var lo = pos + 1
                    var hi = totalLen
                    var bestEnd = pos + 1
                    while (lo <= hi) {
                        val mid = (lo + hi) ushr 1
                        val m = textMeasurer.measure(s.text.substring(pos, mid), style = style, maxLines = 1, constraints = unbounded)
                        if (m.size.width <= maxWidthPx) { bestEnd = mid; lo = mid + 1 } else { hi = mid - 1 }
                    }
                    if (bestEnd < totalLen) {
                        val dash = s.text.lastIndexOf('-', bestEnd - 1)
                        if (dash > pos) bestEnd = dash + 1
                    }
                    val piece = s.text.substring(pos, bestEnd)
                    val pStart = s.startMs + (totalDur * pos) / totalLen
                    val pEnd = if (bestEnd >= totalLen) s.endMs else (s.startMs + (totalDur * bestEnd) / totalLen)
                    val subSyl = LyricSyllable(
                        text = piece,
                        startMs = pStart,
                        endMs = maxOf(pStart + 40L, pEnd),
                        spaceAfter = if (bestEnd >= totalLen) s.spaceAfter else false
                    )
                    val subLay = textMeasurer.measure(piece, style = style, maxLines = 1, constraints = unbounded)
                    out.add(subSyl to subLay)
                    pos = bestEnd
                }
                return out
            }

            // 1. Group syllables into cohesive words, breaking over-wide words cleanly at syllable boundaries
            val rawWords = ArrayList<TempWord>()
            var curList = ArrayList<Pair<LyricSyllable, TextLayoutResult>>()
            var curW = 0f

            fun flushWord() {
                if (curList.isEmpty()) return
                if (curW <= maxWidthPx || curList.size == 1) {
                    rawWords.add(TempWord(curList.first().first.startMs, curList.last().first.endMs, curList.toList(), curW))
                } else {
                    var part = ArrayList<Pair<LyricSyllable, TextLayoutResult>>()
                    var partW = 0f
                    for (pair in curList) {
                        val pw = pair.second.size.width.toFloat()
                        if (part.isNotEmpty() && partW + pw > maxWidthPx) {
                            rawWords.add(TempWord(part.first().first.startMs, part.last().first.endMs, part.toList(), partW))
                            part = ArrayList()
                            partW = 0f
                        }
                        part.add(pair)
                        partW += pw
                    }
                    if (part.isNotEmpty()) {
                        rawWords.add(TempWord(part.first().first.startMs, part.last().first.endMs, part.toList(), partW))
                    }
                }
                curList = ArrayList()
                curW = 0f
            }

            for (s in syllables) {
                for ((subS, res) in measureOrSplit(s)) {
                    curList.add(subS to res)
                    curW += res.size.width.toFloat()
                    if (subS.spaceAfter) flushWord()
                }
            }
            flushWord()

            // 2. Wrap words/chunks into visual rows
            val rows = ArrayList<Pair<Float, List<TempWord>>>()
            var rowWords = ArrayList<TempWord>()
            var rowW = 0f
            for (tw in rawWords) {
                val needed = if (rowWords.isEmpty()) tw.width else (rowW + spaceW + tw.width)
                if (rowWords.isNotEmpty() && needed > maxWidthPx) {
                    rows.add(rowW to rowWords)
                    rowWords = ArrayList()
                    rowWords.add(tw)
                    rowW = tw.width
                } else {
                    if (rowWords.isNotEmpty()) rowW += spaceW
                    rowWords.add(tw)
                    rowW += tw.width
                }
            }
            if (rowWords.isNotEmpty()) rows.add(rowW to rowWords)

            // 3. Position every word & syllable
            val positionedWords = ArrayList<PositionedWord>(rawWords.size)
            rows.forEachIndexed { rIdx, (rWidth, rWords) ->
                val y = rIdx * lineStepPx
                var cx = if (isRight) (maxWidthPx - rWidth).coerceAtLeast(0f) else 0f
                for (tw in rWords) {
                    val wordStartX = cx
                    val items = ArrayList<PositionedSyl>(tw.syls.size)
                    var maxH = lineStepPx
                    for ((syl, layout) in tw.syls) {
                        val w = layout.size.width.toFloat()
                        val h = layout.size.height.toFloat()
                        if (h > maxH) maxH = h
                        items.add(PositionedSyl(syl, layout, cx, y, w, h))
                        cx += w
                    }
                    val wordCenterX = wordStartX + tw.width * 0.5f
                    val wordCenterY = y + maxH * 0.72f
                    positionedWords.add(PositionedWord(tw.startMs, tw.endMs, wordCenterX, wordCenterY, items))
                    cx += spaceW
                }
            }

            val totalH = (rows.size * lineStepPx).coerceAtLeast(lineStepPx)
            MeasuredSyllableBlock(positionedWords, totalH)
        }

        val heightDp = with(density) { block.totalHeightPx.toDp() }
        val liftMaxPx = with(density) { 2.2.dp.toPx() }
        val dimCol = Color.White.copy(alpha = (baseDimAlpha * contentAlpha).coerceIn(0f, 1f))
        val brightCol = Color.White.copy(alpha = (brightAlpha * contentAlpha).coerceIn(0f, 1f))
        val glowShadows = remember {
            Array(8) { i -> Shadow(Color.White.copy(alpha = 0.30f * ((i + 1) / 8f)), Offset.Zero, 14f) }
        }

        Canvas(modifier = Modifier.fillMaxWidth().height(heightDp)) {
            if (phase != VocalPhase.ACTIVE) {
                val staticCol = when {
                    !isParentHighlighted -> brightCol
                    phase == VocalPhase.NOT_SUNG -> dimCol
                    else -> brightCol
                }
                for (w in block.words) {
                    for (it in w.items) {
                        drawText(it.layout, color = staticCol, topLeft = Offset(it.x, it.y))
                    }
                }
                return@Canvas
            }

            val now = posState.longValue
            for (word in block.words) {
                val wDur = (word.endMs - word.startMs).coerceAtLeast(120L).toFloat()
                val liftEnv = syllableLiftEnv(now, word.startMs, word.endMs, wDur)
                val liftY = -liftEnv * liftMaxPx
                val sc = 1f + liftEnv * (if (wDur >= 750f) 0.034f else 0.018f)

                fun paintWordSyllables() {
                    for (item in word.items) {
                        val sDur = (item.syl.endMs - item.syl.startMs).coerceAtLeast(70L).toFloat()
                        val p = ((now - item.syl.startMs).toFloat() / sDur).coerceIn(0f, 1f)
                        val edge = 0.20f
                        val lead = -edge + p * (1f + edge * 2f)
                        val s0 = (lead - edge).coerceIn(0f, 1f)
                        val s1 = (lead + edge).coerceIn(0f, 1f)
                        val sh = if (liftEnv > 0.06f && p > 0.12f && contentAlpha > 0.65f) {
                            glowShadows[((liftEnv * p) * 7.99f).toInt().coerceIn(0, 7)]
                        } else null

                        when {
                            s1 <= 0.001f -> {
                                drawText(item.layout, color = dimCol, topLeft = Offset(item.x, item.y))
                            }
                            s0 >= 0.999f -> {
                                drawText(item.layout, color = brightCol, topLeft = Offset(item.x, item.y), shadow = sh)
                            }
                            else -> {
                                withTransform({ translate(left = item.x, top = item.y) }) {
                                    drawText(
                                        textLayoutResult = item.layout,
                                        brush = Brush.horizontalGradient(
                                            0f to brightCol,
                                            s0 to brightCol,
                                            s1 to dimCol,
                                            1f to dimCol,
                                            startX = 0f,
                                            endX = item.width.coerceAtLeast(1f)
                                        ),
                                        topLeft = Offset.Zero,
                                        shadow = sh
                                    )
                                }
                            }
                        }
                    }
                }

                if (liftEnv > 0.004f) {
                    withTransform({
                        translate(top = liftY)
                        scale(sc, sc, pivot = Offset(word.centerX, word.centerY))
                    }) { paintWordSyllables() }
                } else {
                    paintWordSyllables()
                }
            }
        }
    }
}

private fun syllableLiftEnv(now: Long, startMs: Long, endMs: Long, dur: Float): Float {
    if (now < startMs) return 0f
    return if (now <= endMs) {
        val p = ((now - startMs).toFloat() / dur).coerceIn(0f, 1f)
        val rise = (p / 0.28f).coerceIn(0f, 1f)
        sin(rise * (PI / 2.0)).toFloat()
    } else {
        val post = ((now - endMs).toFloat() / 280f).coerceIn(0f, 1f)
        (1f - post) * (1f - post)
    }
}

@Composable
private fun TranslationLineShimmer(isRight: Boolean) {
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
        horizontalArrangement = if (isRight) Arrangement.End else Arrangement.Start
    ) {
        Box(Modifier.fillMaxWidth(0.62f).height(14.dp).clip(RoundedCornerShape(6.dp)).background(brush))
    }
}

@Composable
private fun InterludeDotsRow(line: LyricLine, posState: LongState) {
    val isRight = line.alignment == LyricAlign.RIGHT
    val totalDur = (line.endMs - line.startMs).coerceAtLeast(600L).toFloat()

    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalArrangement = if (isRight) Arrangement.End else Arrangement.Start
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
private fun SpicyLyricsSkeleton(onSwipeClose: () -> Unit) {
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
private fun LyricsEmptyState(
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


@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun InlineLyricsPanel(
    track: Track,
    lyrics: TrackLyrics?,
    theme: ThemeConfig,
    isPlaying: Boolean,
    accent: Color,
    isUiActive: Boolean = true,
    onSeek: (Long) -> Unit,
    onImportLrc: () -> Unit,
    onRefresh: () -> Unit,
    onHardRefresh: () -> Unit = onRefresh,
    onOpenEditor: () -> Unit = {},
    onClose: () -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val stageKind = when {
        lyrics == null -> LyricsStageKind.LOADING
        !lyrics.hasLyrics -> LyricsStageKind.EMPTY
        else -> LyricsStageKind.READY
    }
    val stageKey = remember(track.id, stageKind) { LyricsStageKey(track.id, stageKind) }

    val trCfg by LyricsTranslateStore.config.collectAsState()
    val targetLang = remember(lyrics, trCfg.targetLang) {
        if (lyrics != null && lyrics.hasLyrics) LyricsTranslator.resolveTargetLang(lyrics, trCfg.targetLang)
        else "ru"
    }
    val lyricsHash = remember(lyrics) { lyrics?.takeIf { it.hasLyrics }?.let { LyricsTranslator.contentHash(it) } }
    var translateOn by remember(track.id, lyricsHash) { mutableStateOf(trCfg.autoTranslate) }
    var isTranslating by remember(track.id) { mutableStateOf(false) }
    var translation by remember(track.id, targetLang, lyricsHash) {
        mutableStateOf(LyricsTranslator.getCached(ctx, track.id, targetLang, lyricsHash))
    }
    var hasCachedTr by remember(track.id, targetLang, lyricsHash, translation) {
        mutableStateOf(translation != null || LyricsTranslator.hasDiskCache(ctx, track.id, targetLang, lyricsHash))
    }
    var trJob by remember { mutableStateOf<Job?>(null) }
    var pendingRefreshToast by remember(track.id) { mutableStateOf(false) }

    fun showQuickToast(msg: String, isError: Boolean = false) {
        AppToast.show(msg, isError = isError, durationMs = if (isError) 3400L else 2200L)
    }

    DisposableEffect(Unit) {
        onDispose { trJob?.cancel() }
    }

    LaunchedEffect(track.id) {
        trJob?.cancel()
        trJob = null
        isTranslating = false
    }

    LaunchedEffect(lyrics, pendingRefreshToast) {
        if (pendingRefreshToast && lyrics != null) {
            pendingRefreshToast = false
            val msg = if (lyrics.hasLyrics) {
                val base = "${lyrics.syncType.name} · ${lyrics.source.ifBlank { "Local" }}"
                val diag = RichLyricsFetcher.lastDiagnostic
                if (diag.isNotBlank() && (!lyrics.isRichSynced || diag.startsWith("kept"))) "$base ($diag)" else base
            } else {
                val diag = RichLyricsFetcher.lastDiagnostic
                if (diag.isNotBlank()) "No lyrics ($diag)" else "No lyrics"
            }
            showQuickToast(msg, isError = !lyrics.hasLyrics)
        }
    }

    fun triggerTranslate(forceRefresh: Boolean, autoTriggered: Boolean = false) {
        val lyr = lyrics ?: return
        if (!lyr.hasLyrics) return
        if (!autoTriggered && !forceRefresh && translateOn && !isTranslating) {
            translateOn = false
            return
        }
        translateOn = true
        if (!forceRefresh && translation != null) return
        trJob?.cancel()
        isTranslating = true
        trJob = scope.launch {
            val res = LyricsTranslator.translate(ctx, track, lyr, targetLang, forceRefresh = forceRefresh)
            isTranslating = false
            res.onSuccess { data ->
                translation = data
                hasCachedTr = true
            }.onFailure { err ->
                translateOn = false
                val msg = err.message?.takeIf { it.isNotBlank() } ?: AppStrings.current().errGeminiGeneric
                showQuickToast(msg, isError = true)
            }
        }
    }

    LaunchedEffect(track.id, lyricsHash, trCfg.autoTranslate, targetLang) {
        if (trCfg.autoTranslate && lyrics != null && lyrics.hasLyrics) {
            if (translation == null && !isTranslating) {
                triggerTranslate(forceRefresh = false, autoTriggered = true)
            } else {
                translateOn = true
            }
        }
    }

    val doRefresh: (Boolean) -> Unit = { hard ->
        if (hard) Haptics.snap(ctx, view) else Haptics.tick(ctx, view)
        pendingRefreshToast = true
        translateOn = false
        LyricsTranslator.invalidate(ctx, track.id, targetLang)
        translation = null
        hasCachedTr = false
        if (hard) onHardRefresh() else onRefresh()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 2.dp, top = 2.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = track.artist,
                        color = Color.White.copy(alpha = 0.66f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (lyrics != null && lyrics.hasLyrics) {
                        val badge = when (lyrics.syncType) {
                            LyricSyncType.SYLLABLE -> "SYLLABLE"
                            LyricSyncType.WORD -> "WORD"
                            LyricSyncType.LINE -> "SYNC"
                            LyricSyncType.UNSYNCED -> "TEXT"
                        }
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (lyrics.isRichSynced) accent.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.12f))
                                .padding(horizontal = 6.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = badge,
                                color = if (lyrics.isRichSynced) accent else Color.White.copy(alpha = 0.74f),
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.6.sp
                            )
                        }
                    }
                }
            }

            if (lyrics != null && lyrics.hasLyrics) {
                val trBg by animateColorAsState(
                    if (translateOn) accent else Color.White.copy(alpha = 0.10f),
                    tween(200), label = "inTrBg"
                )
                val trTint by animateColorAsState(
                    if (translateOn) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.90f),
                    tween(200), label = "inTrTint"
                )
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(trBg)
                        .combinedClickable(
                            onClick = { Haptics.tick(ctx, view); triggerTranslate(forceRefresh = false) },
                            onLongClick = { Haptics.snap(ctx, view); triggerTranslate(forceRefresh = true) }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isTranslating) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = trTint)
                    } else {
                        IconTranslate(trTint, 16.dp)
                        if (hasCachedTr && !translateOn) {
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(5.dp)
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(accent)
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .combinedClickable(onClick = { doRefresh(false) }, onLongClick = { doRefresh(true) }),
                contentAlignment = Alignment.Center
            ) { IconRefresh(Color.White.copy(alpha = 0.88f), 15.dp) }

            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .clickable { Haptics.tick(ctx, view); onOpenEditor() },
                contentAlignment = Alignment.Center
            ) { IconEdit(Color.White.copy(alpha = 0.88f), 15.dp) }

            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .clickable { Haptics.tick(ctx, view); onClose() },
                contentAlignment = Alignment.Center
            ) { IconClose(Color.White.copy(alpha = 0.88f), 13.dp) }
        }

        AnimatedContent(
            targetState = stageKey,
            transitionSpec = {
                (fadeIn(tween(200, easing = FastOutSlowInEasing)) +
                    slideInVertically(tween(200, easing = FastOutSlowInEasing)) { it / 32 }) togetherWith
                    fadeOut(tween(130, easing = FastOutSlowInEasing))
            },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            label = "inlineLyricsStage"
        ) { sk ->
            when (sk.kind) {
                LyricsStageKind.LOADING -> SpicyLyricsSkeleton(onSwipeClose = onClose)
                LyricsStageKind.EMPTY -> LyricsEmptyState(
                    title = track.title,
                    artist = track.artist,
                    accent = accent,
                    onImportLrc = onImportLrc,
                    onOpenEditor = onOpenEditor,
                    onRefresh = { pendingRefreshToast = true; onRefresh() },
                    onSwipeClose = onClose
                )
                LyricsStageKind.READY -> {
                    val readyLyr = lyrics
                    if (readyLyr != null && readyLyr.hasLyrics) {
                        SpicyLyricsLinesView(
                            trackId = sk.trackId,
                            lyrics = readyLyr,
                            theme = theme,
                            translation = if (translateOn) translation else null,
                            isTranslating = translateOn && isTranslating,
                            isPlaying = isPlaying && isUiActive,
                            accent = accent,
                            onSeek = onSeek,
                            horizontalPadding = 4.dp,
                            topPadding = 14.dp,
                            bottomPadding = 82.dp,
                            activeViewportFraction = 0.33f,
                            showFooter = true
                        )
                    }
                }
            }
        }
    }
}
