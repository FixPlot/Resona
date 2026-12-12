package com.aidj.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class EditorTab { TEXT, SYNC, TIMING }
private enum class SyncGranularity { LINE, WORD, SYLLABLE }
private enum class SyncLayer { LEAD, BG }

@Composable
private fun EdIconPlayPause(isPlaying: Boolean, tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        if (isPlaying) {
            val bw = w * 0.24f
            drawRect(tint, topLeft = Offset(w * 0.20f, h * 0.16f), size = androidx.compose.ui.geometry.Size(bw, h * 0.68f))
            drawRect(tint, topLeft = Offset(w * 0.56f, h * 0.16f), size = androidx.compose.ui.geometry.Size(bw, h * 0.68f))
        } else {
            val p = Path().apply {
                moveTo(w * 0.24f, h * 0.14f)
                lineTo(w * 0.86f, h * 0.50f)
                lineTo(w * 0.24f, h * 0.86f)
                close()
            }
            drawPath(p, tint)
        }
    }
}

@Composable
private fun EdIconUndo(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val st = w * 0.12f
        val p = Path().apply {
            moveTo(w * 0.34f, h * 0.22f)
            lineTo(w * 0.14f, h * 0.40f)
            lineTo(w * 0.34f, h * 0.58f)
        }
        drawPath(p, tint, style = Stroke(st, cap = StrokeCap.Round))
        drawArc(tint, startAngle = -140f, sweepAngle = 240f, useCenter = false, topLeft = Offset(w * 0.22f, h * 0.28f), size = androidx.compose.ui.geometry.Size(w * 0.62f, h * 0.56f), style = Stroke(st, cap = StrokeCap.Round))
    }
}

@Composable
fun LyricsEditorScreen(
    track: Track,
    visuals: TrackVisuals,
    initialLyrics: TrackLyrics?,
    theme: ThemeConfig,
    bgTop: Color,
    bgMid: Color,
    accent: Color,
    onExportFile: (fileName: String, content: String) -> Unit,
    onClose: () -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val st by DjEngine.state.collectAsState()

    var draft by remember(track.id) {
        mutableStateOf(LyricsEditorCodec.fromTrackLyrics(initialLyrics, null))
    }
    var userEdited by remember(track.id) { mutableStateOf(false) }
    var draftLoadRev by remember(track.id) { mutableIntStateOf(0) }
    LaunchedEffect(track.id) {
        if (initialLyrics == null || !initialLyrics.hasLyrics) {
            val raw = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                LyricsLoader.loadRawText(ctx, track)
            }
            if (!raw.isNullOrBlank() && !userEdited) {
                draft = LyricsEditorCodec.fromTrackLyrics(initialLyrics, raw)
                draftLoadRev++
            }
        }
    }
    var activeTab by remember { mutableStateOf(EditorTab.TEXT) }
    var speed by remember(track.id) { mutableFloatStateOf(1.0f) }
    LaunchedEffect(track.id) { DjEngine.setEditorPlaybackSpeed(1.0f) }
    var posMs by remember { mutableLongStateOf(DjEngine.currentPositionMs()) }
    var showPreview by remember { mutableStateOf(false) }
    var showExportMenu by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    // Poll real playback clock smoothly at 30fps while editor is open and foregrounded
    val isForeground = LocalAppForeground.current
    LaunchedEffect(isForeground) {
        if (!isForeground) return@LaunchedEffect
        while (isActive) {
            posMs = DjEngine.currentPositionMs()
            delay(33L)
        }
    }

    // Always restore 1.0x speed when closing editor
    DisposableEffect(Unit) {
        onDispose { DjEngine.setEditorPlaybackSpeed(1.0f) }
    }

    fun setSpeed(s: Float) {
        speed = s
        DjEngine.setEditorPlaybackSpeed(s)
    }

    val durMs = st.durationMs.takeIf { it > 0L } ?: track.durationMs.coerceAtLeast(1L)
    val hasCustom = remember(track.id, saving) { LyricsLoader.hasCustomLyrics(ctx, track.id) }

    Box(Modifier.fillMaxSize().background(Color(0xFF0C0F17)).statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            // Top bar
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f))
                        .clickable { Haptics.tick(ctx, view); onClose() },
                    contentAlignment = Alignment.Center
                ) { IconClose(Color.White, 14.dp) }

                Column(Modifier.weight(1f)) {
                    Text(if (en) "Lyrics Studio" else "Редактор текста", color = Color.White, fontSize = 15.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text("${track.artist} — ${track.title}", color = Color.White.copy(alpha = 0.56f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                Box(
                    Modifier.clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.08f))
                        .clickable { Haptics.tick(ctx, view); showPreview = true }
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) { Text(if (en) "Preview" else "Превью", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold) }

                Box {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f))
                            .clickable { Haptics.tick(ctx, view); showExportMenu = true },
                        contentAlignment = Alignment.Center
                    ) { Text("⋮", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold) }

                    DropdownMenu(expanded = showExportMenu, onDismissRequest = { showExportMenu = false }, containerColor = Color(0xFF171C29)) {
                        val safeName = "${track.artist} - ${track.title}".replace(Regex("[\\\\/:*?\"<>|]"), "_").take(64)
                        DropdownMenuItem(
                            text = { Text(if (en) "Export .ttml (Spicy / Apple)" else "Экспорт .ttml (послоговый)", color = Color.White, fontSize = 13.sp) },
                            onClick = { showExportMenu = false; onExportFile("$safeName.ttml", LyricsEditorCodec.toTtml(draft, durMs)) }
                        )
                        DropdownMenuItem(
                            text = { Text(if (en) "Export .lrc" else "Экспорт .lrc", color = Color.White, fontSize = 13.sp) },
                            onClick = { showExportMenu = false; onExportFile("$safeName.lrc", LyricsEditorCodec.toLrc(draft, track)) }
                        )
                        if (hasCustom) {
                            DropdownMenuItem(
                                text = { Text(if (en) "Reset to Online version" else "Сбросить к онлайн-версии", color = Color(0xFFF87171), fontSize = 13.sp) },
                                onClick = { showExportMenu = false; confirmReset = true }
                            )
                        }
                    }
                }

                Button(
                    onClick = {
                        if (draft.lines.isEmpty()) { AppToast.show(if (en) "Add some text first" else "Сначала добавь текст", isError = true); return@Button }
                        Haptics.snap(ctx, view); saving = true
                        scope.launch {
                            try {
                                val ttml = LyricsEditorCodec.toTtml(draft, durMs)
                                val fallbackLrc = LyricsEditorCodec.toLrc(draft, track)
                                val ok = LyricsLoader.saveEditedLyrics(ctx, track.id, ttml, fallbackLrc)
                                AppToast.show(if (ok) (if (en) "Lyrics saved" else "Текст сохранён") else (if (en) "Save failed" else "Ошибка сохранения"), isError = !ok)
                                if (ok) onClose()
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                AppToast.show(if (en) "Save failed" else "Ошибка сохранения", isError = true)
                            } finally {
                                saving = false
                            }
                        }
                    },
                    enabled = !saving,
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(34.dp)
                ) { Text(if (en) "Save" else "Сохр.", color = Color(0xFF0A0B0F), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold) }
            }

            // 3 Studio Tabs
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.05f)).padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    EditorTab.TEXT to (if (en) "Text" else "Текст"),
                    EditorTab.SYNC to (if (en) "Tap-Sync" else "Синхрон"),
                    EditorTab.TIMING to (if (en) "Timings" else "Тайминги")
                ).forEach { (tab, label) ->
                    val sel = activeTab == tab
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                            .background(if (sel) accent else Color.Transparent)
                            .clickable { Haptics.tick(ctx, view); activeTab = tab }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) { Text(label, color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.72f), fontSize = 12.5.sp, fontWeight = FontWeight.Bold) }
                }
            }

            // Tab content area
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (activeTab) {
                    EditorTab.TEXT -> EditorTextTab(draft = draft, accent = accent, loadRev = draftLoadRev, onChange = { userEdited = true; draft = it })
                    EditorTab.SYNC -> EditorSyncTab(draft = draft, posMs = posMs, accent = accent, onUpdate = { fn -> userEdited = true; draft = fn(draft) })
                    EditorTab.TIMING -> EditorTimingTab(draft = draft, posMs = posMs, accent = accent, onChange = { userEdited = true; draft = it })
                }
            }

            // Pinned Mini-Transport bar
            EditorMiniTransport(
                posMs = posMs, durMs = durMs, isPlaying = st.isPlaying, speed = speed, accent = accent,
                onSeek = { DjEngine.seekTo(it.coerceIn(0L, durMs)) },
                onTogglePlay = { DjEngine.togglePlay(ctx) },
                onSpeedChange = { setSpeed(it) }
            )
        }

        // Live full LyricsOverlay preview
        if (showPreview) {
            val previewLyrics = remember(draft, durMs) { LyricsEditorCodec.toPreviewLyrics(draft, durMs) }
            Box(Modifier.fillMaxSize()) {
                LyricsOverlay(
                    track = track, visuals = visuals, lyrics = previewLyrics, theme = theme,
                    isPlaying = st.isPlaying, bgTop = bgTop, bgMid = bgMid, accent = accent,
                    onSeek = { DjEngine.seekTo(it) }, onImportLrc = {}, onRefresh = {}, onHardRefresh = {},
                    onOpenEditor = { showPreview = false },
                    onClose = { showPreview = false }
                )
            }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            containerColor = Color(0xFF151924), titleContentColor = Color.White, textContentColor = Color.White.copy(alpha = 0.8f),
            title = { Text(if (en) "Reset custom lyrics?" else "Сбросить свой текст?", fontWeight = FontWeight.Bold) },
            text = { Text(if (en) "Your edited version will be deleted and online lyrics will be loaded." else "Отредактированная версия будет удалена, и загрузится онлайн-текст.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    LyricsLoader.resetCustomLyrics(ctx, track.id)
                    AppToast.show(if (en) "Reset to online" else "Сброшено к онлайн-версии")
                    onClose()
                }) { Text(if (en) "Reset" else "Сбросить", color = Color(0xFFF87171), fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.7f)) } }
        )
    }
}

@Composable
private fun EditorMiniTransport(
    posMs: Long, durMs: Long, isPlaying: Boolean, speed: Float, accent: Color,
    onSeek: (Long) -> Unit, onTogglePlay: () -> Unit, onSpeedChange: (Float) -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    Column(
        Modifier.fillMaxWidth().background(Color(0xFF131722))
            .border(0.6.dp, Color.White.copy(alpha = 0.10f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(LyricsEditorCodec.fmtMs(posMs), color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Slider(
                value = (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f),
                onValueChange = { onSeek((it * durMs).toLong()) },
                colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = Color.White.copy(alpha = 0.16f)),
                modifier = Modifier.weight(1f).height(24.dp)
            )
            Text(fmtTime(durMs), color = Color.White.copy(alpha = 0.55f), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                TransportChip("-5с") { Haptics.tick(ctx, view); onSeek(posMs - 5000L) }
                TransportChip("-1.5с") { Haptics.tick(ctx, view); onSeek(posMs - 1500L) }
                Box(
                    Modifier.size(38.dp).clip(CircleShape).background(accent).clickable { Haptics.snap(ctx, view); onTogglePlay() },
                    contentAlignment = Alignment.Center
                ) { EdIconPlayPause(isPlaying, Color(0xFF0A0B0F), 18.dp) }
                TransportChip("+1.5с") { Haptics.tick(ctx, view); onSeek(posMs + 1500L) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(0.5f to "0.5×", 0.75f to "0.75×", 1.0f to "1×").forEach { (sp, lbl) ->
                    val sel = kotlin.math.abs(speed - sp) < 0.02f
                    Box(
                        Modifier.clip(RoundedCornerShape(8.dp))
                            .background(if (sel) accent else Color.White.copy(alpha = 0.08f))
                            .clickable { Haptics.tick(ctx, view); onSpeedChange(sp) }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) { Text(lbl, color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.85f), fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
}

@Composable
private fun TransportChip(label: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.08f))
            .clickable { onClick() }.padding(horizontal = 9.dp, vertical = 7.dp)
    ) { Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
}

@Composable
private fun EditorTextTab(
    draft: EditDraft,
    accent: Color,
    loadRev: Int = 0,
    onChange: (EditDraft) -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var plainMode by remember(loadRev) { mutableStateOf(draft.lines.isEmpty()) }
    var plainText by remember(plainMode, loadRev) { mutableStateOf(LyricsEditorCodec.draftToPlainText(draft)) }
    var editingLineIdx by remember { mutableStateOf<Int?>(null) }
    var sylDialogLineIdx by remember { mutableStateOf<Int?>(null) }
    var bgDialogLineIdx by remember { mutableStateOf<Int?>(null) }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(false to (if (en) "Line Cards" else "Карточки"), true to (if (en) "Plain Text" else "Сплошной")).forEach { (isPl, lbl) ->
                val sel = plainMode == isPl
                Box(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(if (sel) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f))
                        .border(0.7.dp, if (sel) accent else Color.White.copy(alpha = 0.10f), RoundedCornerShape(50))
                        .clickable {
                            Haptics.tick(ctx, view)
                            if (plainMode && !isPl) onChange(LyricsEditorCodec.plainTextToDraft(plainText, draft))
                            else if (!plainMode && isPl) plainText = LyricsEditorCodec.draftToPlainText(draft)
                            plainMode = isPl
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) { Text(lbl, color = if (sel) accent else Color.White.copy(alpha = 0.78f), fontSize = 11.5.sp, fontWeight = FontWeight.Bold) }
            }
            Spacer(Modifier.weight(1f))
            if (!plainMode && draft.lines.isNotEmpty()) {
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.08f))
                        .clickable {
                            Haptics.snap(ctx, view)
                            onChange(draft.copy(lines = draft.lines.map { l ->
                                if (l.syllables.isEmpty()) l.copy(syllables = LyricsEditorCodec.splitTextToSyllables(l.text)) else l
                            }))
                            AppToast.show(if (en) "All lines split into syllables" else "Все строки разбиты на слоги")
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) { Text(if (en) "Auto-Syllables" else "Авто-слоги", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            }
        }

        if (plainMode) {
            Text(
                if (en) "Hints: '> line' = Duet Right (V2) · 'bg: line' or '(line)' = Back-vocal · 'sa/cri/fice' = Syllables"
                else "Подсказки: '> строка' = дуэт справа (V2) · 'bg: строка' или '(строка)' = бэк-вокал · 'сло/ги' = перенос слогов",
                color = Color.White.copy(alpha = 0.56f), fontSize = 10.5.sp, lineHeight = 14.sp
            )
            OutlinedTextField(
                value = draft.songwriters,
                onValueChange = { onChange(draft.copy(songwriters = it)) },
                label = { Text(if (en) "Songwriters (optional, comma-separated)" else "Авторы песни (необяз., через запятую)", fontSize = 11.5.sp) },
                singleLine = true, shape = RoundedCornerShape(11.dp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.16f), focusedTextColor = Color.White, unfocusedTextColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = plainText,
                onValueChange = {
                    plainText = it
                    onChange(LyricsEditorCodec.plainTextToDraft(it, draft))
                },
                placeholder = { Text(if (en) "Paste or type lyrics here..." else "Вставь или напиши текст песни...", color = Color.White.copy(alpha = 0.35f)) },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.16f), focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedContainerColor = Color.White.copy(alpha = 0.03f), unfocusedContainerColor = Color.White.copy(alpha = 0.03f)),
                modifier = Modifier.weight(1f).fillMaxWidth().padding(bottom = 6.dp)
            )
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 14.dp)) {
                itemsIndexed(draft.lines, key = { kIdx, l -> "${l.id}_$kIdx" }) { idx, line ->
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
                            .background(Color.White.copy(alpha = 0.045f))
                            .border(0.6.dp, if (line.isRight) accent.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.09f), RoundedCornerShape(13.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("${idx + 1}", color = Color.White.copy(alpha = 0.40f), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            Text(
                                text = if (line.syllables.isNotEmpty()) LyricsEditorCodec.joinSylWithSlashes(line.syllables) else line.text,
                                color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.Bold,
                                textAlign = if (line.isRight) TextAlign.End else TextAlign.Start,
                                modifier = Modifier.weight(1f).clickable { editingLineIdx = idx }
                            )
                        }

                        if (line.bgVocals.isNotEmpty()) {
                            line.bgVocals.forEachIndexed { bIdx, bg ->
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.05f)).padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("BG: ${bg.text}", color = accent.copy(alpha = 0.88f), fontSize = 11.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                                    Text("×", color = Color(0xFFF87171), fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable {
                                        if (idx in draft.lines.indices && bIdx in line.bgVocals.indices) {
                                            val nextBgs = line.bgVocals.toMutableList().apply { removeAt(bIdx) }
                                            onChange(draft.copy(lines = draft.lines.toMutableList().apply { this[idx] = line.copy(bgVocals = nextBgs) }))
                                        }
                                    }.padding(horizontal = 6.dp))
                                }
                            }
                        }

                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            MiniPill(if (line.isRight) "V2 →" else "← V1", if (line.isRight) accent else Color.White.copy(alpha = 0.78f)) {
                                if (idx in draft.lines.indices) {
                                    Haptics.tick(ctx, view)
                                    onChange(draft.copy(lines = draft.lines.toMutableList().apply { this[idx] = line.copy(isRight = !line.isRight) }))
                                }
                            }
                            MiniPill(if (en) "+ BG" else "+ Бэк", Color.White.copy(alpha = 0.82f)) { Haptics.tick(ctx, view); bgDialogLineIdx = idx }
                            MiniPill(if (en) "Syl (${line.syllables.size})" else "Слоги (${line.syllables.size})", accent) { Haptics.tick(ctx, view); sylDialogLineIdx = idx }
                            Spacer(Modifier.weight(1f))
                            if (idx > 0) MiniPill("↑", Color.White.copy(alpha = 0.7f)) {
                                if (idx in 1 until draft.lines.size) onChange(draft.copy(lines = draft.lines.toMutableList().apply { val t = removeAt(idx); add(idx - 1, t) }))
                            }
                            if (idx < draft.lines.lastIndex) MiniPill("↓", Color.White.copy(alpha = 0.7f)) {
                                if (idx in 0 until draft.lines.lastIndex) onChange(draft.copy(lines = draft.lines.toMutableList().apply { val t = removeAt(idx); add(idx + 1, t) }))
                            }
                            MiniPill("⧉", Color.White.copy(alpha = 0.7f)) {
                                if (idx in draft.lines.indices) onChange(draft.copy(lines = draft.lines.toMutableList().apply { add(idx + 1, line.copy(id = LyricsEditorCodec.nextId(), startMs = -1L, endMs = -1L, syllables = line.syllables.map { it.copy(startMs = -1L, endMs = -1L) })) }))
                            }
                            MiniPill("×", Color(0xFFF87171)) {
                                if (idx in draft.lines.indices) onChange(draft.copy(lines = draft.lines.toMutableList().apply { removeAt(idx) }))
                            }
                        }
                    }
                }

                item {
                    OutlinedButton(
                        onClick = {
                            Haptics.tick(ctx, view)
                            val newList = draft.lines + EditLine(id = LyricsEditorCodec.nextId(), text = if (en) "New line" else "Новая строка")
                            onChange(draft.copy(lines = newList))
                            editingLineIdx = newList.lastIndex
                        },
                        shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
                    ) { Text(if (en) "+ Add line" else "+ Добавить строку", color = accent, fontWeight = FontWeight.Bold) }
                }
            }
        }
    }

    // Inline text edit dialog
    editingLineIdx?.let { idx ->
        val line = draft.lines.getOrNull(idx) ?: return@let
        var txt by remember(idx) { mutableStateOf(line.text) }
        AlertDialog(
            onDismissRequest = { editingLineIdx = null },
            containerColor = Color(0xFF151924), titleContentColor = Color.White,
            title = { Text(if (en) "Edit Line" else "Правка строки", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(txt, { txt = it }, singleLine = false, maxLines = 3, colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.2f), focusedTextColor = Color.White, unfocusedTextColor = Color.White), modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                TextButton(onClick = {
                    val c = txt.trim()
                    if (c.isNotEmpty()) {
                        val updatedSyls = if (line.syllables.isNotEmpty()) LyricsEditorCodec.splitTextToSyllables(c) else emptyList()
                        onChange(draft.copy(lines = draft.lines.toMutableList().apply { this[idx] = line.copy(text = c, syllables = updatedSyls) }))
                    }
                    editingLineIdx = null
                }) { Text(if (en) "OK" else "Готово", color = accent, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { editingLineIdx = null }) { Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.7f)) } }
        )
    }

    // Add background vocal dialog
    bgDialogLineIdx?.let { idx ->
        val line = draft.lines.getOrNull(idx) ?: return@let
        var bgTxt by remember(idx) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { bgDialogLineIdx = null },
            containerColor = Color(0xFF151924), titleContentColor = Color.White,
            title = { Text(if (en) "Add Back-Vocal" else "Добавить бэк-вокал", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(bgTxt, { bgTxt = it }, placeholder = { Text(if (en) "e.g. Never gonna die" else "Например: Never gonna die", fontSize = 12.sp) }, colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.2f), focusedTextColor = Color.White, unfocusedTextColor = Color.White), modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                TextButton(onClick = {
                    val c = bgTxt.trim()
                    if (c.isNotEmpty()) {
                        val bSyls = LyricsEditorCodec.splitTextToSyllables(c)
                        val newBg = EditBg(text = LyricsEditorCodec.joinSylText(bSyls).ifEmpty { c }, syllables = bSyls)
                        onChange(draft.copy(lines = draft.lines.toMutableList().apply { this[idx] = line.copy(bgVocals = line.bgVocals + newBg) }))
                    }
                    bgDialogLineIdx = null
                }) { Text(if (en) "Add" else "Добавить", color = accent, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { bgDialogLineIdx = null }) { Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.7f)) } }
        )
    }

    // Syllable splitter dialog (auto + manual slash editing)
    sylDialogLineIdx?.let { idx ->
        val line = draft.lines.getOrNull(idx) ?: return@let
        var slashStr by remember(idx) {
            mutableStateOf(
                if (line.syllables.isNotEmpty()) LyricsEditorCodec.joinSylWithSlashes(line.syllables)
                else LyricsEditorCodec.joinSylWithSlashes(LyricsEditorCodec.splitTextToSyllables(line.text))
            )
        }
        AlertDialog(
            onDismissRequest = { sylDialogLineIdx = null },
            containerColor = Color(0xFF151924), titleContentColor = Color.White,
            title = { Text(if (en) "Syllable Splits" else "Разбивка на слоги", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (en) "Put '/' where a syllable splits (e.g. sa/cri/fice)" else "Ставь '/' на границе слога (напр. sa/cri/fice или до/-о/-о)", color = Color.White.copy(alpha = 0.65f), fontSize = 11.5.sp)
                    OutlinedTextField(slashStr, { slashStr = it }, maxLines = 3, colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = Color.White.copy(alpha = 0.2f), focusedTextColor = Color.White, unfocusedTextColor = Color.White), modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MiniPill(if (en) "Auto-Syllables" else "Авто-слоги", accent) { slashStr = LyricsEditorCodec.joinSylWithSlashes(LyricsEditorCodec.splitTextToSyllables(line.text)) }
                        MiniPill(if (en) "Words only" else "По словам", Color.White.copy(alpha = 0.8f)) { slashStr = line.text.replace("/", "") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val syls = LyricsEditorCodec.splitTextToSyllables(slashStr)
                    val clean = LyricsEditorCodec.joinSylText(syls).ifEmpty { line.text }
                    onChange(draft.copy(lines = draft.lines.toMutableList().apply { this[idx] = line.copy(text = clean, syllables = syls) }))
                    sylDialogLineIdx = null
                }) { Text(if (en) "Apply" else "Применить", color = accent, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { sylDialogLineIdx = null }) { Text(if (en) "Cancel" else "Отмена", color = Color.White.copy(alpha = 0.7f)) } }
        )
    }
}

@Composable
private fun MiniPill(text: String, tint: Color, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(7.dp)).background(Color.White.copy(alpha = 0.08f))
            .clickable { onClick() }.padding(horizontal = 7.dp, vertical = 4.dp)
    ) { Text(text, color = tint, fontSize = 10.5.sp, fontWeight = FontWeight.Bold) }
}

private data class SyncTokenRef(
    val lineIdx: Int,
    val bgIdx: Int, // -1 = lead vocal, >=0 = bgVocal index
    val sylIdx: Int, // -1 = whole line/bg, >=0 = syllable/word index
    val label: String,
    val startMs: Long,
    val endMs: Long
)

private fun readTokenTiming(draft: EditDraft, tk: SyncTokenRef): Pair<Long, Long> {
    val line = draft.lines.getOrNull(tk.lineIdx) ?: return -1L to -1L
    return if (tk.bgIdx < 0) {
        if (tk.sylIdx < 0) line.startMs to line.endMs
        else line.syllables.getOrNull(tk.sylIdx)?.let { it.startMs to it.endMs } ?: (-1L to -1L)
    } else {
        val bg = line.bgVocals.getOrNull(tk.bgIdx) ?: return -1L to -1L
        if (tk.sylIdx < 0) bg.startMs to bg.endMs
        else bg.syllables.getOrNull(tk.sylIdx)?.let { it.startMs to it.endMs } ?: (-1L to -1L)
    }
}

private fun applyTokenTiming(draft: EditDraft, tk: SyncTokenRef, newStart: Long?, newEnd: Long?): EditDraft {
    val lines = draft.lines.toMutableList()
    val line = lines.getOrNull(tk.lineIdx) ?: return draft
    if (tk.bgIdx < 0) {
        if (tk.sylIdx < 0) {
            lines[tk.lineIdx] = line.copy(startMs = newStart ?: line.startMs, endMs = newEnd ?: line.endMs)
        } else {
            val syls = line.syllables.toMutableList()
            val old = syls.getOrNull(tk.sylIdx) ?: return draft
            syls[tk.sylIdx] = old.copy(startMs = newStart ?: old.startMs, endMs = newEnd ?: old.endMs)
            val lStart = syls.firstOrNull { it.startMs >= 0L }?.startMs ?: -1L
            val lEnd = syls.lastOrNull { it.endMs > 0L }?.endMs ?: -1L
            lines[tk.lineIdx] = line.copy(startMs = lStart, endMs = lEnd, syllables = syls)
        }
    } else {
        val bgs = line.bgVocals.toMutableList()
        val bg = bgs.getOrNull(tk.bgIdx) ?: return draft
        if (tk.sylIdx < 0) {
            bgs[tk.bgIdx] = bg.copy(startMs = newStart ?: bg.startMs, endMs = newEnd ?: bg.endMs)
        } else {
            val syls = bg.syllables.toMutableList()
            val old = syls.getOrNull(tk.sylIdx) ?: return draft
            syls[tk.sylIdx] = old.copy(startMs = newStart ?: old.startMs, endMs = newEnd ?: old.endMs)
            val bStart = syls.firstOrNull { it.startMs >= 0L }?.startMs ?: -1L
            val bEnd = syls.lastOrNull { it.endMs > 0L }?.endMs ?: -1L
            bgs[tk.bgIdx] = bg.copy(startMs = bStart, endMs = bEnd, syllables = syls)
        }
        lines[tk.lineIdx] = line.copy(bgVocals = bgs)
    }
    return draft.copy(lines = lines)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditorSyncTab(
    draft: EditDraft,
    posMs: Long,
    accent: Color,
    onUpdate: ((EditDraft) -> EditDraft) -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val listState = rememberLazyListState()

    var gran by remember { mutableStateOf(SyncGranularity.SYLLABLE) }
    var layer by remember { mutableStateOf(SyncLayer.LEAD) }
    var reactOffsetMs by remember { mutableLongStateOf(-70L) }
    var cursor by remember { mutableIntStateOf(0) }
    var isHolding by remember { mutableStateOf(false) }
    val holdRef = remember { longArrayOf(-1L, -1L) }

    val hasAnyBg = remember(draft) { draft.lines.any { it.bgVocals.isNotEmpty() } }

    // Ensure syllables/words exist when switching to WORD or SYLLABLE mode
    LaunchedEffect(gran, layer, draft.lines.size) {
        if (gran == SyncGranularity.LINE) return@LaunchedEffect
        var changed = false
        val newLines = draft.lines.map { l ->
            var cur = l
            if (layer == SyncLayer.LEAD && cur.syllables.isEmpty() && cur.text.isNotBlank()) {
                cur = cur.copy(syllables = if (gran == SyncGranularity.WORD) LyricsEditorCodec.splitTextToWords(cur.text) else LyricsEditorCodec.splitTextToSyllables(cur.text))
                changed = true
            }
            if (layer == SyncLayer.BG && cur.bgVocals.any { it.syllables.isEmpty() && it.text.isNotBlank() }) {
                cur = cur.copy(bgVocals = cur.bgVocals.map { b ->
                    if (b.syllables.isEmpty() && b.text.isNotBlank()) {
                        changed = true
                        b.copy(syllables = if (gran == SyncGranularity.WORD) LyricsEditorCodec.splitTextToWords(b.text) else LyricsEditorCodec.splitTextToSyllables(b.text))
                    } else b
                })
            }
            cur
        }
        if (changed) onUpdate { it.copy(lines = newLines) }
    }

    val tokens = remember(draft, gran, layer) {
        val out = ArrayList<SyncTokenRef>()
        draft.lines.forEachIndexed { lIdx, l ->
            if (layer == SyncLayer.LEAD) {
                if (gran == SyncGranularity.LINE || l.syllables.isEmpty()) {
                    out.add(SyncTokenRef(lIdx, -1, -1, l.text, l.startMs, l.endMs))
                } else {
                    l.syllables.forEachIndexed { sIdx, s -> out.add(SyncTokenRef(lIdx, -1, sIdx, s.text, s.startMs, s.endMs)) }
                }
            } else {
                l.bgVocals.forEachIndexed { bIdx, b ->
                    if (gran == SyncGranularity.LINE || b.syllables.isEmpty()) {
                        out.add(SyncTokenRef(lIdx, bIdx, -1, b.text, b.startMs, b.endMs))
                    } else {
                        b.syllables.forEachIndexed { sIdx, s -> out.add(SyncTokenRef(lIdx, bIdx, sIdx, s.text, s.startMs, s.endMs)) }
                    }
                }
            }
        }
        out
    }

    val safeCursor = cursor.coerceIn(0, (tokens.size - 1).coerceAtLeast(0))
    val activeLineIdx = tokens.getOrNull(safeCursor)?.lineIdx ?: 0

    LaunchedEffect(activeLineIdx) {
        if (activeLineIdx in draft.lines.indices) {
            runCatching { listState.animateScrollToItem((activeLineIdx - 1).coerceAtLeast(0)) }
        }
    }

    val curOnDown by rememberUpdatedState(newValue = {
        val idx = safeCursor
        val tk = tokens.getOrNull(idx)
        if (tk != null) {
            val now = (DjEngine.currentPositionMs() + reactOffsetMs).coerceAtLeast(0L)
            val prevTk = if (idx > 0) tokens.getOrNull(idx - 1) else null
            holdRef[0] = idx.toLong(); holdRef[1] = now; isHolding = true
            onUpdate { cur ->
                var next = cur
                if (prevTk != null) {
                    val pT = readTokenTiming(next, prevTk)
                    if (pT.first in 0L..now && (pT.second < 0L || pT.second > now)) {
                        next = applyTokenTiming(next, prevTk, null, maxOf(pT.first + 60L, now))
                    }
                }
                applyTokenTiming(next, tk, now, -1L)
            }
            Haptics.snap(ctx, view)
        }
    })

    LaunchedEffect(gran, layer) {
        isHolding = false; holdRef[0] = -1L; holdRef[1] = -1L
    }

    val curOnUp by rememberUpdatedState(newValue = {
        val idx = holdRef[0].toInt()
        if (isHolding) {
            isHolding = false
            val startSaved = holdRef[1]; holdRef[0] = -1L; holdRef[1] = -1L
            val tk = if (idx in tokens.indices) tokens[idx] else null
            if (tk != null) {
                val now = (DjEngine.currentPositionMs() + reactOffsetMs).coerceAtLeast(0L)
                val end = maxOf((startSaved.takeIf { it >= 0L } ?: now) + 90L, now)
                onUpdate { cur -> applyTokenTiming(cur, tk, startSaved.takeIf { it >= 0L }, end) }
                if (idx < tokens.lastIndex) cursor = idx + 1
            }
        }
    })

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Controls strip: Mode + Layer + Reaction compensation
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            item {
                listOf(
                    SyncGranularity.LINE to (if (en) "Lines" else "Строки"),
                    SyncGranularity.WORD to (if (en) "Words" else "Слова"),
                    SyncGranularity.SYLLABLE to (if (en) "Syllables" else "Слоги")
                ).forEach { (g, lbl) ->
                    val sel = gran == g
                    Box(
                        Modifier.padding(end = 4.dp).clip(RoundedCornerShape(50))
                            .background(if (sel) accent else Color.White.copy(alpha = 0.08f))
                            .clickable { Haptics.tick(ctx, view); gran = g; cursor = 0 }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) { Text(lbl, color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.85f), fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                }
            }
            if (hasAnyBg) {
                item {
                    val isBg = layer == SyncLayer.BG
                    Box(
                        Modifier.clip(RoundedCornerShape(50))
                            .background(if (isBg) Color(0xFFA855F7) else Color.White.copy(alpha = 0.08f))
                            .clickable { Haptics.tick(ctx, view); layer = if (isBg) SyncLayer.LEAD else SyncLayer.BG; cursor = 0 }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) { Text(if (isBg) (if (en) "Layer: BG" else "Слой: Бэк") else (if (en) "Layer: Lead" else "Слой: Осн."), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                }
            }
            item {
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.08f))
                        .clickable {
                            Haptics.tick(ctx, view)
                            reactOffsetMs = when (reactOffsetMs) { 0L -> -70L; -70L -> -120L; else -> 0L }
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) { Text("${if (en) "Lag" else "Реакц"} ${reactOffsetMs}ms", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            }
        }

        if (tokens.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    if (layer == SyncLayer.BG) (if (en) "No back-vocals added yet" else "Бэк-вокал пока не добавлен")
                    else (if (en) "Add lyrics in the Text tab first" else "Сначала добавь текст во вкладке «Текст»"),
                    color = Color.White.copy(alpha = 0.55f), fontSize = 13.sp, textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(draft.lines, key = { kIdx, l -> "${l.id}_$kIdx" }) { lIdx, line ->
                    val lineTokens = tokens.withIndex().filter { it.value.lineIdx == lIdx }
                    if (lineTokens.isEmpty()) return@itemsIndexed
                    val isCurLine = lIdx == activeLineIdx
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(if (isCurLine) accent.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.035f))
                            .border(0.8.dp, if (isCurLine) accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.07f), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(if (line.isRight) "V2 · #${lIdx + 1}" else "V1 · #${lIdx + 1}", color = Color.White.copy(alpha = 0.45f), fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                            if (line.startMs >= 0L) Text(LyricsEditorCodec.fmtMs(line.startMs), color = accent, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            lineTokens.forEach { indexed ->
                                val tIdx = indexed.index
                                val tk = indexed.value
                                val isCur = tIdx == safeCursor
                                val isDone = tk.startMs >= 0L
                                Box(
                                    Modifier.clip(RoundedCornerShape(8.dp))
                                        .background(
                                            when {
                                                isCur && isHolding -> accent
                                                isCur -> accent.copy(alpha = 0.34f)
                                                isDone -> Color.White.copy(alpha = 0.13f)
                                                else -> Color.White.copy(alpha = 0.05f)
                                            }
                                        )
                                        .border(if (isCur) 1.2.dp else 0.5.dp, if (isCur) accent else Color.Transparent, RoundedCornerShape(8.dp))
                                        .clickable { Haptics.tick(ctx, view); cursor = tIdx }
                                        .padding(horizontal = 8.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        tk.label,
                                        color = if (isCur && isHolding) Color(0xFF0A0B0F) else if (isDone || isCur) Color.White else Color.White.copy(alpha = 0.58f),
                                        fontSize = 13.5.sp, fontWeight = if (isCur) FontWeight.ExtraBold else FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Bottom Hold-to-Extend Tap Pad + Undo (-2s)
            val curTk = tokens.getOrNull(safeCursor)
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(
                    Modifier.width(74.dp).height(66.dp).clip(RoundedCornerShape(16.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .clickable {
                            Haptics.snap(ctx, view)
                            val back = (safeCursor - 1).coerceAtLeast(0)
                            val curTkRef = tokens.getOrNull(safeCursor)
                            val backTkRef = tokens.getOrNull(back)
                            isHolding = false; holdRef[0] = -1L; holdRef[1] = -1L
                            onUpdate { cur ->
                                var next = cur
                                if (curTkRef != null) next = applyTokenTiming(next, curTkRef, -1L, -1L)
                                if (backTkRef != null && back != safeCursor) next = applyTokenTiming(next, backTkRef, -1L, -1L)
                                next
                            }
                            cursor = back
                            DjEngine.seekTo((DjEngine.currentPositionMs() - 2000L).coerceAtLeast(0L))
                        },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
                ) {
                    EdIconUndo(Color.White, 20.dp)
                    Text("-2с", color = Color.White.copy(alpha = 0.72f), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                }

                Box(
                    Modifier.weight(1f).height(66.dp).clip(RoundedCornerShape(16.dp))
                        .background(if (isHolding) accent else accent.copy(alpha = 0.22f))
                        .border(1.4.dp, accent, RoundedCornerShape(16.dp))
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                curOnDown()
                                try {
                                    waitForUpOrCancellation()
                                } finally {
                                    curOnUp()
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            curTk?.label?.take(28) ?: (if (en) "Done" else "Готово"),
                            color = if (isHolding) Color(0xFF0A0B0F) else Color.White,
                            fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            if (isHolding) (if (en) "HOLDING... RELEASE FOR END" else "УДЕРЖИВАЙ... ОТПУСТИ В КОНЦЕ")
                            else (if (en) "TAP / HOLD TO SYNC (${safeCursor + 1}/${tokens.size})" else "ТАП / УДЕРЖИВАЙ (${safeCursor + 1}/${tokens.size})"),
                            color = if (isHolding) Color(0xFF0A0B0F).copy(alpha = 0.8f) else accent,
                            fontSize = 10.5.sp, fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorTimingTab(
    draft: EditDraft,
    posMs: Long,
    accent: Color,
    onChange: (EditDraft) -> Unit
) {
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var expandedLineIdx by remember { mutableStateOf<Int?>(null) }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Global track shift bar
        Column(
            Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(12.dp))
                .background(Color.White.copy(alpha = 0.05f))
                .border(0.6.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(if (en) "Global Shift (all lines & syllables)" else "Глобальный сдвиг всего текста", color = Color.White.copy(alpha = 0.72f), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                listOf(-500L to "-500", -100L to "-100", -25L to "-25", 25L to "+25", 100L to "+100", 500L to "+500").forEach { (d, lbl) ->
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.09f))
                            .clickable {
                                Haptics.tick(ctx, view)
                                onChange(LyricsEditorCodec.shiftAll(draft, d))
                            }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) { Text(lbl, color = if (d > 0) accent else Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold) }
                }
            }
        }

        if (draft.lines.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(if (en) "No lines yet" else "Строк пока нет", color = Color.White.copy(alpha = 0.5f))
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 14.dp)) {
                itemsIndexed(draft.lines, key = { kIdx, l -> "${l.id}_$kIdx" }) { idx, line ->
                    val expanded = expandedLineIdx == idx
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.045f))
                            .border(0.6.dp, if (expanded) accent.copy(alpha = 0.5f) else Color.White.copy(alpha = 0.09f), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth().clickable { Haptics.tick(ctx, view); expandedLineIdx = if (expanded) null else idx },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                Modifier.size(28.dp).clip(CircleShape).background(accent.copy(alpha = 0.18f))
                                    .clickable { if (line.startMs >= 0L) DjEngine.seekTo(line.startMs) },
                                contentAlignment = Alignment.Center
                            ) { EdIconPlayPause(false, accent, 12.dp) }
                            Column(Modifier.weight(1f)) {
                                Text(line.text, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${LyricsEditorCodec.fmtMs(line.startMs)} → ${LyricsEditorCodec.fmtMs(line.endMs)}${if (line.syllables.isNotEmpty()) " · ${line.syllables.size} syl" else ""}",
                                    color = accent, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace
                                )
                            }
                            Text(if (expanded) "▴" else "▾", color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp)
                        }

                        AnimatedVisibility(visible = expanded) {
                            Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                TimingAdjustRow(if (en) "Start" else "Начало", line.startMs, posMs, accent) { ns ->
                                    val delta = if (line.startMs >= 0L) ns - line.startMs else 0L
                                    val shiftedSyls = if (delta != 0L && line.syllables.isNotEmpty()) {
                                        line.syllables.map { s ->
                                            s.copy(
                                                startMs = if (s.startMs >= 0L) (s.startMs + delta).coerceAtLeast(0L) else -1L,
                                                endMs = if (s.endMs >= 0L) (s.endMs + delta).coerceAtLeast(0L) else -1L
                                            )
                                        }
                                    } else line.syllables
                                    val sylEnd = shiftedSyls.lastOrNull { it.endMs > 0L }?.endMs ?: -1L
                                    val shiftedEnd = if (line.endMs >= 0L) {
                                        val baseE = if (delta != 0L && line.syllables.isNotEmpty()) line.endMs + delta else line.endMs
                                        maxOf(ns + 120L, baseE, sylEnd)
                                    } else sylEnd
                                    onChange(draft.copy(lines = draft.lines.toMutableList().apply { this[idx] = line.copy(startMs = ns, endMs = shiftedEnd, syllables = shiftedSyls) }))
                                }
                                TimingAdjustRow(if (en) "End" else "Конец", line.endMs, posMs, accent) { ne ->
                                    val minEnd = (line.startMs.takeIf { it >= 0L } ?: 0L) + 80L
                                    onChange(draft.copy(lines = draft.lines.toMutableList().apply { this[idx] = line.copy(endMs = maxOf(minEnd, ne)) }))
                                }

                                if (line.bgVocals.isNotEmpty()) {
                                    Text(if (en) "Back-Vocals" else "Бэк-вокал", color = Color.White.copy(alpha = 0.52f), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                    line.bgVocals.forEachIndexed { bIdx, bg ->
                                        fun setBgStart(ns: Long) {
                                            val d = if (bg.startMs >= 0L) ns - bg.startMs else 0L
                                            val bgs = line.bgVocals.toMutableList().apply {
                                                this[bIdx] = bg.copy(
                                                    startMs = ns,
                                                    endMs = if (bg.endMs >= 0L) maxOf(ns + 120L, bg.endMs + d) else maxOf(ns + 250L, -1L),
                                                    syllables = if (d != 0L) bg.syllables.map { s ->
                                                        s.copy(
                                                            startMs = if (s.startMs >= 0L) (s.startMs + d).coerceAtLeast(0L) else -1L,
                                                            endMs = if (s.endMs >= 0L) (s.endMs + d).coerceAtLeast(0L) else -1L
                                                        )
                                                    } else bg.syllables
                                                )
                                            }
                                            onChange(draft.copy(lines = draft.lines.toMutableList().apply { this[idx] = line.copy(bgVocals = bgs) }))
                                        }
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                            Text(bg.text, color = accent.copy(alpha = 0.90f), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(78.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(LyricsEditorCodec.fmtMs(bg.startMs), color = Color.White, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                            Spacer(Modifier.weight(1f))
                                            MiniPill("-50", Color.White) { setBgStart(((if (bg.startMs >= 0L) bg.startMs else posMs) - 50L).coerceAtLeast(0L)) }
                                            MiniPill("+50", accent) { setBgStart(((if (bg.startMs >= 0L) bg.startMs else posMs) + 50L).coerceAtLeast(0L)) }
                                            MiniPill(if (en) "Now" else "Тек.", accent) { setBgStart(posMs) }
                                        }
                                    }
                                }

                                if (line.syllables.isNotEmpty()) {
                                    Text(if (en) "Syllables" else "Слоги", color = Color.White.copy(alpha = 0.52f), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                    line.syllables.forEachIndexed { sIdx, syl ->
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                            Text(syl.text, color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(68.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(LyricsEditorCodec.fmtMs(syl.startMs), color = accent, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                            Spacer(Modifier.weight(1f))
                                            MiniPill("-50", Color.White) {
                                                val ns = ((if (syl.startMs >= 0L) syl.startMs else posMs) - 50L).coerceAtLeast(0L)
                                                val syls = line.syllables.toMutableList().apply { this[sIdx] = syl.copy(startMs = ns) }
                                                onChange(draft.copy(lines = draft.lines.toMutableList().apply { this[idx] = line.copy(syllables = syls) }))
                                            }
                                            MiniPill("+50", accent) {
                                                val ns = ((if (syl.startMs >= 0L) syl.startMs else posMs) + 50L).coerceAtLeast(0L)
                                                val syls = line.syllables.toMutableList().apply { this[sIdx] = syl.copy(startMs = ns) }
                                                onChange(draft.copy(lines = draft.lines.toMutableList().apply { this[idx] = line.copy(syllables = syls) }))
                                            }
                                            MiniPill(if (en) "Now" else "Тек.", accent) {
                                                val syls = line.syllables.toMutableList().apply { this[sIdx] = syl.copy(startMs = posMs, endMs = maxOf(posMs + 220L, syl.endMs)) }
                                                onChange(draft.copy(lines = draft.lines.toMutableList().apply { this[idx] = line.copy(syllables = syls) }))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TimingAdjustRow(label: String, valueMs: Long, nowMs: Long, accent: Color, onSet: (Long) -> Unit) {
    val en = LocalStrings.current.isEn
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, color = Color.White.copy(alpha = 0.65f), fontSize = 11.sp, modifier = Modifier.width(48.dp))
        Text(LyricsEditorCodec.fmtMs(valueMs), color = Color.White, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
        MiniPill("-100", Color.White) { onSet(((if (valueMs >= 0L) valueMs else nowMs) - 100L).coerceAtLeast(0L)) }
        MiniPill("-25", Color.White) { onSet(((if (valueMs >= 0L) valueMs else nowMs) - 25L).coerceAtLeast(0L)) }
        MiniPill("+25", accent) { onSet(((if (valueMs >= 0L) valueMs else nowMs) + 25L).coerceAtLeast(0L)) }
        MiniPill("+100", accent) { onSet(((if (valueMs >= 0L) valueMs else nowMs) + 100L).coerceAtLeast(0L)) }
        MiniPill(if (en) "Now" else "Тек.", accent) { onSet(nowMs) }
    }
}
