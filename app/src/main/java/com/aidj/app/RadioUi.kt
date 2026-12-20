package com.aidj.app

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun RadioSheetCard(st: DjUiState, accent: Color, onOpenRadioSettings: () -> Unit, onCloseSheet: () -> Unit) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val cfg by RadioStore.config.collectAsState()
    val rUi by RadioEngine.uiState.collectAsState()
    val active = cfg.mode != RadioMode.OFF

    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(if (active) accent.copy(alpha = 0.09f) else rc.ink.copy(alpha = 0.045f))
            .border(0.7.dp, if (active) accent.copy(alpha = 0.44f) else rc.ink.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconRadio(if (active) accent else rc.ink.copy(alpha = 0.72f), 17.dp)
                Column {
                    Text(if (en) "Discovery Radio" else "Радио · Новые треки", color = rc.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                    Text(
                        when {
                            rUi.isFetching -> rUi.statusNote.ifBlank { if (en) "Loading track..." else "Ищу трек..." }
                            cfg.mode == RadioMode.MIX -> if (en) ("1 new track every " + cfg.mixEveryN + " local") else ("1 новый через каждые " + cfg.mixEveryN + " своих")
                            cfg.mode == RadioMode.ONLY -> if (en) "Endless stream of new tracks" else "Бесконечный поток новых треков"
                            else -> if (en) "Mixes fresh tracks into your Auto-Mix" else "Подмешивает новинки прямо в Auto-Mix"
                        },
                        color = if (rUi.isFetching) accent else rc.ink.copy(alpha = 0.56f),
                        fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                if (en) "Server" else "Сервер", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { Haptics.tick(ctx, view); onOpenRadioSettings() }.padding(horizontal = 6.dp, vertical = 3.dp)
            )
        }

        SegmentedChoice(
            listOf(RadioMode.OFF to (if (en) "Off" else "Выкл"), RadioMode.MIX to (if (en) "Mix" else "Микс"), RadioMode.ONLY to (if (en) "Radio Only" else "Только радио")),
            cfg.mode, accent
        ) { m -> Haptics.snap(ctx, view); RadioStore.update { it.copy(mode = m) } }

        AnimatedVisibility(visible = cfg.mode == RadioMode.MIX) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (en) "Mix ratio" else "Частота новинок", color = rc.ink.copy(alpha = 0.65f), fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1, 2, 3, 4).forEach { n ->
                        val sel = cfg.mixEveryN == n
                        Box(
                            Modifier.clip(RoundedCornerShape(8.dp)).background(if (sel) accent else rc.ink.copy(alpha = 0.08f))
                                .clickable { Haptics.tick(ctx, view); RadioStore.update { it.copy(mixEveryN = n) } }.padding(horizontal = 9.dp, vertical = 4.dp)
                        ) { Text("1:" + n, color = if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.84f), fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                    }
                }
            }
        }

        AnimatedVisibility(visible = active) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                if (rUi.pendingLikesCount > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        IconHeart(Color(0xFFF43F5E), filled = true, size = 12.dp)
                        Text((if (en) "Queue: " else "В очереди FLAC: ") + rUi.pendingLikesCount, color = Color(0xFFF43F5E), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        IconHeart(rc.ink.copy(alpha = 0.55f), filled = false, size = 12.dp)
                        Text(if (en) "Like track to save FLAC" else "Лайк на треке — заберёт в FLAC", color = rc.ink.copy(alpha = 0.50f), fontSize = 10.5.sp)
                    }
                }
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(accent.copy(alpha = 0.20f))
                        .border(0.6.dp, accent.copy(alpha = 0.50f), RoundedCornerShape(50))
                        .clickable(enabled = !rUi.isFetching) {
                            Haptics.snap(ctx, view)
                            RadioEngine.ensurePrefetch(ctx, st.current, st.allTracks, DjEngine.activeMoodPrompt(), playNow = true)
                            onCloseSheet()
                        }.padding(horizontal = 11.dp, vertical = 5.dp)
                ) {
                    if (rUi.isFetching) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CircularProgressIndicator(Modifier.size(11.dp), strokeWidth = 1.6.dp, color = accent)
                            Text(if (en) "Loading..." else "Ищу...", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Text(if (en) "Play new now" else "Новинку сейчас", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        rUi.lastError?.let { err -> Text(err, color = Color(0xFFF87171), fontSize = 11.sp, lineHeight = 14.sp) }
    }
}

@Composable
fun RadioSettingsCard(st: DjUiState, accent: Color) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val cfg by RadioStore.config.collectAsState()
    val rUi by RadioEngine.uiState.collectAsState()
    var showServer by remember { mutableStateOf(false) }
    var showKey by remember { mutableStateOf(false) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accent, unfocusedBorderColor = rc.ink.copy(alpha = 0.18f),
        focusedTextColor = rc.ink, unfocusedTextColor = rc.ink, cursorColor = accent,
        focusedContainerColor = rc.ink.copy(alpha = 0.05f), unfocusedContainerColor = rc.ink.copy(alpha = 0.03f)
    )

    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(rc.cardBg)
            .border(0.7.dp, if (cfg.mode != RadioMode.OFF) accent.copy(alpha = 0.38f) else rc.ink.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconRadio(if (cfg.mode != RadioMode.OFF) accent else rc.ink.copy(alpha = 0.72f), 17.dp)
                Text(if (en) "Radio & FLAC Bridge" else "Радио и FLAC-сервер", color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Text("" + rUi.cacheUsedMb + " / " + cfg.cacheLimitMb + " MB", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }

        SegmentedChoice(
            listOf(RadioMode.OFF to (if (en) "Off" else "Выкл"), RadioMode.MIX to (if (en) "Mix" else "Микс"), RadioMode.ONLY to (if (en) "Radio Only" else "Только радио")),
            cfg.mode, accent
        ) { m -> Haptics.tick(ctx, view); RadioStore.update { it.copy(mode = m) } }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    IconHeart(Color(0xFFF43F5E), filled = true, size = 13.dp)
                    Text(if (en) "Add to Spotify Liked" else "Добавлять в Spotify Liked", color = rc.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(if (en) "Server saves FLAC + adds song to Spotify" else "Сервер скачает FLAC и лайкнет в Spotify", color = rc.ink.copy(alpha = 0.55f), fontSize = 11.sp)
            }
            Switch(checked = cfg.likeToSpotify, onCheckedChange = { v -> RadioStore.update { it.copy(likeToSpotify = v) } }, colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = onAccentColor(accent), uncheckedTrackColor = rc.chipBg, uncheckedThumbColor = rc.inkAlpha(0.55f), uncheckedBorderColor = rc.cardBorder))
        }

        if (rUi.pendingLikesCount > 0) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    IconHeart(Color(0xFFF43F5E), filled = true, size = 12.dp)
                    Text((if (en) "Pending FLAC queue: " else "В очереди на сервер: ") + rUi.pendingLikesCount, color = Color(0xFFF43F5E), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(if (en) "Send now →" else "Отправить →", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { RadioEngine.flushPendingLikes() })
            }
        }

        Text(
            if (showServer) (if (en) "▾ Hide bridge server settings" else "▾ Скрыть настройки FLAC-сервера")
            else (if (en) "▸ Bridge server (FLAC + Spotify)" else "▸ FLAC-сервер (FLAC + Spotify)"),
            color = rc.ink.copy(alpha = 0.65f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clickable { showServer = !showServer }.padding(vertical = 2.dp)
        )

        AnimatedVisibility(visible = showServer) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = cfg.serverUrl, onValueChange = { v -> RadioStore.update { it.copy(serverUrl = v) } },
                    label = { Text(if (en) "Bridge Server URL" else "URL FLAC-сервера", fontSize = 12.sp) },
                    placeholder = { Text("https://your-server:8080", color = rc.ink.copy(alpha = 0.35f), fontSize = 11.sp) },
                    singleLine = true, shape = RoundedCornerShape(12.dp), colors = fieldColors, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = cfg.serverKey, onValueChange = { v -> RadioStore.update { it.copy(serverKey = v) } },
                    label = { Text(if (en) "Server API Key" else "API-ключ сервера", fontSize = 12.sp) },
                    singleLine = true, visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Text(if (showKey) (if (en) "Hide" else "Скр.") else (if (en) "Show" else "Пок."), color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { showKey = !showKey }.padding(horizontal = 8.dp))
                    },
                    shape = RoundedCornerShape(12.dp), colors = fieldColors, modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { RadioEngine.clearCache(ctx) }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
                Text((if (en) "Clear cache (" else "Очистить кэш (") + rUi.cacheFileCount + ")", color = rc.ink.copy(alpha = 0.72f), fontSize = 11.5.sp)
            }
            if (rUi.dislikedCount > 0) {
                TextButton(onClick = { RadioEngine.clearDislikes() }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
                    IconThumbDown(Color(0xFFF87171), 13.dp)
                    Spacer(Modifier.width(5.dp))
                    Text((if (en) "Reset (" else "Сбросить (") + rUi.dislikedCount + ")", color = Color(0xFFF87171), fontSize = 11.5.sp)
                }
            }
        }
    }
}
