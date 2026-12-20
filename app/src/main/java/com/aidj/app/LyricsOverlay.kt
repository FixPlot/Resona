package com.aidj.app
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults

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

internal enum class LyricsStageKind { LOADING, EMPTY, READY }

@Immutable
internal data class LyricsStageKey(
    val trackId: Long,
    val kind: LyricsStageKind
)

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
        mutableStateOf(LyricsTranslator.getMemCached(track.id, targetLang, lyricsHash))
    }
    var hasCachedTr by remember(track.id, targetLang, lyricsHash, translation) {
        mutableStateOf(translation != null)
    }
    LaunchedEffect(track.id, targetLang, lyricsHash) {
        if (translation == null) {
            val disk = withContext(Dispatchers.IO) { LyricsTranslator.getCached(ctx, track.id, targetLang, lyricsHash) }
            if (disk != null) {
                translation = disk
                hasCachedTr = true
            } else {
                hasCachedTr = withContext(Dispatchers.IO) { LyricsTranslator.hasDiskCache(ctx, track.id, targetLang, lyricsHash) }
            }
        }
    }
    var trJob by remember { mutableStateOf<Job?>(null) }
    var pendingRefreshToast by remember(track.id) { mutableStateOf(false) }
    val plugSt by PluginManager.state.collectAsState()
    val pcOffloadReady by remember {
        PhoneConnectManager.state.map { it.pcConnected && it.pcState.aiOffload }.distinctUntilChanged()
    }.collectAsState(initial = PhoneConnectManager.isPcOffloadAvailable())
    val hasNeuralAlign = remember(plugSt.installed, pcOffloadReady) {
        pcOffloadReady || PluginManager.findActivePlugin(ResonaPluginContract.CAP_LYRICS_ALIGN) != null
    }
    val hasStemPlugin = remember(plugSt.installed) {
        PluginManager.findActivePlugin(ResonaPluginContract.CAP_STEM_SPLIT) != null
    }
    val karaokeSt by StemPlaybackController.state.collectAsState()
    val canAlign =
        lyrics != null && lyrics.hasLyrics && !track.isRemoteJam &&
        (lyrics.syncType == LyricSyncType.LINE || (lyrics.syncType == LyricSyncType.UNSYNCED && hasNeuralAlign))
    val alignEngineKey = remember(plugSt.installed) { LyricsForcedAligner.activeEngineTag() }
    var alignedOn by remember(track.id, lyricsHash, alignEngineKey) { mutableStateOf(true) }
    var isAligning by remember(track.id) { mutableStateOf(false) }
    val alignProg by LyricsForcedAligner.alignProgress.collectAsState()
    val alignStatus by LyricsForcedAligner.alignStatus.collectAsState()
    var alignedLyrics by remember(track.id, lyricsHash, alignEngineKey) {
        mutableStateOf(if (canAlign && lyricsHash != null) LyricsForcedAligner.getMemCached(track.id, lyricsHash) else null)
    }
    LaunchedEffect(track.id, lyricsHash, canAlign, alignEngineKey) {
        if (canAlign && lyricsHash != null && alignedLyrics == null) {
            alignedLyrics = withContext(Dispatchers.IO) { LyricsForcedAligner.getCached(ctx, track.id, lyricsHash) }
        }
    }
    var alignJob by remember { mutableStateOf<Job?>(null) }
    val displayLyrics = if (canAlign && alignedOn && alignedLyrics != null) alignedLyrics else lyrics

    fun showQuickToast(msg: String, isError: Boolean = false) {
        AppToast.show(msg, isError = isError, durationMs = if (isError) 3400L else 2200L)
    }

    DisposableEffect(Unit) {
        onDispose { trJob?.cancel(); alignJob?.cancel() }
    }

    LaunchedEffect(track.id) {
        trJob?.cancel(); trJob = null; isTranslating = false
        alignJob?.cancel(); alignJob = null; isAligning = false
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

    fun triggerAlign(forceRefresh: Boolean) {
        val lyr = lyrics ?: return
        if (!canAlign) return
        val en = AppStrings.current().isEn
        if (!forceRefresh && alignedLyrics != null && !isAligning) {
            alignedOn = !alignedOn
            showQuickToast(if (alignedOn) (if (en) "Forced Alignment: On" else "Послоговый синк: Вкл") else (if (lyr.syncType == LyricSyncType.UNSYNCED) (if (en) "Original plain lyrics" else "Исходный обычный текст") else (if (en) "Original line sync" else "Исходный построчный текст")))
            return
        }
        alignJob?.cancel()
        isAligning = true; alignedOn = true
        val activePl = PluginManager.findActivePlugin(ResonaPluginContract.CAP_LYRICS_ALIGN)
        showQuickToast(when {
            PhoneConnectManager.isPcOffloadAvailable() -> if (en) "Aligning on PC..." else "Анализ на ПК..."
            activePl != null -> if (en) "Aligning via ${activePl.name}..." else "Анализ: ${activePl.name}..."
            else -> if (en) "Aligning lyrics · DSP..." else "Синхронизация · DSP..."
        })
        alignJob = scope.launch {
            val res = LyricsForcedAligner.align(ctx, track, lyr, forceRefresh = forceRefresh)
            isAligning = false
            res.onSuccess { data ->
                alignedLyrics = data; alignedOn = true
                val engLbl = LyricsForcedAligner.resultEngineLabel(data)
                showQuickToast(if (en) "Aligned · $engLbl" else "Готово · $engLbl")
            }.onFailure { err ->
                alignedOn = false
                showQuickToast(err.message?.takeIf { it.isNotBlank() } ?: (if (en) "Alignment failed" else "Ошибка синхронизации"), isError = true)
            }
        }
    }

    fun triggerPcTranscribe() {
        if (isAligning || track.isRemoteJam) return
        val en = AppStrings.current().isEn
        alignJob?.cancel()
        isAligning = true
        showQuickToast(if (en) "Transcribing on PC (Whisper)..." else "Распознаём текст на ПК (Whisper)...")
        alignJob = scope.launch {
            val res = LyricsForcedAligner.transcribeOnPc(ctx, track)
            isAligning = false
            res.onSuccess { data ->
                val engLbl = LyricsForcedAligner.resultEngineLabel(data)
                showQuickToast(if (en) "Transcribed · $engLbl" else "Текст готов · $engLbl")
            }.onFailure { err ->
                showQuickToast(err.message?.takeIf { it.isNotBlank() } ?: (if (en) "Transcription failed" else "Ошибка распознавания"), isError = true)
            }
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
            LyricsForcedAligner.invalidate(ctx, track.id)
            alignedLyrics = null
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
                    LyricsStageKind.EMPTY -> Column(Modifier.fillMaxSize()) {
                        if (pcOffloadReady && !track.isRemoteJam) {
                            PcWhisperTranscribeCard(
                                isRunning = isAligning,
                                accent = accent,
                                horizontalPadding = 20.dp,
                                onStart = { Haptics.snap(ctx, view); triggerPcTranscribe() }
                            )
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            LyricsEmptyState(
                                title = track.title, artist = track.artist, accent = accent,
                                onImportLrc = onImportLrc, onOpenEditor = onOpenEditor,
                                onRefresh = { pendingRefreshToast = true; onRefresh() }, onSwipeClose = curClose
                            )
                        }
                    }
                    LyricsStageKind.READY -> {
                        val readyLyr = displayLyrics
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
                    track = track, visuals = visuals, lyrics = displayLyrics, accent = accent,
                    canAlign = canAlign, alignActive = canAlign && alignedOn && alignedLyrics != null, isAligning = isAligning, alignProgress = alignProg,
                    onToggleAlign = { Haptics.tick(ctx, view); triggerAlign(false) },
                    onForceRealign = { Haptics.snap(ctx, view); triggerAlign(true) },
                    translateOn = translateOn, isTranslating = isTranslating, hasCachedTranslation = hasCachedTr,
                    onToggleTranslate = { Haptics.tick(ctx, view); triggerTranslate(forceRefresh = false) },
                    onForceRetranslate = { Haptics.snap(ctx, view); triggerTranslate(forceRefresh = true) },
                    onRefresh = { doRefresh(false) },
                    onHardRefresh = { doRefresh(true) },
                    onOpenEditor = onOpenEditor,
                    onClose = { Haptics.tick(ctx, view); curClose() }
                )
                Box(Modifier.fillMaxHeight().padding(vertical = 18.dp).width(0.6.dp).background(Color.White.copy(alpha = 0.12f)))
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    if (hasStemPlugin && !track.isRemoteJam) {
                        KaraokeControlBar(track = track, st = karaokeSt, accent = accent)
                    }
                    AlignProgressBanner(
                        visible = isAligning,
                        status = alignStatus,
                        progress = alignProg,
                        accent = accent,
                        horizontalPadding = 20.dp,
                        onCancel = { Haptics.tick(ctx, view); alignJob?.cancel(); alignJob = null; isAligning = false }
                    )
                    lyricsStage(Modifier.weight(1f).fillMaxWidth())
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
                SpicyLyricsHeader(
                    onOpenEditor = onOpenEditor,
                    track = track, visuals = visuals, lyrics = displayLyrics, accent = accent,
                    canAlign = canAlign, alignActive = canAlign && alignedOn && alignedLyrics != null, isAligning = isAligning, alignProgress = alignProg,
                    onToggleAlign = { Haptics.tick(ctx, view); triggerAlign(false) },
                    onForceRealign = { Haptics.snap(ctx, view); triggerAlign(true) },
                    translateOn = translateOn, isTranslating = isTranslating, hasCachedTranslation = hasCachedTr,
                    onToggleTranslate = { Haptics.tick(ctx, view); triggerTranslate(forceRefresh = false) },
                    onForceRetranslate = { Haptics.snap(ctx, view); triggerTranslate(forceRefresh = true) },
                    onRefresh = { doRefresh(false) },
                    onHardRefresh = { doRefresh(true) },
                    onClose = { Haptics.tick(ctx, view); curClose() }
                )
                AlignProgressBanner(
                    visible = isAligning,
                    status = alignStatus,
                    progress = alignProg,
                    accent = accent,
                    horizontalPadding = 20.dp,
                    onCancel = { Haptics.tick(ctx, view); alignJob?.cancel(); alignJob = null; isAligning = false }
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
    canAlign: Boolean = false,
    alignActive: Boolean = false,
    isAligning: Boolean = false,
    alignProgress: Float = 0f,
    onToggleAlign: () -> Unit = {},
    onForceRealign: () -> Unit = {},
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

            if (canAlign) {
                val alBg by animateColorAsState(if (alignActive) accent else Color.White.copy(alpha = 0.14f), tween(200), label = "alBg")
                val alTint by animateColorAsState(if (alignActive) onAccentColor(accent) else Color.White.copy(alpha = 0.94f), tween(200), label = "alTint")
                Box(
                    modifier = Modifier.size(34.dp).clip(CircleShape).background(alBg)
                        .combinedClickable(onClick = onToggleAlign, onLongClick = onForceRealign),
                    contentAlignment = Alignment.Center
                ) {
                    if (isAligning) {
                        if (alignProgress > 0.03f) CircularProgressIndicator(progress = { alignProgress }, modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = alTint)
                        else CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = alTint)
                    }
                    else IconSparkle(alTint, 16.dp)
                }
            }

            if (lyrics != null && lyrics.hasLyrics) {
                val trBg by animateColorAsState(
                    if (translateOn) accent else Color.White.copy(alpha = 0.10f),
                    tween(200), label = "trBg"
                )
                val trTint by animateColorAsState(
                    if (translateOn) onAccentColor(accent) else Color.White.copy(alpha = 0.90f),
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
    canAlign: Boolean = false,
    alignActive: Boolean = false,
    isAligning: Boolean = false,
    alignProgress: Float = 0f,
    onToggleAlign: () -> Unit = {},
    onForceRealign: () -> Unit = {},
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
            if (canAlign) {
                val alBg by animateColorAsState(if (alignActive) accent else Color.White.copy(alpha = 0.12f), tween(200), label = "alBgL")
                val alTint by animateColorAsState(if (alignActive) onAccentColor(accent) else Color.White.copy(alpha = 0.94f), tween(200), label = "alTintL")
                Box(
                    modifier = Modifier.size(38.dp).clip(CircleShape).background(alBg)
                        .combinedClickable(onClick = onToggleAlign, onLongClick = onForceRealign),
                    contentAlignment = Alignment.Center
                ) {
                    if (isAligning) {
                        if (alignProgress > 0.03f) CircularProgressIndicator(progress = { alignProgress }, modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = alTint)
                        else CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = alTint)
                    }
                    else IconSparkle(alTint, 17.dp)
                }
            }
            if (lyrics != null && lyrics.hasLyrics) {
                val trBg by animateColorAsState(if (translateOn) accent else Color.White.copy(alpha = 0.12f), tween(200), label = "trBgL")
                val trTint by animateColorAsState(if (translateOn) onAccentColor(accent) else Color.White.copy(alpha = 0.90f), tween(200), label = "trTintL")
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

@Composable
private fun KaraokeControlBar(
    track: Track,
    st: KaraokeUiState,
    accent: Color
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val en = LocalStrings.current.isEn
    val forThis = st.trackId == track.id
    val isActive = forThis && st.isActive
    val isLoading = forThis && st.isLoading
    val modelTag = PluginManager.getStemModel().uppercase()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (isActive) accent.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.06f))
            .border(
                0.7.dp,
                if (isActive) accent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.12f),
                RoundedCornerShape(12.dp)
            )
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .clickable(enabled = !isLoading) {
                        Haptics.tick(ctx, view)
                        StemPlaybackController.toggleKaraoke(ctx, track)
                    }
            ) {
                Box(
                    Modifier.size(8.dp).clip(CircleShape)
                        .background(if (isActive) accent else Color.White.copy(alpha = 0.35f))
                )
                Text(
                    text = when {
                        isLoading -> if (en) "Splitting vocals… ${(st.progress * 100).toInt()}%" else "Отделяем вокал… ${(st.progress * 100).toInt()}%"
                        isActive -> if (en) "Karaoke · Vocal ${(st.vocalLevel * 100).toInt()}%" else "Караоке · Вокал ${(st.vocalLevel * 100).toInt()}%"
                        else -> if (en) "Karaoke · Strip vocals ($modelTag)" else "Караоке · Убрать вокал ($modelTag)"
                    },
                    color = if (isActive) accent else Color.White.copy(alpha = 0.88f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isLoading || isActive) {
                Text(
                    text = if (isLoading) (if (en) "Cancel" else "Отмена") else (if (en) "Off" else "Выкл"),
                    color = Color.White.copy(alpha = 0.75f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.10f))
                        .clickable {
                            Haptics.tick(ctx, view)
                            StemPlaybackController.disableKaraoke(restoreOriginal = isActive)
                        }
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }
        if (isLoading) {
            LinearProgressIndicator(
                progress = { st.progress.coerceIn(0.02f, 1f) },
                modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(50)),
                color = accent,
                trackColor = Color.White.copy(alpha = 0.14f)
            )
        } else if (isActive) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Slider(
                    value = st.vocalLevel,
                    onValueChange = { StemPlaybackController.setVocalLevel(it) },
                    valueRange = 0f..1f,
                    modifier = Modifier.weight(1f).height(26.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = accent,
                        activeTrackColor = accent,
                        inactiveTrackColor = Color.White.copy(alpha = 0.18f)
                    )
                )
                listOf(0f to "0%", 0.20f to "20%", 1f to "100%").forEach { (lvl, lbl) ->
                    val sel = kotlin.math.abs(st.vocalLevel - lvl) < 0.04f
                    Text(
                        text = lbl,
                        color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.78f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (sel) accent else Color.White.copy(alpha = 0.10f))
                            .clickable { Haptics.tick(ctx, view); StemPlaybackController.setVocalLevel(lvl) }
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}


@Composable
internal fun AlignProgressBanner(
    visible: Boolean,
    status: String,
    progress: Float,
    accent: Color,
    horizontalPadding: Dp = 20.dp,
    onCancel: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val animProg by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "alignBannerProg"
    )
    val pct = (animProg * 100f).roundToInt().coerceIn(0, 100)
    val label = status.ifBlank { if (en) "Aligning lyrics..." else "Синхронизация текста..." }

    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
        exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding, vertical = 4.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(accent.copy(alpha = 0.12f))
                .border(0.7.dp, accent.copy(alpha = 0.38f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconSparkle(accent, 14.dp)
                Text(
                    text = label,
                    color = Color.White.copy(alpha = 0.94f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "$pct%",
                    color = accent,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.10f))
                        .clickable { onCancel() },
                    contentAlignment = Alignment.Center
                ) {
                    IconClose(Color.White.copy(alpha = 0.80f), 10.dp)
                }
            }
            if (animProg > 0.02f) {
                LinearProgressIndicator(
                    progress = { animProg },
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(50)),
                    color = accent,
                    trackColor = Color.White.copy(alpha = 0.14f)
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(50)),
                    color = accent,
                    trackColor = Color.White.copy(alpha = 0.14f)
                )
            }
        }
    }
}

@Composable
internal fun PcWhisperTranscribeCard(
    isRunning: Boolean,
    accent: Color,
    horizontalPadding: Dp = 20.dp,
    onStart: () -> Unit
) {
    val en = LocalStrings.current.isEn
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(accent.copy(alpha = 0.16f))
            .border(0.8.dp, accent.copy(alpha = 0.50f), RoundedCornerShape(14.dp))
            .clickable(enabled = !isRunning) { onStart() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(accent.copy(alpha = 0.24f)),
            contentAlignment = Alignment.Center
        ) { IconSparkle(accent, 18.dp) }
        Column(Modifier.weight(1f)) {
            Text(
                text = if (isRunning) (if (en) "Transcribing on PC..." else "Распознаём на ПК...")
                else (if (en) "Transcribe on PC (Whisper AI)" else "Распознать текст на ПК (Whisper)"),
                color = Color.White,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (en) "MDX-Net HQ vocals + Whisper v3 Turbo + syllable sync"
                else "Вокал (HQ) + Whisper v3 Turbo + послоговый синк",
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
