package com.aidj.app

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun LastFmScrobbleSection(accent: Color) {
    val lfm by LastFmStore.state.collectAsState()
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    var secretInput by remember(lfm.apiSecret) { mutableStateOf(lfm.apiSecret) }
    var showSecret by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.045f))
            .border(
                0.7.dp,
                if (lfm.isScrobbleAuthorized && lfm.scrobbleEnabled) accent.copy(alpha = 0.35f)
                else Color.White.copy(alpha = 0.09f),
                RoundedCornerShape(14.dp)
            )
            .padding(14.dp)
    ) {
        AnimatedContent(
            targetState = lfm.isScrobbleAuthorized,
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(140)) },
            label = "scrobbleCard"
        ) { authorized ->
            if (authorized) {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                if (en) "Native Scrobbling" else "Нативный скробблинг",
                                color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold
                            )
                            Text(
                                if (en) "Sends Now Playing & scrobbles at 50% / 4 min"
                                else "Now Playing и запись на 50% трека / 4 мин",
                                color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp
                            )
                        }
                        Switch(
                            checked = lfm.scrobbleEnabled,
                            onCheckedChange = { LastFmStore.setScrobbleEnabled(it) },
                            colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF0A0B0F))
                        )
                    }

                    if (lfm.lastScrobbled.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            IconCheck(accent, 13.dp)
                            Text((if (en) "Scrobbled: " else "Записано: ") + lfm.lastScrobbled, color = accent, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    if (lfm.pendingScrobblesCount > 0) {
                        Spacer(Modifier.height(6.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                if (en) "Offline queue: ${lfm.pendingScrobblesCount}"
                                else "В офлайн-очереди: ${lfm.pendingScrobblesCount}",
                                color = Color.White.copy(alpha = 0.72f), fontSize = 11.sp
                            )
                            Text(
                                if (en) "Send now →" else "Отправить →",
                                color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.clickable { LastFmStore.flushPendingScrobbles() }
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            if (en) "Disable Resona in Pano Scrobbler to avoid duplicates"
                            else "Отключи Resona в Pano Scrobbler, чтобы не было дублей",
                            color = Color.White.copy(alpha = 0.46f), fontSize = 10.sp, lineHeight = 14.sp,
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        )
                        Text(
                            if (en) "Reset" else "Сброс",
                            color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable { LastFmStore.clearScrobbleSession() }
                        )
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            if (en) "Enable Native Scrobbling" else "Включить свой скробблинг",
                            color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold
                        )
                        Text(
                            if (showSecret) (if (en) "Hide" else "Скрыть") else (if (en) "Show" else "Показать"),
                            color = Color.White.copy(alpha = 0.65f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable { showSecret = !showSecret }
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (en) "Paste your Shared Secret from last.fm/api/accounts and approve once in browser so you don't need Pano Scrobbler."
                        else "Вставь Shared Secret с last.fm/api/accounts и один раз подтверди доступ в браузере — Pano Scrobbler больше не понадобится.",
                        color = Color.White.copy(alpha = 0.62f), fontSize = 11.sp, lineHeight = 16.sp
                    )
                    Spacer(Modifier.height(10.dp))

                    val fieldColors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
                        focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent,
                        focusedContainerColor = Color.White.copy(alpha = 0.05f), unfocusedContainerColor = Color.White.copy(alpha = 0.03f)
                    )
                    OutlinedTextField(
                        value = secretInput,
                        onValueChange = { secretInput = it },
                        label = { Text("Last.fm Shared Secret", fontSize = 12.sp) },
                        singleLine = true,
                        visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (en) "Open last.fm/api/accounts →" else "Открыть last.fm/api/accounts →",
                        color = accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable {
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.last.fm/api/accounts"))) }
                        }.padding(vertical = 3.dp)
                    )

                    lfm.authError?.let { err ->
                        Spacer(Modifier.height(4.dp))
                        Text(err, color = Color(0xFFF87171), fontSize = 11.sp, lineHeight = 15.sp)
                    }

                    Spacer(Modifier.height(10.dp))
                    if (lfm.pendingAuthToken.isBlank()) {
                        Button(
                            onClick = {
                                LastFmStore.startScrobbleAuth(secretInput) { url ->
                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                }
                            },
                            enabled = !lfm.isAuthBusy,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = accent)
                        ) {
                            if (lfm.isAuthBusy) {
                                CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = Color(0xFF0A0B0F))
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(
                                if (en) "Authorize in Last.fm" else "Авторизовать в Last.fm",
                                color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold, fontSize = 13.sp
                            )
                        }
                    } else {
                        Text(
                            if (en) "Tap «Yes, allow access» in your browser, then tap Confirm below:"
                            else "Нажми «Да, разрешить доступ» в браузере, затем вернись и жми кнопку ниже:",
                            color = accent, fontSize = 11.sp, lineHeight = 15.sp
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { LastFmStore.completeScrobbleAuth() },
                                enabled = !lfm.isAuthBusy,
                                modifier = Modifier.weight(1.3f),
                                colors = ButtonDefaults.buttonColors(containerColor = accent)
                            ) {
                                if (lfm.isAuthBusy) {
                                    CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = Color(0xFF0A0B0F))
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(
                                    if (en) "Confirm access" else "Подтвердить вход",
                                    color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold, fontSize = 12.sp
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    LastFmStore.startScrobbleAuth(secretInput) { url ->
                                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                    }
                                },
                                enabled = !lfm.isAuthBusy,
                                modifier = Modifier.weight(0.7f),
                                contentPadding = PaddingValues(horizontal = 6.dp)
                            ) { Text(if (en) "Retry" else "Заново", color = Color.White, fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
    }
}
