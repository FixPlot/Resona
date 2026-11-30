package com.aidj.app

import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private enum class TrackSort {
    TITLE, ARTIST, BPM, ENERGY, DURATION;
    fun label(s: Strings): String = when (this) {
        TITLE -> s.sortTitle
        ARTIST -> s.sortArtist
        BPM -> "BPM"
        ENERGY -> s.sortEnergy
        DURATION -> s.sortDuration
    }
}

@Composable
fun TrackThumb(track: Track, accent: Color, size: Dp = 44.dp) {
    val ctx = LocalContext.current
    var bmp by remember(track.id) { mutableStateOf(ArtworkLoader.getCachedThumb(track.id)) }
    LaunchedEffect(track.id) { if (bmp == null) bmp = ArtworkLoader.loadThumb(ctx, track) }
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.size(size).clip(shape).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Text(track.title.take(1).uppercase(), color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

private fun trackSubLine(tr: Track): String = buildString {
    append(tr.artist)
    append(" · "); append(fmtTime(tr.durationMs))
    if (tr.bpm > 0f) append(" · ${tr.bpm.toInt()} BPM")
    if (tr.key.isNotEmpty()) append(" · ${tr.key}")
}

@Composable
fun LibraryScreenContent(
    st: DjUiState,
    accent: Color,
    tab: Int,
    onTabChange: (Int) -> Unit,
    onJumpQueue: (Int) -> Unit,
    onRemoveQueue: (Int) -> Unit,
    onPlayTrack: (Track) -> Unit,
    onEnqueueNext: (Track) -> Unit,
    onVibe: () -> Unit,
    onRegenQueue: () -> Unit,
    onOpenPlayer: () -> Unit
) {
    val s = LocalStrings.current
    val th by ThemeStore.config.collectAsState()
    var sortBy by remember { mutableStateOf(TrackSort.TITLE) }
    var sortAsc by remember { mutableStateOf(true) }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0D14).copy(alpha = if (th.bottomGradStrength > 0 && th.bottomGradForLists) 0.44f else 0.72f))
            .statusBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp, bottom = 6.dp)
    ) {
        SegmentedChoice(
            listOf(0 to "${s.queueTab} (${st.queue.size})", 1 to "${s.allTracksTab} (${st.allTracks.size})"),
            tab, accent, onTabChange
        )
        Spacer(Modifier.height(10.dp))

        AnimatedContent(
            targetState = tab,
            transitionSpec = {
                val dir = if (targetState > initialState) 1 else -1
                (slideInHorizontally(tween(240, easing = FastOutSlowInEasing)) { dir * it / 8 } + fadeIn(tween(210))) togetherWith
                    (slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { -dir * it / 8 } + fadeOut(tween(140)))
            },
            modifier = Modifier.fillMaxWidth().weight(1f),
            label = "libTab"
        ) { curTab ->
            Column(Modifier.fillMaxSize()) {
                if (curTab == 0) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(s.currentMixWave, color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
                        Row {
                            TextButton(onClick = onRegenQueue) { Text(s.rebuildBtn, color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp) }
                            TextButton(onClick = { onVibe(); onOpenPlayer() }) { IconSparkle(accent, 14.dp); Spacer(Modifier.width(5.dp)); Text(s.vibeChip, color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                    if (st.activeMoodLabel.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(10.dp))
                                .background(accent.copy(alpha = 0.14f)).border(0.6.dp, accent.copy(alpha = 0.40f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                IconSparkle(accent, 14.dp)
                                Text(st.activeMoodLabel, color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Box(Modifier.size(26.dp).clip(CircleShape).clickable { DjEngine.clearActiveMood() }, contentAlignment = Alignment.Center) {
                                IconClose(Color.White.copy(alpha = 0.8f), 13.dp)
                            }
                        }
                    }
                    val start = (st.queueIndex - 2).coerceAtLeast(0)
                    val slice = if (st.queue.isNotEmpty()) st.queue.subList(start, st.queue.size) else emptyList()
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        itemsIndexed(slice, key = { offset, tr -> "${start + offset}_${tr.id}" }) { offset, tr ->
                            val realIdx = start + offset
                            val isCur = realIdx == st.queueIndex
                            Row(
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    .background(if (isCur) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.04f))
                                    .clickable { if (isCur) onOpenPlayer() else onJumpQueue(realIdx) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TrackThumb(tr, accent, 42.dp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(tr.title, color = if (isCur) accent else Color.White, fontSize = 14.sp, fontWeight = if (isCur) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text((if (tr.isRadio) "RADIO · " else "") + (if (isCur) "${s.playingBadge} · ${trackSubLine(tr)}" else trackSubLine(tr)), color = Color.White.copy(alpha = 0.58f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (realIdx > st.queueIndex) {
                                    Box(Modifier.size(32.dp).clip(CircleShape).clickable { onRemoveQueue(realIdx) }, contentAlignment = Alignment.Center) {
                                        IconClose(Color.White.copy(alpha = 0.55f), 14.dp)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val sortedTracks = remember(st.allTracks, sortBy, sortAsc) {
                        val base = when (sortBy) {
                            TrackSort.TITLE -> st.allTracks.sortedBy { it.title.lowercase() }
                            TrackSort.ARTIST -> st.allTracks.sortedWith(compareBy({ it.artist.lowercase() }, { it.title.lowercase() }))
                            TrackSort.BPM -> if (sortAsc) st.allTracks.sortedWith(compareBy<Track> { it.bpm <= 0f }.thenBy { it.bpm }) else st.allTracks.sortedByDescending { it.bpm }
                            TrackSort.ENERGY -> st.allTracks.sortedBy { it.energy }
                            TrackSort.DURATION -> st.allTracks.sortedBy { it.durationMs }
                        }
                        if (sortBy == TrackSort.BPM || sortAsc) base else base.reversed()
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                        items(TrackSort.entries) { opt ->
                            val sel = sortBy == opt
                            Box(
                                modifier = Modifier.clip(RoundedCornerShape(50))
                                    .background(if (sel) accent else Color.White.copy(alpha = 0.09f))
                                    .clickable { if (sortBy == opt) sortAsc = !sortAsc else { sortBy = opt; sortAsc = opt != TrackSort.BPM && opt != TrackSort.ENERGY } }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                val arrow = if (sel) (if (sortAsc) " ↑" else " ↓") else ""
                                Text("${opt.label(s)}$arrow", color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.84f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(sortedTracks, key = { it.id }, contentType = { "track" }) { tr ->
                            val isCur = st.current?.id == tr.id
                            TrackListRow(
                                tr, isCur, accent,
                                onPlay = { if (isCur) onOpenPlayer() else onPlayTrack(tr) },
                                onAddNext = { onEnqueueNext(tr) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackListRow(tr: Track, isCur: Boolean, accent: Color, onPlay: () -> Unit, onAddNext: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(if (isCur) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.04f))
            .clickable { onPlay() }.padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TrackThumb(tr, accent, 44.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(end = 6.dp)) {
            Text(tr.title, color = if (isCur) accent else Color.White, fontSize = 14.sp, fontWeight = if (isCur) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(trackSubLine(tr), color = Color.White.copy(alpha = 0.58f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(
            modifier = Modifier.size(34.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f))
                .border(0.6.dp, Color.White.copy(alpha = 0.14f), CircleShape).clickable { onAddNext() },
            contentAlignment = Alignment.Center
        ) { IconPlus(Color.White.copy(alpha = 0.9f), 16.dp) }
    }
}

@Composable
fun SearchScreenContent(
    allTracks: List<Track>,
    currentId: Long?,
    accent: Color,
    onPlayTrack: (Track) -> Unit,
    onEnqueueNext: (Track) -> Unit,
    onOpenPlayer: () -> Unit
) {
    val s = LocalStrings.current
    val th by ThemeStore.config.collectAsState()
    var query by remember { mutableStateOf("") }
    val focusReq = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(140); runCatching { focusReq.requestFocus() } }

    val results = remember(query, allTracks) {
        val q = query.trim()
        if (q.isEmpty()) allTracks.take(80)
        else allTracks.filter { t ->
            t.title.contains(q, ignoreCase = true) || t.artist.contains(q, ignoreCase = true) ||
                t.album.contains(q, ignoreCase = true) || t.fileName.contains(q, ignoreCase = true) ||
                (t.key.isNotEmpty() && t.key.contains(q, ignoreCase = true)) ||
                (t.bpm > 0f && t.bpm.toInt().toString().contains(q))
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0D14).copy(alpha = if (th.bottomGradStrength > 0 && th.bottomGradForLists) 0.46f else 0.74f))
            .statusBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp, bottom = 6.dp)
    ) {
        OutlinedTextField(
            value = query, onValueChange = { query = it },
            placeholder = { Text(s.searchPlaceholder, color = Color.White.copy(alpha = 0.45f), fontSize = 14.sp) },
            singleLine = true, shape = RoundedCornerShape(14.dp),
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { IconClose(Color.White.copy(alpha = 0.7f), 16.dp) }
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent,
                focusedContainerColor = Color.White.copy(alpha = 0.07f), unfocusedContainerColor = Color.White.copy(alpha = 0.05f)
            ),
            modifier = Modifier.fillMaxWidth().focusRequester(focusReq)
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (query.isBlank()) String.format(s.quickPickTotal, allTracks.size) else String.format(s.foundCount, results.size),
            color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f).imePadding(),
            contentPadding = PaddingValues(bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(results, key = { it.id }, contentType = { "track" }) { tr ->
                val isCur = tr.id == currentId
                TrackListRow(
                    tr, isCur, accent,
                    onPlay = { if (isCur) onOpenPlayer() else onPlayTrack(tr) },
                    onAddNext = { onEnqueueNext(tr) }
                )
            }
        }
    }
}
