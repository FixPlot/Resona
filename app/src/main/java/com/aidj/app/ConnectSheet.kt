package com.aidj.app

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ConnectSettingsTab(st: DjUiState, accent: Color, onOpenPlayer: () -> Unit = {}) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val conn by PhoneConnectManager.state.collectAsState()
    val jam by JamManager.state.collectAsState()
    var pcInput by remember(conn.pcAddress) { mutableStateOf(conn.pcAddress) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accent, unfocusedBorderColor = rc.ink.copy(alpha = 0.20f),
        focusedTextColor = rc.ink, unfocusedTextColor = rc.ink, cursorColor = accent,
        focusedContainerColor = rc.ink.copy(alpha = 0.05f), unfocusedContainerColor = rc.ink.copy(alpha = 0.03f)
    )

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        JamHubSection(jam = jam, conn = conn, accent = accent)

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(rc.cardBg)
                .border(0.7.dp, if (conn.serverRunning) accent.copy(alpha = 0.38f) else rc.ink.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(if (en) "Share Library with PC" else "Раздача музыки на ПК", color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (conn.serverRunning) buildString { if (conn.usbCablePlugged && !conn.serverEnabled) append("USB") else append("${conn.localIp}:${PhoneConnectManager.PHONE_HTTP_PORT}"); if (conn.usbIp.isNotBlank()) append(" · USB ${conn.usbIp}"); append(" · ${st.tracksCount} ${if (en) "tracks" else "треков"}") }
                        else (if (en) "Off" else "Выключено"),
                        color = if (conn.serverRunning) accent else rc.ink.copy(alpha = 0.5f),
                        fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
                    )
                }
                Switch(
                    checked = conn.serverEnabled,
                    onCheckedChange = { PhoneConnectManager.setServerEnabled(it) },
                    colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = onAccentColor(accent), uncheckedTrackColor = rc.chipBg, uncheckedThumbColor = rc.inkAlpha(0.55f), uncheckedBorderColor = rc.cardBorder)
                )
            }
            Text(
                if (en) "PC streams FLAC, BPM, covers & lyrics over Wi-Fi or automatically via USB cable"
                else "ПК читает FLAC, BPM, обложки и .lrc с телефона по Wi-Fi или автоматически по USB-кабелю",
                color = rc.ink.copy(alpha = 0.55f), fontSize = 11.sp
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(if (en) "Require PIN on Wi-Fi" else "Защита PIN-кодом в Wi-Fi", color = rc.ink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (conn.requireLanPin) "PIN: ${conn.lanPin} · X-Resona-Pin"
                        else (if (en) "Open LAN (legacy PC clients)" else "Открытый LAN (для старых ПК-клиентов)"),
                        color = if (conn.requireLanPin) accent else rc.ink.copy(alpha = 0.48f),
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
                    colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = onAccentColor(accent), uncheckedTrackColor = rc.chipBg, uncheckedThumbColor = rc.inkAlpha(0.55f), uncheckedBorderColor = rc.cardBorder)
                )
            }
        }

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(rc.cardBg)
                .border(0.7.dp, if (conn.pcConnected) accent.copy(alpha = 0.42f) else rc.ink.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (conn.pcConnected) Color(0xFF34D399) else rc.ink.copy(alpha = 0.3f)))
                    Column {
                        Text(
                            if (conn.pcConnected) conn.pcState.deviceName else (if (en) "Control PC Player" else "Управление плеером на ПК"),
                            color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold
                        )
                        Text(
                            when {
                                conn.pcConnected && conn.isUsbConnection -> "USB · ${conn.pcAddress}"
                                conn.pcConnected -> conn.pcAddress
                                conn.usbCablePlugged -> if (en) "USB cable detected · waiting for Resona Desktop..." else "USB-кабель подключён · жду Resona Desktop..."
                                else -> if (en) "Plug in USB cable (works with VPN) or find PC on Wi-Fi" else "Подключи USB-кабель (работает с VPN) или найди ПК в Wi-Fi"
                            },
                            color = if (conn.pcConnected || conn.usbCablePlugged) accent else rc.ink.copy(alpha = 0.55f), fontSize = 11.sp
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
                        onClick = {
                            if (conn.controlPcMode) {
                                PhoneConnectManager.setControlPcMode(false)
                            } else {
                                PhoneConnectManager.setControlPcMode(true)
                                onOpenPlayer()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            if (conn.controlPcMode) (if (en) "Switch to Phone" else "Вернуть на телефон")
                            else (if (en) "Control on Player" else "Управлять в плеере"),
                            color = onAccentColor(accent), fontSize = 12.sp, fontWeight = FontWeight.Bold
                        )
                    }
                    OutlinedButton(
                        onClick = { PhoneConnectManager.sendHandoffToPc(onSuccess = onOpenPlayer) },
                        enabled = st.current != null,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (en) "Send to PC →" else "На ПК →", color = rc.ink, fontSize = 12.sp)
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = pcInput, onValueChange = { pcInput = it },
                        label = { Text(if (en) "PC IP (:17474)" else "IP компьютера (:17474)", fontSize = 12.sp) },
                        placeholder = { Text("192.168.1.10:17474", color = rc.ink.copy(alpha = 0.35f), fontSize = 12.sp) },
                        singleLine = true, shape = RoundedCornerShape(12.dp), colors = fieldColors,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { PhoneConnectManager.connectPc(pcInput) },
                        enabled = pcInput.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        modifier = Modifier.height(52.dp)
                    ) { Text("OK", color = onAccentColor(accent), fontWeight = FontWeight.Bold) }
                }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (en) "PCs on Wi-Fi" else "ПК в локальной сети", color = rc.ink.copy(alpha = 0.65f), fontSize = 11.5.sp)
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
                            Text(pc.name, color = rc.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Text((if (pc.isUsb) "USB · " else "") + pc.address, color = accent, fontSize = 11.sp)
                        }
                        Text(if (en) "Connect →" else "Подкл. →", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            conn.lastError?.let { err -> Text(err, color = Color(0xFFF87171), fontSize = 11.5.sp) }
        }
    }
}
