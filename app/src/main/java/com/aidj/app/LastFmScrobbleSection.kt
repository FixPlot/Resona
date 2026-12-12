package com.aidj.app

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LastFmScrobbleSection(accent: Color) {
    val lfm by LastFmStore.state.collectAsState()
    val en = LocalStrings.current.isEn
    var tokInput by remember(lfm.sessionKey) { mutableStateOf(lfm.sessionKey) }
    var showTok by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.045f))
            .border(0.7.dp, if (lfm.isScrobbleAuthorized && lfm.scrobbleEnabled) accent.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        if (lfm.isScrobbleAuthorized) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(if (en) "Native Scrobbling" else "Нативный скробблинг", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(if (en) "Playing Now & scrobbles at 50% / 4 min" else "Playing Now и запись на 50% / 4 мин", color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp)
                }
                Switch(checked = lfm.scrobbleEnabled, onCheckedChange = { LastFmStore.setScrobbleEnabled(it) }, colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF0A0B0F)))
            }
            if (lfm.lastScrobbled.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    IconCheck(accent, 13.dp)
                    Text((if (en) "Scrobbled: " else "Записано: ") + lfm.lastScrobbled, color = accent, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (lfm.pendingScrobblesCount > 0) {
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (en) "Offline queue: ${lfm.pendingScrobblesCount}" else "Офлайн-очередь: ${lfm.pendingScrobblesCount}", color = Color.White.copy(alpha = 0.72f), fontSize = 11.sp)
                    Text(if (en) "Send now →" else "Отправить →", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { LastFmStore.flushPendingScrobbles() })
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (en) "Disable ListenBrainz for Resona in Pano to avoid dupes" else "Отключи ListenBrainz для Resona в Pano, чтобы без дублей", color = Color.White.copy(alpha = 0.46f), fontSize = 10.sp, modifier = Modifier.weight(1f).padding(end = 8.dp))
                Text(if (en) "Reset" else "Сброс", color = Color.White.copy(alpha = 0.58f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable { LastFmStore.clearScrobbleSession() })
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (en) "Enable Scrobbling" else "Включить скробблинг", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(if (showTok) (if (en) "Hide" else "Скрыть") else (if (en) "Show" else "Показать"), color = Color.White.copy(alpha = 0.65f), fontSize = 11.sp, modifier = Modifier.clickable { showTok = !showTok })
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = tokInput, onValueChange = { tokInput = it }, label = { Text("ListenBrainz User Token", fontSize = 12.sp) },
                singleLine = true, visualTransformation = if (showTok) VisualTransformation.None else PasswordVisualTransformation(),
                shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.18f), focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent)
            )
            lfm.authError?.let { Spacer(Modifier.height(4.dp)); Text(it, color = Color(0xFFF87171), fontSize = 11.sp) }
            Spacer(Modifier.height(8.dp))
            Button(onClick = { LastFmStore.saveToken(tokInput) }, enabled = !lfm.isAuthBusy, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = accent)) {
                Text(if (en) "Save token" else "Сохранить токен", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }
    }
}

@Composable
internal fun ListenBrainzSettingsTab(accent: Color) {
    val lfm by LastFmStore.state.collectAsState()
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var userInput by remember(lfm.username) { mutableStateOf(lfm.username) }
    var tokenInput by remember(lfm.sessionKey) { mutableStateOf(lfm.sessionKey) }
    var showToken by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var activePage by remember { mutableIntStateOf(0) }
    LaunchedEffect(lfm.profile?.syncedAtMs) { if (lfm.profile != null) editing = false }

    if (lfm.profile != null && !editing) {
        val prof = lfm.profile!!
        val nf = remember { NumberFormat.getIntegerInstance(Locale.US) }
        val syncStr = remember(prof.syncedAtMs) { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(prof.syncedAtMs)) }
        val chevRot by animateFloatAsState(if (menuOpen) 180f else 0f, tween(220), label = "lbCh")

        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.05f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(16.dp))
                    .clickable { Haptics.tick(ctx, view); menuOpen = !menuOpen }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)
            ) {
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(13.dp)).background(accent.copy(alpha = 0.18f)).border(0.8.dp, accent.copy(alpha = 0.40f), RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                    Text(prof.username.take(1).uppercase(), color = accent, fontSize = 20.sp, fontWeight = FontWeight.Black)
                }
                Column(Modifier.weight(1f)) {
                    Text(prof.username, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${nf.format(prof.totalScrobbles)} ${if (en) "scrobbles" else "скробблов"} · $syncStr", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box(Modifier.size(32.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable(enabled = !lfm.isSyncing) {
                    Haptics.tick(ctx, view); LastFmStore.sync(lfm.username, lfm.sessionKey)
                }, contentAlignment = Alignment.Center) {
                    if (lfm.isSyncing) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.8.dp, color = accent)
                    else IconRefresh(Color.White.copy(alpha = 0.85f), 15.dp)
                }
                Box(Modifier.size(28.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) {
                    Box(Modifier.graphicsLayer { rotationZ = chevRot }) { IconChevronDown(Color.White.copy(alpha = 0.85f), 14.dp) }
                }
            }

            AnimatedVisibility(visible = menuOpen) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { menuOpen = false; editing = true }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) { Text(if (en) "Token" else "Токен", color = Color.White, fontSize = 12.sp) }
                    OutlinedButton(onClick = { menuOpen = false; runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://listenbrainz.org/user/${prof.username}"))) } }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) { Text(if (en) "Profile" else "Профиль", color = Color.White, fontSize = 12.sp) }
                    OutlinedButton(onClick = { menuOpen = false; LastFmStore.disconnect(); userInput = ""; tokenInput = "" }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) { Text(if (en) "Logout" else "Выйти", color = Color(0xFFF87171), fontSize = 12.sp) }
                }
            }

            lfm.error?.let { Text(it, color = Color(0xFFF87171), fontSize = 12.sp) }

            SegmentedChoice(
                options = listOf(0 to (if (en) "Scrobbles" else "Скробблы"), 1 to (if (en) "Charts & Stats" else "Статистика")),
                selected = activePage, accent = accent
            ) { p -> Haptics.tick(ctx, view); activePage = p }

            AnimatedContent(
                targetState = activePage,
                transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(130)) },
                label = "lbPage"
            ) { page ->
                if (page == 0) LbScrobblesPage(lfm, prof, accent)
                else LbStatsPage(lfm, prof, accent)
            }
        }
    } else {
        val fc = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.2f), focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent)
        Column(Modifier.fillMaxWidth()) {
            Text(if (en) "Free open scrobbler by MusicBrainz. Paste your User Token from listenbrainz.org/settings — username is detected automatically." else "Бесплатный скробблер от MusicBrainz. Вставь User Token с listenbrainz.org/settings — ник подтянется сам и сразу заработает скробблинг.", color = Color.White.copy(alpha = 0.72f), fontSize = 12.sp, lineHeight = 17.sp)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(value = tokenInput, onValueChange = { tokenInput = it }, label = { Text("ListenBrainz User Token", fontSize = 12.sp) }, singleLine = true, visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(), trailingIcon = { Text(if (showToken) (if (en) "Hide" else "Скр.") else (if (en) "Show" else "Пок."), color = accent, fontSize = 11.sp, modifier = Modifier.clickable { showToken = !showToken }.padding(horizontal = 8.dp)) }, shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            Text(if (en) "Open listenbrainz.org/settings →" else "Открыть listenbrainz.org/settings →", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://listenbrainz.org/settings/"))) } }.padding(vertical = 4.dp))
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(value = userInput, onValueChange = { userInput = it }, label = { Text(if (en) "Username (optional with token)" else "Ник (необязательно с токеном)", fontSize = 12.sp) }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = fc, modifier = Modifier.fillMaxWidth())
            lfm.error?.let { Spacer(Modifier.height(6.dp)); Text(it, color = Color(0xFFF87171), fontSize = 12.sp) }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { LastFmStore.sync(userInput, tokenInput) }, enabled = !lfm.isSyncing, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = accent)) {
                    if (lfm.isSyncing) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF0A0B0F)); Spacer(Modifier.width(8.dp)) }
                    Text(if (lfm.isSyncing) (if (en) "Connecting..." else "Подключаю...") else (if (en) "Connect" else "Подключить"), color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold)
                }
                if (lfm.profile != null) OutlinedButton(onClick = { editing = false }) { Text(if (en) "Back" else "Назад", color = Color.White) }
            }
        }
    }
}

@Composable
private fun LbScrobblesPage(lfm: LastFmUiState, prof: LastFmProfile, accent: Color) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val djSt by DjEngine.state.collectAsState()
    val lookup = remember(djSt.allTracks) { LocalLibLookup(djSt.allTracks) }
    var filter by remember { mutableIntStateOf(0) }
    var showScrobblePanel by remember { mutableStateOf(!lfm.isScrobbleAuthorized) }
    var visibleCount by remember(filter) { mutableIntStateOf(30) }

    val list = if (filter == 0) prof.recentTracks else prof.lovedTracks

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.clip(RoundedCornerShape(50))
                    .background(if (filter == 0) accent else Color.White.copy(alpha = 0.08f))
                    .clickable { Haptics.tick(ctx, view); filter = 0 }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconClock(if (filter == 0) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.82f), 15.dp)
                Text(if (en) "Recents" else "Недавние", color = if (filter == 0) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.88f), fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
            }
            Row(
                Modifier.clip(RoundedCornerShape(50))
                    .background(if (filter == 1) accent else Color.White.copy(alpha = 0.08f))
                    .clickable { Haptics.tick(ctx, view); filter = 1 }
                    .padding(horizontal = 13.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                IconHeart(if (filter == 1) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.82f), filled = filter == 1, size = 15.dp)
                if (prof.lovedTracks.isNotEmpty()) {
                    Text("${prof.lovedTracks.size}", color = if (filter == 1) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.85f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.weight(1f))
            Text("${list.size}", color = Color.White.copy(alpha = 0.45f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
        }

        val scrobOn = lfm.isScrobbleAuthorized && lfm.scrobbleEnabled
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(if (scrobOn) accent.copy(alpha = 0.09f) else Color.White.copy(alpha = 0.045f))
                .border(0.6.dp, if (scrobOn) accent.copy(alpha = 0.32f) else Color.White.copy(alpha = 0.09f), RoundedCornerShape(12.dp))
                .clickable { Haptics.tick(ctx, view); showScrobblePanel = !showScrobblePanel }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (scrobOn) Color(0xFF34D399) else Color(0xFFF59E0B)))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            !lfm.isScrobbleAuthorized -> if (en) "Scrobbler token needed" else "Нужен токен для скробблинга"
                            lfm.scrobbleEnabled -> if (en) "Scrobbler active" else "Скробблер активен"
                            else -> if (en) "Scrobbler disabled" else "Скробблер выключен"
                        },
                        color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold
                    )
                    val sub = when {
                        lfm.pendingScrobblesCount > 0 -> if (en) "Pending: ${lfm.pendingScrobblesCount}" else "В очереди: ${lfm.pendingScrobblesCount}"
                        lfm.lastScrobbled.isNotBlank() -> lfm.lastScrobbled
                        else -> if (en) "Tap for scrobble settings" else "Нажми для настроек"
                    }
                    Text(sub, color = Color.White.copy(alpha = 0.54f), fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            IconChevronRight(Color.White.copy(alpha = 0.55f), 15.dp)
        }
        AnimatedVisibility(visible = showScrobblePanel) { LastFmScrobbleSection(accent) }

        if (list.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(vertical = 36.dp), contentAlignment = Alignment.Center) {
                Text(
                    if (filter == 0) (if (en) "No scrobbles yet — play a track to start!" else "Скробблов пока нет — включи трек, и история начнёт копиться!")
                    else (if (en) "No loved tracks in ListenBrainz yet" else "Любимых треков в ListenBrainz пока нет"),
                    color = Color.White.copy(alpha = 0.52f), fontSize = 12.5.sp
                )
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                list.take(visibleCount).forEach { tr ->
                    val localMatch = remember(tr.artist, tr.title, lookup) { lookup.findTrack(tr.artist, tr.title) }
                    val timeStr = remember(tr.playedAtSec, en) { formatRelativeListenTime(tr.playedAtSec, en) }
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
                            .background(Color.White.copy(alpha = 0.04f))
                            .clickable {
                                if (localMatch != null) {
                                    Haptics.tick(ctx, view)
                                    PlaybackRouter.playTrackFromLibrary(localMatch)
                                    AppToast.show("▶ ${localMatch.title}")
                                }
                            }
                            .padding(horizontal = 9.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LbMediaThumb(localTrack = localMatch, caaMbid = tr.caaMbid, accent = accent, size = 48.dp, fallbackIcon = 0)
                        Spacer(Modifier.width(11.dp))
                        Column(Modifier.weight(1f)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(tr.title, color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 6.dp))
                                if (timeStr.isNotEmpty()) Text(timeStr, color = Color.White.copy(alpha = 0.52f), fontSize = 10.sp, maxLines = 1)
                            }
                            Text(tr.artist, color = Color.White.copy(alpha = 0.76f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (tr.album.isNotBlank()) {
                                Text(tr.album, color = Color.White.copy(alpha = 0.46f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                if (list.size > visibleCount) {
                    OutlinedButton(onClick = { visibleCount += 40 }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                        Text(if (en) "Show more (${list.size - visibleCount})" else "Показать ещё (${list.size - visibleCount})", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                } else if (filter == 0 && lfm.canLoadMoreRecent && (prof.totalScrobbles == 0L || prof.totalScrobbles > list.size)) {
                    OutlinedButton(
                        onClick = { Haptics.tick(ctx, view); visibleCount += 100; LastFmStore.loadMoreRecentListens() },
                        enabled = !lfm.isLoadingMore,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (lfm.isLoadingMore) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.8.dp, color = accent)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            if (lfm.isLoadingMore) (if (en) "Loading older..." else "Загружаю...")
                            else (if (en) "Load older from ListenBrainz" else "Загрузить более старые"),
                            color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
