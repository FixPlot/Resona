package com.aidj.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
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
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import kotlin.math.sin

@Immutable
private data class LyricsStage(
    val trackId: Long,
    val title: String,
    val artist: String,
    val lyrics: TrackLyrics?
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
    onSeek: (Long) -> Unit,
    onImportLrc: () -> Unit,
    onRefresh: () -> Unit,
    onClose: () -> Unit
) {
    val curClose by rememberUpdatedState(onClose)
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val stage = remember(track.id, track.title, track.artist, lyrics) {
        LyricsStage(track.id, track.title, track.artist, lyrics)
    }

    val targetLang = remember(lyrics, theme.lyricsTranslateLang) {
        if (lyrics != null && lyrics.hasLyrics) LyricsTranslator.resolveTargetLang(lyrics, theme.lyricsTranslateLang)
        else "ru"
    }
    var translateOn by remember(track.id) { mutableStateOf(false) }
    var isTranslating by remember(track.id) { mutableStateOf(false) }
    var translation by remember(track.id, targetLang) {
        mutableStateOf(LyricsTranslator.getCached(ctx, track.id, targetLang))
    }
    var hasCachedTr by remember(track.id, targetLang, translation) {
        mutableStateOf(translation != null || LyricsTranslator.hasDiskCache(ctx, track.id, targetLang))
    }
    var trJob by remember { mutableStateOf<Job?>(null) }
    var pendingRefreshToast by remember(track.id) { mutableStateOf(false) }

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
                if (!lyrics.isRichSynced && RichLyricsFetcher.lastDiagnostic.isNotBlank()) {
                    "$base (${RichLyricsFetcher.lastDiagnostic})"
                } else base
            } else {
                val diag = RichLyricsFetcher.lastDiagnostic
                if (diag.isNotBlank()) "No lyrics ($diag)" else "No lyrics"
            }
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        }
    }

    fun triggerTranslate(forceRefresh: Boolean) {
        val lyr = lyrics ?: return
        if (!lyr.hasLyrics) return
        if (!forceRefresh && translateOn && !isTranslating) {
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
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 1. Live Fluid Mesh-Blur Background (or clean dark scrim when disabled)
        if (theme.lyricsFluidBg) {
            FluidLyricsBackground(
                trackId = track.id,
                visuals = visuals,
                bgTop = bgTop,
                bgMid = bgMid,
                accent = accent
            )
        } else {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.42f)))
        }

        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            // 2. Top drag handle + Compact Spicy Header with AI Translate button
            SpicyLyricsHeader(
                track = track,
                visuals = visuals,
                lyrics = lyrics,
                accent = accent,
                translateOn = translateOn,
                isTranslating = isTranslating,
                hasCachedTranslation = hasCachedTr,
                onToggleTranslate = { Haptics.tick(ctx, view); triggerTranslate(forceRefresh = false) },
                onForceRetranslate = { Haptics.snap(ctx, view); triggerTranslate(forceRefresh = true) },
                onRefresh = {
                    Haptics.tick(ctx, view)
                    pendingRefreshToast = true
                    translateOn = false
                    LyricsTranslator.invalidate(ctx, track.id, targetLang)
                    translation = null
                    hasCachedTr = false
                    onRefresh()
                },
                onClose = { Haptics.tick(ctx, view); curClose() }
            )

            // 3. Lyrics Content Stage
            AnimatedContent(
                targetState = stage,
                transitionSpec = {
                    (fadeIn(tween(260, easing = FastOutSlowInEasing)) +
                        slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it / 28 }) togetherWith
                        fadeOut(tween(160, easing = FastOutSlowInEasing))
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                label = "spicyLyricsStage"
            ) { st ->
                when {
                    st.lyrics == null -> {
                        SpicyLyricsSkeleton(onSwipeClose = curClose)
                    }
                    !st.lyrics.hasLyrics -> {
                        LyricsEmptyState(
                            title = st.title,
                            artist = st.artist,
                            accent = accent,
                            onImportLrc = onImportLrc,
                            onRefresh = onRefresh,
                            onSwipeClose = curClose
                        )
                    }
                    else -> {
                        SpicyLyricsLinesView(
                            trackId = st.trackId,
                            lyrics = st.lyrics,
                            theme = theme,
                            translation = if (translateOn) translation else null,
                            isTranslating = translateOn && isTranslating,
                            isPlaying = isPlaying,
                            accent = accent,
                            onSeek = onSeek
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FluidLyricsBackground(
    trackId: Long,
    visuals: TrackVisuals,
    bgTop: Color,
    bgMid: Color,
    accent: Color
) {
    val blurred by produceState(initialValue = visuals.defaultBlurBg, keys = arrayOf(trackId, visuals.bgBitmap)) {
        val src = visuals.bgBitmap ?: run { value = null; return@produceState }
        val cached = ArtworkLoader.getCachedBlur(trackId, 9, 5)
        value = cached ?: withContext(Dispatchers.Default) { ArtworkLoader.getBlurredBg(trackId, src, 9, 5) }
    }
    val inf = rememberInfiniteTransition(label = "fluidBg")
    val rotA by inf.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(42_000, easing = LinearEasing), RepeatMode.Restart),
        label = "rotA"
    )
    val rotB by inf.animateFloat(
        initialValue = 360f, targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(58_000, easing = LinearEasing), RepeatMode.Restart),
        label = "rotB"
    )
    val drift by inf.animateFloat(
        initialValue = 0f, targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(24_000, easing = LinearEasing), RepeatMode.Restart),
        label = "drift"
    )

    val satFilter = remember {
        val m = ColorMatrix().apply { setToSaturation(1.45f) }
        ColorFilter.colorMatrix(m)
    }

    Box(Modifier.fillMaxSize().background(bgMid)) {
        val img = blurred
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                colorFilter = satFilter,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = 1.95f; scaleY = 1.95f
                    rotationZ = rotA
                    translationX = sin(drift) * 42f
                    translationY = cos(drift) * 34f
                    alpha = 0.85f
                }
            )
            Image(
                bitmap = img,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                colorFilter = satFilter,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = 2.15f; scaleY = 2.15f
                    rotationZ = rotB
                    translationX = -cos(drift) * 48f
                    translationY = sin(drift) * 38f
                    alpha = 0.45f
                }
            )
        } else {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = 0.35f), bgTop, Color(0xFF0A0C12)),
                        radius = 1200f
                    )
                )
            )
        }

        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.52f),
                    0.18f to Color.Black.copy(alpha = 0.34f),
                    0.78f to Color.Black.copy(alpha = 0.38f),
                    1f to Color.Black.copy(alpha = 0.66f)
                )
            )
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpicyLyricsHeader(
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
                    .clickable { onRefresh() },
                contentAlignment = Alignment.Center
            ) { IconRefresh(Color.White.copy(alpha = 0.88f), 16.dp) }

            Box(
                modifier = Modifier.size(34.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .clickable { onClose() },
                contentAlignment = Alignment.Center
            ) { IconClose(Color.White.copy(alpha = 0.88f), 14.dp) }
        }
    }
}

@Composable
private fun rememberLyricsSmoothPosMs(trackId: Long, isPlaying: Boolean, isSynced: Boolean): MutableLongState {
    val smooth = remember(trackId) { mutableLongStateOf(DjEngine.playbackPosMs.value) }
    val anchor = remember(trackId) { longArrayOf(DjEngine.playbackPosMs.value, System.nanoTime()) }
    val playingState by rememberUpdatedState(isPlaying)

    LaunchedEffect(trackId, isSynced) {
        if (!isSynced) return@LaunchedEffect
        val cur = DjEngine.playbackPosMs.value
        smooth.longValue = cur
        anchor[0] = cur
        anchor[1] = System.nanoTime()

        DjEngine.playbackPosMs.collect { enginePos ->
            val diff = enginePos - smooth.longValue
            if (!playingState || abs(diff) > 220L) {
                smooth.longValue = enginePos
                anchor[0] = enginePos
                anchor[1] = System.nanoTime()
            } else if (abs(diff) > 18L) {
                anchor[0] = smooth.longValue + (diff * 0.38f).toLong()
                anchor[1] = System.nanoTime()
            }
        }
    }

    LaunchedEffect(trackId, isPlaying, isSynced) {
        if (!isPlaying || !isSynced) return@LaunchedEffect
        anchor[0] = smooth.longValue
        anchor[1] = System.nanoTime()
        while (isActive) {
            withFrameNanos { now ->
                val elapsed = ((now - anchor[1]) / 1_000_000L).coerceAtLeast(0L)
                val btOffset = AudioSpectrumBus.userDelayOffsetMs.coerceIn(-400L, 600L)
                smooth.longValue = (anchor[0] + elapsed - btOffset).coerceAtLeast(0L)
            }
        }
    }
    return smooth
}

@Composable
private fun SpicyLyricsLinesView(
    trackId: Long,
    lyrics: TrackLyrics,
    theme: ThemeConfig,
    translation: TrackLyricsTranslation?,
    isTranslating: Boolean,
    isPlaying: Boolean,
    accent: Color,
    onSeek: (Long) -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val listState = rememberLazyListState()
    val smoothPos = rememberLyricsSmoothPosMs(trackId, isPlaying, lyrics.isSynced)
    var isUserDragging by remember { mutableStateOf(false) }
    var resumeAutoScrollAt by remember { mutableLongStateOf(0L) }
    var userBrowsing by remember { mutableStateOf(false) }

    LaunchedEffect(listState.interactionSource) {
        listState.interactionSource.interactions.collect { inter ->
            when (inter) {
                is DragInteraction.Start -> {
                    isUserDragging = true
                    userBrowsing = true
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    isUserDragging = false
                    resumeAutoScrollAt = System.currentTimeMillis() + 2800L
                }
            }
        }
    }

    LaunchedEffect(resumeAutoScrollAt, isUserDragging) {
        if (!isUserDragging && resumeAutoScrollAt > 0L) {
            val wait = resumeAutoScrollAt - System.currentTimeMillis()
            if (wait > 0L) delay(wait)
            if (!isUserDragging) userBrowsing = false
        }
    }

    val activeIndex by remember(trackId, lyrics) {
        derivedStateOf {
            if (!lyrics.isSynced) -1
            else {
                val p = smoothPos.longValue + 110L
                var idx = -1
                for (i in lyrics.lines.indices) {
                    if (lyrics.lines[i].startMs <= p) idx = i else break
                }
                idx
            }
        }
    }

    LaunchedEffect(activeIndex, lyrics.isSynced, userBrowsing) {
        if (!lyrics.isSynced || activeIndex < 0) return@LaunchedEffect
        if (isUserDragging || userBrowsing) return@LaunchedEffect
        var viewportH = listState.layoutInfo.viewportSize.height
        if (viewportH <= 0) {
            delay(40L)
            viewportH = listState.layoutInfo.viewportSize.height
        }
        if (viewportH <= 0) return@LaunchedEffect

        val targetY = (viewportH * 0.27f).toInt()
        val itemInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == activeIndex }
        if (itemInfo != null) {
            val delta = (itemInfo.offset - targetY).toFloat()
            if (abs(delta) > 6f) {
                listState.animateScrollBy(
                    value = delta,
                    animationSpec = spring(dampingRatio = 0.88f, stiffness = 230f)
                )
            }
        } else {
            listState.animateScrollToItem(activeIndex, -targetY)
        }
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 46.dp, bottom = 190.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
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
            val dist = if (activeIndex >= 0) abs(idx - activeIndex) else 0

            if (line.isInterlude) {
                AnimatedVisibility(
                    visible = isActive,
                    enter = expandVertically(tween(280, easing = FastOutSlowInEasing)) + fadeIn(tween(260)),
                    exit = shrinkVertically(tween(320, easing = FastOutSlowInEasing)) + fadeOut(tween(240))
                ) {
                    InterludeDotsRow(line = line, posState = smoothPos)
                }
            } else {
                SpicyLyricRow(
                    line = line,
                    translated = translation?.lines?.get(idx),
                    showTranslationShimmer = isTranslating && isActive,
                    theme = theme,
                    accent = accent,
                    isSynced = lyrics.isSynced,
                    isActive = isActive,
                    isPast = lyrics.isSynced && activeIndex >= 0 && idx < activeIndex,
                    distance = dist,
                    userBrowsing = userBrowsing,
                    posState = smoothPos,
                    onClick = {
                        if (lyrics.isSynced && line.startMs >= 0L) {
                            Haptics.tick(ctx, view)
                            userBrowsing = false
                            resumeAutoScrollAt = 0L
                            smoothPos.longValue = line.startMs
                            onSeek(line.startMs)
                        }
                    }
                )
            }
        }

        // Source & Credits footer
        item(key = "lyrics_footer") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 26.dp, bottom = 12.dp),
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
                    if (translation != null) append(" · AI ${translation.targetLang.uppercase()}")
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpicyLyricRow(
    line: LyricLine,
    translated: TranslatedLine?,
    showTranslationShimmer: Boolean,
    theme: ThemeConfig,
    accent: Color,
    isSynced: Boolean,
    isActive: Boolean,
    isPast: Boolean,
    distance: Int,
    userBrowsing: Boolean,
    posState: LongState,
    onClick: () -> Unit
) {
    val isRight = line.alignment == LyricAlign.RIGHT
    val fontSpec = theme.lyricsFontSize
    val targetAlpha = when {
        !isSynced -> 0.94f
        isActive -> 1.0f
        userBrowsing -> 0.72f
        distance == 1 -> if (isPast) 0.40f else 0.50f
        distance == 2 -> 0.34f
        else -> 0.22f
    }
    val targetScale = when {
        !isSynced -> 1.0f
        isActive -> 1.0f
        else -> 0.94f
    }
    val targetBlur = when {
        !theme.lyricsBlurInactive || !isSynced || isActive || userBrowsing -> 0.dp
        distance == 1 -> 1.1.dp
        distance == 2 -> 2.1.dp
        else -> 3.0.dp
    }

    val animAlpha by animateFloatAsState(targetAlpha, tween(360, easing = FastOutSlowInEasing), label = "rowA")
    val animScale by animateFloatAsState(targetScale, spring(dampingRatio = 0.80f, stiffness = 260f), label = "rowS")
    val animBlur by animateDpAsState(targetBlur, tween(320, easing = FastOutSlowInEasing), label = "rowB")

    val blurMod = if (Build.VERSION.SDK_INT >= 31 && animBlur > 0.08.dp) {
        Modifier.blur(animBlur, BlurredEdgeTreatment.Unbounded)
    } else Modifier

    Column(
        horizontalAlignment = if (isRight) Alignment.End else Alignment.Start,
        modifier = Modifier
            .fillMaxWidth()
            .then(blurMod)
            .graphicsLayer {
                alpha = animAlpha
                scaleX = animScale
                scaleY = animScale
                transformOrigin = TransformOrigin(if (isRight) 1f else 0f, 0.5f)
            }
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = isSynced && line.startMs >= 0L,
                onClick = onClick
            )
            .padding(vertical = 3.dp)
    ) {
        if (line.syllables.isNotEmpty()) {
            SyllableFlowLine(
                syllables = line.syllables,
                isActiveLine = isActive,
                isRight = isRight,
                fontSize = fontSpec.mainSp.sp,
                lineHeight = fontSpec.lineSp.sp,
                wordGap = 7.dp,
                posState = posState
            )
        } else {
            val activeStyle = remember(isActive, fontSpec) {
                TextStyle(
                    fontSize = fontSpec.mainSp.sp,
                    lineHeight = fontSpec.lineSp.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    shadow = if (isActive) Shadow(Color.White.copy(alpha = 0.42f), Offset.Zero, 18f) else null
                )
            }
            Text(
                text = line.text,
                style = activeStyle,
                textAlign = if (isRight) TextAlign.End else TextAlign.Start,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Background vocals (smaller, independent timing)
        if (line.bgVocals.isNotEmpty()) {
            Spacer(Modifier.height(5.dp))
            line.bgVocals.forEach { bg ->
                if (bg.syllables.isNotEmpty()) {
                    SyllableFlowLine(
                        syllables = bg.syllables,
                        isActiveLine = isActive,
                        isRight = isRight,
                        fontSize = fontSpec.bgSp.sp,
                        lineHeight = (fontSpec.bgSp + 6f).sp,
                        wordGap = 5.dp,
                        baseDimAlpha = 0.34f,
                        brightAlpha = 0.86f,
                        posState = posState
                    )
                } else {
                    Text(
                        text = bg.text,
                        color = Color.White.copy(alpha = if (isActive) 0.72f else 0.42f),
                        fontSize = fontSpec.bgSp.sp,
                        lineHeight = (fontSpec.bgSp + 6f).sp,
                        fontWeight = FontWeight.Bold,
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
            enter = expandVertically(tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
            exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
        ) {
            val tr = translated ?: return@AnimatedVisibility
            Column(
                horizontalAlignment = if (isRight) Alignment.End else Alignment.Start,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
            ) {
                Text(
                    text = tr.translation,
                    color = Color.White.copy(alpha = if (isActive) 0.80f else 0.62f),
                    fontSize = fontSpec.trSp.sp,
                    lineHeight = (fontSpec.trSp + 5.5f).sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = if (isRight) TextAlign.End else TextAlign.Start,
                    modifier = Modifier.fillMaxWidth()
                )

                val showWords = theme.lyricsWordBreakdown && (isActive || !isSynced) && tr.words.isNotEmpty()
                AnimatedVisibility(
                    visible = showWords,
                    enter = expandVertically(tween(280, easing = FastOutSlowInEasing)) + fadeIn(tween(240)),
                    exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyllableFlowLine(
    syllables: List<LyricSyllable>,
    isActiveLine: Boolean,
    isRight: Boolean,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    wordGap: Dp,
    baseDimAlpha: Float = 0.36f,
    brightAlpha: Float = 1.0f,
    posState: LongState
) {
    val wordGroups = remember(syllables) {
        val groups = ArrayList<List<LyricSyllable>>()
        var cur = ArrayList<LyricSyllable>()
        for (s in syllables) {
            cur.add(s)
            if (s.spaceAfter) {
                groups.add(cur)
                cur = ArrayList()
            }
        }
        if (cur.isNotEmpty()) groups.add(cur)
        groups
    }

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(wordGap, if (isRight) Alignment.End else Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        wordGroups.forEach { word ->
            Row(verticalAlignment = Alignment.Bottom) {
                word.forEach { syl ->
                    SyllableUnit(
                        syl = syl,
                        isActiveLine = isActiveLine,
                        fontSize = fontSize,
                        lineHeight = lineHeight,
                        dimAlpha = baseDimAlpha,
                        brightAlpha = brightAlpha,
                        posState = posState
                    )
                }
            }
        }
    }
}

@Composable
private fun SyllableUnit(
    syl: LyricSyllable,
    isActiveLine: Boolean,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    dimAlpha: Float,
    brightAlpha: Float,
    posState: LongState
) {
    val dur = (syl.endMs - syl.startMs).coerceAtLeast(80L).toFloat()
    val isSustained = dur >= 750f

    if (!isActiveLine) {
        Text(
            text = syl.text,
            color = Color.White,
            fontSize = fontSize,
            lineHeight = lineHeight,
            fontWeight = FontWeight.ExtraBold
        )
        return
    }

    Box(
        modifier = Modifier
            .graphicsLayer {
                val now = posState.longValue
                val liftEnv = syllableLiftEnv(now, syl.startMs, syl.endMs, dur)
                translationY = -liftEnv * 2.6.dp.toPx()
                val boost = if (isSustained) 0.048f else 0.024f
                val sc = 1f + liftEnv * boost
                scaleX = sc
                scaleY = sc
                transformOrigin = TransformOrigin(0.5f, 0.72f)
            }
            .drawBehind {
                val now = posState.longValue
                val liftEnv = syllableLiftEnv(now, syl.startMs, syl.endMs, dur)
                if (liftEnv > 0.03f) {
                    val r = maxOf(size.width, size.height) * 0.78f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color.White.copy(alpha = 0.24f * liftEnv), Color.Transparent),
                            center = center,
                            radius = r.coerceAtLeast(1f)
                        ),
                        radius = r,
                        center = center
                    )
                }
            }
    ) {
        Text(
            text = syl.text,
            color = Color.White,
            fontSize = fontSize,
            lineHeight = lineHeight,
            fontWeight = FontWeight.ExtraBold,
            modifier = Modifier
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    val now = posState.longValue
                    val p = ((now - syl.startMs).toFloat() / dur).coerceIn(0f, 1f)
                    val dimCol = Color.White.copy(alpha = dimAlpha)
                    val brightCol = Color.White.copy(alpha = brightAlpha)
                    val edge = 0.22f
                    val lead = -edge + p * (1f + edge * 2f)
                    val s0 = (lead - edge).coerceIn(0f, 1f)
                    val s1 = (lead + edge).coerceIn(0f, 1f)
                    when {
                        s1 <= 0.001f -> drawRect(dimCol, blendMode = BlendMode.SrcIn)
                        s0 >= 0.999f -> drawRect(brightCol, blendMode = BlendMode.SrcIn)
                        else -> drawRect(
                            brush = Brush.horizontalGradient(
                                colorStops = arrayOf(
                                    0f to brightCol,
                                    s0 to brightCol,
                                    s1 to dimCol,
                                    1f to dimCol
                                )
                            ),
                            blendMode = BlendMode.SrcIn
                        )
                    }
                }
        )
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
                if (fill > 0.15f && exitScale > 0.1f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(Color.White.copy(alpha = 0.32f * fill * exitScale), Color.Transparent),
                            center = Offset(cx, cy),
                            radius = r * 2.4f
                        ),
                        radius = r * 2.4f,
                        center = Offset(cx, cy)
                    )
                }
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

@Composable
private fun LyricsEmptyState(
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
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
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
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (en) "Search in browser →" else "Найти в браузере →",
                color = accent.copy(alpha = 0.85f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable {
                    val q = URLEncoder.encode("$artist $title lyrics", "UTF-8")
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https" + "://www.google.com/search?q=$q"))) }
                }.padding(vertical = 6.dp)
            )
        }
    }
}
