package com.aidj.app

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
fun IconPlugin(tint: Color, size: Dp = 19.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val sw = w * 0.095f
        val st = Stroke(sw)
        drawRoundRect(tint, Offset(w * 0.22f, h * 0.26f), Size(w * 0.56f, h * 0.56f), CornerRadius(w * 0.12f), style = st)
        drawCircle(tint, w * 0.11f, Offset(w * 0.50f, h * 0.20f))
        drawCircle(tint, w * 0.11f, Offset(w * 0.84f, h * 0.54f))
    }
}

private fun isHeavyNeuralCaps(caps: Collection<String>): Boolean =
    caps.any { it == ResonaPluginContract.CAP_LYRICS_ALIGN || it == ResonaPluginContract.CAP_STEM_SPLIT }

private fun capabilityLabel(cap: String, en: Boolean): String = when (cap) {
    ResonaPluginContract.CAP_LYRICS_ALIGN -> if (en) "Neural Sync" else "Нейро-синк"
    ResonaPluginContract.CAP_DUET_SPLIT -> if (en) "Duet L/R" else "Дуэты Л/П"
    ResonaPluginContract.CAP_STEM_SPLIT -> if (en) "Stems" else "Стемы"
    ResonaPluginContract.CAP_RADIO_ENGINE -> if (en) "Discovery Radio" else "Discovery Радио"
    ResonaPluginContract.CAP_MEDIA_IMPORTER -> if (en) "Library Importer" else "Импорт треков"
    ResonaPluginContract.CAP_RADIO_RESOLVER -> if (en) "Radio Audio" else "Радио-аудио"
    else -> cap
}

@Composable
fun PluginsSettingsContent(accent: Color) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val st by PluginManager.state.collectAsState()

    var showCustomUrl by remember { mutableStateOf(false) }
    var customUrl by remember { mutableStateOf("") }
    var showApiInfo by remember { mutableStateOf(false) }
    var pendingHeavyAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingHeavyTitle by remember { mutableStateOf("") }

    fun runWithHeavyWarning(moduleName: String, action: () -> Unit) {
        if (PluginManager.isHeavyWarningAccepted(ctx)) {
            action()
        } else {
            pendingHeavyTitle = moduleName
            pendingHeavyAction = action
        }
    }

    LaunchedEffect(Unit) {
        PluginManager.refreshCatalog(ctx)
    }

    val installedPkgs = remember(st.installed) { st.installed.mapTo(HashSet()) { it.packageName } }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accent, unfocusedBorderColor = rc.ink.copy(alpha = 0.20f),
        focusedTextColor = rc.ink, unfocusedTextColor = rc.ink, cursorColor = accent,
        focusedContainerColor = rc.ink.copy(alpha = 0.05f), unfocusedContainerColor = rc.ink.copy(alpha = 0.03f)
    )

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Header banner
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(accent.copy(alpha = 0.10f))
                .border(0.7.dp, accent.copy(alpha = 0.36f), RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.20f)), contentAlignment = Alignment.Center) {
                IconPlugin(accent, 19.dp)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    if (en) "Companion APK Modules" else "Подключаемые APK-модули",
                    color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold
                )
                Text(
                    if (st.installed.isEmpty()) {
                        if (en) "Plugin API v${ResonaPluginContract.API_VERSION} ready · 0 installed"
                        else "Plugin API v${ResonaPluginContract.API_VERSION} готов · не установлено"
                    } else {
                        val onCnt = st.installed.count { it.enabled }
                        if (en) "$onCnt / ${st.installed.size} active · API v${ResonaPluginContract.API_VERSION}"
                        else "Активно: $onCnt из ${st.installed.size} · API v${ResonaPluginContract.API_VERSION}"
                    },
                    color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
                )
            }
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(rc.ink.copy(alpha = 0.10f))
                    .clickable(enabled = !st.isRefreshing) { Haptics.tick(ctx, view); PluginManager.refreshCatalog(ctx) },
                contentAlignment = Alignment.Center
            ) {
                if (st.isRefreshing) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = accent)
                else IconRefresh(rc.ink, 16.dp)
            }
        }

        // Installed plugins
        if (st.installed.isNotEmpty()) {
            Text(
                if (en) "INSTALLED MODULES" else "УСТАНОВЛЕННЫЕ МОДУЛИ",
                color = rc.ink.copy(alpha = 0.48f), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.9.sp,
                modifier = Modifier.padding(start = 4.dp)
            )
            st.installed.forEach { pl ->
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(rc.cardBg)
                        .border(0.7.dp, if (pl.enabled) accent.copy(alpha = 0.42f) else rc.ink.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                        .padding(13.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(pl.name, color = rc.ink, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("v${pl.versionName} · ${pl.packageName}", color = rc.ink.copy(alpha = 0.50f), fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Switch(
                            checked = pl.enabled,
                            onCheckedChange = { on ->
                                Haptics.tick(ctx, view)
                                if (on && isHeavyNeuralCaps(pl.capabilities)) runWithHeavyWarning(pl.name) { PluginManager.setPluginEnabled(pl.id, true) }
                                else if (on) PluginManager.setPluginEnabled(pl.id, true)
                                else PluginManager.setPluginEnabled(pl.id, false)
                            },
                            colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = onAccentColor(accent), uncheckedTrackColor = rc.chipBg, uncheckedThumbColor = rc.inkAlpha(0.55f), uncheckedBorderColor = rc.cardBorder)
                        )
                    }
                    if (pl.description.isNotBlank()) {
                        Text(pl.description, color = rc.ink.copy(alpha = 0.72f), fontSize = 12.sp, lineHeight = 16.sp)
                    }
                    if (pl.capabilities.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            pl.capabilities.forEach { cap ->
                                Box(Modifier.clip(RoundedCornerShape(50)).background(accent.copy(alpha = 0.16f)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                                    Text(capabilityLabel(cap, en), color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    if (ResonaPluginContract.CAP_STEM_SPLIT in pl.capabilities && pl.enabled) {
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                .background(rc.cardBg)
                                .border(0.6.dp, rc.cardBorder, RoundedCornerShape(10.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                if (en) "MDX-Net Model" else "Модель разделения (MDX-Net)",
                                color = rc.ink.copy(alpha = 0.72f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(
                                    "fast" to (if (en) "Fast · MDX-Net 1" else "Быстрая · MDX-Net 1"),
                                    "hq" to (if (en) "HQ · Voc FT" else "Качество · Voc FT")
                                ).forEach { (id, label) ->
                                    val sel = st.stemModel == id
                                    Box(
                                        Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                                            .background(if (sel) accent.copy(alpha = 0.24f) else rc.ink.copy(alpha = 0.05f))
                                            .border(0.8.dp, if (sel) accent else rc.ink.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                                            .clickable { Haptics.tick(ctx, view); PluginManager.setStemModel(ctx, id) }
                                            .padding(vertical = 7.dp, horizontal = 6.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            label,
                                            color = if (sel) accent else rc.ink.copy(alpha = 0.78f),
                                            fontSize = 11.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        if (en) "Clean vocals for Neural Lyrics" else "Чистить вокал для Neural Lyrics",
                                        color = rc.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        if (en) "Feeds isolated acapella to CTC & Duet (slower, studio-grade)"
                                        else "Подаёт чистую акапеллу в нейро-синк и дуэты (дольше, но точнее)",
                                        color = rc.ink.copy(alpha = 0.54f), fontSize = 10.5.sp, lineHeight = 14.sp
                                    )
                                }
                                Switch(
                                    checked = st.useStemsForLyrics,
                                    onCheckedChange = { on -> Haptics.tick(ctx, view); PluginManager.setUseStemsForLyrics(ctx, on) },
                                    colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = onAccentColor(accent), uncheckedTrackColor = rc.chipBg, uncheckedThumbColor = rc.inkAlpha(0.55f), uncheckedBorderColor = rc.cardBorder)
                                )
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        if (en) "Clean Stem DJ transitions" else "Стем-переходы в DJ-микшере",
                                        color = rc.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        if (en) "Pre-strips vocals on track outro in background (Fast, ~15s)"
                                        else "В фоне убирает вокал на стыке треков перед миксом (Fast, ~15с)",
                                        color = rc.ink.copy(alpha = 0.54f), fontSize = 10.5.sp, lineHeight = 14.sp
                                    )
                                }
                                Switch(
                                    checked = st.useStemsForDj,
                                    onCheckedChange = { on -> Haptics.tick(ctx, view); PluginManager.setUseStemsForDj(ctx, on) },
                                    colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = onAccentColor(accent), uncheckedTrackColor = rc.chipBg, uncheckedThumbColor = rc.inkAlpha(0.55f), uncheckedBorderColor = rc.cardBorder)
                                )
                            }
                        }
                    }
                    if (ResonaPluginContract.CAP_MEDIA_IMPORTER in pl.capabilities && pl.enabled) {
                        Button(
                            onClick = {
                                Haptics.snap(ctx, view)
                                val argb = android.graphics.Color.argb((accent.alpha * 255).toInt(), (accent.red * 255).toInt(), (accent.green * 255).toInt(), (accent.blue * 255).toInt())
                                PluginManager.launchMediaImporter(ctx, argb, rc.isLight, en)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = accent),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth().height(38.dp)
                        ) { Text(if (en) "Open Library Importer" else "Открыть импортёр", color = onAccentColor(accent), fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                Haptics.tick(ctx, view)
                                scope.launch {
                                    val r = PluginManager.pingPlugin(ctx, pl)
                                    r.onSuccess { AppToast.show("${pl.name}: $it") }
                                        .onFailure { AppToast.show("${pl.name}: ${it.message}", isError = true) }
                                }
                            },
                            shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f).height(36.dp)
                        ) { Text(if (en) "Test IPC" else "Проверить", color = rc.ink, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold) }
                        OutlinedButton(
                            onClick = {
                                Haptics.tick(ctx, view)
                                runCatching {
                                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pl.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                }
                            },
                            shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f).height(36.dp)
                        ) { Text(if (en) "App Info" else "О пакете", color = rc.ink.copy(alpha = 0.85f), fontSize = 11.5.sp) }
                    }
                }
            }
        }

        // Available modules catalog
        Text(
            if (en) "AVAILABLE MODULES" else "ДОСТУПНЫЕ МОДУЛИ",
            color = rc.ink.copy(alpha = 0.48f), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.9.sp,
            modifier = Modifier.padding(start = 4.dp)
        )

        st.catalog.forEach { item ->
            val installedPl = st.installed.firstOrNull { item.packageName.isNotBlank() && it.packageName == item.packageName }
            val isInstalled = installedPl != null
            val catalogVer = PluginManager.resolveCatalogVersion(item)
            val hasUpdate = isInstalled && PluginManager.isNewerVersion(installedPl!!.versionName, catalogVer)
            val isDl = st.downloadingId == item.id
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(rc.cardBg)
                    .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
                    .padding(13.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(item.name, color = rc.ink, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (hasUpdate) {
                        Text(
                            "v${installedPl!!.versionName} → v$catalogVer",
                            color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold
                        )
                    } else if (isInstalled) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconCheck(Color(0xFF34D399), 14.dp)
                            Text(
                                if (en) "Up to date · v${installedPl!!.versionName}" else "Актуально · v${installedPl!!.versionName}",
                                color = Color(0xFF34D399), fontSize = 11.sp, fontWeight = FontWeight.Bold
                            )
                        }
                    } else if (item.sizeLabel.isNotBlank()) {
                        val meta = if (catalogVer.isNotBlank()) "v$catalogVer · ${item.sizeLabel}" else item.sizeLabel
                        Text(meta, color = rc.ink.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Text(if (en) item.descEn else item.descRu, color = rc.ink.copy(alpha = 0.68f), fontSize = 12.sp, lineHeight = 16.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item.capabilities.forEach { cap ->
                        Box(Modifier.clip(RoundedCornerShape(50)).background(rc.ink.copy(alpha = 0.08f)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                            Text(capabilityLabel(cap, en), color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                if (isDl) {
                    LinearProgressIndicator(
                        progress = { st.downloadProgress.coerceIn(0f, 1f) },
                        color = accent, trackColor = rc.ink.copy(alpha = 0.14f),
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50))
                    )
                    OutlinedButton(
                        onClick = { Haptics.tick(ctx, view); PluginManager.cancelDownload() },
                        shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().height(38.dp)
                    ) { Text(if (en) "Cancel (${(st.downloadProgress * 100).toInt()}%)" else "Отмена (${(st.downloadProgress * 100).toInt()}%)", color = Color(0xFFF87171), fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (item.apkUrl.isNotBlank()) {
                            if (!isInstalled || hasUpdate) {
                                Button(
                                    onClick = {
                                        Haptics.snap(ctx, view)
                                        if (isHeavyNeuralCaps(item.capabilities)) runWithHeavyWarning(item.name) {
                                            PluginManager.downloadAndInstallApk(ctx, item.id, item.apkUrl, item.id, item.sha256)
                                        } else PluginManager.downloadAndInstallApk(ctx, item.id, item.apkUrl, item.id, item.sha256)
                                    },
                                    enabled = st.downloadingId == null,
                                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                                    shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1.25f).height(38.dp)
                                ) {
                                    val lbl = when {
                                        hasUpdate && catalogVer.isNotBlank() -> if (en) "Update to v$catalogVer" else "Обновить до v$catalogVer"
                                        hasUpdate -> if (en) "Update APK" else "Обновить APK"
                                        else -> if (en) "Download APK" else "Скачать APK"
                                    }
                                    Text(lbl, color = onAccentColor(accent), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        Haptics.snap(ctx, view)
                                        if (isHeavyNeuralCaps(item.capabilities)) runWithHeavyWarning(item.name) {
                                            PluginManager.downloadAndInstallApk(ctx, item.id, item.apkUrl, item.id, item.sha256)
                                        } else PluginManager.downloadAndInstallApk(ctx, item.id, item.apkUrl, item.id, item.sha256)
                                    },
                                    enabled = st.downloadingId == null,
                                    shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1.25f).height(38.dp)
                                ) {
                                    Text(if (en) "Reinstall" else "Переустановить", color = rc.ink.copy(alpha = 0.85f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = { Haptics.tick(ctx, view); PluginManager.openExternalUrl(ctx, item.pageUrl) },
                            shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f).height(38.dp)
                        ) {
                            Text(if (item.apkUrl.isBlank()) (if (en) "GitHub Releases →" else "Релизы GitHub →") else "GitHub", color = rc.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // Install from direct APK link
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(rc.cardBg)
                .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
                .padding(13.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().clickable { Haptics.tick(ctx, view); showCustomUrl = !showCustomUrl },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(if (en) "Install plugin APK from URL" else "Установить APK-плагин по ссылке", color = rc.ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                Text(if (showCustomUrl) "▴" else "▾", color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            AnimatedVisibility(visible = showCustomUrl) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = customUrl, onValueChange = { customUrl = it },
                        placeholder = { Text("https://.../resona-plugin.apk", color = rc.ink.copy(alpha = 0.35f), fontSize = 12.sp) },
                        singleLine = true, shape = RoundedCornerShape(12.dp), colors = fieldColors, modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = { Haptics.snap(ctx, view); runWithHeavyWarning("Plugin APK") { PluginManager.downloadAndInstallApk(ctx, "custom_url", customUrl, "custom_${System.currentTimeMillis()}") } },
                        enabled = customUrl.isNotBlank() && st.downloadingId == null,
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().height(40.dp)
                    ) { Text(if (en) "Download & Install" else "Скачать и установить", color = onAccentColor(accent), fontWeight = FontWeight.Bold, fontSize = 12.5.sp) }
                }
            }
        }

        // Developer API v1 spec
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(rc.cardBg)
                .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp))
                .padding(13.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().clickable { Haptics.tick(ctx, view); showApiInfo = !showApiInfo },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(if (en) "Resona Plugin API v${ResonaPluginContract.API_VERSION} (For Devs)" else "Resona Plugin API v${ResonaPluginContract.API_VERSION} (Спецификация)", color = rc.ink.copy(alpha = 0.85f), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                Text(if (showApiInfo) "▴" else "▾", color = rc.ink.copy(alpha = 0.6f), fontSize = 14.sp)
            }
            AnimatedVisibility(visible = showApiInfo) {
                Text(
                    text = "Action: ${ResonaPluginContract.ACTION_PLUGIN_SERVICE}\n" +
                        "Meta: ${ResonaPluginContract.META_ID}, ${ResonaPluginContract.META_NAME}, ${ResonaPluginContract.META_CAPABILITIES}\n" +
                        "Caps: lyrics_align, duet_split, stem_separation, radio_engine, media_importer\n" +
                        "IPC: Messenger (PING=1, ALIGN=10 -> PROGRESS=11 / RESULT=12)",
                    color = rc.ink.copy(alpha = 0.62f),
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        st.lastError?.let { err -> Text(err, color = Color(0xFFF87171), fontSize = 11.5.sp) }
    }

    pendingHeavyAction?.let { act ->
        AlertDialog(
            onDismissRequest = { pendingHeavyAction = null },
            containerColor = rc.dialogBg,
            titleContentColor = rc.ink,
            textContentColor = rc.ink.copy(alpha = 0.86f),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconSparkle(Color(0xFFF59E0B), 20.dp)
                    Text(
                        if (en) "Heavy neural load" else "Высокая нагрузка на телефон",
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            text = {
                Text(
                    if (en) "Module «$pendingHeavyTitle» runs on-device neural networks (ONNX) locally.\n\nProcessing a track uses heavy CPU/RAM and takes ~10–30 s offline. Results are cached so each track is analyzed only once. Without plugins, Resona uses the fast built-in DSP aligner."
                    else "Модуль «$pendingHeavyTitle» запускает локальные нейросети (ONNX) прямо на устройстве.\n\nАнализ трека сильно нагружает процессор и ОЗУ и занимает ~10–30 сек офлайн. Результат кэшируется, поэтому трек обрабатывается один раз. Без плагина Resona использует быстрый встроенный DSP.",
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        Haptics.snap(ctx, view)
                        PluginManager.acceptHeavyWarning(ctx)
                        pendingHeavyAction = null
                        act()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B))
                ) {
                    Text(if (en) "Continue" else "Продолжить", color = onAccentColor(accent), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { Haptics.tick(ctx, view); pendingHeavyAction = null }) {
                    Text(if (en) "Cancel" else "Отмена", color = rc.ink.copy(alpha = 0.72f))
                }
            }
        )
    }
}
