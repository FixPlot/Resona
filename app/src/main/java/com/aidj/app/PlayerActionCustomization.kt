package com.aidj.app

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlayerActionRow(
    actions: List<PlayerActionSlot>, st: DjUiState, unified: UnifiedPlayerState,
    lyrics: TrackLyrics?, favIds: Set<Long>, radioCfg: RadioConfig, radioLikedKeys: Set<String>,
    eqActive: Boolean, pcConnected: Boolean, accent: Color,
    btnSize: Dp = 44.dp, iconSize: Dp = 21.dp, showInlineLyrics: Boolean = false, enableTourTargets: Boolean = false,
    onVibe: () -> Unit, onOpenDjRequest: () -> Unit, onOpenAddToPlaylist: (Track) -> Unit,
    onOpenQueue: () -> Unit, onOpenSleepTimer: () -> Unit, onMix: () -> Unit,
    onOpenDeskMode: () -> Unit, onOpenLyrics: () -> Unit, onOpenEqualizer: () -> Unit,
    onOpenOutputSheet: () -> Unit, onOpenPcSettings: () -> Unit, modifier: Modifier = Modifier
) {
    val s = LocalStrings.current; val ctx = LocalContext.current; val view = LocalView.current
    var showOrderMenu by remember { mutableStateOf(false) }
    val effectiveActions = remember(actions) { actions.distinct().take(5).let { if (it.size >= 3) it else DEFAULT_PLAYER_ACTIONS } }

    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        effectiveActions.forEach { slot ->
            when (slot) {
                PlayerActionSlot.VIBE -> {
                    val moodActive = unified.activeMoodLabel.isNotEmpty() || (!unified.isPcRemote && radioCfg.mode != RadioMode.OFF)
                    Box(
                        Modifier.size(btnSize).then(if (enableTourTargets) Modifier.tourTarget("vibe") else Modifier).clip(CircleShape)
                            .then(if (moodActive) Modifier.background(accent.copy(alpha = 0.18f)).border(0.8.dp, accent.copy(alpha = 0.52f), CircleShape) else Modifier)
                            .combinedClickable(onClick = onVibe, onLongClick = { if (!unified.isPcRemote) { Haptics.snap(ctx, view); onOpenDjRequest() } }),
                        contentAlignment = Alignment.Center
                    ) { IconSparkle(accent, iconSize + 1.dp) }
                }
                PlayerActionSlot.FAVORITE -> {
                    val likeTarget = unified.matchedLocalTrack
                    val isFavNow = when {
                        likeTarget == null -> false
                        likeTarget.isRadio -> RadioStore.normKey(likeTarget.artist, likeTarget.title) in radioLikedKeys
                        else -> likeTarget.id in favIds
                    }
                    val heartScale by animateFloatAsState(if (isFavNow) 1.12f else 1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), label = "favScale")
                    Box(
                        Modifier.size(btnSize).then(if (enableTourTargets) Modifier.tourTarget("fav") else Modifier).clip(CircleShape)
                            .combinedClickable(
                                enabled = likeTarget != null,
                                onClick = {
                                    val tr = likeTarget ?: return@combinedClickable; Haptics.snap(ctx, view)
                                    when {
                                        tr.isRemoteJam -> JamManager.saveRemoteTrackToDevice(ctx, tr)
                                        tr.isRadio -> RadioEngine.likeTrack(ctx, tr)
                                        else -> {
                                            val added = FavoritesStore.toggle(tr.id)
                                            AppToast.show(if (added) (if (s.isEn) "Added to Favorites" else "Добавлено в избранное") else (if (s.isEn) "Removed from Favorites" else "Убрано из избранного"))
                                        }
                                    }
                                },
                                onLongClick = { val tr = likeTarget ?: return@combinedClickable; if (!tr.isRadio && !tr.isRemoteJam) { Haptics.snap(ctx, view); onOpenAddToPlaylist(tr) } }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(Modifier.graphicsLayer { scaleX = heartScale; scaleY = heartScale }) {
                            IconHeart(when { likeTarget == null -> Color.White.copy(alpha = 0.28f); isFavNow -> Color(0xFFF43F5E); else -> Color.White.copy(alpha = 0.68f) }, filled = isFavNow, size = iconSize)
                        }
                    }
                }
                PlayerActionSlot.QUEUE -> {
                    Box(Modifier.then(if (enableTourTargets) Modifier.tourTarget("queue") else Modifier).clip(RoundedCornerShape(50)).clickable { onOpenQueue() }.padding(horizontal = 10.dp, vertical = 4.dp)) {
                        val cntText = when {
                            unified.isPcRemote -> "${(unified.pcQueueIndex + 1).coerceAtMost(unified.pcQueue.size.coerceAtLeast(1))} / ${unified.pcQueue.size.coerceAtLeast(1)}"
                            unified.isJamGuest -> {
                                val tot = unified.jamQueueTotal.coerceAtLeast(st.queue.size).coerceAtLeast(1)
                                val idx = if (unified.jamQueueTotal > 0) unified.jamQueueIndex else st.queueIndex
                                "${(idx + 1).coerceIn(1, tot)} / $tot"
                            }
                            else -> {
                                val ctxCnt = st.activeContextCount
                                if (ctxCnt > 0) "${(st.queueIndex % ctxCnt) + 1} / $ctxCnt" else "${st.queueIndex + 1} / ${st.tracksCount}"
                            }
                        }
                        Text(cntText, color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                PlayerActionSlot.SLEEP -> SleepTimerActionButton(
                    accent = accent, btnSize = btnSize, iconSize = iconSize,
                    modifier = if (enableTourTargets) Modifier.tourTarget("sleep") else Modifier,
                    onOpenSleepTimer = {
                        if (unified.isPcRemote) AppToast.show(if (s.isEn) "Sleep timer works on phone" else "Таймер сна работает на телефоне")
                        else onOpenSleepTimer()
                    }
                )
                PlayerActionSlot.SHUFFLE -> Box {
                    Box(
                        Modifier.size(btnSize).then(if (enableTourTargets) Modifier.tourTarget("shuffle") else Modifier).clip(CircleShape).combinedClickable(
                            onClick = {
                                Haptics.tick(ctx, view)
                                if (unified.isPcRemote) PlaybackRouter.toggleAutoMix(s.isEn)
                                else {
                                    val lbl = when (DjEngine.cycleOrderMode()) {
                                        DjOrderMode.SEQUENTIAL -> if (s.isEn) "Play in order" else "По порядку"
                                        DjOrderMode.SHUFFLE -> if (s.isEn) "Standard Shuffle" else "Обычный шафл"
                                        DjOrderMode.SMART_SHUFFLE -> if (s.isEn) "Smart Shuffle" else "Умный шафл"
                                    }
                                    AppToast.show(lbl)
                                }
                            },
                            onLongClick = { if (!unified.isPcRemote) { Haptics.snap(ctx, view); showOrderMenu = true } }
                        ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (unified.isPcRemote) IconCrossfade(if (unified.autoMix || unified.isMixing) accent else Color.White.copy(alpha = 0.50f), iconSize)
                        else {
                            when (st.orderMode) {
                                DjOrderMode.SEQUENTIAL -> IconShuffle(Color.White.copy(alpha = 0.42f), iconSize)
                                DjOrderMode.SHUFFLE -> IconShuffle(accent, iconSize)
                                DjOrderMode.SMART_SHUFFLE -> IconSmartShuffle(accent, iconSize + 1.dp)
                            }
                            if (st.repeatMode == DjRepeatMode.ONE) Box(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(7.dp).clip(CircleShape).background(accent))
                        }
                    }
                    OrderOptionsDropdownMenu(showOrderMenu, st, accent, { showOrderMenu = false }, onMix, onOpenDeskMode)
                }
                PlayerActionSlot.LYRICS -> {
                    val hasLyr = !unified.isPcRemote && lyrics?.hasLyrics == true
                    Box(
                        Modifier.size(btnSize).clip(CircleShape)
                            .then(if (showInlineLyrics) Modifier.background(accent.copy(alpha = 0.22f)).border(0.8.dp, accent.copy(alpha = 0.55f), CircleShape) else Modifier)
                            .clickable {
                                Haptics.tick(ctx, view)
                                if (unified.isPcRemote) AppToast.show(if (s.isEn) "Lyrics are available on phone playback" else "Тексты доступны при игре на телефоне")
                                else onOpenLyrics()
                            },
                        contentAlignment = Alignment.Center
                    ) { IconLyrics(when { unified.isPcRemote -> Color.White.copy(alpha = 0.30f); showInlineLyrics || hasLyr -> accent; else -> Color.White.copy(alpha = 0.72f) }, iconSize - 1.dp) }
                }
                PlayerActionSlot.EQUALIZER -> Box(
                    Modifier.size(btnSize).clip(CircleShape)
                        .then(if (eqActive) Modifier.background(accent.copy(alpha = 0.16f)).border(0.7.dp, accent.copy(alpha = 0.46f), CircleShape) else Modifier)
                        .clickable { Haptics.tick(ctx, view); onOpenEqualizer() },
                    contentAlignment = Alignment.Center
                ) { IconEqBars(if (eqActive) accent else Color.White.copy(alpha = 0.72f), iconSize) }
                PlayerActionSlot.DESK_MODE -> Box(
                    Modifier.size(btnSize).clip(CircleShape).clickable { Haptics.snap(ctx, view); onOpenDeskMode() },
                    contentAlignment = Alignment.Center
                ) { IconDeskMode(Color.White.copy(alpha = 0.76f), iconSize) }
                PlayerActionSlot.PC_CONNECT -> Box(
                    Modifier.size(btnSize).clip(CircleShape)
                        .then(if (unified.isPcRemote) Modifier.background(accent.copy(alpha = 0.18f)).border(0.8.dp, accent.copy(alpha = 0.52f), CircleShape) else Modifier)
                        .combinedClickable(onClick = { Haptics.tick(ctx, view); onOpenOutputSheet() }, onLongClick = { Haptics.snap(ctx, view); onOpenPcSettings() }),
                    contentAlignment = Alignment.Center
                ) {
                    IconLaptop(if (unified.isPcRemote || pcConnected) accent else Color.White.copy(alpha = 0.72f), iconSize)
                    if (pcConnected && !unified.isPcRemote) Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(6.dp).clip(CircleShape).background(Color(0xFF34D399)))
                }
            }
        }
    }
}

@Composable
private fun ActionSlotPreviewIcon(slot: PlayerActionSlot, tint: Color, accent: Color) {
    when (slot) {
        PlayerActionSlot.VIBE -> IconSparkle(accent, 17.dp)
        PlayerActionSlot.FAVORITE -> IconHeart(tint, filled = false, size = 16.dp)
        PlayerActionSlot.QUEUE -> Text("1/9", color = tint, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
        PlayerActionSlot.SLEEP -> IconClock(tint, 16.dp)
        PlayerActionSlot.SHUFFLE -> IconSmartShuffle(tint, 17.dp)
        PlayerActionSlot.LYRICS -> IconLyrics(tint, 16.dp)
        PlayerActionSlot.EQUALIZER -> IconEqBars(tint, 16.dp)
        PlayerActionSlot.DESK_MODE -> IconDeskMode(tint, 16.dp)
        PlayerActionSlot.PC_CONNECT -> IconLaptop(tint, 16.dp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerActionsCustomizerCard(theme: ThemeConfig, accent: Color) {
    val en = LocalStrings.current.isEn; val ctx = LocalContext.current; val view = LocalView.current
    val cur = theme.playerActions.ifEmpty { DEFAULT_PLAYER_ACTIONS }
    var selectedSlot by remember { mutableStateOf<PlayerActionSlot?>(null) }
    LaunchedEffect(cur) { if (selectedSlot != null && selectedSlot !in cur) selectedSlot = null }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.045f))
            .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text((if (en) "Player Action Bar" else "Панель кнопок плеера").uppercase(), color = Color.White.copy(alpha = 0.46f), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.9.sp)
                Text(if (en) "Choose 3–5 quick actions · tap preview to reorder" else "Выбери 3–5 кнопок · нажми на превью, чтобы двигать", color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp)
            }
            if (cur != DEFAULT_PLAYER_ACTIONS) {
                Text(
                    if (en) "Reset" else "Сброс", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                        Haptics.tick(ctx, view); selectedSlot = null
                        ThemeStore.update { it.copy(playerActions = DEFAULT_PLAYER_ACTIONS) }
                    }.padding(horizontal = 6.dp, vertical = 3.dp)
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.28f))
                .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp)).padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
        ) {
            cur.forEach { slot ->
                val isSel = selectedSlot == slot
                Box(
                    Modifier.size(38.dp).clip(CircleShape)
                        .background(if (isSel) accent.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.06f))
                        .border(if (isSel) 1.dp else 0.5.dp, if (isSel) accent else Color.White.copy(alpha = 0.10f), CircleShape)
                        .clickable { Haptics.tick(ctx, view); selectedSlot = if (isSel) null else slot },
                    contentAlignment = Alignment.Center
                ) { ActionSlotPreviewIcon(slot, if (isSel) accent else Color.White.copy(alpha = 0.88f), accent) }
            }
        }
        selectedSlot?.let { sel ->
            val idx = cur.indexOf(sel)
            if (idx >= 0) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.10f))
                        .border(0.6.dp, accent.copy(alpha = 0.32f), RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("${idx + 1}. ${if (en) sel.en else sel.ru}", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            Modifier.size(30.dp).clip(CircleShape).background(Color.White.copy(alpha = if (idx > 0) 0.12f else 0.04f))
                                .clickable(enabled = idx > 0) {
                                    Haptics.tick(ctx, view); val m = cur.toMutableList()
                                    m[idx] = m[idx - 1].also { m[idx - 1] = m[idx] }
                                    ThemeStore.update { it.copy(playerActions = m) }
                                }, contentAlignment = Alignment.Center
                        ) { Text("←", color = Color.White.copy(alpha = if (idx > 0) 0.92f else 0.28f), fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                        Box(
                            Modifier.size(30.dp).clip(CircleShape).background(Color.White.copy(alpha = if (idx < cur.lastIndex) 0.12f else 0.04f))
                                .clickable(enabled = idx < cur.lastIndex) {
                                    Haptics.tick(ctx, view); val m = cur.toMutableList()
                                    m[idx] = m[idx + 1].also { m[idx + 1] = m[idx] }
                                    ThemeStore.update { it.copy(playerActions = m) }
                                }, contentAlignment = Alignment.Center
                        ) { Text("→", color = Color.White.copy(alpha = if (idx < cur.lastIndex) 0.92f else 0.28f), fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                    }
                }
            }
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            PlayerActionSlot.entries.forEach { slot ->
                val activeIdx = cur.indexOf(slot); val active = activeIdx >= 0
                Row(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(if (active) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.06f))
                        .border(0.7.dp, if (active) accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.12f), RoundedCornerShape(50))
                        .clickable {
                            Haptics.tick(ctx, view)
                            if (active) {
                                if (cur.size <= 3) AppToast.show(if (en) "Minimum 3 buttons required" else "Минимум 3 кнопки")
                                else { if (selectedSlot == slot) selectedSlot = null; ThemeStore.update { it.copy(playerActions = cur.filterNot { a -> a == slot }) } }
                            } else {
                                if (cur.size >= 5) AppToast.show(if (en) "Maximum 5 buttons — remove one first" else "Максимум 5 кнопок — сначала убери лишнюю")
                                else ThemeStore.update { it.copy(playerActions = cur + slot) }
                            }
                        }.padding(horizontal = 11.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (active) Text("${activeIdx + 1}", color = accent, fontSize = 10.5.sp, fontWeight = FontWeight.ExtraBold)
                    Text(if (en) slot.en else slot.ru, color = if (active) Color.White else Color.White.copy(alpha = 0.68f), fontSize = 11.5.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}
