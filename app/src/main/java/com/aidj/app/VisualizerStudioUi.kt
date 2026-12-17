package com.aidj.app

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VisualizerStudioSheet(
    accent: Color,
    secondary: Color,
    isPlaying: Boolean,
    onImportFile: () -> Unit,
    onExportRvis: (fileName: String, content: String) -> Unit,
    onEnterStage: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val cfg by VisualizerStore.config.collectAsState()
    val presets by VisualizerStore.presets.collectAsState()
    val shaderErr by VisualizerStore.lastShaderError.collectAsState()
    val activePreset = remember(cfg.activePresetId, presets) { VisualizerStore.activePreset(cfg, presets) }

    var activeTab by remember { mutableIntStateOf(0) } // 0 = Scenes, 1 = Tuning
    var selectedCat by remember { mutableStateOf(VisualizerCategory.ALL) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showSaveDialog by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<VisualizerPreset?>(null) }

    val filteredPresets = remember(presets, selectedCat, searchQuery) {
        val q = searchQuery.trim()
        presets.filter { p ->
            val catOk = selectedCat == VisualizerCategory.ALL || p.category == selectedCat
            val qOk = q.isEmpty() || p.name.contains(q, ignoreCase = true)
            catOk && qOk
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF10131C),
        contentColor = Color.White,
        scrimColor = Color.Black.copy(alpha = 0.28f)
    ) {
        BindWindowVolumeKeys(accent = accent)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.76f)
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(accent.copy(alpha = 0.16f))
                        .border(0.7.dp, accent.copy(alpha = 0.42f), RoundedCornerShape(11.dp)),
                    contentAlignment = Alignment.Center
                ) { IconVisualizer(accent, 19.dp) }

                Column(Modifier.weight(1f)) {
                    Text(
                        if (en) "Visualizer Studio" else "Студия визуализации",
                        color = Color.White,
                        fontSize = 17.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    Text(
                        if (cfg.isActive) "${activePreset.name} · OpenGL ES 3.0"
                        else (if (en) "Off · pick a mode below" else "Выключен · выбери режим ниже"),
                        color = if (cfg.isActive) accent else Color.White.copy(alpha = 0.54f),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .clickable {
                            Haptics.snap(ctx, view)
                            val p = VisualizerStore.randomPreset()
                            AppToast.show(p.name)
                        },
                    contentAlignment = Alignment.Center
                ) { IconMood(MoodIcon.DICE, accent, 16.dp) }

                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .clickable {
                            Haptics.tick(ctx, view)
                            onImportFile()
                        },
                    contentAlignment = Alignment.Center
                ) { IconPlus(Color.White, 16.dp) }
            }

            // Placement selector (Off / Background / Cover / Stage)
            SegmentedChoice(
                options = listOf(
                    VisualizerPlacement.OFF to (if (en) "Off" else "Выкл"),
                    VisualizerPlacement.BACKGROUND to (if (en) "Backdrop" else "Фон"),
                    VisualizerPlacement.COVER to (if (en) "Cover" else "Обложка"),
                    VisualizerPlacement.IMMERSIVE to (if (en) "Stage" else "Экран")
                ),
                selected = cfg.placement,
                accent = accent
            ) { pl ->
                Haptics.tick(ctx, view)
                VisualizerStore.update { it.copy(placement = pl) }
                if (pl == VisualizerPlacement.IMMERSIVE) {
                    onEnterStage()
                    onDismiss()
                }
            }

            // Error notice if imported GLSL failed to compile
            shaderErr?.let { err ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFF87171).copy(alpha = 0.14f))
                        .border(0.6.dp, Color(0xFFF87171).copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "GLSL: $err",
                        color = Color(0xFFFCA5A5),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .clickable { Haptics.tick(ctx, view); VisualizerStore.reportShaderError(null) },
                        contentAlignment = Alignment.Center
                    ) { IconClose(Color(0xFFFCA5A5), 13.dp) }
                }
            }

            // Two Studio Tabs: Scenes / Tuning
            SegmentedChoice(
                options = listOf(
                    0 to (if (en) "Scenes (${presets.size})" else "Сцены (${presets.size})"),
                    1 to (if (en) "Tuning & FX" else "Тюнинг и FX")
                ),
                selected = activeTab,
                accent = accent
            ) { t ->
                Haptics.tick(ctx, view)
                activeTab = t
            }

            // Tab Body
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (activeTab == 0) {
                    // Category filter row + Search toggle
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            items(VisualizerCategory.entries, key = { it.name }) { cat ->
                                val sel = selectedCat == cat
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(if (sel) accent else Color.White.copy(alpha = 0.07f))
                                        .clickable { Haptics.tick(ctx, view); selectedCat = cat }
                                        .padding(horizontal = 11.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        if (en) cat.en else cat.ru,
                                        color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.84f),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        Box(
                            Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(if (searchOpen) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.07f))
                                .clickable {
                                    Haptics.tick(ctx, view)
                                    searchOpen = !searchOpen
                                    if (!searchOpen) searchQuery = ""
                                },
                            contentAlignment = Alignment.Center
                        ) { IconSearch(if (searchOpen) accent else Color.White.copy(alpha = 0.80f), 15.dp) }
                    }

                    AnimatedVisibility(visible = searchOpen) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = {
                                Text(
                                    if (en) "Search scenes..." else "Поиск сцены...",
                                    color = Color.White.copy(alpha = 0.40f),
                                    fontSize = 12.5.sp
                                )
                            },
                            singleLine = true,
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        IconClose(Color.White.copy(alpha = 0.65f), 14.dp)
                                    }
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = accent,
                                unfocusedBorderColor = Color.White.copy(alpha = 0.16f),
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                cursorColor = accent
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // 2-column visual scene grid (no likes/dislikes)
                    if (filteredPresets.isEmpty()) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                if (selectedCat == VisualizerCategory.CUSTOM) {
                                    if (en) "No custom presets yet — import .glsl / .rvis or save your tuning"
                                    else "Своих пресетов пока нет — импортируй .glsl / .rvis или сохрани тюнинг"
                                } else {
                                    if (en) "Nothing found" else "Ничего не найдено"
                                },
                                color = Color.White.copy(alpha = 0.52f),
                                fontSize = 12.sp
                            )
                        }
                    } else {
                        val chunkedPresets = remember(filteredPresets) { filteredPresets.chunked(2) }
                        chunkedPresets.forEach { pair ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(9.dp)
                            ) {
                                pair.forEach { preset ->
                                    VisualizerSceneCard(
                                        preset = preset,
                                        selected = cfg.activePresetId == preset.id,
                                        accent = accent,
                                        secondary = secondary,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            Haptics.tick(ctx, view)
                                            VisualizerStore.selectPreset(preset.id, applyPresetDefaults = true)
                                        },
                                        onDelete = if (preset.isCustom) {
                                            { Haptics.snap(ctx, view); deleteCandidate = preset }
                                        } else null
                                    )
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }

                    // Auto-cycle + Import row
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.045f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SectionLabel(if (en) "Auto-cycle scenes" else "Автосмена сцен")
                        SegmentedChoice(
                            options = VisualizerAutoCycle.entries.map { it to (if (en) it.en else it.ru) },
                            selected = cfg.autoCycle,
                            accent = accent
                        ) { ac ->
                            Haptics.tick(ctx, view)
                            VisualizerStore.update { it.copy(autoCycle = ac) }
                        }

                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { Haptics.tick(ctx, view); onImportFile() },
                                shape = RoundedCornerShape(11.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier.weight(1f).height(40.dp)
                            ) {
                                Text(
                                    if (en) "Import .glsl / .rvis" else "Импорт .glsl / .rvis",
                                    color = accent,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    Haptics.tick(ctx, view)
                                    val safe = activePreset.name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "preset" }
                                    onExportRvis("$safe.rvis", VisualizerCodec.exportRvisJson(activePreset, cfg))
                                },
                                shape = RoundedCornerShape(11.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier.weight(0.85f).height(40.dp)
                            ) {
                                Text(
                                    if (en) "Export .rvis" else "Экспорт .rvis",
                                    color = Color.White,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                } else {
                    // Tuning & FX Tab
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.045f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SectionLabel(if (en) "Color Palette" else "Цветовая палитра")
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            items(VisualizerPalette.entries, key = { it.name }) { pal ->
                                val sel = cfg.palette == pal
                                val c1 = if (pal == VisualizerPalette.COVER) accent else Color(pal.primaryArgb)
                                val c2 = if (pal == VisualizerPalette.COVER) secondary else Color(pal.secondaryArgb)
                                Row(
                                    Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(if (sel) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.07f))
                                        .border(
                                            if (sel) 1.dp else 0.6.dp,
                                            if (sel) accent else Color.White.copy(alpha = 0.10f),
                                            RoundedCornerShape(50)
                                        )
                                        .clickable {
                                            Haptics.tick(ctx, view)
                                            VisualizerStore.update { it.copy(palette = pal) }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        Modifier
                                            .size(13.dp)
                                            .clip(CircleShape)
                                            .background(Brush.linearGradient(listOf(c1, c2)))
                                    )
                                    Text(
                                        if (en) pal.en else pal.ru,
                                        color = if (sel) accent else Color.White.copy(alpha = 0.86f),
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        SliderRow(
                            title = if (en) "Audio Reactivity" else "Реакция на звук",
                            valueText = String.format(Locale.US, "%.2fx", cfg.sensitivity),
                            value = cfg.sensitivity,
                            range = 0.40f..2.50f,
                            accent = accent
                        ) { v -> VisualizerStore.update { it.copy(sensitivity = (v * 20f).roundToInt() / 20f) } }

                        SliderRow(
                            title = if (en) "Motion Speed" else "Скорость движения",
                            valueText = String.format(Locale.US, "%.2fx", cfg.speed),
                            value = cfg.speed,
                            range = 0.25f..2.50f,
                            accent = accent
                        ) { v -> VisualizerStore.update { it.copy(speed = (v * 20f).roundToInt() / 20f) } }

                        SliderRow(
                            title = if (en) "Trail Persistence (Feedback)" else "Шлейф / Послесвечение",
                            valueText = "${(cfg.feedback * 100f).roundToInt()}%",
                            value = cfg.feedback,
                            range = 0.0f..0.96f,
                            accent = accent
                        ) { v -> VisualizerStore.update { it.copy(feedback = (v * 100f).roundToInt() / 100f) } }

                        SliderRow(
                            title = if (en) "Glow Brightness" else "Яркость свечения",
                            valueText = "${(cfg.brightness * 100f).roundToInt()}%",
                            value = cfg.brightness,
                            range = 0.35f..1.60f,
                            accent = accent
                        ) { v -> VisualizerStore.update { it.copy(brightness = (v * 20f).roundToInt() / 20f) } }

                        SliderRow(
                            title = if (en) "Overlay Opacity" else "Прозрачность слоя",
                            valueText = "${(cfg.opacity * 100f).roundToInt()}%",
                            value = cfg.opacity,
                            range = 0.25f..1.0f,
                            accent = accent
                        ) { v -> VisualizerStore.update { it.copy(opacity = (v * 20f).roundToInt() / 20f) } }
                    }

                    // Render performance settings
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.045f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SectionLabel(if (en) "Render Quality (GPU)" else "Качество рендера (GPU)")
                        SegmentedChoice(
                            options = VisualizerQuality.entries.map { it to (if (en) it.en else it.ru) },
                            selected = cfg.quality,
                            accent = accent
                        ) { q ->
                            Haptics.tick(ctx, view)
                            VisualizerStore.update { it.copy(quality = q) }
                        }
                        SectionLabel(if (en) "Frame Rate" else "Частота кадров")
                        SegmentedChoice(
                            options = listOf(30 to "30 FPS", 60 to "60 FPS"),
                            selected = if (cfg.targetFps <= 35) 30 else 60,
                            accent = accent
                        ) { fps ->
                            Haptics.tick(ctx, view)
                            VisualizerStore.update { it.copy(targetFps = fps) }
                        }
                    }

                    // Save & Reset actions
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { Haptics.tick(ctx, view); showSaveDialog = true },
                            colors = ButtonDefaults.buttonColors(containerColor = accent),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1.25f).height(42.dp)
                        ) {
                            Text(
                                if (en) "Save as Preset" else "Сохранить пресет",
                                color = Color(0xFF0A0B0F),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                Haptics.snap(ctx, view)
                                VisualizerStore.resetTuning()
                                AppToast.show(if (en) "Tuning reset" else "Параметры сброшены")
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(0.75f).height(42.dp)
                        ) {
                            Text(if (en) "Reset" else "Сброс", color = Color.White, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }

    if (showSaveDialog) {
        var nameInput by remember { mutableStateOf("${activePreset.name} Mix") }
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            containerColor = Color(0xFF141824),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text(if (en) "Save Visualizer Preset" else "Сохранить пресет", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { if (it.length <= 36) nameInput = it },
                    placeholder = { Text(if (en) "Preset name..." else "Название...", color = Color.White.copy(alpha = 0.4f)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.22f),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        cursorColor = accent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val saved = VisualizerStore.saveCurrentAsCustomPreset(nameInput)
                        showSaveDialog = false
                        if (saved != null) {
                            AppToast.show(if (en) "Saved «${saved.name}»" else "Сохранён «${saved.name}»")
                        }
                    },
                    enabled = nameInput.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = accent)
                ) { Text(if (en) "Save" else "Сохранить", color = Color(0xFF0A0B0F), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.7f))
                }
            }
        )
    }

    deleteCandidate?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            containerColor = Color(0xFF141824),
            titleContentColor = Color.White,
            textContentColor = Color.White.copy(alpha = 0.8f),
            title = { Text(if (en) "Delete custom preset?" else "Удалить пресет?", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = { Text("«${target.name}»") },
            confirmButton = {
                TextButton(onClick = {
                    VisualizerStore.deleteCustomPreset(target.id)
                    deleteCandidate = null
                }) { Text(if (en) "Delete" else "Удалить", color = Color(0xFFF87171), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.7f))
                }
            }
        )
    }
}

@Composable
private fun VisualizerSceneCard(
    preset: VisualizerPreset,
    selected: Boolean,
    accent: Color,
    secondary: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onDelete: (() -> Unit)? = null
) {
    val en = LocalStrings.current.isEn
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) accent.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.045f))
            .border(
                width = if (selected) 1.3.dp else 0.6.dp,
                color = if (selected) accent else Color.White.copy(alpha = 0.09f),
                shape = RoundedCornerShape(14.dp)
            )
            .clickable { onClick() }
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(68.dp)
                .background(Color(0xFF0A0D16))
        ) {
            VisualizerPresetPreviewArt(
                key = preset.builtInKey,
                isCustomGlsl = preset.customGlsl.isNotBlank(),
                accent = accent,
                secondary = secondary,
                modifier = Modifier.fillMaxSize()
            )
            if (selected) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(accent),
                    contentAlignment = Alignment.Center
                ) { IconCheck(Color(0xFF0A0B0F), 12.dp) }
            } else if (onDelete != null) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.60f))
                        .clickable { onDelete() },
                    contentAlignment = Alignment.Center
                ) { IconClose(Color(0xFFF87171), 11.dp) }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(
                text = preset.name,
                color = if (selected) accent else Color.White,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val tag = when {
                preset.customGlsl.isNotBlank() -> "GLSL Shader"
                preset.isCustom -> if (en) "Custom .rvis" else "Свой .rvis"
                else -> if (en) preset.category.en else preset.category.ru
            }
            Text(
                text = tag,
                color = Color.White.copy(alpha = 0.52f),
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun VisualizerPresetPreviewArt(
    key: String,
    isCustomGlsl: Boolean,
    accent: Color,
    secondary: Color,
    modifier: Modifier = Modifier
) {
    Spacer(
        modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val cx = w * 0.5f
            val cy = h * 0.5f
            val c1 = accent
            val c2 = Color(
                red = (secondary.red * 1.4f + 0.14f).coerceIn(0f, 1f),
                green = (secondary.green * 1.4f + 0.10f).coerceIn(0f, 1f),
                blue = (secondary.blue * 1.4f + 0.22f).coerceIn(0f, 1f),
                alpha = 1f
            )
            val bgBrush = Brush.radialGradient(listOf(c2.copy(alpha = 0.28f), Color(0xFF070910)), Offset(cx, cy), (w * 0.8f).coerceAtLeast(1f))
            val paths = ArrayList<Pair<Path, Stroke>>(6)
            var extraBrush1: Brush? = null
            var extraBrush2: Brush? = null
            val st1 = Stroke(1.6.dp.toPx())
            val st15 = Stroke(1.5.dp.toPx())
            val st2r = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
            val st22r = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round)
            val st18r = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round)

            when {
                isCustomGlsl -> {}
                key == "prism_lasers" -> {
                    for (k in 0..3) {
                        val p = Path()
                        for (i in 0..24) {
                            val x = (i / 24f) * w
                            val y = cy + sin(i * 0.45f + k * 1.4f) * h * (0.28f - k * 0.04f)
                            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                        }
                        paths.add(p to Stroke((2.2f - k * 0.3f).dp.toPx(), cap = StrokeCap.Round))
                    }
                }
                key == "nebula_ribbon" -> {
                    extraBrush1 = Brush.horizontalGradient(listOf(c2, c1, Color.White.copy(alpha = 0.85f)))
                    for (k in 0..3) {
                        val p = Path()
                        val yBase = h * (0.24f + k * 0.17f)
                        for (i in 0..20) {
                            val x = (i / 20f) * w
                            val y = yBase + sin(i * 0.5f + k * 1.2f) * h * 0.11f
                            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                        }
                        paths.add(p to st22r)
                    }
                }
                key == "liquid_plasma" -> {
                    extraBrush1 = Brush.radialGradient(listOf(c1.copy(alpha = 0.72f), Color.Transparent), Offset(w * 0.30f, h * 0.42f), (w * 0.45f).coerceAtLeast(1f))
                    extraBrush2 = Brush.radialGradient(listOf(c2.copy(alpha = 0.78f), Color.Transparent), Offset(w * 0.72f, h * 0.58f), (w * 0.48f).coerceAtLeast(1f))
                }
                key == "cyber_horizon" -> {
                    extraBrush1 = Brush.verticalGradient(listOf(c1, c2))
                }
                key == "kaleido_flux" -> {
                    for (i in 0 until 6) {
                        val a = i * (PI / 3.0)
                        val p = Path().apply {
                            moveTo(cx, cy)
                            lineTo(cx + cos(a - 0.22).toFloat() * h * 0.42f, cy + sin(a - 0.22).toFloat() * h * 0.42f)
                            lineTo(cx + cos(a + 0.22).toFloat() * h * 0.42f, cy + sin(a + 0.22).toFloat() * h * 0.42f)
                            close()
                        }
                        paths.add(p to st15)
                    }
                }
                key == "dual_scope" -> {
                    val p1 = Path(); val p2 = Path()
                    for (i in 0..32) {
                        val x = (i / 32f) * w
                        val y1 = cy + sin(i * 0.55f) * h * 0.28f
                        val y2 = cy + cos(i * 0.42f) * h * 0.22f
                        if (i == 0) { p1.moveTo(x, y1); p2.moveTo(x, y2) } else { p1.lineTo(x, y1); p2.lineTo(x, y2) }
                    }
                    paths.add(p2 to st18r)
                    paths.add(p1 to st22r)
                }
                key != "hyper_tunnel" && key != "solar_halo" && key != "vortex_rings" -> {
                    extraBrush1 = Brush.verticalGradient(listOf(c1, Color.White.copy(alpha = 0.9f), c2))
                }
            }

            onDrawBehind {
                drawRect(bgBrush)
                when {
                    isCustomGlsl -> {
                        drawArc(c1, -40f, 220f, false, Offset(cx - h * 0.34f, cy - h * 0.34f), Size(h * 0.68f, h * 0.68f), style = st2r)
                        drawArc(c2, 140f, 160f, false, Offset(cx - h * 0.20f, cy - h * 0.20f), Size(h * 0.40f, h * 0.40f), style = st2r)
                    }
                    key == "prism_lasers" -> {
                        for (k in paths.indices) {
                            val (p, st) = paths[k]
                            drawPath(p, if (k % 2 == 0) c1.copy(alpha = 0.9f) else c2.copy(alpha = 0.78f), style = st)
                        }
                        drawCircle(c1.copy(alpha = 0.75f), h * 0.22f, Offset(cx, cy), style = st1)
                    }
                    key == "hyper_tunnel" -> {
                        for (i in 1..5) {
                            drawCircle(if (i % 2 == 0) c1.copy(alpha = 0.85f) else c2.copy(alpha = 0.72f), h * (0.09f * i), Offset(cx, cy), style = st1)
                        }
                        val lw = 1.dp.toPx()
                        for (i in 0 until 8) {
                            val a = i * (PI / 4.0)
                            drawLine(c1.copy(alpha = 0.35f), Offset(cx, cy), Offset(cx + cos(a).toFloat() * w * 0.55f, cy + sin(a).toFloat() * h * 0.65f), lw)
                        }
                    }
                    key == "nebula_ribbon" -> {
                        val b = extraBrush1 ?: return@onDrawBehind
                        for ((p, st) in paths) drawPath(p, b, style = st)
                    }
                    key == "solar_halo" -> {
                        drawCircle(c1.copy(alpha = 0.22f), h * 0.26f, Offset(cx, cy))
                        drawCircle(c1, h * 0.24f, Offset(cx, cy), style = st2r)
                        val lw = 1.8.dp.toPx()
                        for (i in 0 until 20) {
                            val a = i * (2.0 * PI / 20.0)
                            val len = h * (0.29f + 0.14f * ((i * 7) % 4) / 3f)
                            drawLine(
                                if (i % 2 == 0) c1 else c2,
                                Offset(cx + cos(a).toFloat() * h * 0.24f, cy + sin(a).toFloat() * h * 0.24f),
                                Offset(cx + cos(a).toFloat() * len, cy + sin(a).toFloat() * len),
                                lw, StrokeCap.Round
                            )
                        }
                    }
                    key == "liquid_plasma" -> {
                        extraBrush1?.let { drawCircle(it, w * 0.45f, Offset(w * 0.30f, h * 0.42f)) }
                        extraBrush2?.let { drawCircle(it, w * 0.48f, Offset(w * 0.72f, h * 0.58f)) }
                    }
                    key == "cyber_horizon" -> {
                        val hy = h * 0.54f
                        extraBrush1?.let { drawCircle(it, h * 0.22f, Offset(cx, hy - h * 0.10f)) }
                        drawRect(Color(0xFF090B14), Offset(0f, hy), Size(w, h - hy))
                        drawLine(c1, Offset(0f, hy), Offset(w, hy), 1.6.dp.toPx())
                        val lw1 = 1.1.dp.toPx(); val lw2 = 1.dp.toPx()
                        for (i in -3..3) drawLine(c2.copy(alpha = 0.65f), Offset(cx + i * w * 0.08f, hy), Offset(cx + i * w * 0.26f, h), lw1)
                        for (row in 1..3) {
                            val y = hy + (h - hy) * (row / 3.2f)
                            drawLine(c1.copy(alpha = 0.45f), Offset(0f, y), Offset(w, y), lw2)
                        }
                    }
                    key == "kaleido_flux" -> {
                        for (i in paths.indices) {
                            val (p, st) = paths[i]
                            drawPath(p, if (i % 2 == 0) c1.copy(alpha = 0.65f) else c2.copy(alpha = 0.55f), style = st)
                        }
                    }
                    key == "vortex_rings" -> {
                        for (i in 1..4) {
                            val r = h * (0.11f * i)
                            drawArc(if (i % 2 == 0) c1 else c2, startAngle = i * 48f, sweepAngle = 250f, useCenter = false, topLeft = Offset(cx - r, cy - r), size = Size(r * 2f, r * 2f), style = st2r)
                        }
                    }
                    key == "dual_scope" -> {
                        if (paths.size >= 2) {
                            drawPath(paths[0].first, c2.copy(alpha = 0.80f), style = paths[0].second)
                            drawPath(paths[1].first, c1, style = paths[1].second)
                        }
                    }
                    else -> {
                        val b = extraBrush1 ?: return@onDrawBehind
                        val n = 14
                        val slot = w / n
                        val bw = slot * 0.55f
                        val cr = CornerRadius(bw * 0.5f)
                        for (i in 0 until n) {
                            val amp = 0.25f + 0.60f * kotlin.math.abs(sin((i + 1) * 0.65f))
                            val bh = h * 0.72f * amp
                            val x = i * slot + (slot - bw) * 0.5f
                            drawRoundRect(b, Offset(x, cy - bh * 0.5f), Size(bw, bh), cr)
                        }
                    }
                }
            }
        }
    )
}

@Composable
fun VisualizerStageOverlay(
    unified: UnifiedPlayerState,
    cfg: VisualizerConfig,
    preset: VisualizerPreset,
    accent: Color,
    secondary: Color,
    isUiActive: Boolean,
    keepAliveWhenPaused: Boolean,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onOpenStudio: () -> Unit,
    onClose: () -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var hudVisible by remember { mutableStateOf(true) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures { hudVisible = !hudVisible }
            }
    ) {
        VisualizerSurfaceView(
            preset = preset,
            config = cfg,
            accent = accent,
            secondary = secondary,
            isPlaying = unified.isPlaying,
            isUiActive = isUiActive,
            keepAliveWhenPaused = keepAliveWhenPaused,
            modifier = Modifier.fillMaxSize()
        )

        // Top minimal HUD
        AnimatedVisibility(
            visible = hudVisible,
            enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { -it / 2 },
            exit = fadeOut(tween(180)) + slideOutVertically(tween(180)) { -it / 2 },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.58f))
                        .border(0.7.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(50))
                        .clickable { Haptics.tick(ctx, view); onOpenStudio() }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    IconVisualizer(accent, 16.dp)
                    Text(
                        preset.name,
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                        .clickable {
                            Haptics.snap(ctx, view)
                            val p = VisualizerStore.nextPreset()
                            AppToast.show(p.name)
                        },
                    contentAlignment = Alignment.Center
                ) { IconMood(MoodIcon.DICE, accent, 15.dp) }

                Spacer(Modifier.weight(1f))

                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.58f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                        .clickable { Haptics.tick(ctx, view); onClose() },
                    contentAlignment = Alignment.Center
                ) { IconClose(Color.White, 15.dp) }
            }
        }

        // Bottom minimal floating transport pill
        AnimatedVisibility(
            visible = hudVisible,
            enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 2 },
            exit = fadeOut(tween(180)) + slideOutVertically(tween(180)) { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xFF0E111A).copy(alpha = 0.72f))
                    .border(0.7.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(22.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                unified.matchedLocalTrack?.let { tr ->
                    TrackThumb(tr, accent, 42.dp)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        unified.title,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        unified.artist,
                        color = Color.White.copy(alpha = 0.68f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    Modifier.size(36.dp).clip(CircleShape).clickable { Haptics.tick(ctx, view); onPrev() },
                    contentAlignment = Alignment.Center
                ) { IconPrev(Color.White, 18.dp) }
                Box(
                    Modifier.size(42.dp).clip(CircleShape).background(accent).clickable { Haptics.snap(ctx, view); onTogglePlay() },
                    contentAlignment = Alignment.Center
                ) {
                    MorphingPlayPauseIcon(isPlaying = unified.isPlaying, tint = Color(0xFF0A0B0F), size = 20.dp)
                }
                Box(
                    Modifier.size(36.dp).clip(CircleShape).clickable { Haptics.tick(ctx, view); onNext() },
                    contentAlignment = Alignment.Center
                ) { IconNext(Color.White, 18.dp) }
            }
        }
    }
}
