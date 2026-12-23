package com.aidj.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
internal fun LibraryAiSettingsCard(st: DjUiState, accent: Color) {
    val rc = LocalResonaColors.current
    val s = LocalStrings.current
    val en = s.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val cfg by LibraryAiStore.config.collectAsState()
    val fetchedModels by LibraryAiStore.fetchedModels.collectAsState()
    val djCfg by AiDjStore.config.collectAsState()
    val genreScan by GenreStore.scanState.collectAsState()
    val genreMap by GenreStore.artistGenres.collectAsState()
    val moodScan by TrackMoodStore.scanState.collectAsState()
    val moodMap by TrackMoodStore.trackMoods.collectAsState()
    val indexedMoods = remember(st.allTracks, moodMap) { TrackMoodStore.indexedCountFor(st.allTracks, moodMap) }

    var showKey by remember { mutableStateOf(false) }
    var showCustomBase by remember { mutableStateOf(cfg.baseUrl.isNotBlank()) }
    var showModelPicker by remember { mutableStateOf(false) }
    var fetchingModels by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accent,
        unfocusedBorderColor = rc.ink.copy(alpha = 0.18f),
        focusedTextColor = rc.ink,
        unfocusedTextColor = rc.ink,
        cursorColor = accent,
        focusedContainerColor = rc.ink.copy(alpha = 0.05f),
        unfocusedContainerColor = rc.ink.copy(alpha = 0.03f)
    )

    val hasOwn = cfg.hasOwnKey
    val hasFallbackDj = !hasOwn && djCfg.effectiveDjKey.isNotBlank()
    val isActive = hasOwn || hasFallbackDj

    fun triggerFetchModels(openPickerOnSuccess: Boolean) {
        if (fetchingModels) return
        val targetCfg = if (cfg.hasOwnKey) cfg else LibraryAiClient.effectiveConfig() ?: cfg
        fetchingModels = true
        statusText = null
        scope.launch {
            val res = LibraryAiClient.fetchModels(targetCfg)
            fetchingModels = false
            res.onSuccess { list ->
                statusText = true to (if (en) "Loaded ${list.size} models" else "Загружено моделей: ${list.size}")
                if (openPickerOnSuccess) showModelPicker = true
            }.onFailure { err ->
                statusText = false to (err.message?.take(120) ?: "Error")
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(rc.cardBg)
            .border(
                0.7.dp,
                if (isActive) accent.copy(alpha = 0.36f) else rc.ink.copy(alpha = 0.09f),
                RoundedCornerShape(14.dp)
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        // Header
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(accent.copy(alpha = if (isActive) 0.18f else 0.10f)),
                    contentAlignment = Alignment.Center
                ) { IconSparkle(accent, 17.dp) }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (en) "AI for Library & Lyrics" else "AI для библиотеки и текстов",
                        color = rc.ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        when {
                            hasOwn -> "${cfg.provider.shortLabel} · ${cfg.effectiveModel}"
                            hasFallbackDj -> if (en) "Using AI DJ key (${djCfg.effectiveTextModelId})" else "Ключ из AI DJ (${djCfg.effectiveTextModelId})"
                            else -> if (en) "Gemini, GPT, Claude or multi-model proxy" else "Gemini, GPT, Claude или мульти-ключ"
                        },
                        color = if (isActive) accent else rc.ink.copy(alpha = 0.56f),
                        fontSize = 11.sp,
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (genreMap.isNotEmpty()) {
                Text(
                    "${genreMap.size}",
                    color = rc.ink.copy(alpha = 0.55f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Provider switcher
        SegmentedChoice(
            options = LibraryAiProvider.entries.map { it to it.shortLabel },
            selected = cfg.provider,
            accent = accent
        ) { p ->
            Haptics.tick(ctx, view)
            statusText = null
            LibraryAiStore.switchProvider(p)
        }

        // API key input
        OutlinedTextField(
            value = cfg.apiKey,
            onValueChange = { v -> LibraryAiStore.update { it.copy(apiKey = v) } },
            label = {
                Text(
                    if (en) "${cfg.provider.shortLabel} API Key" else "API-ключ (${cfg.provider.shortLabel})",
                    fontSize = 12.sp
                )
            },
            placeholder = {
                Text(
                    if (hasFallbackDj) (if (en) "Empty = reuse AI DJ Gemini key" else "Пусто = ключ из AI DJ")
                    else cfg.provider.keyHint,
                    color = rc.ink.copy(alpha = 0.36f),
                    fontSize = 12.sp
                )
            },
            singleLine = true,
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (cfg.apiKey.isNotEmpty()) {
                        Box(
                            Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .clickable { LibraryAiStore.update { it.copy(apiKey = "") }; statusText = null },
                            contentAlignment = Alignment.Center
                        ) { IconClose(rc.ink.copy(alpha = 0.55f), 12.dp) }
                    }
                    Text(
                        if (showKey) s.hide else s.show,
                        color = accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clickable { showKey = !showKey }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            },
            shape = RoundedCornerShape(12.dp),
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth()
        )

        // Base URL (always visible for Multi/Proxy, collapsible for official providers)
        if (cfg.provider == LibraryAiProvider.OPENAI_COMPAT) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = cfg.baseUrl,
                    onValueChange = { v -> LibraryAiStore.update { it.copy(baseUrl = v) } },
                    label = { Text(if (en) "API Base URL (OpenAI-compatible)" else "Base URL (OpenAI-совместимый)", fontSize = 12.sp) },
                    placeholder = { Text(cfg.provider.defaultBaseUrl(), color = rc.ink.copy(alpha = 0.35f), fontSize = 11.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(LibraryAiPresets.compatProxies, key = { it.label }) { pr ->
                        val sel = cfg.effectiveBaseUrl.equals(pr.baseUrl, true)
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (sel) accent else rc.ink.copy(alpha = 0.08f))
                                .clickable {
                                    Haptics.tick(ctx, view)
                                    LibraryAiStore.update { cur ->
                                        cur.copy(baseUrl = pr.baseUrl, model = pr.sampleModel)
                                    }
                                    statusText = null
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                pr.label,
                                color = if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.84f),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        } else {
            Text(
                if (showCustomBase) (if (en) "▾ Hide custom Base URL" else "▾ Скрыть свой Base URL / Прокси")
                else (if (en) "▸ Custom Base URL / Proxy (optional)" else "▸ Свой Base URL / Прокси (необяз.)"),
                color = rc.ink.copy(alpha = 0.56f),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clickable { showCustomBase = !showCustomBase }
                    .padding(vertical = 2.dp)
            )
            AnimatedVisibility(visible = showCustomBase) {
                OutlinedTextField(
                    value = cfg.baseUrl,
                    onValueChange = { v -> LibraryAiStore.update { it.copy(baseUrl = v) } },
                    label = { Text("Base URL", fontSize = 12.sp) },
                    placeholder = { Text(cfg.provider.defaultBaseUrl(), color = rc.ink.copy(alpha = 0.35f), fontSize = 11.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Model selector row
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                if (en) "Model" else "Модель",
                color = rc.ink.copy(alpha = 0.65f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !fetchingModels) {
                        Haptics.tick(ctx, view)
                        triggerFetchModels(openPickerOnSuccess = true)
                    }
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                if (fetchingModels) {
                    CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.8.dp, color = accent)
                } else {
                    IconRefresh(accent, 13.dp)
                }
                Text(
                    if (fetchingModels) (if (en) "Loading..." else "Загрузка...")
                    else if (fetchedModels.isNotEmpty()) (if (en) "Models (${fetchedModels.size})" else "Модели (${fetchedModels.size})")
                    else (if (en) "Fetch models" else "Загрузить модели"),
                    color = accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(rc.cardBg)
                .border(0.6.dp, rc.cardBorder, RoundedCornerShape(12.dp))
                .clickable { Haptics.tick(ctx, view); showModelPicker = true }
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    cfg.effectiveModel,
                    color = rc.ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    if (en) "Tap to search, pick or enter any model ID" else "Нажми, чтобы выбрать или ввести ID модели",
                    color = rc.ink.copy(alpha = 0.48f),
                    fontSize = 10.5.sp
                )
            }
            IconChevronRight(accent, 16.dp)
        }

        // Quick preset chips for current provider
        val quickList = remember(cfg.provider, fetchedModels) {
            if (fetchedModels.isNotEmpty()) {
                val pref = cfg.provider.presetModels.filter { it in fetchedModels }
                (pref + fetchedModels).distinct().take(8)
            } else cfg.provider.presetModels
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(quickList, key = { it }) { m ->
                val sel = cfg.effectiveModel.equals(m, true)
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (sel) accent else rc.ink.copy(alpha = 0.07f))
                        .clickable {
                            Haptics.tick(ctx, view)
                            LibraryAiStore.update { it.copy(model = m) }
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        m.substringAfterLast('/'),
                        color = if (sel) onAccentColor(accent) else rc.ink.copy(alpha = 0.84f),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }

        // Status & scan diagnostics feedback
        statusText?.let { (ok, msg) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (ok) IconCheck(Color(0xFF34D399), 13.dp)
                Text(
                    msg,
                    color = if (ok) Color(0xFF34D399) else Color(0xFFF87171),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 15.sp
                )
            }
        }
        if (genreScan.isScanning) {
            Text(
                (if (en) "Scanning: " else "Сканирую: ") + genreScan.stage + " · " + genreScan.done + "/" + genreScan.total,
                color = accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (genreScan.lastError.isNotBlank()) {
            Text(
                genreScan.lastError,
                color = Color(0xFFF87171),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 14.sp
            )
        }
        if (moodScan.isScanning) {
            Text(
                (if (en) "Moods: " else "Настроения: ") + moodScan.stage + " · " + moodScan.done + "/" + moodScan.total,
                color = accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (moodScan.lastError.isNotBlank()) {
            Text(
                moodScan.lastError,
                color = Color(0xFFF87171),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 14.sp
            )
        }

        // Action buttons: Test key + Scan / Stop genres
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    Haptics.tick(ctx, view)
                    testing = true
                    statusText = null
                    scope.launch {
                        val r = LibraryAiClient.testConnection(cfg)
                        testing = false
                        r.onSuccess { info -> statusText = true to ("OK · " + info) }
                            .onFailure { err -> statusText = false to (err.message?.take(120) ?: "Failed") }
                    }
                },
                enabled = !testing && isActive,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f).height(40.dp)
            ) {
                if (testing) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = accent)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    if (testing) (if (en) "Testing..." else "Проверка...") else (if (en) "Test key" else "Проверить"),
                    color = rc.ink,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }

            if (genreScan.isScanning) {
                OutlinedButton(
                    onClick = {
                        Haptics.snap(ctx, view)
                        GenreStore.stopScan()
                        AppToast.show(if (en) "Genre scan stopped" else "Скан жанров остановлен")
                    },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1.1f).height(40.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.8.dp, color = Color(0xFFF87171))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        (if (en) "Stop · " else "Стоп · ") + genreScan.done + "/" + genreScan.total,
                        color = Color(0xFFF87171),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            } else {
                Button(
                    onClick = {
                        Haptics.snap(ctx, view)
                        GenreStore.ensureResolved(ctx, st.allTracks, force = true)
                        AppToast.show(if (en) "Re-scanning library genres..." else "Пересканирую жанры библиотеки...")
                    },
                    enabled = st.allTracks.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1.1f).height(40.dp)
                ) {
                    Text(
                        if (en) "Scan genres" else "Скан жанров",
                        color = onAccentColor(accent),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }

        // Emotional Mood & Lyrics Valence scanner row
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (moodScan.isScanning) {
                OutlinedButton(
                    onClick = {
                        Haptics.snap(ctx, view)
                        TrackMoodStore.stopScan()
                        AppToast.show(if (en) "Mood scan stopped" else "Скан настроений остановлен")
                    },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.fillMaxWidth().height(40.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.8.dp, color = Color(0xFFF87171))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        (if (en) "Stop moods · " else "Стоп настроений · ") + moodScan.done + "/" + moodScan.total,
                        color = Color(0xFFF87171),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            } else {
                val allIndexed = st.allTracks.isNotEmpty() && indexedMoods >= st.allTracks.size
                OutlinedButton(
                    onClick = {
                        Haptics.snap(ctx, view)
                        TrackMoodStore.ensureResolved(ctx, st.allTracks, force = allIndexed)
                        AppToast.show(
                            if (allIndexed) (if (en) "Re-scanning track moods..." else "Пересканирую настроения треков...")
                            else (if (en) "Scanning moods & lyrics valence..." else "Сканирую настроения и смысл текстов...")
                        )
                    },
                    enabled = st.allTracks.isNotEmpty() && isActive,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f).height(40.dp)
                ) {
                    Text(
                        when {
                            st.allTracks.isEmpty() -> if (en) "Scan moods" else "Скан настроений"
                            allIndexed -> if (en) "Re-scan moods ($indexedMoods)" else "Настроения ($indexedMoods) · Обновить"
                            indexedMoods > 0 -> if (en) "Continue moods ($indexedMoods/${st.allTracks.size})" else "Досканить настроения ($indexedMoods/${st.allTracks.size})"
                            else -> if (en) "Scan moods & lyrics (0/${st.allTracks.size})" else "Скан настроений и текстов (0/${st.allTracks.size})"
                        },
                        color = if (isActive) accent else rc.ink.copy(alpha = 0.45f),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (indexedMoods > 0 && !allIndexed) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(rc.ink.copy(alpha = 0.06f))
                            .border(0.6.dp, rc.cardBorder, RoundedCornerShape(12.dp))
                            .clickable(enabled = isActive) {
                                Haptics.snap(ctx, view)
                                TrackMoodStore.ensureResolved(ctx, st.allTracks, force = true)
                                AppToast.show(if (en) "Full mood re-scan started" else "Полный перескан настроений")
                            },
                        contentAlignment = Alignment.Center
                    ) { IconRefresh(if (isActive) accent else rc.ink.copy(alpha = 0.4f), 16.dp) }
                }
            }
        }
    }

    if (showModelPicker) {
        LibraryAiModelPickerDialog(
            cfg = cfg,
            fetchedModels = fetchedModels,
            fetching = fetchingModels,
            accent = accent,
            onRefresh = { triggerFetchModels(openPickerOnSuccess = false) },
            onSelect = { chosen ->
                LibraryAiStore.update { it.copy(model = chosen) }
                showModelPicker = false
            },
            onDismiss = { showModelPicker = false }
        )
    }
}

@Composable
private fun LibraryAiModelPickerDialog(
    cfg: LibraryAiConfig,
    fetchedModels: List<String>,
    fetching: Boolean,
    accent: Color,
    onRefresh: () -> Unit,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val rc = LocalResonaColors.current
    val en = LocalStrings.current.isEn
    val ctx = LocalContext.current
    val view = LocalView.current
    var query by remember { mutableStateOf("") }

    val allModels = remember(cfg.provider, fetchedModels) {
        if (fetchedModels.isNotEmpty()) {
            (fetchedModels + cfg.provider.presetModels).distinct()
        } else {
            cfg.provider.presetModels
        }
    }

    val filtered = remember(allModels, query) {
        val q = query.trim()
        if (q.isEmpty()) allModels
        else {
            val tokens = q.lowercase().split(' ').filter { it.isNotBlank() }
            allModels.filter { m ->
                val ml = m.lowercase()
                tokens.all { ml.contains(it) }
            }
        }
    }

    val cleanQuery = query.trim()
    val exactInList = cleanQuery.isEmpty() || allModels.any { it.equals(cleanQuery, true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = rc.dialogBg,
        titleContentColor = rc.ink,
        textContentColor = rc.ink,
        title = {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (en) "Select Model" else "Выбор модели",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (fetchedModels.isNotEmpty()) {
                            if (en) "${cfg.provider.shortLabel} · ${fetchedModels.size} from API"
                            else "${cfg.provider.shortLabel} · ${fetchedModels.size} из API"
                        } else {
                            if (en) "${cfg.provider.shortLabel} presets · tap Refresh to fetch all"
                            else "Пресеты ${cfg.provider.shortLabel} · нажми обновить для списка"
                        },
                        color = accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(rc.ink.copy(alpha = 0.08f))
                        .clickable(enabled = !fetching) { Haptics.tick(ctx, view); onRefresh() },
                    contentAlignment = Alignment.Center
                ) {
                    if (fetching) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = accent)
                    else IconRefresh(accent, 16.dp)
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = {
                        Text(
                            if (en) "Search or type custom model ID..." else "Поиск или свой ID модели...",
                            color = rc.ink.copy(alpha = 0.40f),
                            fontSize = 12.5.sp
                        )
                    },
                    singleLine = true,
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) { IconClose(rc.ink.copy(alpha = 0.65f), 14.dp) }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
                        unfocusedBorderColor = rc.ink.copy(alpha = 0.18f),
                        focusedTextColor = rc.ink,
                        unfocusedTextColor = rc.ink,
                        cursorColor = accent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                if (!exactInList) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(accent.copy(alpha = 0.16f))
                            .border(0.7.dp, accent.copy(alpha = 0.50f), RoundedCornerShape(10.dp))
                            .clickable { Haptics.snap(ctx, view); onSelect(cleanQuery) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            (if (en) "Use custom: " else "Своя модель: ") + cleanQuery,
                            color = accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconCheck(accent, 15.dp)
                    }
                }

                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    items(filtered, key = { it }) { m ->
                        val sel = cfg.effectiveModel.equals(m, true)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (sel) accent.copy(alpha = 0.18f) else rc.ink.copy(alpha = 0.045f))
                                .border(
                                    0.6.dp,
                                    if (sel) accent.copy(alpha = 0.55f) else rc.ink.copy(alpha = 0.08f),
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable { Haptics.tick(ctx, view); onSelect(m) }
                                .padding(horizontal = 11.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                m,
                                color = if (sel) accent else rc.ink,
                                fontSize = 12.5.sp,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 6.dp)
                            )
                            if (sel) IconCheck(accent, 14.dp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(if (en) "Close" else "Закрыть", color = rc.ink.copy(alpha = 0.72f))
            }
        }
    )
}
