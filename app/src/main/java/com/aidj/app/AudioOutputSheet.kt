package com.aidj.app

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun deviceDisplayTitle(item: OutputDeviceItem, en: Boolean): String = when (item.kind) {
    AudioDeviceKind.SPEAKER -> if (en) "This phone" else "Этот телефон"
    AudioDeviceKind.BLUETOOTH -> item.name.ifBlank { "Bluetooth" }
    AudioDeviceKind.USB -> item.name.ifBlank { "USB Audio / DAC" }
    AudioDeviceKind.HDMI -> item.name.ifBlank { "HDMI Audio" }
    AudioDeviceKind.WIRED -> item.name.ifBlank { if (en) "Wired headphones" else "Проводные наушники" }
}

internal fun deviceDisplaySubtitle(item: OutputDeviceItem, en: Boolean): String = when (item.kind) {
    AudioDeviceKind.SPEAKER -> if (en) "Phone speaker" else "Динамик телефона"
    AudioDeviceKind.BLUETOOTH -> "Bluetooth"
    AudioDeviceKind.USB -> if (en) "USB / External DAC" else "USB / Внешний ЦАП"
    AudioDeviceKind.HDMI -> "HDMI / Line"
    AudioDeviceKind.WIRED -> if (en) "3.5mm / Wired" else "Проводной выход"
}

@Composable
internal fun DeviceKindIcon(kind: AudioDeviceKind, tint: Color, size: Dp = 18.dp) {
    when (kind) {
        AudioDeviceKind.BLUETOOTH, AudioDeviceKind.WIRED -> IconHeadphones(tint, size)
        AudioDeviceKind.USB -> IconUsbAudio(tint, size)
        AudioDeviceKind.HDMI -> IconSpeaker(tint, size)
        AudioDeviceKind.SPEAKER -> IconPhoneDevice(tint, size)
    }
}

@Composable
fun PlayerOutputPill(
    outState: AudioOutputUiState,
    conn: PhoneConnectUiState,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val en = LocalStrings.current.isEn
    val isPcActive = conn.controlPcMode && conn.pcConnected
    val isExternalActive = isPcActive || outState.activeRoute != AudioOutputRoute.SPEAKER

    val label = when {
        isPcActive -> conn.pcState.deviceName.ifBlank { "PC" }
        outState.activeKind == AudioDeviceKind.BLUETOOTH -> outState.activeDeviceName.ifBlank { "Bluetooth" }
        outState.activeKind == AudioDeviceKind.USB -> outState.activeDeviceName.ifBlank { "USB DAC" }
        outState.activeKind == AudioDeviceKind.WIRED -> outState.activeDeviceName.ifBlank { if (en) "Headphones" else "Наушники" }
        outState.activeKind == AudioDeviceKind.HDMI -> outState.activeDeviceName.ifBlank { "HDMI" }
        else -> if (en) "Speaker" else "Динамик"
    }

    val fg = if (isExternalActive) accent else Color.White.copy(alpha = 0.88f)
    val bg = if (isExternalActive) Color.Black.copy(alpha = 0.34f) else Color.Black.copy(alpha = 0.26f)
    val brd = if (isExternalActive) accent.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.16f)

    Row(
        modifier = modifier
            .widthIn(max = 220.dp)
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(0.7.dp, brd, RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        if (isPcActive) {
            IconLaptop(fg, 16.dp)
        } else {
            DeviceKindIcon(outState.activeKind, fg, 16.dp)
        }
        Text(
            text = label,
            color = fg,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!isPcActive && conn.pcConnected) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(Color(0xFF34D399)))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioOutputModalSheet(
    st: DjUiState,
    outState: AudioOutputUiState,
    conn: PhoneConnectUiState,
    accent: Color,
    onOpenPcSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current

    LaunchedEffect(Unit) {
        AudioProfileManager.refreshNow()
        if (!conn.pcConnected && !conn.isScanningPc) {
            PhoneConnectManager.scanForPcs()
        }
    }

    val isPcActive = conn.controlPcMode && conn.pcConnected
    val activeLocalItem = outState.devices.firstOrNull { it.id == outState.activeDeviceId }
        ?: outState.devices.firstOrNull()

    var draggingPcVol by remember { mutableStateOf<Float?>(null) }
    var lastVolSentMs by remember { mutableLongStateOf(0L) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF11141D),
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Active device header card (Spotify Connect style)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(accent.copy(alpha = 0.12f))
                    .border(0.8.dp, accent.copy(alpha = 0.44f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        Modifier.size(42.dp).clip(CircleShape).background(accent.copy(alpha = 0.20f)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isPcActive) IconLaptop(accent, 21.dp)
                        else DeviceKindIcon(outState.activeKind, accent, 21.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
                            Text(
                                if (en) "Listening on" else "Сейчас играет на",
                                color = accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = if (isPcActive) conn.pcState.deviceName.ifBlank { "Resona PC" }
                            else activeLocalItem?.let { deviceDisplayTitle(it, en) } ?: (if (en) "This phone" else "Этот телефон"),
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val subSpec = if (isPcActive) {
                            conn.pcAddress.ifBlank { "PC Connect · Wi-Fi" }
                        } else {
                            st.activeOutputSpec.ifBlank {
                                activeLocalItem?.let { deviceDisplaySubtitle(it, en) }.orEmpty()
                            }
                        }
                        if (subSpec.isNotBlank()) {
                            Text(subSpec, color = Color.White.copy(alpha = 0.62f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                if (isPcActive) {
                    val shownVol = draggingPcVol ?: (if (conn.pcState.muted) 0f else conn.pcState.volume)
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IconSpeaker(accent, 16.dp)
                        Slider(
                            value = shownVol,
                            onValueChange = { v ->
                                draggingPcVol = v
                                val now = System.currentTimeMillis()
                                if (now - lastVolSentMs >= 110L) {
                                    lastVolSentMs = now
                                    PhoneConnectManager.sendPcCommand("volume", v.toDouble())
                                }
                            },
                            onValueChangeFinished = {
                                draggingPcVol?.let { PhoneConnectManager.sendPcCommand("volume", it.toDouble()) }
                                draggingPcVol = null
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = accent,
                                activeTrackColor = accent,
                                inactiveTrackColor = Color.White.copy(alpha = 0.16f)
                            ),
                            modifier = Modifier.weight(1f).height(26.dp)
                        )
                        Text("${(shownVol * 100).toInt()}%", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                Haptics.snap(ctx, view)
                                PhoneConnectManager.pullHandoffFromPc()
                                onDismiss()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = accent),
                            shape = RoundedCornerShape(11.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1.3f).height(36.dp)
                        ) {
                            Text(
                                if (en) "Take over here" else "Забрать на телефон",
                                color = Color(0xFF0A0B0F),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                Haptics.tick(ctx, view)
                                PhoneConnectManager.setControlPcMode(false)
                                onDismiss()
                            },
                            shape = RoundedCornerShape(11.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.weight(0.9f).height(36.dp)
                        ) {
                            Text(
                                if (en) "Phone UI" else "К телефону",
                                color = Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // Section 1: Local Audio Outputs
            Text(
                if (en) "AUDIO OUTPUT ON THIS PHONE" else "ВЫВОД НА ТЕЛЕФОНЕ",
                color = Color.White.copy(alpha = 0.50f),
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.9.sp,
                modifier = Modifier.padding(start = 4.dp)
            )

            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                outState.devices.forEach { dev ->
                    val selected = !isPcActive && dev.id == outState.activeDeviceId
                    val title = deviceDisplayTitle(dev, en)
                    val sub = deviceDisplaySubtitle(dev, en)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(13.dp))
                            .background(if (selected) accent.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.045f))
                            .border(
                                width = if (selected) 0.9.dp else 0.6.dp,
                                color = if (selected) accent.copy(alpha = 0.52f) else Color.White.copy(alpha = 0.09f),
                                shape = RoundedCornerShape(13.dp)
                            )
                            .clickable {
                                Haptics.snap(ctx, view)
                                AudioProfileManager.selectDevice(dev.id)
                                if (isPcActive) {
                                    PhoneConnectManager.pullHandoffFromPc()
                                }
                                AppToast.show((if (en) "Output: " else "Вывод: ") + title)
                                onDismiss()
                            }
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                                .background(if (selected) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.07f)),
                            contentAlignment = Alignment.Center
                        ) {
                            DeviceKindIcon(dev.kind, if (selected) accent else Color.White.copy(alpha = 0.84f), 18.dp)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                title,
                                color = if (selected) accent else Color.White,
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (isPcActive) (if (en) "Switch from PC · $sub" else "Забрать с ПК · $sub") else sub,
                                color = Color.White.copy(alpha = 0.54f),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (selected) {
                            IconCheck(accent, 16.dp)
                        }
                    }
                }
            }

            // Section 2: PC Connect (Spotify Connect style)
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    if (en) "OTHER DEVICES (PC CONNECT)" else "КОМПЬЮТЕР (PC CONNECT)",
                    color = Color.White.copy(alpha = 0.50f),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.9.sp
                )
                if (!conn.pcConnected) {
                    Text(
                        if (conn.isScanningPc) (if (en) "Scanning..." else "Поиск...") else (if (en) "Scan Wi-Fi" else "Найти ПК"),
                        color = accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = !conn.isScanningPc) { Haptics.tick(ctx, view); PhoneConnectManager.scanForPcs() }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            if (conn.pcConnected) {
                val pcName = conn.pcState.deviceName.ifBlank { "Resona PC" }
                val pcSub = when {
                    isPcActive -> if (en) "Active playback · ${conn.pcAddress}" else "Сейчас играет на ПК · ${conn.pcAddress}"
                    conn.pcState.title.isNotBlank() -> "${conn.pcState.title} · ${conn.pcAddress}"
                    else -> if (en) "Tap to switch playback to PC" else "Нажми, чтобы перевести звук на ПК"
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .background(if (isPcActive) accent.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.045f))
                        .border(
                            width = if (isPcActive) 0.9.dp else 0.6.dp,
                            color = if (isPcActive) accent.copy(alpha = 0.52f) else Color.White.copy(alpha = 0.10f),
                            shape = RoundedCornerShape(13.dp)
                        )
                        .clickable {
                            Haptics.snap(ctx, view)
                            if (!isPcActive) {
                                if (st.current != null) PhoneConnectManager.sendHandoffToPc()
                                else PhoneConnectManager.setControlPcMode(true)
                            }
                            onDismiss()
                        }
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (isPcActive) accent.copy(alpha = 0.22f) else Color(0xFF34D399).copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        IconLaptop(if (isPcActive) accent else Color(0xFF34D399), 18.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            pcName,
                            color = if (isPcActive) accent else Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(pcSub, color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (isPcActive) {
                        IconCheck(accent, 16.dp)
                    } else {
                        Text(if (en) "Switch →" else "На ПК →", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            } else if (conn.discoveredPcs.isNotEmpty()) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    conn.discoveredPcs.forEach { pc ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(13.dp))
                                .background(Color.White.copy(alpha = 0.05f))
                                .border(0.6.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(13.dp))
                                .clickable {
                                    Haptics.snap(ctx, view)
                                    PhoneConnectManager.connectPcAndHandoff(pc.address)
                                    AppToast.show((if (en) "Connecting to " else "Подключаю ") + pc.name + "...")
                                    onDismiss()
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center
                            ) { IconLaptop(accent, 18.dp) }
                            Column(Modifier.weight(1f)) {
                                Text(pc.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(pc.address, color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp)
                            }
                            Text(if (en) "Connect →" else "На ПК →", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .background(Color.White.copy(alpha = 0.035f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(13.dp))
                        .clickable { Haptics.tick(ctx, view); onOpenPcSettings() }
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.06f)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (conn.isScanningPc) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 1.8.dp, color = accent)
                        else IconLaptop(Color.White.copy(alpha = 0.65f), 18.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (conn.isScanningPc) (if (en) "Searching for Resona PC on Wi-Fi..." else "Ищу Resona на ПК в Wi-Fi...")
                            else (if (en) "No PC found on Wi-Fi" else "ПК в сети Wi-Fi не найден"),
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            if (en) "Open PC Connect settings to enter IP" else "Открыть настройки PC Connect / ввести IP",
                            color = Color.White.copy(alpha = 0.48f),
                            fontSize = 11.sp
                        )
                    }
                    IconChevronRight(Color.White.copy(alpha = 0.45f), 15.dp)
                }
            }

            // Bottom quick utilities
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        Haptics.tick(ctx, view)
                        runCatching { ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                    },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    IconBluetooth(accent, 15.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("Bluetooth", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = { Haptics.tick(ctx, view); onOpenPcSettings() },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    IconLaptop(Color.White.copy(alpha = 0.82f), 15.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("PC Connect", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
fun AudioOutputPopupMenu(
    expanded: Boolean,
    st: DjUiState,
    outState: AudioOutputUiState,
    conn: PhoneConnectUiState,
    accent: Color,
    onOpenPcSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current

    LaunchedEffect(expanded) {
        if (expanded) {
            AudioProfileManager.refreshNow()
            if (!conn.pcConnected && !conn.isScanningPc) {
                PhoneConnectManager.scanForPcs()
            }
        }
    }

    val isPcActive = conn.controlPcMode && conn.pcConnected
    val activeLocalItem = outState.devices.firstOrNull { it.id == outState.activeDeviceId }
        ?: outState.devices.firstOrNull()
    var draggingPcVol by remember { mutableStateOf<Float?>(null) }
    var lastVolSentMs by remember { mutableLongStateOf(0L) }

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        offset = DpOffset((-8).dp, (-6).dp),
        containerColor = Color(0xFF141824),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .width(282.dp)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            // Compact active header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.12f))
                    .border(0.7.dp, accent.copy(alpha = 0.40f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Box(
                        Modifier.size(32.dp).clip(CircleShape).background(accent.copy(alpha = 0.20f)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isPcActive) IconLaptop(accent, 16.dp)
                        else DeviceKindIcon(outState.activeKind, accent, 16.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (en) "Listening on" else "Сейчас играет на",
                            color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold
                        )
                        Text(
                            if (isPcActive) conn.pcState.deviceName.ifBlank { "Resona PC" }
                            else activeLocalItem?.let { deviceDisplayTitle(it, en) } ?: (if (en) "This phone" else "Этот телефон"),
                            color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                val spec = if (isPcActive) conn.pcAddress.ifBlank { "PC Connect" } else st.activeOutputSpec
                if (spec.isNotBlank()) {
                    Text(spec, color = Color.White.copy(alpha = 0.58f), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (isPcActive) {
                    val shownVol = draggingPcVol ?: (if (conn.pcState.muted) 0f else conn.pcState.volume)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        IconSpeaker(accent, 14.dp)
                        Slider(
                            value = shownVol,
                            onValueChange = { v ->
                                draggingPcVol = v
                                val now = System.currentTimeMillis()
                                if (now - lastVolSentMs >= 110L) {
                                    lastVolSentMs = now
                                    PhoneConnectManager.sendPcCommand("volume", v.toDouble())
                                }
                            },
                            onValueChangeFinished = {
                                draggingPcVol?.let { PhoneConnectManager.sendPcCommand("volume", it.toDouble()) }
                                draggingPcVol = null
                            },
                            colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = Color.White.copy(alpha = 0.16f)),
                            modifier = Modifier.weight(1f).height(22.dp)
                        )
                        Text("${(shownVol * 100).toInt()}%", color = accent, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            modifier = Modifier
                                .weight(1.25f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(accent)
                                .clickable {
                                    Haptics.snap(ctx, view)
                                    PhoneConnectManager.pullHandoffFromPc()
                                    onDismiss()
                                }
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                if (en) "Take over" else "На телефон",
                                color = Color(0xFF0A0B0F),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(0.9f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(Color.White.copy(alpha = 0.10f))
                                .clickable {
                                    Haptics.tick(ctx, view)
                                    PhoneConnectManager.setControlPcMode(false)
                                    onDismiss()
                                }
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                if (en) "Phone UI" else "Пульт выкл",
                                color = Color.White,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            // Local devices
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                outState.devices.forEach { dev ->
                    val selected = !isPcActive && dev.id == outState.activeDeviceId
                    val title = deviceDisplayTitle(dev, en)
                    val sub = deviceDisplaySubtitle(dev, en)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) accent.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.045f))
                            .border(0.6.dp, if (selected) accent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                            .clickable {
                                Haptics.snap(ctx, view)
                                AudioProfileManager.selectDevice(dev.id)
                                if (isPcActive) PhoneConnectManager.pullHandoffFromPc()
                                AppToast.show((if (en) "Output: " else "Вывод: ") + title)
                                onDismiss()
                            }
                            .padding(horizontal = 9.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        DeviceKindIcon(dev.kind, if (selected) accent else Color.White.copy(alpha = 0.80f), 16.dp)
                        Column(Modifier.weight(1f)) {
                            Text(title, color = if (selected) accent else Color.White, fontSize = 12.5.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(sub, color = Color.White.copy(alpha = 0.50f), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (selected) IconCheck(accent, 14.dp)
                    }
                }
            }

            // PC Connect compact entry
            if (conn.pcConnected) {
                val pcName = conn.pcState.deviceName.ifBlank { "Resona PC" }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isPcActive) accent.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.045f))
                        .border(0.6.dp, if (isPcActive) accent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                        .clickable {
                            Haptics.snap(ctx, view)
                            if (!isPcActive) {
                                if (st.current != null) PhoneConnectManager.sendHandoffToPc()
                                else PhoneConnectManager.setControlPcMode(true)
                            }
                            onDismiss()
                        }
                        .padding(horizontal = 9.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    IconLaptop(if (isPcActive) accent else Color(0xFF34D399), 16.dp)
                    Column(Modifier.weight(1f)) {
                        Text(pcName, color = if (isPcActive) accent else Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(conn.pcAddress, color = Color.White.copy(alpha = 0.52f), fontSize = 10.sp, maxLines = 1)
                    }
                    if (isPcActive) IconCheck(accent, 14.dp)
                    else Text(if (en) "Switch" else "На ПК", color = accent, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                }
            } else if (conn.discoveredPcs.isNotEmpty()) {
                conn.discoveredPcs.take(2).forEach { pc ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.05f))
                            .border(0.6.dp, accent.copy(alpha = 0.32f), RoundedCornerShape(10.dp))
                            .clickable {
                                Haptics.snap(ctx, view)
                                PhoneConnectManager.connectPcAndHandoff(pc.address)
                                AppToast.show((if (en) "Connecting to " else "Подключаю ") + pc.name + "...")
                                onDismiss()
                            }
                            .padding(horizontal = 9.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        IconLaptop(accent, 16.dp)
                        Column(Modifier.weight(1f)) {
                            Text(pc.name, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(pc.address, color = Color.White.copy(alpha = 0.52f), fontSize = 10.sp)
                        }
                        Text("→", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Quick utility pills
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.07f))
                        .clickable {
                            Haptics.tick(ctx, view)
                            onDismiss()
                            runCatching { ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                        }
                        .padding(vertical = 7.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconBluetooth(accent, 13.dp)
                    Spacer(Modifier.width(5.dp))
                    Text("Bluetooth", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.07f))
                        .clickable {
                            Haptics.tick(ctx, view)
                            onOpenPcSettings()
                        }
                        .padding(vertical = 7.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconLaptop(Color.White.copy(alpha = 0.82f), 13.dp)
                    Spacer(Modifier.width(5.dp))
                    Text("PC Connect", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
