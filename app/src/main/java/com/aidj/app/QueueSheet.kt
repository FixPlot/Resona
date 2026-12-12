package com.aidj.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueModalSheet(
    st: DjUiState,
    conn: PhoneConnectUiState = PhoneConnectManager.state.value,
    jam: JamUiState = JamManager.state.value,
    accent: Color,
    onJumpQueue: (Int) -> Unit,
    onMoveQueue: (Int, Int) -> Unit,
    onRemoveQueue: (Int) -> Unit,
    onRegenQueue: () -> Unit,
    onVibe: () -> Unit,
    onDismiss: () -> Unit
) {
    val s = LocalStrings.current
    val en = s.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val isPc = !jam.isActive && conn.controlPcMode && conn.pcConnected
    val isJamGuest = jam.isGuest

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF11141D),
        contentColor = Color.White
    ) {
        BindWindowVolumeKeys(accent = accent)
        if (isPc) {
            val pc = conn.pcState
            val curIdx = pc.queue.indexOfFirst { it.isCurrent }.coerceAtLeast(0)
            Column(
                Modifier.fillMaxWidth().fillMaxHeight(0.82f).navigationBarsPadding()
                    .padding(horizontal = 18.dp).padding(bottom = 16.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(if (en) "PC Queue · ${pc.deviceName}" else "Очередь ПК · ${pc.deviceName}", fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${(curIdx + 1).coerceAtMost(pc.queue.size.coerceAtLeast(1))} / ${pc.queue.size}",
                            color = Color.White.copy(alpha = 0.56f), fontSize = 11.5.sp
                        )
                    }
                    TextButton(onClick = { Haptics.snap(ctx, view); onVibe(); onDismiss() }) {
                        IconSparkle(accent, 14.dp)
                        Spacer(Modifier.width(4.dp))
                        Text(s.vibeChip, color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(if (en) "NOW PLAYING ON PC" else "СЕЙЧАС НА ПК", color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                Spacer(Modifier.height(4.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(accent.copy(alpha = 0.16f))
                        .border(0.7.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .clickable { onDismiss() }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                        val art = pc.art
                        if (art != null) Image(art, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else IconLaptop(accent, 20.dp)
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(pc.title.ifBlank { "Resona Desktop" }, color = accent, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            buildString {
                                append(pc.artist.ifBlank { pc.deviceName })
                                if (pc.bpm > 0f) append(" · ${pc.bpm.toInt()} BPM")
                            },
                            color = Color.White.copy(alpha = 0.68f), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    if (en) "QUEUE (${pc.queue.size})" else "ОЧЕРЕДЬ (${pc.queue.size})",
                    color = Color.White.copy(alpha = 0.50f), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp
                )
                Spacer(Modifier.height(6.dp))

                LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(pc.queue, key = { "${it.index}_${it.title}_${it.artist}" }) { q ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(if (q.isCurrent) accent.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.045f))
                                .clickable {
                                    Haptics.tick(ctx, view)
                                    PlaybackRouter.jumpQueue(q.index)
                                    onDismiss()
                                }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(q.title, color = if (q.isCurrent) accent else Color.White, fontSize = 13.5.sp, fontWeight = if (q.isCurrent) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(q.artist, color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (q.isCurrent) IconCheck(accent, 15.dp)
                        }
                    }
                }
            }
            return@ModalBottomSheet
        }

        val upcomingStart = (st.queueIndex + 1).coerceAtMost(st.queue.size)
        val upcoming = if (upcomingStart < st.queue.size) st.queue.subList(upcomingStart, st.queue.size) else emptyList()

        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.82f).navigationBarsPadding()
                .padding(horizontal = 18.dp).padding(bottom = 16.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (isJamGuest) (if (en) "Jam Queue · ${jam.hostName}" else "Очередь Jam · ${jam.hostName}")
                        else (if (en) "Play Queue" else "Очередь воспроизведения"),
                        fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    val badge = if (isJamGuest) "" else st.activeMoodLabel.ifEmpty { st.activeContextLabel }
                    val qTot = if (isJamGuest) jam.queueTotal.coerceAtLeast(st.queue.size).coerceAtLeast(1) else st.queue.size
                    val qPos = if (isJamGuest && jam.queueTotal > 0) (jam.globalQueueIndex + 1).coerceIn(1, qTot) else (st.queueIndex + 1).coerceAtMost(st.queue.size.coerceAtLeast(1))
                    Text(
                        "$qPos / $qTot" + if (badge.isNotEmpty()) " · $badge" else "",
                        color = Color.White.copy(alpha = 0.56f), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!isJamGuest) {
                        TextButton(onClick = { Haptics.tick(ctx, view); onRegenQueue() }) {
                            Text(s.rebuildBtn, color = Color.White.copy(alpha = 0.82f), fontSize = 12.sp)
                        }
                    }
                    if (!isJamGuest || jam.canControlPlayback) {
                        TextButton(onClick = { Haptics.snap(ctx, view); onVibe(); onDismiss() }) {
                            IconSparkle(accent, 14.dp)
                            Spacer(Modifier.width(4.dp))
                            Text(s.vibeChip, color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            if (!isJamGuest && st.activeMoodLabel.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.14f))
                        .border(0.6.dp, accent.copy(alpha = 0.40f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(st.activeMoodLabel, color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Box(Modifier.size(24.dp).clip(CircleShape).clickable { DjEngine.clearActiveMood() }, contentAlignment = Alignment.Center) {
                        IconClose(Color.White.copy(alpha = 0.8f), 12.dp)
                    }
                }
            } else if (!isJamGuest && st.activeContextLabel.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.12f))
                        .border(0.6.dp, accent.copy(alpha = 0.36f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "${st.activeContextLabel} · ${st.activeContextCount}",
                        color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                    )
                    Box(Modifier.size(24.dp).clip(CircleShape).clickable {
                        Haptics.tick(ctx, view)
                        DjEngine.clearActiveContext()
                        AppToast.show(if (en) "Playing from all tracks" else "Очередь: все треки")
                    }, contentAlignment = Alignment.Center) {
                        IconClose(Color.White.copy(alpha = 0.8f), 12.dp)
                    }
                }
            }

            st.current?.let { cur ->
                Spacer(Modifier.height(10.dp))
                Text(if (en) "NOW PLAYING" else "СЕЙЧАС В ЭФИРЕ", color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                Spacer(Modifier.height(4.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(accent.copy(alpha = 0.16f))
                        .border(0.7.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .clickable { onDismiss() }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TrackThumb(cur, accent, 42.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(cur.title, color = accent, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(cur.artist + if (cur.bpm > 0f) " · ${cur.bpm.toInt()} BPM" else "", color = Color.White.copy(alpha = 0.68f), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Text(
                if (en) "UP NEXT (${upcoming.size})" else "ДАЛЕЕ (${upcoming.size})",
                color = Color.White.copy(alpha = 0.50f), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp
            )
            Spacer(Modifier.height(6.dp))

            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(upcoming, key = { off, tr -> "${upcomingStart + off}_${tr.id}" }) { off, tr ->
                    val realIdx = upcomingStart + off
                    val canUp = off > 0
                    val canDown = off < upcoming.lastIndex
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.045f))
                            .clickable { Haptics.tick(ctx, view); onJumpQueue(realIdx); onDismiss() }
                            .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TrackThumb(tr, accent, 40.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f).padding(end = 4.dp)) {
                            Text(tr.title, color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                (if (tr.isRemoteJam) "JAM · " else if (tr.isRadio) "RADIO · " else "") + tr.artist + if (tr.bpm > 0f) " · ${tr.bpm.toInt()} BPM" else "",
                                color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!isJamGuest) {
                            Box(
                                Modifier.size(30.dp).clip(CircleShape).clickable(enabled = canUp) {
                                    Haptics.tick(ctx, view); onMoveQueue(realIdx, realIdx - 1)
                                },
                                contentAlignment = Alignment.Center
                            ) { IconArrowUp(Color.White.copy(alpha = if (canUp) 0.72f else 0.18f), 14.dp) }
                            Box(
                                Modifier.size(30.dp).clip(CircleShape).clickable(enabled = canDown) {
                                    Haptics.tick(ctx, view); onMoveQueue(realIdx, realIdx + 1)
                                },
                                contentAlignment = Alignment.Center
                            ) { IconArrowDown(Color.White.copy(alpha = if (canDown) 0.72f else 0.18f), 14.dp) }
                            Box(
                                Modifier.size(30.dp).clip(CircleShape).clickable {
                                    Haptics.tick(ctx, view); onRemoveQueue(realIdx)
                                },
                                contentAlignment = Alignment.Center
                            ) { IconClose(Color.White.copy(alpha = 0.52f), 13.dp) }
                        }
                    }
                }
            }
        }
    }
}
