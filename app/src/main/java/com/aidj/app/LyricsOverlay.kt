package com.aidj.app

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
fun LyricsOverlay(
    track: Track,
    visuals: TrackVisuals,
    lyrics: TrackLyrics,
    isPlaying: Boolean,
    accent: Color,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onClose: () -> Unit
) {
    val listState = rememberLazyListState()
    var smoothPosMs by remember(track.id) { mutableLongStateOf(DjEngine.playbackPosMs.value) }
    var isUserDragging by remember { mutableStateOf(false) }
    var resumeAutoScrollAt by remember { mutableLongStateOf(0L) }

    // 50ms interpolated clock so synced lyrics switch right on the beat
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

    // Track manual finger drags without colliding with programmatic smooth scroll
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

    // Silky smooth glide to the active line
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
            .clickable(enabled = false) {}
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 124.dp, bottom = 180.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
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

                    // Fixed fontSize & fontWeight = zero text reflow, pure GPU 120Hz scale + alpha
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

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color.Black.copy(alpha = 0.56f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(22.dp))
                    .clickable { onClose() }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.1f)),
                    contentAlignment = Alignment.Center
                ) {
                    val img = visuals.imageBitmap
                    if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Text(track.title.take(1).uppercase(), color = accent, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).padding(end = 6.dp)) {
                    Text(track.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = if (lyrics.isSynced) "${track.artist} · LRC" else track.artist,
                        color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onToggle, modifier = Modifier.size(38.dp)) {
                    if (isPlaying) IconPause(Color.White, 21.dp) else IconPlay(Color.White, 21.dp)
                }
                IconButton(onClick = onNext, modifier = Modifier.size(38.dp)) {
                    IconNext(Color.White, 21.dp)
                }
                IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                    IconClose(Color.White.copy(alpha = 0.8f), 15.dp)
                }
            }
        }
    }
}
