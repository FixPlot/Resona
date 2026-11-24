package com.aidj.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 26.dp)) {
            SegmentedChoice(listOf(0 to "Микшер", 1 to "Тема и фон"), tab, accent) { tab = it }
            Spacer(Modifier.height(16.dp))
            Column(Modifier.fillMaxWidth().heightIn(max = 470.dp).verticalScroll(rememberScrollState())) {
                if (tab == 0) {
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
                } else {
                    SectionLabel("Цветовая палитра")
                    SegmentedChoice(listOf(ThemeColorMode.COVER to "Обложка", ThemeColorMode.MATERIAL_YOU to "Material You", ThemeColorMode.AMOLED to "AMOLED"), theme.colorMode, accent) { m -> ThemeStore.update { it.copy(colorMode = m) } }
                    Spacer(Modifier.height(12.dp))
                    SectionLabel("Стиль фона")
                    SegmentedChoice(listOf(BgStyle.BLUR_COVER to "Размытие", BgStyle.GRADIENT to "Градиент", BgStyle.SOLID to "Тёмный"), theme.bgStyle, accent) { b -> ThemeStore.update { it.copy(bgStyle = b) } }
                    Spacer(Modifier.height(10.dp))
                    if (theme.bgStyle == BgStyle.BLUR_COVER) {
                        SliderRow("Сила размытия фона", "${theme.blurDp.toInt()} dp", theme.blurDp, 8f..64f, accent) { v -> ThemeStore.update { it.copy(blurDp = v) } }
                    }
                    if (theme.bgStyle != BgStyle.SOLID) {
                        SliderRow("Насыщенность градиента", "${(theme.gradientTint * 100).toInt()}%", theme.gradientTint, 0f..1f, accent) { v -> ThemeStore.update { it.copy(gradientTint = v) } }
                        SliderRow("Затемнение (читаемость)", "${(theme.scrimDarkness * 100).toInt()}%", theme.scrimDarkness, 0.15f..0.85f, accent) { v -> ThemeStore.update { it.copy(scrimDarkness = v) } }
                        ToggleRow("Диагональный градиент", "Мягкий угловой перелив вместо вертикального", theme.gradientAngled, accent) { v -> ThemeStore.update { it.copy(gradientAngled = v) } }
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
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun <T> SegmentedChoice(options: List<Pair<T, String>>, selected: T, accent: Color, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.07f)).padding(3.dp)) {
        options.forEach { (v, lbl) ->
            val sel = v == selected
            Box(
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                    .background(if (sel) accent else Color.Transparent)
                    .clickable { onSelect(v) }.padding(vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) { Text(lbl, color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.78f), fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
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
