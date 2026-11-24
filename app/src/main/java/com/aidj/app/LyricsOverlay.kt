package com.aidj.app

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.URLEncoder
import kotlin.math.abs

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
    lyrics: TrackLyrics?,
    isPlaying: Boolean,
    accent: Color,
    onSeek: (Long) -> Unit,
    onImportLrc: () -> Unit,
    onClose: () -> Unit
) {
    val curClose by rememberUpdatedState(onClose)
    val stage = remember(track.id, track.title, track.artist, lyrics) {
        LyricsStage(track.id, track.title, track.artist, lyrics)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.28f))
            .statusBarsPadding()
    ) {
        // Smooth transition between tracks, loading state, and empty state
        AnimatedContent(
            targetState = stage,
            transitionSpec = {
                (fadeIn(tween(260, easing = FastOutSlowInEasing)) +
                    slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it / 28 }) togetherWith
                    fadeOut(tween(170, easing = FastOutSlowInEasing))
            },
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            label = "lyricsTrackSwitch"
        ) { st ->
            when {
                st.lyrics == null -> {
                    LyricsLoadingState(accent = accent, onSwipeClose = curClose)
                }
                !st.lyrics.hasLyrics -> {
                    LyricsEmptyState(
                        title = st.title,
                        artist = st.artist,
                        accent = accent,
                        onImportLrc = onImportLrc,
                        onSwipeClose = curClose
                    )
                }
                else -> {
                    LyricsLinesView(
                        trackId = st.trackId,
                        lyrics = st.lyrics,
                        isPlaying = isPlaying,
                        onSeek = onSeek
                    )
                }
            }
        }

        // Minimal top drag/tap handle (no track header) to glide back to Player
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(34.dp)
                .clickable { curClose() }
                .pointerInput(Unit) {
                    var dy = 0f
                    detectVerticalDragGestures(
                        onDragStart = { dy = 0f },
                        onVerticalDrag = { _, a -> dy += a },
                        onDragEnd = { if (dy > 45f) curClose() }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier
                    .width(40.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.28f))
            )
        }
    }
}

@Composable
private fun LyricsLinesView(
    trackId: Long,
    lyrics: TrackLyrics,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit
) {
    val listState = rememberLazyListState()
    var smoothPosMs by remember(trackId) { mutableLongStateOf(DjEngine.playbackPosMs.value) }
    var isUserDragging by remember { mutableStateOf(false) }
    var resumeAutoScrollAt by remember { mutableLongStateOf(0L) }

    LaunchedEffect(trackId, isPlaying, lyrics.isSynced) {
        if (!lyrics.isSynced) return@LaunchedEffect
        var basePos = DjEngine.playbackPosMs.value
        var baseTime = System.currentTimeMillis()
        smoothPosMs = basePos

        launch {
            DjEngine.playbackPosMs.collect { p ->
                val curEst = basePos + if (isPlaying) (System.currentTimeMillis() - baseTime) else 0L
                if (!isPlaying || abs(p - curEst) > 220L) {
                    basePos = p
                    baseTime = System.currentTimeMillis()
                    smoothPosMs = p
                } else {
                    basePos = (curEst + (p - curEst) * 0.35).toLong()
                    baseTime = System.currentTimeMillis()
                }
            }
        }
        if (isPlaying) {
            while (isActive) {
                delay(50L)
                smoothPosMs = basePos + (System.currentTimeMillis() - baseTime)
            }
        }
    }

    LaunchedEffect(listState.interactionSource) {
        listState.interactionSource.interactions.collect { inter ->
            when (inter) {
                is DragInteraction.Start -> isUserDragging = true
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    isUserDragging = false
                    resumeAutoScrollAt = System.currentTimeMillis() + 2600L
                }
            }
        }
    }

    val activeIndex by remember(trackId, lyrics) {
        derivedStateOf {
            if (!lyrics.isSynced) -1
            else {
                val p = smoothPosMs + 160L
                var idx = -1
                for (i in lyrics.lines.indices) {
                    if (lyrics.lines[i].timeMs <= p) idx = i else break
                }
                idx
            }
        }
    }

    LaunchedEffect(activeIndex, lyrics.isSynced) {
        if (!lyrics.isSynced || activeIndex < 0) return@LaunchedEffect
        if (isUserDragging || System.currentTimeMillis() < resumeAutoScrollAt) return@LaunchedEffect
        var viewportH = listState.layoutInfo.viewportSize.height
        if (viewportH <= 0) {
            delay(50L)
            viewportH = listState.layoutInfo.viewportSize.height
        }
        if (viewportH <= 0) return@LaunchedEffect

        val targetY = (viewportH * 0.36f).toInt()
        val itemInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == activeIndex }
        if (itemInfo != null) {
            val itemCenter = itemInfo.offset + itemInfo.size / 2
            val delta = (itemCenter - targetY).toFloat()
            if (abs(delta) > 4f) {
                listState.animateScrollBy(
                    value = delta,
                    animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing)
                )
            }
        } else {
            listState.animateScrollToItem(activeIndex, -targetY)
        }
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(top = 72.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.12f to Color.Black,
                        0.86f to Color.Black,
                        1f to Color.Transparent
                    ),
                    blendMode = BlendMode.DstIn
                )
            }
    ) {
        itemsIndexed(lyrics.lines) { idx, line ->
            val dist = if (activeIndex >= 0) abs(idx - activeIndex) else 0
            val targetAlpha = when {
                !lyrics.isSynced -> 0.92f
                activeIndex < 0 -> 0.44f
                dist == 0 -> 1.0f
                dist == 1 -> 0.48f
                dist == 2 -> 0.34f
                else -> 0.22f
            }
            val targetScale = when {
                !lyrics.isSynced -> 1.0f
                idx == activeIndex -> 1.07f
                else -> 0.94f
            }
            val animAlpha by animateFloatAsState(
                targetValue = targetAlpha,
                animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
                label = "la"
            )
            val animScale by animateFloatAsState(
                targetValue = targetScale,
                animationSpec = tween(durationMillis = 440, easing = FastOutSlowInEasing),
                label = "ls"
            )

            Text(
                text = line.text,
                color = Color.White,
                fontSize = 21.sp,
                lineHeight = 29.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = animAlpha
                        scaleX = animScale
                        scaleY = animScale
                        transformOrigin = TransformOrigin.Center
                    }
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = lyrics.isSynced && line.timeMs >= 0L) {
                        resumeAutoScrollAt = 0L
                        smoothPosMs = line.timeMs
                        onSeek(line.timeMs)
                    }
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun LyricsLoadingState(accent: Color, onSwipeClose: () -> Unit) {
    val inf = rememberInfiniteTransition(label = "lyrLoad")
    val a1 by inf.animateFloat(0.25f, 1f, infiniteRepeatable(tween(520), RepeatMode.Reverse), label = "d1")
    val a2 by inf.animateFloat(0.25f, 1f, infiniteRepeatable(tween(520, delayMillis = 150), RepeatMode.Reverse), label = "d2")
    val a3 by inf.animateFloat(0.25f, 1f, infiniteRepeatable(tween(520, delayMillis = 300), RepeatMode.Reverse), label = "d3")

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
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(accent.copy(alpha = a1)))
            Box(Modifier.size(8.dp).clip(CircleShape).background(accent.copy(alpha = a2)))
            Box(Modifier.size(8.dp).clip(CircleShape).background(accent.copy(alpha = a3)))
        }
    }
}

@Composable
private fun LyricsEmptyState(
    title: String,
    artist: String,
    accent: Color,
    onImportLrc: () -> Unit,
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
            ) {
                IconLyrics(Color.White.copy(alpha = 0.72f), 24.dp)
            }

            Spacer(Modifier.height(16.dp))

            Text(
                text = if (en) "No lyrics found" else "Текст не найден",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (en) "No embedded tags or .lrc file for this track"
                else "В тегах файла и папке нет .lrc для этого трека",
                color = Color.White.copy(alpha = 0.56f),
                fontSize = 12.5.sp,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(20.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        val q = URLEncoder.encode("$artist $title lyrics", "UTF-8")
                        runCatching {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$q")))
                        }
                    },
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(
                        if (en) "Search online" else "Найти в сети",
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Button(
                    onClick = onImportLrc,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(
                        if (en) "Import .lrc" else "Выбрать .lrc",
                        color = Color(0xFF0A0B0F),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
