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
                if (diag.isNotBlank() && (!lyrics.isRichSynced || diag.startsWith("kept"))) "$base ($diag)" else base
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
                    if (displayLyrics != null && displayLyrics.hasLyrics) {
                        val badge = when (displayLyrics.syncType) {
                            LyricSyncType.SYLLABLE -> "SYLLABLE"
                            LyricSyncType.WORD -> "WORD"
                            LyricSyncType.LINE -> "SYNC"
                            LyricSyncType.UNSYNCED -> "TEXT"
                        }
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (displayLyrics.isRichSynced) accent.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.12f))
                                .padding(horizontal = 6.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = badge,
                                color = if (displayLyrics.isRichSynced) accent else Color.White.copy(alpha = 0.74f),
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.6.sp
                            )
                        }
                    }
                }
            }

            if (canAlign) {
                val alActive = alignedOn && alignedLyrics != null
                val alBg by animateColorAsState(if (alActive) accent else Color.White.copy(alpha = 0.14f), tween(200), label = "inAlBg")
                val alTint by animateColorAsState(if (alActive) onAccentColor(accent) else Color.White.copy(alpha = 0.94f), tween(200), label = "inAlTint")
                Box(
                    modifier = Modifier.size(32.dp).clip(CircleShape).background(alBg)
                        .combinedClickable(
                            onClick = { Haptics.tick(ctx, view); triggerAlign(false) },
                            onLongClick = { Haptics.snap(ctx, view); triggerAlign(true) }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isAligning) {
                        if (alignProg > 0.03f) CircularProgressIndicator(progress = { alignProg }, modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = alTint)
                        else CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = alTint)
                    }
                    else IconSparkle(alTint, 15.dp)
                }
            }

            if (lyrics != null && lyrics.hasLyrics) {
                val trBg by animateColorAsState(
                    if (translateOn) accent else Color.White.copy(alpha = 0.10f),
                    tween(200), label = "inTrBg"
                )
                val trTint by animateColorAsState(
                    if (translateOn) onAccentColor(accent) else Color.White.copy(alpha = 0.90f),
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

        AlignProgressBanner(
            visible = isAligning,
            status = alignStatus,
            progress = alignProg,
            accent = accent,
            horizontalPadding = 4.dp,
            onCancel = { Haptics.tick(ctx, view); alignJob?.cancel(); alignJob = null; isAligning = false }
        )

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
                LyricsStageKind.EMPTY -> Column(Modifier.fillMaxSize()) {
                    if (pcOffloadReady && !track.isRemoteJam) {
                        PcWhisperTranscribeCard(
                            isRunning = isAligning,
                            accent = accent,
                            horizontalPadding = 4.dp,
                            onStart = { Haptics.snap(ctx, view); triggerPcTranscribe() }
                        )
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        LyricsEmptyState(
                            title = track.title,
                            artist = track.artist,
                            accent = accent,
                            onImportLrc = onImportLrc,
                            onOpenEditor = onOpenEditor,
                            onRefresh = { pendingRefreshToast = true; onRefresh() },
                            onSwipeClose = onClose
                        )
                    }
                }
                LyricsStageKind.READY -> {
                    val readyLyr = displayLyrics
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
