package com.aidj.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
    val posMs by if (lyrics.isSynced) DjEngine.playbackPosMs.collectAsState() else remember { mutableLongStateOf(0L) }

    val activeIndex = remember(posMs, lyrics) {
        if (!lyrics.isSynced) -1
        else {
            var idx = -1
            for (i in lyrics.lines.indices) {
                if (lyrics.lines[i].timeMs <= posMs + 180L) idx = i else break
            }
            idx
        }
    }

    LaunchedEffect(activeIndex) {
        if (lyrics.isSynced && activeIndex >= 0 && !listState.isScrollInProgress) {
            listState.animateScrollToItem((activeIndex - 3).coerceAtLeast(0))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.26f))
            .clickable(enabled = false) {}
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 18.dp, vertical = 10.dp)
        ) {
            // Clean lyrics stream with real alpha-fading top & bottom edges (Poweramp style)
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 96.dp, bottom = 110.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.11f to Color.Black,
                                0.87f to Color.Black,
                                1f to Color.Transparent
                            ),
                            blendMode = BlendMode.DstIn
                        )
                    }
            ) {
                itemsIndexed(lyrics.lines) { idx, line ->
                    val isActive = !lyrics.isSynced || idx == activeIndex
                    val col by animateColorAsState(
                        if (isActive) Color.White else Color.White.copy(alpha = 0.40f),
                        tween(200), label = "lc"
                    )
                    Text(
                        text = line.text,
                        color = col,
                        fontSize = if (lyrics.isSynced && idx == activeIndex) 23.sp else 19.sp,
                        lineHeight = 29.sp,
                        fontWeight = if (lyrics.isSynced && idx == activeIndex) FontWeight.ExtraBold else FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = lyrics.isSynced && line.timeMs >= 0L) { onSeek(line.timeMs) }
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            // Sleek bottom mini-player bar (Poweramp style)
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
