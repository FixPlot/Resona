package com.aidj.app

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
fun LyricsOverlay(
    track: Track,
    lyrics: TrackLyrics,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit
) {
    val listState = rememberLazyListState()
    var smoothPosMs by remember(track.id) { mutableLongStateOf(DjEngine.playbackPosMs.value) }
    var isUserDragging by remember { mutableStateOf(false) }
    var resumeAutoScrollAt by remember { mutableLongStateOf(0L) }

    LaunchedEffect(track.id, isPlaying, lyrics.isSynced) {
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

    val activeIndex by remember(lyrics) {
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.28f))
            .statusBarsPadding()
            .padding(horizontal = 16.dp)
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = 84.dp, bottom = 140.dp),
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
                    activeIndex < 0 -> 0.42f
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
}
