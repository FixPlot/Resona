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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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
            listState.animateScrollToItem((activeIndex - 2).coerceAtLeast(0))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.54f))
            .clickable(enabled = false) {}
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 18.dp, vertical = 10.dp)
        ) {
            // Top bar (Poweramp style)
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.1f)),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = visuals.bitmap
                    if (bmp != null) Image(bmp.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Text(track.title.take(1).uppercase(), color = accent, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(track.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = if (lyrics.isSynced) "${track.artist} · LRC" else track.artist,
                        color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    Modifier.size(36.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.12f))
                        .clickable { onClose() },
                    contentAlignment = Alignment.Center
                ) { IconClose(Color.White, 16.dp) }
            }

            // Lyrics list with soft top/bottom fade
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(vertical = 84.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(lyrics.lines) { idx, line ->
                        val isActive = !lyrics.isSynced || idx == activeIndex
                        val col by animateColorAsState(
                            if (isActive) Color.White else Color.White.copy(alpha = 0.36f),
                            tween(220), label = "lc"
                        )
                        Text(
                            text = line.text,
                            color = col,
                            fontSize = if (lyrics.isSynced && idx == activeIndex) 22.sp else 19.sp,
                            lineHeight = 28.sp,
                            fontWeight = if (lyrics.isSynced && idx == activeIndex) FontWeight.ExtraBold else FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(enabled = lyrics.isSynced && line.timeMs >= 0L) { onSeek(line.timeMs) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                Box(Modifier.fillMaxWidth().height(42.dp).align(Alignment.TopCenter).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent))))
                Box(Modifier.fillMaxWidth().height(42.dp).align(Alignment.BottomCenter).background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)))))
            }

            Spacer(Modifier.height(10.dp))

            // Mini-player bar at bottom
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .border(0.7.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(22.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(track.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onToggle) {
                    if (isPlaying) IconPause(Color.White, 22.dp) else IconPlay(Color.White, 22.dp)
                }
                IconButton(onClick = onNext) {
                    IconNext(Color.White, 22.dp)
                }
            }
        }
    }
}
