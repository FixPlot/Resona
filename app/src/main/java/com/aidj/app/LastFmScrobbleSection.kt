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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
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
    val ctx = LocalContext.current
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
                    Text(if (en) "Sends Playing Now & scrobbles at 50% / 4 min" else "Playing Now и запись на 50% трека / 4 мин", color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp)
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
                    Text(if (en) "Offline queue: ${lfm.pendingScrobblesCount}" else "В офлайн-очереди: ${lfm.pendingScrobblesCount}", color = Color.White.copy(alpha = 0.72f), fontSize = 11.sp)
                    Text(if (en) "Send now →" else "Отправить →", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { LastFmStore.flushPendingScrobbles() })
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (en) "Disable Resona in Pano Scrobbler to avoid duplicates" else "Отключи Resona в Pano Scrobbler, чтобы не было дублей", color = Color.White.copy(alpha = 0.46f), fontSize = 10.sp, modifier = Modifier.weight(1f).padding(end = 8.dp))
                Text(if (en) "Reset" else "Сброс", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable { LastFmStore.clearScrobbleSession() })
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
    var userInput by remember(lfm.username) { mutableStateOf(lfm.username) }
    var tokenInput by remember(lfm.sessionKey) { mutableStateOf(lfm.sessionKey) }
    var showToken by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    LaunchedEffect(lfm.profile?.syncedAtMs) { if (lfm.profile != null) editing = false }

    if (lfm.profile != null && !editing) {
        val prof = lfm.profile!!
        val nf = remember { NumberFormat.getIntegerInstance(Locale.US) }
        val syncStr = remember(prof.syncedAtMs) { SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(prof.syncedAtMs)) }
        val chevRot by animateFloatAsState(if (menuOpen) 180f else 0f, tween(220), label = "lbCh")
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(116.dp).shadow(12.dp, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp)).background(accent.copy(alpha = 0.16f)).border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
                Text(prof.username.take(1).uppercase(), color = accent, fontSize = 46.sp, fontWeight = FontWeight.Black)
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.clip(RoundedCornerShape(50)).clickable { menuOpen = !menuOpen }.padding(horizontal = 10.dp, vertical = 2.dp)) {
                Text(prof.username, color = accent, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Box(Modifier.size(26.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.10f)), contentAlignment = Alignment.Center) {
                    Box(Modifier.graphicsLayer { rotationZ = chevRot }) { IconChevronDown(Color.White.copy(alpha = 0.88f), 14.dp) }
                }
            }
            Text((if (en) "ListenBrainz · synced " else "ListenBrainz · обновлено ") + syncStr, color = Color.White.copy(alpha = 0.56f), fontSize = 12.sp)
            AnimatedVisibility(visible = menuOpen) {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { menuOpen = false; editing = true }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) { Text(if (en) "Token" else "Токен", color = Color.White, fontSize = 12.sp) }
                    OutlinedButton(onClick = { menuOpen = false; runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://listenbrainz.org/user/${prof.username}"))) } }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) { Text(if (en) "Profile" else "Профиль", color = Color.White, fontSize = 12.sp) }
                    OutlinedButton(onClick = { menuOpen = false; LastFmStore.disconnect(); userInput = ""; tokenInput = "" }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) { Text(if (en) "Logout" else "Выйти", color = Color(0xFFF87171), fontSize = 12.sp) }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                LbStatChip(nf.format(prof.totalScrobbles)) { IconPlayOutline(Color.White.copy(alpha = 0.85f), 15.dp) }
                if (prof.artistCount > 0L) LbStatChip(nf.format(prof.artistCount)) { IconMic(Color.White.copy(alpha = 0.85f), 15.dp) }
                if (prof.albumCount > 0L) LbStatChip(nf.format(prof.albumCount)) { IconAlbum(Color.White.copy(alpha = 0.85f), 15.dp) }
                if (prof.trackCount > 0L) LbStatChip(nf.format(prof.trackCount)) { IconMusicNote(Color.White.copy(alpha = 0.85f), 15.dp) }
            }
            Spacer(Modifier.height(12.dp))
            Button(onClick = { LastFmStore.sync(lfm.username, lfm.sessionKey) }, enabled = !lfm.isSyncing, shape = RoundedCornerShape(50), colors = ButtonDefaults.buttonColors(containerColor = accent.copy(alpha = 0.22f))) {
                if (lfm.isSyncing) { CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = accent); Spacer(Modifier.width(8.dp)) }
                Text(if (lfm.isSyncing) (if (en) "Syncing..." else "Обновляю...") else (if (en) "Refresh history" else "Обновить историю"), color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            lfm.error?.let { Spacer(Modifier.height(6.dp)); Text(it, color = Color(0xFFF87171), fontSize = 12.sp) }
            Spacer(Modifier.height(12.dp))
            LastFmScrobbleSection(accent)
            Spacer(Modifier.height(12.dp))
            val topList = prof.topArtistsMonth.ifEmpty { prof.topArtistsOverall }
            if (topList.isNotEmpty() || prof.recentTracks.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.045f)).border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp)).padding(14.dp)) {
                    if (topList.isNotEmpty()) {
                        Text(if (prof.topArtistsMonth.isNotEmpty()) (if (en) "Top this month" else "Топ за месяц") else (if (en) "Top artists" else "Топ артистов"), color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(3.dp))
                        Text(topList.take(6).joinToString(" · ") { "${it.name} (${it.plays})" }, color = Color.White.copy(alpha = 0.90f), fontSize = 12.sp, lineHeight = 17.sp)
                    }
                    if (prof.recentTracks.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(if (en) "Recent listens" else "Последние треки", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(3.dp))
                        prof.recentTracks.take(4).forEach { t -> Text("• ${t.artist} — ${t.title}", color = Color.White.copy(alpha = 0.78f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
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
private fun LbStatChip(value: String, icon: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        icon(); Text(value, color = Color.White.copy(alpha = 0.92f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
