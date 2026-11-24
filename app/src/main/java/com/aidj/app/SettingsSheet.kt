package com.aidj.app

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsModalSheet(
    st: DjUiState, theme: ThemeConfig, accent: Color, initialTab: Int,
    onRescan: () -> Unit, onImportIndex: () -> Unit, onDismiss: () -> Unit
) {
    var tab by remember { mutableIntStateOf(initialTab) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF11141D), contentColor = Color.White
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 26.dp)
                .animateContentSize(spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow))
        ) {
            SegmentedChoice(listOf(0 to "Микшер", 1 to "Тема", 2 to "Last.fm"), tab, accent) { tab = it }
            Spacer(Modifier.height(16.dp))

            AnimatedContent(
                targetState = tab,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { dir * it / 8 } + fadeIn(tween(230))) togetherWith
                        (slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { -dir * it / 8 } + fadeOut(tween(150))) using
                        SizeTransform(clip = false) { _, _ -> spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow) }
                },
                label = "settingsTab"
            ) { currentTab ->
                Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                    when (currentTab) {
                        0 -> {
                            SectionLabel("Вывод звука")
                            SegmentedChoice(listOf(OutputMode.MIXER to "Встроенный микшер", OutputMode.POWERAMP to "Poweramp"), st.mode, accent) { DjEngine.setMode(it) }
                            Spacer(Modifier.height(14.dp))
                            ToggleRow("Bass Swap (150 Гц)", "Подмена баса при автосведении", st.bassSwap, accent) { DjEngine.setBassSwap(it) }
                            ToggleRow("Умный подбор DJ", "Подбирает треки по BPM, энергии и ключу", st.smartDj, accent) { DjEngine.toggleSmartDj() }
                            ToggleRow("Tempo Match (подгонка BPM)", "Выравнивает темп на стыке при близком BPM", st.tempoMatch, accent) { DjEngine.setTempoMatch(it) }
                            ToggleRow("LUFS нормализация", "Ровная громкость между треками", st.lufsNorm, accent) { DjEngine.setLufsNorm(it) }
                            ToggleRow("«Назад» отматывает в 0:00", "Если прошло > 4 сек, кнопка перезапускает трек", st.prevRewinds, accent) { DjEngine.setPrevRewinds(it) }
                            SliderRow("Авто-сведение", "${st.crossfadeSec.toInt()} сек", st.crossfadeSec, 4f..14f, accent) { DjEngine.setCrossfade(it) }
                            SliderRow("Быстрый скип (микро-фейд)", if (st.quickFadeMs <= 20) "Мгновенно" else "${st.quickFadeMs} мс", st.quickFadeMs.toFloat(), 0f..500f, accent) { DjEngine.setQuickFade(it.toInt()) }
                            Spacer(Modifier.height(8.dp))
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("EQ: ${if (st.eqSessionCount > 0) "активен" else "ожидание"} · BPM: ${st.indexedCount}", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                                Row {
                                    TextButton(onClick = { onImportIndex() }) { Text("Индекс JSON", color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp) }
                                    TextButton(onClick = { onRescan(); onDismiss() }) { Text("Обновить", color = accent, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                                }
                            }
                        }
                        1 -> {
                            SectionLabel("Цветовая палитра")
                            SegmentedChoice(listOf(ThemeColorMode.COVER to "Обложка", ThemeColorMode.MATERIAL_YOU to "Material You", ThemeColorMode.AMOLED to "AMOLED"), theme.colorMode, accent) { m -> ThemeStore.update { it.copy(colorMode = m) } }
                            Spacer(Modifier.height(12.dp))
                            SectionLabel("Стиль фона")
                            SegmentedChoice(listOf(BgStyle.BLUR_COVER to "Размытие", BgStyle.GRADIENT to "Градиент", BgStyle.SOLID to "Тёмный"), theme.bgStyle, accent) { b -> ThemeStore.update { it.copy(bgStyle = b) } }
                            Spacer(Modifier.height(8.dp))

                            AnimatedVisibility(
                                visible = theme.bgStyle == BgStyle.BLUR_COVER,
                                enter = expandVertically(tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(240)),
                                exit = shrinkVertically(tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(150))
                            ) {
                                SliderRow("Сила размытия фона", "${theme.blurDp.toInt()} dp", theme.blurDp, 8f..64f, accent) { v -> ThemeStore.update { it.copy(blurDp = v) } }
                            }

                            AnimatedVisibility(
                                visible = theme.bgStyle != BgStyle.SOLID,
                                enter = expandVertically(tween(280, easing = FastOutSlowInEasing)) + fadeIn(tween(240)),
                                exit = shrinkVertically(tween(230, easing = FastOutSlowInEasing)) + fadeOut(tween(150))
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    SliderRow("Насыщенность градиента", "${(theme.gradientTint * 100).toInt()}%", theme.gradientTint, 0f..1f, accent) { v -> ThemeStore.update { it.copy(gradientTint = v) } }
                                    SliderRow("Затемнение (читаемость)", "${(theme.scrimDarkness * 100).toInt()}%", theme.scrimDarkness, 0.15f..0.85f, accent) { v -> ThemeStore.update { it.copy(scrimDarkness = v) } }
                                    ToggleRow("Диагональный градиент", "Мягкий угловой перелив вместо вертикального", theme.gradientAngled, accent) { v -> ThemeStore.update { it.copy(gradientAngled = v) } }
                                }
                            }

                            SliderRow("Скругление обложки", "${theme.coverCornerDp.toInt()} dp", theme.coverCornerDp, 8f..34f, accent) { v -> ThemeStore.update { it.copy(coverCornerDp = v) } }
                            SectionLabel("Стиль волны и управления")
                            SegmentedChoice(listOf(WaveformStyle.TAPE to "Лента Poweramp", WaveformStyle.STATIC to "Классика"), theme.waveformStyle, accent) { w -> ThemeStore.update { it.copy(waveformStyle = w) } }
                            Spacer(Modifier.height(8.dp))
                            ToggleRow("Остаток времени", "Показывать -2:58 вместо длительности", theme.showRemaining, accent) { v -> ThemeStore.update { it.copy(showRemaining = v) } }
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                                TextButton(onClick = { ThemeStore.reset() }) { Text("Сбросить тему", color = Color.White.copy(alpha = 0.65f)) }
                            }
                        }
                        else -> LastFmSettingsTab(accent)
                    }
                }
            }
        }
    }
}

@Composable
private fun LastFmSettingsTab(accent: Color) {
    val lfm by LastFmStore.state.collectAsState()
    val ctx = LocalContext.current
    var userInput by remember(lfm.username) { mutableStateOf(lfm.username) }
    var keyInput by remember(lfm.apiKey) { mutableStateOf(lfm.apiKey) }
    var editingCreds by remember { mutableStateOf(false) }
    var showAccountMenu by remember { mutableStateOf(false) }

    LaunchedEffect(lfm.profile?.syncedAtMs) {
        if (lfm.profile != null) editingCreds = false
    }

    val isConnectedView = lfm.profile != null && !editingCreds

    AnimatedContent(
        targetState = isConnectedView,
        transitionSpec = {
            (fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 14 }) togetherWith
                (fadeOut(tween(160)) + slideOutVertically(tween(180)) { -it / 14 }) using
                SizeTransform(clip = false) { _, _ -> spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow) }
        },
        label = "lfmView"
    ) { connected ->
        if (connected && lfm.profile != null) {
            val prof = lfm.profile!!
            val nf = remember { NumberFormat.getIntegerInstance(Locale.US) }
            val syncStr = remember(prof.syncedAtMs) {
                SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(prof.syncedAtMs))
            }
            val chevRot by animateFloatAsState(if (showAccountMenu) 180f else 0f, tween(240), label = "chev")

            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                // Pano Scrobbler-style big rounded-square avatar
                val avShape = RoundedCornerShape(26.dp)
                Box(
                    modifier = Modifier.size(152.dp).shadow(16.dp, avShape)
                        .clip(avShape).background(accent.copy(alpha = 0.16f))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), avShape),
                    contentAlignment = Alignment.Center
                ) {
                    val av = lfm.avatar
                    if (av != null) {
                        Image(av, "Last.fm Avatar", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } else {
                        Text(prof.username.take(1).uppercase(), color = accent, fontSize = 52.sp, fontWeight = FontWeight.Black)
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Username + circular dropdown chevron (just like Pano Scrobbler)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .clickable { showAccountMenu = !showAccountMenu }
                        .padding(horizontal = 10.dp, vertical = 2.dp)
                ) {
                    Text(prof.username, color = accent, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Box(
                        modifier = Modifier.size(28.dp).clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.10f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(Modifier.graphicsLayer { rotationZ = chevRot }) {
                            IconChevronDown(Color.White.copy(alpha = 0.88f), 15.dp)
                        }
                    }
                }
                Text("Last.fm · обновлено $syncStr", color = Color.White.copy(alpha = 0.56f), fontSize = 12.sp)

                // Expandable account actions (replaces cluttered input fields)
                AnimatedVisibility(
                    visible = showAccountMenu,
                    enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
                    exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(150))
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showAccountMenu = false; editingCreds = true },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) { Text("Ключ", color = Color.White, fontSize = 12.sp, maxLines = 1) }

                        OutlinedButton(
                            onClick = {
                                showAccountMenu = false
                                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.last.fm/user/${prof.username}"))) }
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) { Text("Профиль", color = Color.White, fontSize = 12.sp, maxLines = 1) }

                        OutlinedButton(
                            onClick = { showAccountMenu = false; LastFmStore.disconnect(); userInput = ""; keyInput = "" },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) { Text("Выйти", color = Color(0xFFF87171), fontSize = 12.sp, maxLines = 1) }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Pano Scrobbler 4-stat bar: Scrobbles · Artists · Albums · Tracks
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatChip(nf.format(prof.totalScrobbles)) { IconPlayOutline(Color.White.copy(alpha = 0.85f), 15.dp) }
                    if (prof.artistCount > 0L) StatChip(nf.format(prof.artistCount)) { IconMic(Color.White.copy(alpha = 0.85f), 15.dp) }
                    if (prof.albumCount > 0L) StatChip(nf.format(prof.albumCount)) { IconAlbum(Color.White.copy(alpha = 0.85f), 15.dp) }
                    if (prof.trackCount > 0L) StatChip(nf.format(prof.trackCount)) { IconMusicNote(Color.White.copy(alpha = 0.85f), 15.dp) }
                }

                Spacer(Modifier.height(14.dp))

                // Refresh pill button
                Button(
                    onClick = { LastFmStore.sync(lfm.username, lfm.apiKey) },
                    enabled = !lfm.isSyncing,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(containerColor = accent.copy(alpha = 0.22f)),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp)
                ) {
                    if (lfm.isSyncing) {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = accent)
                        Spacer(Modifier.width(8.dp))
                        Text("Обновляю...", color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    } else {
                        Text("Обновить историю", color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }

                lfm.error?.let { err ->
                    Spacer(Modifier.height(6.dp))
                    Text(err, color = Color(0xFFF87171), fontSize = 12.sp)
                }

                Spacer(Modifier.height(14.dp))

                // Compact cached rotation summary for AI DJ
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.045f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                        .padding(14.dp)
                ) {
                    val topList = prof.topArtistsMonth.ifEmpty { prof.topArtistsOverall }
                    if (topList.isNotEmpty()) {
                        Text(
                            if (prof.topArtistsMonth.isNotEmpty()) "Топ за месяц" else "Топ за всё время",
                            color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            topList.take(6).joinToString(" · ") { "${it.name} (${it.plays})" },
                            color = Color.White.copy(alpha = 0.90f), fontSize = 12.sp, lineHeight = 17.sp
                        )
                    }
                    if (prof.recentTracks.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text("Последние скробблы", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(3.dp))
                        prof.recentTracks.take(4).forEach { t ->
                            Text("• ${t.artist} — ${t.title}", color = Color.White.copy(alpha = 0.78f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        } else {
            // Initial setup / edit credentials form
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "Подключи Last.fm — плеер загрузит всю твою историю прослушивания, топ артистов и избранное, чтобы AI DJ в эфире понимал твои вкусы.",
                    color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, lineHeight = 17.sp
                )
                Spacer(Modifier.height(12.dp))

                val fieldColors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                    focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = accent,
                    focusedContainerColor = Color.White.copy(alpha = 0.05f), unfocusedContainerColor = Color.White.copy(alpha = 0.03f)
                )

                OutlinedTextField(
                    value = userInput, onValueChange = { userInput = it },
                    label = { Text("Ник в Last.fm", fontSize = 12.sp) },
                    singleLine = true, shape = RoundedCornerShape(12.dp), colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = keyInput, onValueChange = { keyInput = it },
                    label = { Text("Last.fm API Key", fontSize = 12.sp) },
                    singleLine = true, shape = RoundedCornerShape(12.dp), colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Получить бесплатный API-ключ на last.fm/api →",
                    color = accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.last.fm/api/account/create"))) }
                    }.padding(vertical = 4.dp)
                )

                lfm.error?.let { err ->
                    Spacer(Modifier.height(6.dp))
                    Text(err, color = Color(0xFFF87171), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }

                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { LastFmStore.sync(userInput, keyInput) },
                        enabled = !lfm.isSyncing,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = accent)
                    ) {
                        if (lfm.isSyncing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF0A0B0F))
                            Spacer(Modifier.width(8.dp))
                            Text("Загружаю...", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold)
                        } else {
                            Text("Подключить", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold)
                        }
                    }
                    if (lfm.profile != null) {
                        OutlinedButton(onClick = { editingCreds = false }) {
                            Text("Назад", color = Color.White.copy(alpha = 0.85f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatChip(value: String, icon: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        icon()
        Text(value, color = Color.White.copy(alpha = 0.92f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(6.dp))
}

@Composable
internal fun <T> SegmentedChoice(options: List<Pair<T, String>>, selected: T, accent: Color, onSelect: (T) -> Unit) {
    val selIdx = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.07f)).padding(3.dp)
    ) {
        val count = options.size.coerceAtLeast(1)
        val slotW = maxWidth / count
        val indOffset by animateDpAsState(
            targetValue = slotW * selIdx,
            animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
            label = "segOff"
        )
        Box(
            Modifier.offset(x = indOffset).width(slotW).height(36.dp)
                .clip(RoundedCornerShape(9.dp)).background(accent)
        )
        Row(Modifier.fillMaxWidth().height(36.dp)) {
            options.forEach { (v, lbl) ->
                val sel = v == selected
                val txtCol by animateColorAsState(
                    if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.78f),
                    tween(220), label = "segTxt"
                )
                Box(
                    modifier = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(9.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onSelect(v) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(lbl, color = txtCol, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(title: String, sub: String, checked: Boolean, accent: Color, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF0A0B0F)))
    }
}

@Composable
private fun SliderRow(title: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>, accent: Color, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, color = Color.White, fontSize = 13.sp)
            Text(valueText, color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueModalSheet(st: DjUiState, accent: Color, onJump: (Int) -> Unit, onVibe: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Color(0xFF11141D), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Очередь микса (${st.queue.size})", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = { onVibe(); onDismiss() }) { Text("✨ Новый вайб", color = accent, fontWeight = FontWeight.Bold) }
            }
            Spacer(Modifier.height(8.dp))
            val start = (st.queueIndex - 2).coerceAtLeast(0)
            val slice = if (st.queue.isNotEmpty()) st.queue.subList(start, st.queue.size) else emptyList()
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                itemsIndexed(slice) { offset, tr ->
                    val realIdx = start + offset
                    val isCur = realIdx == st.queueIndex
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(if (isCur) accent.copy(alpha = 0.16f) else Color.Transparent)
                            .clickable { onJump(realIdx); onDismiss() }.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("${realIdx + 1}", color = if (isCur) accent else Color.White.copy(alpha = 0.4f), fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(30.dp))
                        Column(Modifier.weight(1f)) {
                            Text(tr.title, color = if (isCur) accent else Color.White, fontSize = 14.sp, fontWeight = if (isCur) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(tr.artist, color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (tr.bpm > 0f) Text("${tr.bpm.toInt()} BPM", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackInfoSheet(track: Track, spec: String, accent: Color, onMix: () -> Unit, onVibe: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Color(0xFF11141D), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 28.dp)) {
            Text(track.title, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(track.artist, fontSize = 14.sp, color = Color.White.copy(alpha = 0.65f))
            Spacer(Modifier.height(10.dp))
            Text(spec.ifEmpty { track.fileName }, fontSize = 12.sp, color = accent, fontWeight = FontWeight.SemiBold)
            Text("Файл: ${track.fileName}", fontSize = 11.sp, color = Color.White.copy(alpha = 0.45f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { onMix(); onDismiss() }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = accent)) {
                    Text("Свести сейчас", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold)
                }
                OutlinedButton(onClick = { onVibe(); onDismiss() }, modifier = Modifier.weight(1f)) {
                    Text("Сменить вайб", color = Color.White)
                }
            }
        }
    }
}
