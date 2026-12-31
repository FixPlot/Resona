package com.aidj.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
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
    val plSt by PluginManager.state.collectAsState()
    val hasPlugin = remember(plSt.installed) {
        plSt.installed.any { it.enabled && ResonaPluginContract.CAP_RADIO_ENGINE in it.capabilities }
    }
    val active = hasPlugin && cfg.mode != RadioMode.OFF

    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(if (active) accent.copy(alpha = 0.09f) else rc.ink.copy(alpha = 0.045f))
            .border(0.7.dp, if (active) accent.copy(alpha = 0.44f) else rc.ink.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                IconRadio(if (active) accent else rc.ink.copy(alpha = 0.72f), 17.dp)
                Column {
                    Text(if (en) "Discovery Radio" else "Радио · Новые треки", color = rc.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                    Text(
                        when {
                            !hasPlugin -> if (en) "Requires Discovery Radio plugin" else "Нужен плагин Discovery Radio"
                            rUi.isFetching -> rUi.statusNote.ifBlank { if (en) "Loading track..." else "Ищу трек..." }
                            cfg.mode == RadioMode.MIX -> if (en) "1 new track every ${cfg.mixEveryN} local" else "1 новый через каждые ${cfg.mixEveryN} своих"
                            cfg.mode == RadioMode.ONLY -> if (en) "Endless stream of new tracks" else "Бесконечный поток новых треков"
                            else -> if (en) "Mixes fresh tracks into Auto-Mix" else "Подмешивает новинки прямо в Auto-Mix"
                        },
                        color = if (rUi.isFetching) accent else rc.ink.copy(alpha = 0.56f),
                        fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                if (!hasPlugin) (if (en) "Install" else "Установить") else (if (en) "Settings" else "Настройки"),
                color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { Haptics.tick(ctx, view); onOpenRadioSettings() }.padding(horizontal = 6.dp, vertical = 3.dp)
            )
        }

        if (hasPlugin) {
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
                            ) { Text("1:$n", color = if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.84f), fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = active) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        IconHeart(if (rUi.savedLikes.isNotEmpty()) Color(0xFFF43F5E) else rc.ink.copy(alpha = 0.55f), filled = rUi.savedLikes.isNotEmpty(), size = 12.dp)
                        Text(
                            if (rUi.savedLikes.isNotEmpty()) (if (en) "Saved likes: ${rUi.savedLikes.size}" else "Лайков в плагине: ${rUi.savedLikes.size}")
                            else (if (en) "Like tracks to save in plugin" else "Лайки сохраняются в плагине"),
                            color = if (rUi.savedLikes.isNotEmpty()) Color(0xFFF43F5E) else rc.ink.copy(alpha = 0.52f),
                            fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold
                        )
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
}

@Composable
fun RadioSettingsCard(st: DjUiState, accent: Color) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val cfg by RadioStore.config.collectAsState()
    val rUi by RadioEngine.uiState.collectAsState()
    val plSt by PluginManager.state.collectAsState()
    var showLikes by remember { mutableStateOf(false) }

    val installedPl = remember(plSt.installed) {
        plSt.installed.firstOrNull { ResonaPluginContract.CAP_RADIO_ENGINE in it.capabilities }
    }
    val catalogItem = remember(plSt.catalog) {
        plSt.catalog.firstOrNull { it.id == "discovery_radio" || ResonaPluginContract.CAP_RADIO_ENGINE in it.capabilities }
    }

    LaunchedEffect(installedPl?.enabled) {
        PluginManager.refreshInstalled(ctx)
        if (installedPl?.enabled == true) RadioEngine.syncFromPlugin(ctx)
    }

    if (installedPl == null || !installedPl.enabled) {
        val isDl = plSt.downloadingId == (catalogItem?.id ?: "discovery_radio")
        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(rc.cardBg)
                .border(0.7.dp, accent.copy(alpha = 0.36f), RoundedCornerShape(14.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(38.dp).clip(RoundedCornerShape(11.dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                    IconRadio(accent, 20.dp)
                }
                Column(Modifier.weight(1f)) {
                    Text("Resona Discovery Radio", color = rc.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (installedPl != null) (if (en) "Installed · currently disabled" else "Установлен · сейчас выключен")
                        else (if (en) "Optional companion APK module (~11 MB)" else "Отдельный подключаемый APK-модуль (~11 МБ)"),
                        color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Text(
                if (en) "Streams similar new tracks via YT Music Automix, Deezer, SoundCloud & Audius with studio-track filtering, synced lyrics, Auto-Mix analysis, and a temporary liked-tracks list — keeping Resona core 100% lightweight & offline."
                else "Подбирает похожие новинки через YT Music Automix, Deezer, SoundCloud и Audius с анти-мусор фильтром, текстами, анализом под Auto-Mix и списком понравившихся треков — оставляя сам плеер лёгким и офлайновым.",
                color = rc.ink.copy(alpha = 0.72f), fontSize = 12.sp, lineHeight = 17.sp
            )
            if (installedPl != null) {
                Button(
                    onClick = { Haptics.snap(ctx, view); PluginManager.setPluginEnabled(installedPl.id, true) },
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                    shape = RoundedCornerShape(11.dp), modifier = Modifier.fillMaxWidth().height(42.dp)
                ) { Text(if (en) "Enable Discovery Radio" else "Включить Discovery Radio", color = onAccentColor(accent), fontWeight = FontWeight.Bold) }
            } else if (isDl) {
                LinearProgressIndicator(progress = { plSt.downloadProgress.coerceIn(0f, 1f) }, color = accent, trackColor = rc.ink.copy(alpha = 0.14f), modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)))
                OutlinedButton(
                    onClick = { Haptics.tick(ctx, view); PluginManager.cancelDownload() },
                    shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().height(38.dp)
                ) { Text(if (en) "Cancel (${(plSt.downloadProgress * 100).toInt()}%)" else "Отмена (${(plSt.downloadProgress * 100).toInt()}%)", color = Color(0xFFF87171), fontWeight = FontWeight.Bold) }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val url = catalogItem?.apkUrl.orEmpty()
                    if (url.isNotBlank()) {
                        Button(
                            onClick = { Haptics.snap(ctx, view); PluginManager.downloadAndInstallApk(ctx, catalogItem!!.id, url, "discovery-radio", catalogItem.sha256) },
                            enabled = plSt.downloadingId == null,
                            colors = ButtonDefaults.buttonColors(containerColor = accent),
                            shape = RoundedCornerShape(11.dp), modifier = Modifier.weight(1.25f).height(40.dp)
                        ) { Text(if (en) "Download Plugin" else "Скачать плагин", color = onAccentColor(accent), fontSize = 12.5.sp, fontWeight = FontWeight.Bold) }
                    }
                    OutlinedButton(
                        onClick = { Haptics.tick(ctx, view); PluginManager.openExternalUrl(ctx, catalogItem?.pageUrl ?: "https://github.com/FixPlot/Resona-Plugins/releases") },
                        shape = RoundedCornerShape(11.dp), modifier = Modifier.weight(1f).height(40.dp)
                    ) { Text("GitHub", color = rc.ink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
        return
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(rc.cardBg)
                .border(0.7.dp, if (cfg.mode != RadioMode.OFF) accent.copy(alpha = 0.38f) else rc.ink.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconRadio(if (cfg.mode != RadioMode.OFF) accent else rc.ink.copy(alpha = 0.72f), 17.dp)
                    Column {
                        Text("Discovery Radio", color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text("v${installedPl.versionName} · Plugin active", color = Color(0xFF34D399), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Text("${rUi.cacheUsedMb} / ${cfg.cacheLimitMb} MB", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }

            SegmentedChoice(
                listOf(RadioMode.OFF to (if (en) "Off" else "Выкл"), RadioMode.MIX to (if (en) "Mix" else "Микс"), RadioMode.ONLY to (if (en) "Radio Only" else "Только радио")),
                cfg.mode, accent
            ) { m -> Haptics.tick(ctx, view); RadioStore.update { it.copy(mode = m) } }

            if (cfg.mode == RadioMode.MIX) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (en) "Mix ratio" else "Частота новинок", color = rc.ink.copy(alpha = 0.68f), fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 3, 4).forEach { n ->
                            val sel = cfg.mixEveryN == n
                            Box(
                                Modifier.clip(RoundedCornerShape(8.dp)).background(if (sel) accent else rc.ink.copy(alpha = 0.08f))
                                    .clickable { Haptics.tick(ctx, view); RadioStore.update { it.copy(mixEveryN = n) } }.padding(horizontal = 10.dp, vertical = 5.dp)
                            ) { Text("1:$n", color = if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.84f), fontSize = 11.5.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (en) "Stream quality" else "Качество потока", color = rc.ink.copy(alpha = 0.68f), fontSize = 12.sp)
                SegmentedChoice(
                    RadioAudioQuality.entries.map { it to (if (en) it.en else it.ru) },
                    cfg.audioQuality, accent
                ) { q -> Haptics.tick(ctx, view); RadioStore.update { it.copy(audioQuality = q) } }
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

        // Temporary saved likes stored inside the Radio plugin
        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(rc.cardBg)
                .border(0.6.dp, rc.cardBorder, RoundedCornerShape(14.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().clickable { Haptics.tick(ctx, view); showLikes = !showLikes; if (showLikes) RadioEngine.syncFromPlugin(ctx) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconHeart(Color(0xFFF43F5E), filled = true, size = 16.dp)
                    Column {
                        Text(
                            if (en) "Liked from Radio (${rUi.savedLikes.size})" else "Понравившиеся в Радио (${rUi.savedLikes.size})",
                            color = rc.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Bold
                        )
                        Text(
                            if (en) "Stored in plugin · tap track to copy name" else "Хранятся в плагине · тап — скопировать название",
                            color = rc.ink.copy(alpha = 0.54f), fontSize = 11.sp
                        )
                    }
                }
                Text(if (showLikes) "▴" else "▾", color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }

            AnimatedVisibility(visible = showLikes) {
                if (rUi.savedLikes.isEmpty()) {
                    Text(
                        if (en) "No liked radio tracks yet" else "Пока нет лайкнутых радио-треков",
                        color = rc.ink.copy(alpha = 0.50f), fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                        Button(
                            onClick = {
                                Haptics.snap(ctx, view)
                                val arr = org.json.JSONArray()
                                rUi.savedLikes.forEach { it ->
                                    arr.put(
                                        org.json.JSONObject()
                                            .put("a", it.artist).put("t", it.title)
                                            .put("al", it.album).put("d", it.durationMs)
                                            .put("vid", it.videoId).put("art", it.artworkUrl)
                                    )
                                }
                                val argb = android.graphics.Color.argb((accent.alpha * 255).toInt(), (accent.red * 255).toInt(), (accent.green * 255).toInt(), (accent.blue * 255).toInt())
                                PluginManager.launchMediaImporter(
                                    ctx, argb, rc.isLight, en,
                                    initialPlaylistName = if (en) "Radio Likes" else "Лайки из Радио",
                                    initialTracksJson = arr.toString()
                                )
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = accent.copy(alpha = 0.18f)),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.fillMaxWidth().height(36.dp).padding(bottom = 4.dp)
                        ) {
                            Text(
                                if (en) "Save all to playlist (Importer)" else "Скачать все в плейлист (Импортёр)",
                                color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold
                            )
                        }
                        rUi.savedLikes.forEach { item ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                    .background(rc.ink.copy(alpha = 0.045f))
                                    .clickable {
                                        Haptics.tick(ctx, view)
                                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText("Track", "${item.artist} - ${item.title}"))
                                        AppToast.show(if (en) "Copied: ${item.artist} — ${item.title}" else "Скопировано: ${item.artist} — ${item.title}")
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(item.title, color = rc.ink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(item.artist, color = rc.ink.copy(alpha = 0.58f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Box(
                                    Modifier.size(28.dp).clip(CircleShape).background(rc.ink.copy(alpha = 0.07f))
                                        .clickable { Haptics.tick(ctx, view); RadioEngine.removeSavedLike(ctx, item) },
                                    contentAlignment = Alignment.Center
                                ) { IconClose(rc.ink.copy(alpha = 0.65f), 12.dp) }
                            }
                        }
                    }
                }
            }
        }
    }
}
