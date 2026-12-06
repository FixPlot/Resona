package com.aidj.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
fun ConnectSettingsTab(st: DjUiState, accent: Color) {
    val en = LocalStrings.current.isEn
    val conn by PhoneConnectManager.state.collectAsState()
    var pcInput by remember(conn.pcAddress) { mutableStateOf(conn.pcAddress) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.20f),
        focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent,
        focusedContainerColor = Color.White.copy(alpha = 0.05f), unfocusedContainerColor = Color.White.copy(alpha = 0.03f)
    )

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Раздача библиотеки телефона на ПК
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.045f))
                .border(0.7.dp, if (conn.serverRunning) accent.copy(alpha = 0.38f) else Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(if (en) "Share Library with PC" else "Раздача музыки на ПК", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (conn.serverRunning) "${conn.localIp}:${PhoneConnectManager.PHONE_HTTP_PORT} · ${st.tracksCount} ${if (en) "tracks" else "треков"}"
                        else (if (en) "Off" else "Выключено"),
                        color = if (conn.serverRunning) accent else Color.White.copy(alpha = 0.5f),
                        fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
                    )
                }
                Switch(
                    checked = conn.serverEnabled,
                    onCheckedChange = { PhoneConnectManager.setServerEnabled(it) },
                    colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF0A0B0F))
                )
            }
            Text(
                if (en) "PC streams FLAC, BPM, covers & lyrics over Wi-Fi without storing files"
                else "ПК стримит FLAC, BPM, обложки и .lrc по Wi-Fi без хранения на диске",
                color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(if (en) "Require PIN on Wi-Fi" else "Защита PIN-кодом в Wi-Fi", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (conn.requireLanPin) "PIN: ${conn.lanPin} · X-Resona-Pin"
                        else (if (en) "Open LAN (legacy PC clients)" else "Открытый LAN (для старых ПК-клиентов)"),
                        color = if (conn.requireLanPin) accent else Color.White.copy(alpha = 0.48f),
                        fontSize = 11.sp, fontWeight = if (conn.requireLanPin) FontWeight.Bold else FontWeight.Normal
                    )
                }
                if (conn.requireLanPin) {
                    Text(
                        if (en) "New" else "Новый",
                        color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(end = 10.dp).clip(RoundedCornerShape(8.dp))
                            .background(accent.copy(alpha = 0.14f))
                            .clickable { PhoneConnectManager.regenerateLanPin() }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Switch(
                    checked = conn.requireLanPin,
                    onCheckedChange = { PhoneConnectManager.setRequireLanPin(it) },
                    colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF0A0B0F))
                )
            }
        }

        // 2. Подключение к ПК (Spotify Connect режим)
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.045f))
                .border(0.7.dp, if (conn.pcConnected) accent.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (conn.pcConnected) Color(0xFF34D399) else Color.White.copy(alpha = 0.3f)))
                    Column {
                        Text(
                            if (conn.pcConnected) conn.pcState.deviceName else (if (en) "Control PC Player" else "Управление плеером на ПК"),
                            color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold
                        )
                        Text(
                            if (conn.pcConnected) conn.pcAddress else (if (en) "Find PC on Wi-Fi or enter IP" else "Найди ПК в Wi-Fi или введи IP"),
                            color = if (conn.pcConnected) accent else Color.White.copy(alpha = 0.55f), fontSize = 11.sp
                        )
                    }
                }
                if (conn.pcConnected) {
                    Text(
                        if (en) "Disconnect" else "Откл.", color = Color(0xFFF87171), fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { PhoneConnectManager.disconnectPc(); pcInput = "" }.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }

            if (conn.pcConnected) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { PhoneConnectManager.setControlPcMode(!conn.controlPcMode) },
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            if (conn.controlPcMode) (if (en) "Back to Phone UI" else "Вернуться на телефон")
                            else (if (en) "Open PC Remote" else "Пульт ПК"),
                            color = Color(0xFF0A0B0F), fontSize = 12.sp, fontWeight = FontWeight.Bold
                        )
                    }
                    OutlinedButton(
                        onClick = { PhoneConnectManager.sendHandoffToPc() },
                        enabled = st.current != null,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (en) "Send to PC →" else "На ПК →", color = Color.White, fontSize = 12.sp)
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = pcInput, onValueChange = { pcInput = it },
                        label = { Text(if (en) "PC IP (:17474)" else "IP компьютера (:17474)", fontSize = 12.sp) },
                        placeholder = { Text("192.168.1.10:17474", color = Color.White.copy(alpha = 0.35f), fontSize = 12.sp) },
                        singleLine = true, shape = RoundedCornerShape(12.dp), colors = fieldColors,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { PhoneConnectManager.connectPc(pcInput) },
                        enabled = pcInput.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        modifier = Modifier.height(52.dp)
                    ) { Text("OK", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold) }
                }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (en) "PCs on Wi-Fi" else "ПК в локальной сети", color = Color.White.copy(alpha = 0.65f), fontSize = 11.5.sp)
                    Text(
                        if (conn.isScanningPc) (if (en) "Scanning..." else "Ищу...") else (if (en) "Scan Wi-Fi" else "Найти ПК"),
                        color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = !conn.isScanningPc) { PhoneConnectManager.scanForPcs() }.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                conn.discoveredPcs.forEach { pc ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.14f))
                            .border(0.6.dp, accent.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            .clickable { pcInput = pc.address; PhoneConnectManager.connectPc(pc.address) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(pc.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Text(pc.address, color = accent, fontSize = 11.sp)
                        }
                        Text(if (en) "Connect →" else "Подкл. →", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            conn.lastError?.let { err -> Text(err, color = Color(0xFFF87171), fontSize = 11.5.sp) }
        }
    }
}

@Composable
fun PcRemotePlayerView(
    conn: PhoneConnectUiState,
    outState: AudioOutputUiState = AudioProfileManager.state.value,
    theme: ThemeConfig,
    accent: Color,
    onOpenOutputSheet: () -> Unit = {},
    onOpenConnectSettings: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val pc = conn.pcState
    var livePosMs by remember(pc.trackId) { mutableLongStateOf(pc.posMs) }
    var draggingPos by remember { mutableStateOf<Long?>(null) }
    var draggingVol by remember { mutableStateOf<Float?>(null) }
    var lastVolSentMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(pc.posMs, pc.syncedAtMs, pc.isPlaying, pc.durMs) {
        livePosMs = pc.posMs
        if (pc.isPlaying) {
            while (isActive) {
                delay(100L)
                val el = (System.currentTimeMillis() - pc.syncedAtMs).coerceAtLeast(0L)
                livePosMs = if (pc.durMs > 0L) (pc.posMs + el).coerceIn(0L, pc.durMs) else (pc.posMs + el)
            }
        }
    }

    val shownPos = draggingPos ?: livePosMs
    val shape = RoundedCornerShape(theme.coverCornerDp.dp)
    val isLand = isLandscapeLayout()

    if (isLand) {
        Row(
            Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 18.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(0.46f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
                        .background(accent.copy(alpha = 0.16f)).border(0.8.dp, accent.copy(alpha = 0.48f), RoundedCornerShape(50))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.weight(1f).clickable { onOpenOutputSheet() }) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF34D399)))
                        Text("PC · ${pc.deviceName}", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(if (en) "Take" else "На тел.", color = Color(0xFF0A0B0F), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(50)).background(accent).clickable { PhoneConnectManager.pullHandoffFromPc() }.padding(horizontal = 8.dp, vertical = 3.dp))
                        Box(Modifier.size(22.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.12f)).clickable { PhoneConnectManager.setControlPcMode(false) }, contentAlignment = Alignment.Center) { IconClose(Color.White, 11.dp) }
                    }
                }
                Box(
                    Modifier.weight(1f).padding(vertical = 8.dp).aspectRatio(1f).shadow(12.dp, shape).clip(shape)
                        .border(if (pc.isMixing) 2.dp else 0.6.dp, if (pc.isMixing) accent else Color.White.copy(alpha = 0.14f), shape)
                        .background(Color(0xFF161A25)),
                    contentAlignment = Alignment.Center
                ) {
                    val art = pc.art
                    if (art != null) Image(art, "PC Cover", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(accent.copy(alpha = 0.25f), Color(0xFF10131C)))), contentAlignment = Alignment.Center) {
                        Text("RESONA PC", color = Color.White.copy(alpha = 0.35f), fontSize = 20.sp, fontWeight = FontWeight.Black)
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    PlayerOutputPill(outState = outState, conn = conn, accent = accent, onClick = onOpenOutputSheet)
                    Text(if (en) "Settings" else "Настройки", color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onOpenConnectSettings() }.padding(horizontal = 6.dp, vertical = 3.dp))
                }
            }
            Column(Modifier.weight(0.54f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(pc.title.ifBlank { "Resona Desktop" }, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    buildString { append(pc.artist.ifBlank { if (en) "Connected" else "Подключено" }); if (pc.bpm > 0f) append(" · ${pc.bpm.toInt()} BPM"); if (pc.key.isNotBlank()) append(" · ${pc.key}") },
                    color = Color.White.copy(alpha = 0.72f), fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Slider(
                    value = if (pc.durMs > 0L) (shownPos.toFloat() / pc.durMs).coerceIn(0f, 1f) else 0f,
                    onValueChange = { if (pc.durMs > 0L) draggingPos = (it * pc.durMs).toLong() },
                    onValueChangeFinished = { draggingPos?.let { PhoneConnectManager.sendPcCommand("seek", it) }; draggingPos = null },
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = Color.White.copy(alpha = 0.18f)),
                    modifier = Modifier.fillMaxWidth().height(24.dp)
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(fmtRemoteTime(shownPos), color = Color.White.copy(alpha = 0.72f), fontSize = 10.5.sp)
                    Text(fmtRemoteTime(pc.durMs), color = Color.White.copy(alpha = 0.58f), fontSize = 10.5.sp)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                    IconButton(onClick = { PhoneConnectManager.sendPcCommand("vibe") }) { IconSparkle(accent, 20.dp) }
                    IconButton(onClick = { PhoneConnectManager.sendPcCommand("prev") }) { IconPrev(Color.White, 22.dp) }
                    Box(Modifier.size(48.dp).shadow(8.dp, CircleShape).clip(CircleShape).background(Color.White).clickable { PhoneConnectManager.sendPcCommand("toggle") }, contentAlignment = Alignment.Center) {
                        if (pc.isPlaying) IconPause(Color(0xFF0A0B0F), 22.dp) else IconPlay(Color(0xFF0A0B0F), 22.dp)
                    }
                    IconButton(onClick = { PhoneConnectManager.sendPcCommand("next") }) { IconNext(Color.White, 22.dp) }
                    IconButton(onClick = { PhoneConnectManager.sendPcCommand("mix") }) { IconCrossfade(if (pc.autoMix || pc.isMixing) accent else Color.White.copy(alpha = 0.55f), 20.dp) }
                }
                val shownVol = draggingVol ?: (if (pc.muted) 0f else pc.volume)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (en) "PC Vol" else "Громк.", color = Color.White.copy(alpha = 0.65f), fontSize = 11.sp)
                    Slider(
                        value = shownVol,
                        onValueChange = { v -> draggingVol = v; val now = System.currentTimeMillis(); if (now - lastVolSentMs >= 120L) { lastVolSentMs = now; PhoneConnectManager.sendPcCommand("volume", v.toDouble()) } },
                        onValueChangeFinished = { draggingVol?.let { PhoneConnectManager.sendPcCommand("volume", it.toDouble()) }; draggingVol = null },
                        colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = Color.White.copy(alpha = 0.16f)),
                        modifier = Modifier.weight(1f).height(22.dp)
                    )
                    Text("${(shownVol * 100).toInt()}%", color = accent, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                }
                if (pc.queue.isNotEmpty()) {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(pc.queue) { q ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                    .background(if (q.isCurrent) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.045f))
                                    .clickable { PhoneConnectManager.sendPcCommand("jump", q.index) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("${q.title} — ${q.artist}", color = if (q.isCurrent) accent else Color.White, fontSize = 12.sp, fontWeight = if (q.isCurrent) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
        return
    }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Верхняя плашка устройства (как в Spotify Connect)
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
                .background(accent.copy(alpha = 0.16f))
                .border(0.8.dp, accent.copy(alpha = 0.48f), RoundedCornerShape(50))
                .padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f).clickable { onOpenOutputSheet() }
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF34D399)))
                Text("PC · ${pc.deviceName}", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (en) "Take over" else "На телефон",
                    color = Color(0xFF0A0B0F), fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(accent)
                        .clickable { PhoneConnectManager.pullHandoffFromPc() }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
                Box(
                    Modifier.size(24.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.12f))
                        .clickable { PhoneConnectManager.setControlPcMode(false) },
                    contentAlignment = Alignment.Center
                ) { IconClose(Color.White, 12.dp) }
            }
        }

        Spacer(Modifier.height(14.dp))

        // Обложка трека с ПК
        Box(
            Modifier.size(250.dp).shadow(14.dp, shape).clip(shape)
                .border(if (pc.isMixing) 2.dp else 0.6.dp, if (pc.isMixing) accent else Color.White.copy(alpha = 0.14f), shape)
                .background(Color(0xFF161A25)),
            contentAlignment = Alignment.Center
        ) {
            val art = pc.art
            if (art != null) Image(art, "PC Cover", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(accent.copy(alpha = 0.25f), Color(0xFF10131C)))), contentAlignment = Alignment.Center) {
                Text("RESONA PC", color = Color.White.copy(alpha = 0.35f), fontSize = 26.sp, fontWeight = FontWeight.Black)
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(pc.title.ifBlank { "Resona Desktop" }, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            buildString {
                append(pc.artist.ifBlank { if (en) "Connected" else "Подключено" })
                if (pc.bpm > 0f) append(" · ${pc.bpm.toInt()} BPM")
                if (pc.key.isNotBlank()) append(" · ${pc.key}")
            },
            color = Color.White.copy(alpha = 0.72f), fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
        )

        Spacer(Modifier.height(8.dp))

        // Синхронизированный прогресс трека на ПК
        Slider(
            value = if (pc.durMs > 0L) (shownPos.toFloat() / pc.durMs).coerceIn(0f, 1f) else 0f,
            onValueChange = { if (pc.durMs > 0L) draggingPos = (it * pc.durMs).toLong() },
            onValueChangeFinished = {
                draggingPos?.let { PhoneConnectManager.sendPcCommand("seek", it) }
                draggingPos = null
            },
            colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = Color.White.copy(alpha = 0.18f)),
            modifier = Modifier.fillMaxWidth().height(28.dp)
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(fmtRemoteTime(shownPos), color = Color.White.copy(alpha = 0.72f), fontSize = 11.sp)
            Text(fmtRemoteTime(pc.durMs), color = Color.White.copy(alpha = 0.58f), fontSize = 11.sp)
        }

        Spacer(Modifier.height(8.dp))

        // Кнопки управления ПК
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
            IconButton(onClick = { PhoneConnectManager.sendPcCommand("vibe") }) { IconSparkle(accent, 22.dp) }
            IconButton(onClick = { PhoneConnectManager.sendPcCommand("prev") }) { IconPrev(Color.White, 26.dp) }
            Box(
                Modifier.size(60.dp).shadow(10.dp, CircleShape).clip(CircleShape).background(Color.White)
                    .clickable { PhoneConnectManager.sendPcCommand("toggle") },
                contentAlignment = Alignment.Center
            ) {
                if (pc.isPlaying) IconPause(Color(0xFF0A0B0F), 26.dp) else IconPlay(Color(0xFF0A0B0F), 26.dp)
            }
            IconButton(onClick = { PhoneConnectManager.sendPcCommand("next") }) { IconNext(Color.White, 26.dp) }
            IconButton(onClick = { PhoneConnectManager.sendPcCommand("mix") }) {
                IconCrossfade(if (pc.autoMix || pc.isMixing) accent else Color.White.copy(alpha = 0.55f), 22.dp)
            }
        }

        // Громкость ПК
        val shownVol = draggingVol ?: (if (pc.muted) 0f else pc.volume)
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (en) "PC Vol" else "Громк.", color = Color.White.copy(alpha = 0.65f), fontSize = 11.5.sp)
            Slider(
                value = shownVol,
                onValueChange = { v ->
                    draggingVol = v
                    val now = System.currentTimeMillis()
                    if (now - lastVolSentMs >= 120L) {
                        lastVolSentMs = now
                        PhoneConnectManager.sendPcCommand("volume", v.toDouble())
                    }
                },
                onValueChangeFinished = {
                    draggingVol?.let { PhoneConnectManager.sendPcCommand("volume", it.toDouble()) }
                    draggingVol = null
                },
                colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = Color.White.copy(alpha = 0.16f)),
                modifier = Modifier.weight(1f).height(26.dp)
            )
            Text("${(shownVol * 100).toInt()}%", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }

        // Очередь ПК
        if (pc.queue.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(pc.queue) { q ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(if (q.isCurrent) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.045f))
                            .clickable { PhoneConnectManager.sendPcCommand("jump", q.index) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(q.title, color = if (q.isCurrent) accent else Color.White, fontSize = 13.sp, fontWeight = if (q.isCurrent) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(q.artist, color = Color.White.copy(alpha = 0.58f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            PlayerOutputPill(outState = outState, conn = conn, accent = accent, onClick = onOpenOutputSheet)
            Text(
                if (en) "PC Settings" else "Настройки ПК",
                color = Color.White.copy(alpha = 0.52f),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onOpenConnectSettings() }.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

private fun fmtRemoteTime(ms: Long): String {
    val s = (ms / 1000L).coerceAtLeast(0L)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}