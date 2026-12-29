package com.aidj.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

object TourAnchors {
    val rects = HashMap<String, Rect>()
    val version = mutableIntStateOf(0)
    @Volatile var isTracking = false
    val requestedEqPage = mutableIntStateOf(-1)

    fun register(key: String, rect: Rect) {
        if (rect.width > 1f && rect.height > 1f) {
            val prev = rects[key]
            if (prev == null ||
                kotlin.math.abs(prev.left - rect.left) > 0.5f ||
                kotlin.math.abs(prev.top - rect.top) > 0.5f ||
                kotlin.math.abs(prev.right - rect.right) > 0.5f ||
                kotlin.math.abs(prev.bottom - rect.bottom) > 0.5f
            ) {
                rects[key] = rect
                if (isTracking) version.intValue++
            }
        }
    }
}

fun Modifier.tourTarget(key: String): Modifier = this.onGloballyPositioned { coords ->
    if (coords.isAttached) TourAnchors.register(key, coords.boundsInRoot())
}

object OnboardingStore {
    private const val PREF = "ai_dj_onboarding"
    private const val KEY_DONE = "done_v1"

    fun shouldShowOnLaunch(ctx: Context, hasAudioPerm: Boolean): Boolean {
        val app = ctx.applicationContext
        val p = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (p.getBoolean(KEY_DONE, false)) return false
        val mixerPr = app.getSharedPreferences("ai_dj_mixer", Context.MODE_PRIVATE)
        val eqPr = app.getSharedPreferences("ai_dj_eq", Context.MODE_PRIVATE)
        val existingUser = hasAudioPerm && (mixerPr.contains("last_track_id") || mixerPr.contains("cf") || eqPr.contains("eqEnabled"))
        if (existingUser) {
            p.edit().putBoolean(KEY_DONE, true).apply()
            return false
        }
        return true
    }

    fun markDone(ctx: Context) {
        ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DONE, true).apply()
    }
}

@Composable
private fun ResonaBrandMark(size: Dp = 76.dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.27f))
            .background(Brush.linearGradient(listOf(Color(0xFF17223B), Color(0xFF0E1426))))
            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(size * 0.27f)),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            val cx = w / 2f
            val cy = h / 2f
            val ringR = w * 0.34f
            val arcR = w * 0.235f

            drawCircle(Color(0xFF38D4F5), ringR, Offset(cx, cy), style = Stroke(width = w * 0.082f))
            drawArc(
                color = Color(0xFFA855F7),
                startAngle = -90f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = Offset(cx - arcR, cy - arcR),
                size = Size(arcR * 2f, arcR * 2f),
                style = Stroke(width = w * 0.052f, cap = StrokeCap.Butt)
            )
            val tri = Path().apply {
                moveTo(cx - w * 0.095f, cy - h * 0.155f)
                lineTo(cx + w * 0.165f, cy)
                lineTo(cx - w * 0.095f, cy + h * 0.155f)
                close()
            }
            drawPath(tri, Color.White)
        }
    }
}

@Composable
fun OnboardingOverlay(
    hasAudioPerm: Boolean,
    accent: Color,
    onRequestAudioPerm: () -> Unit,
    onLoadLibrary: (resetQueue: Boolean) -> Unit,
    onFinish: (startTour: Boolean) -> Unit
) {
    val rc = LocalResonaColors.current
    val ctx = LocalContext.current
    val view = LocalView.current
    val theme by ThemeStore.config.collectAsState()
    val en = theme.appLanguage == AppLanguage.EN

    var step by remember { mutableIntStateOf(0) } // 0 = language, 1 = permissions, 2 = folders
    var folders by remember { mutableStateOf<List<AudioFolder>>(emptyList()) }
    var loadingFolders by remember { mutableStateOf(false) }
    var folderMode by remember { mutableStateOf(TrackRepository.getFolderMode(ctx)) }
    var selectedFolders by remember { mutableStateOf(TrackRepository.getSelectedFolders(ctx)) }

    BackHandler(enabled = step > 0) { step-- }

    LaunchedEffect(step, hasAudioPerm) {
        if (step == 2 && hasAudioPerm) {
            loadingFolders = true
            val found = withContext(Dispatchers.IO) { TrackRepository.listAudioFolders(ctx) }
            folders = found
            if (folderMode == FolderMode.AUTO && selectedFolders.isEmpty()) {
                val sp = found.filter { it.path.contains("SpotifyFLAC", ignoreCase = true) }.map { it.path }.toSet()
                selectedFolders = sp.ifEmpty { found.map { it.path }.toSet() }
            } else if (folderMode == FolderMode.ALL) {
                selectedFolders = found.map { it.path }.toSet()
            }
            loadingFolders = false
        }
    }

    fun finishAll(startTour: Boolean, saveFolderChoice: Boolean) {
        if (saveFolderChoice && !loadingFolders && folders.isNotEmpty()) {
            val finalMode = when {
                selectedFolders.isEmpty() || selectedFolders.size == folders.size -> FolderMode.ALL
                else -> FolderMode.CUSTOM
            }
            TrackRepository.setFolders(ctx, finalMode, if (finalMode == FolderMode.CUSTOM) selectedFolders else emptySet())
            onLoadLibrary(true)
        } else if (hasAudioPerm && DjEngine.state.value.allTracks.isEmpty()) {
            onLoadLibrary(false)
        }
        OnboardingStore.markDone(ctx)
        onFinish(startTour)
    }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent()
                        ev.changes.forEach { it.consume() }
                    }
                }
            }
            .background(
                if (rc.isLight) Brush.verticalGradient(listOf(Color(0xFFF8FAFF), Color(0xFFF2F4FA), Color(0xFFECEFF6)))
                else Brush.verticalGradient(listOf(Color(0xFF0E1322), Color(0xFF0A0C14), Color(0xFF07090F)))
            )
            .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top))
            .navigationBarsPadding()
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    repeat(3) { i ->
                        val w by animateDpAsState(if (i == step) 22.dp else 7.dp, tween(220), label = "obDot")
                        Box(
                            Modifier
                                .height(6.dp)
                                .width(w)
                                .clip(RoundedCornerShape(50))
                                .background(if (i <= step) accent else rc.ink.copy(alpha = 0.18f))
                        )
                    }
                }
                Text(
                    if (en) "Skip" else "Пропустить",
                    color = rc.ink.copy(alpha = 0.56f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { Haptics.tick(ctx, view); finishAll(startTour = false, saveFolderChoice = false) }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }

            Spacer(Modifier.height(14.dp))

            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    val dir = if (targetState >= initialState) 1 else -1
                    (slideInHorizontally(tween(240, easing = FastOutSlowInEasing)) { dir * it / 5 } + fadeIn(tween(220))) togetherWith
                        (slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { -dir * it / 5 } + fadeOut(tween(140)))
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                label = "obStep"
            ) { curStep ->
                when (curStep) {
                    // STEP 0: Pure Language Picker + Localized Greeting
                    0 -> {
                        Column(
                            Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            ResonaBrandMark(94.dp)
                            Spacer(Modifier.height(22.dp))

                            AnimatedContent(
                                targetState = en,
                                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(140)) },
                                label = "greetLang"
                            ) { isEn ->
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        if (isEn) "Welcome to Resona" else "Добро пожаловать в Resona",
                                        color = rc.ink,
                                        fontSize = 25.sp,
                                        fontWeight = FontWeight.Black,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        if (isEn) "Choose your language to begin"
                                        else "Выбери язык интерфейса, чтобы начать",
                                        color = rc.ink.copy(alpha = 0.64f),
                                        fontSize = 13.5.sp,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }

                            Spacer(Modifier.height(28.dp))

                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                LanguageChoiceCard(
                                    code = "RU",
                                    title = "Русский",
                                    subtitle = "Интерфейс на русском языке",
                                    selected = theme.appLanguage == AppLanguage.RU,
                                    accent = accent
                                ) {
                                    Haptics.tick(ctx, view)
                                    ThemeStore.update { it.copy(appLanguage = AppLanguage.RU) }
                                }
                                LanguageChoiceCard(
                                    code = "EN",
                                    title = "English",
                                    subtitle = "English interface",
                                    selected = theme.appLanguage == AppLanguage.EN,
                                    accent = accent
                                ) {
                                    Haptics.tick(ctx, view)
                                    ThemeStore.update { it.copy(appLanguage = AppLanguage.EN) }
                                }
                            }

                            Spacer(Modifier.height(28.dp))

                            Button(
                                onClick = { Haptics.snap(ctx, view); step = 1 },
                                colors = ButtonDefaults.buttonColors(containerColor = accent),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth().height(50.dp)
                            ) {
                                Text(
                                    if (en) "Continue →" else "Продолжить →",
                                    color = onAccentColor(accent),
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    // STEP 1: Features & Audio Permissions
                    1 -> {
                        Column(
                            Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            ResonaBrandMark(84.dp)
                            Spacer(Modifier.height(16.dp))
                            Text(
                                "Resona",
                                color = rc.ink,
                                fontSize = 29.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 0.5.sp
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                if (en) "Offline Hi-Res player with C++ 64-bit DSP,\nDaylist, Auto-Mix and Spicy Lyrics"
                                else "Офлайн Hi-Res плеер с C++ 64-bit DSP,\nDaylist, Auto-Mix и послоговыми текстами",
                                color = rc.ink.copy(alpha = 0.68f),
                                fontSize = 13.5.sp,
                                lineHeight = 20.sp,
                                textAlign = TextAlign.Center
                            )

                            Spacer(Modifier.height(18.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                listOf("64-bit DSP", "Daylist", "Auto-Mix", "Spicy Lyrics").forEach { tag ->
                                    Box(
                                        Modifier
                                            .clip(RoundedCornerShape(50))
                                            .background(accent.copy(alpha = 0.12f))
                                            .border(0.7.dp, accent.copy(alpha = 0.36f), RoundedCornerShape(50))
                                            .padding(horizontal = 11.dp, vertical = 5.dp)
                                    ) { Text(tag, color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                                }
                            }

                            Spacer(Modifier.height(26.dp))

                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(rc.cardBg)
                                    .border(
                                        0.8.dp,
                                        if (hasAudioPerm) (if (rc.isLight) Color(0xFF059669) else Color(0xFF34D399)).copy(alpha = 0.5f) else rc.ink.copy(alpha = 0.11f),
                                        RoundedCornerShape(16.dp)
                                    )
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Box(
                                        Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(if (hasAudioPerm) (if (rc.isLight) Color(0xFF059669) else Color(0xFF34D399)).copy(alpha = 0.18f) else accent.copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (hasAudioPerm) IconCheck((if (rc.isLight) Color(0xFF059669) else Color(0xFF34D399)), 18.dp)
                                        else IconFolder(accent, 19.dp)
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            if (hasAudioPerm) (if (en) "Audio access granted" else "Доступ к музыке выдан")
                                            else (if (en) "Music & Notifications" else "Доступ к музыке"),
                                            color = rc.ink,
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            if (hasAudioPerm) (if (en) "Ready to pick your music folders" else "Можно выбрать папки с библиотекой")
                                            else (if (en) "Needed to scan local audio & show playback controls" else "Нужен для поиска треков и медиа-уведомления"),
                                            color = rc.ink.copy(alpha = 0.58f),
                                            fontSize = 11.5.sp,
                                            lineHeight = 16.sp
                                        )
                                    }
                                }

                                if (!hasAudioPerm) {
                                    Button(
                                        onClick = { Haptics.snap(ctx, view); onRequestAudioPerm() },
                                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth().height(46.dp)
                                    ) {
                                        Text(
                                            if (en) "Grant access" else "Выдать доступ",
                                            color = onAccentColor(accent),
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(18.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(
                                    onClick = { Haptics.tick(ctx, view); step = 0 },
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.weight(0.68f).height(50.dp)
                                ) { Text(if (en) "Back" else "Назад", color = rc.ink) }

                                Button(
                                    onClick = { Haptics.tick(ctx, view); step = 2 },
                                    enabled = hasAudioPerm,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = accent,
                                        disabledContainerColor = rc.ink.copy(alpha = 0.10f)
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.weight(1.45f).height(50.dp)
                                ) {
                                    Text(
                                        if (en) "Music folders →" else "Папки с музыкой →",
                                        color = if (hasAudioPerm) onAccentColor(accent) else rc.ink.copy(alpha = 0.35f),
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    // STEP 2: Music Folders
                    else -> {
                        Column(Modifier.fillMaxSize()) {
                            Text(
                                if (en) "Music Folders" else "Папки с музыкой",
                                color = rc.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold
                            )
                            Text(
                                if (en) "Pick where your tracks live — changeable anytime in Settings"
                                else "Выбери папки с треками — потом можно изменить в Настройках",
                                color = rc.ink.copy(alpha = 0.58f), fontSize = 12.sp
                            )

                            Spacer(Modifier.height(12.dp))

                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val allSel = folders.isNotEmpty() && selectedFolders.size == folders.size
                                OutlinedButton(
                                    onClick = {
                                        Haptics.tick(ctx, view)
                                        folderMode = FolderMode.AUTO
                                        val sp = folders.filter { it.path.contains("SpotifyFLAC", true) }.map { it.path }.toSet()
                                        selectedFolders = sp.ifEmpty { folders.map { it.path }.toSet() }
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(vertical = 8.dp)
                                ) { Text(if (en) "Auto" else "Авто", color = rc.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }

                                OutlinedButton(
                                    onClick = {
                                        Haptics.tick(ctx, view)
                                        if (allSel) { folderMode = FolderMode.CUSTOM; selectedFolders = emptySet() }
                                        else { folderMode = FolderMode.ALL; selectedFolders = folders.map { it.path }.toSet() }
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(vertical = 8.dp)
                                ) {
                                    Text(
                                        if (allSel) (if (en) "Clear all" else "Снять все") else (if (en) "Select all" else "Все папки"),
                                        color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            Spacer(Modifier.height(10.dp))

                            if (loadingFolders) {
                                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(color = accent)
                                }
                            } else if (folders.isEmpty()) {
                                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    Text(
                                        if (en) "No audio folders found on device yet" else "Папки с аудио пока не найдены",
                                        color = rc.ink.copy(alpha = 0.56f), fontSize = 13.sp
                                    )
                                }
                            } else {
                                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(folders, key = { it.path }) { f ->
                                        val checked = f.path in selectedFolders
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(if (checked) accent.copy(alpha = 0.14f) else rc.cardBg)
                                                .border(0.6.dp, if (checked) accent.copy(alpha = 0.45f) else rc.ink.copy(alpha = 0.09f), RoundedCornerShape(12.dp))
                                                .clickable {
                                                    Haptics.tick(ctx, view)
                                                    val nxt = if (checked) selectedFolders - f.path else selectedFolders + f.path
                                                    selectedFolders = nxt
                                                    folderMode = if (nxt.size == folders.size) FolderMode.ALL else FolderMode.CUSTOM
                                                }
                                                .padding(horizontal = 12.dp, vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Checkbox(
                                                checked = checked,
                                                onCheckedChange = null,
                                                colors = CheckboxDefaults.colors(checkedColor = accent, checkmarkColor = onAccentColor(accent), uncheckedColor = rc.ink.copy(alpha = 0.45f))
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(f.displayName, color = rc.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(f.path, color = rc.ink.copy(alpha = 0.52f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            Text("${f.trackCount}", color = if (checked) accent else rc.ink.copy(alpha = 0.6f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.height(10.dp))
                            val totalSel = folders.filter { it.path in selectedFolders }.sumOf { it.trackCount }
                            Button(
                                onClick = { Haptics.snap(ctx, view); finishAll(startTour = true, saveFolderChoice = true) },
                                enabled = !loadingFolders,
                                colors = ButtonDefaults.buttonColors(containerColor = accent),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth().height(48.dp)
                            ) {
                                Text(
                                    if (totalSel > 0) (if (en) "Quick UI Tour ($totalSel tracks) →" else "Быстрый обзор ($totalSel) →")
                                    else (if (en) "Quick UI Tour →" else "Быстрый обзор плеера →"),
                                    color = onAccentColor(accent),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { Haptics.tick(ctx, view); step = 1 }) {
                                    Text(if (en) "← Back" else "← Назад", color = rc.ink.copy(alpha = 0.72f), fontSize = 12.5.sp)
                                }
                                TextButton(onClick = { Haptics.tick(ctx, view); finishAll(startTour = false, saveFolderChoice = true) }) {
                                    Text(if (en) "Go straight to Player" else "Сразу в плеер", color = rc.ink.copy(alpha = 0.78f), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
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
private fun LanguageChoiceCard(
    code: String,
    title: String,
    subtitle: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val rc = LocalResonaColors.current
    val bg by animateColorAsState(if (selected) accent.copy(alpha = 0.16f) else rc.cardBg, tween(180), label = "lcBg")
    val brd by animateColorAsState(if (selected) accent.copy(alpha = 0.65f) else rc.ink.copy(alpha = 0.10f), tween(180), label = "lcBrd")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(if (selected) 1.2.dp else 0.7.dp, brd, RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (selected) accent else rc.ink.copy(alpha = 0.09f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                code,
                color = if (selected) onAccentColor(accent) else rc.ink.copy(alpha = 0.84f),
                fontSize = 14.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = rc.ink, fontSize = 16.5.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = rc.ink.copy(alpha = 0.58f), fontSize = 12.sp)
        }
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .border(2.dp, if (selected) accent else rc.ink.copy(alpha = 0.32f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (selected) Box(Modifier.size(11.dp).clip(CircleShape).background(accent))
        }
    }
}

enum class TourTargetScreen { PLAYER, LIBRARY_HOME, LIBRARY_TRACKS, EQUALIZER }

private data class SpotlightStep(
    val anchorKey: String,
    val screen: TourTargetScreen,
    val cornerDp: Float,
    val padDp: Float,
    val sectionRu: String,
    val sectionEn: String,
    val titleRu: String,
    val titleEn: String,
    val descRu: String,
    val descEn: String,
    val holdHintRu: String? = null,
    val holdHintEn: String? = null,
    val optional: Boolean = false
)

private val SPOTLIGHT_STEPS = listOf(
    SpotlightStep(
        anchorKey = "cover", screen = TourTargetScreen.PLAYER, cornerDp = 24f, padDp = 4f,
        sectionRu = "ПЛЕЕР", sectionEn = "PLAYER",
        titleRu = "Жесты по обложке", titleEn = "Cover Artwork Gestures",
        descRu = "Свайпай влево или вправо для смены трека. Свайп вверх открывает Библиотеку, а свайп вниз — послоговые тексты.",
        descEn = "Swipe left or right to switch tracks. Swipe up for Library, or swipe down for synced lyrics.",
        holdHintRu = "Кнопки в углу обложки: тексты и инфо о треке (включая Valence и теги настроения)",
        holdHintEn = "Corner buttons open lyrics and track info (including Valence & mood editor)"
    ),
    SpotlightStep(
        anchorKey = "vibe", screen = TourTargetScreen.PLAYER, cornerDp = 26f, padDp = 5f,
        sectionRu = "ПЛЕЕР", sectionEn = "PLAYER",
        titleRu = "Вайб, AI DJ и Радио", titleEn = "Vibe, AI DJ & Radio",
        descRu = "Короткий тап резко меняет волну и подбирает свежий контрастный трек под настроение.",
        descEn = "Tap to shift the vibe and jump into a fresh contrasting track.",
        holdHintRu = "Зажать: запрос к AI DJ (по жанру, артисту или настроению) и Discovery Радио",
        holdHintEn = "Hold: open AI DJ mood/vibe requests & Discovery Radio",
        optional = true
    ),
    SpotlightStep(
        anchorKey = "fav", screen = TourTargetScreen.PLAYER, cornerDp = 26f, padDp = 5f,
        sectionRu = "ПЛЕЕР", sectionEn = "PLAYER",
        titleRu = "Избранное и плейлисты", titleEn = "Favorites & Playlists",
        descRu = "Один тап добавляет или убирает текущий трек из Избранного.",
        descEn = "Tap to add or remove the current track from Favorites.",
        holdHintRu = "Зажать: сразу добавить трек в любой свой плейлист",
        holdHintEn = "Hold: add this track directly to any custom playlist",
        optional = true
    ),
    SpotlightStep(
        anchorKey = "queue", screen = TourTargetScreen.PLAYER, cornerDp = 20f, padDp = 6f,
        sectionRu = "ПЛЕЕР", sectionEn = "PLAYER",
        titleRu = "Счётчик и очередь", titleEn = "Play Queue",
        descRu = "Показывает позицию в текущей очереди. Тап открывает список следующих треков, где их можно переставлять и удалять.",
        descEn = "Shows your position in the active queue. Tap to reorder, jump or rebuild upcoming tracks.",
        optional = true
    ),
    SpotlightStep(
        anchorKey = "sleep", screen = TourTargetScreen.PLAYER, cornerDp = 26f, padDp = 5f,
        sectionRu = "ПЛЕЕР", sectionEn = "PLAYER",
        titleRu = "Таймер сна", titleEn = "Sleep Timer",
        descRu = "Гибкий таймер: в заданное время, через минуты или до конца трека/очереди — с плавным 10с затуханием.",
        descEn = "Flexible timer: at a clock time, custom duration, or end of track/queue with a 10s fade-out.",
        holdHintRu = "Зажать при активном таймере: мгновенный сброс",
        holdHintEn = "Hold while active: cancel timer immediately",
        optional = true
    ),
    SpotlightStep(
        anchorKey = "shuffle", screen = TourTargetScreen.PLAYER, cornerDp = 26f, padDp = 5f,
        sectionRu = "ПЛЕЕР", sectionEn = "PLAYER",
        titleRu = "Умный шафл и Auto-Mix", titleEn = "Smart Shuffle & Auto-Mix",
        descRu = "Тап переключает: По порядку → Шафл → Умный шафл (учитывает TasteGraph, BPM, ключ и эмоциональный Valence).",
        descEn = "Tap cycles: In Order → Shuffle → Smart Shuffle (powered by TasteGraph, BPM, key & mood valence).",
        holdHintRu = "Зажать: Повтор трека, вкл/выкл Auto-Mix и «Свести сейчас»",
        holdHintEn = "Hold: Repeat Track, Auto-Mix toggle & Mix Now",
        optional = true
    ),
    SpotlightStep(
        anchorKey = "wave", screen = TourTargetScreen.PLAYER, cornerDp = 20f, padDp = 3f,
        sectionRu = "ПЛЕЕР", sectionEn = "PLAYER",
        titleRu = "Лента-волна", titleEn = "Tape Waveform",
        descRu = "Тяни волну пальцем влево или вправо для точной перемотки до секунды. По центру — Play/Pause, по краям — переключение треков.",
        descEn = "Drag the moving waveform left or right for exact seeking. Center toggles Play/Pause; side buttons skip tracks."
    ),
    SpotlightStep(
        anchorKey = "nav", screen = TourTargetScreen.PLAYER, cornerDp = 16f, padDp = 2f,
        sectionRu = "НАВИГАЦИЯ", sectionEn = "NAVIGATION",
        titleRu = "Нижняя панель и «Назад»", titleEn = "Bottom Bar & Back History",
        descRu = "Библиотека, 64-битный Эквалайзер, Поиск и Настройки. У каждого раздела своя история «Назад», а на плеере — защита от случайного выхода.",
        descEn = "Library, 64-bit Equalizer, Search and Settings. Each section keeps its own Back history, with double-back exit guard.",
        holdHintRu = "Зажать иконку меню справа: быстрый вход в тему и внешний вид",
        holdHintEn = "Hold the menu icon on the right: jump straight to Theme settings"
    ),
    SpotlightStep(
        anchorKey = "lib_daylist", screen = TourTargetScreen.LIBRARY_HOME, cornerDp = 18f, padDp = 4f,
        sectionRu = "БИБЛИОТЕКА", sectionEn = "LIBRARY",
        titleRu = "Главная и офлайн Daylist", titleEn = "Home & Offline Daylist",
        descRu = "Быстрые плитки, недавние треки, чипы настроений и личный Daylist, который сам меняется 6 раз в день по твоей истории и вкусу — полностью офлайн.",
        descEn = "Quick tiles, recents, mood chips, and a personal Daylist that updates across 6 daily slots from your local taste — 100% offline.",
        holdHintRu = "Нажми на Daylist, чтобы открыть все 30 треков и сохранить удачный сет кнопкой «+»",
        holdHintEn = "Tap Daylist to browse all 30 tracks and save your favorite mix with '+'",
        optional = true
    ),
    SpotlightStep(
        anchorKey = "lib_tracks_bar", screen = TourTargetScreen.LIBRARY_TRACKS, cornerDp = 14f, padDp = 4f,
        sectionRu = "БИБЛИОТЕКА", sectionEn = "LIBRARY",
        titleRu = "Пинч-зум и сортировка", titleEn = "Pinch-to-Zoom & Sorting",
        descRu = "Своди и разводи двумя пальцами на любом списке треков, чтобы плавно переключаться между 6 масштабами — от компактного списка в 2 колонки до крупной сетки обложек.",
        descEn = "Pinch with two fingers on any track list to switch between 6 layouts — from 2-column compact text to large artwork grids.",
        holdHintRu = "Кнопка сетки справа переключает масштаб одной рукой",
        holdHintEn = "Tap the grid pill on the right to cycle layouts one-handed"
    ),
    SpotlightStep(
        anchorKey = "eq_pills", screen = TourTargetScreen.EQUALIZER, cornerDp = 22f, padDp = 5f,
        sectionRu = "ЭКВАЛАЙЗЕР · C++ DSP", sectionEn = "EQUALIZER · C++ DSP",
        titleRu = "Лимитер, Тембр и EQ", titleEn = "Limiter, Tone & EQ",
        descRu = "Включай отдельно Лимитер (защита от хрипа на любом бусте), ручки Бас/Верха и сам 64-битный эквалайзер.",
        descEn = "Toggle Lookahead Limiter (zero clipping), Bass/Treble tone shelves, and the 64-bit equalizer independently."
    ),
    SpotlightStep(
        anchorKey = "eq_bank", screen = TourTargetScreen.EQUALIZER, cornerDp = 16f, padDp = 3f,
        sectionRu = "ЭКВАЛАЙЗЕР · C++ DSP", sectionEn = "EQUALIZER · C++ DSP",
        titleRu = "Точная настройка полос", titleEn = "Precision Band Control",
        descRu = "Веди пальцем прямо по полосам, чтобы нарисовать кривую. Доступен Графический (10 полос) и Параметрик (до 32 полос) с импортом JSON/AutoEQ.",
        descEn = "Drag across faders to sculpt your curve. Switch between 10-band Graphic and 32-band Parametric with JSON/AutoEQ import.",
        holdHintRu = "Двойной тап по полосе — сброс в 0 dB · Тап по цифре — ручной ввод",
        holdHintEn = "Double-tap a fader to reset to 0 dB · Tap any value badge to type exact numbers"
    ),
    SpotlightStep(
        anchorKey = "eq_tabs", screen = TourTargetScreen.EQUALIZER, cornerDp = 24f, padDp = 5f,
        sectionRu = "ЭКВАЛАЙЗЕР · C++ DSP", sectionEn = "EQUALIZER · C++ DSP",
        titleRu = "Динамика и DVC", titleEn = "Dynamics & DVC",
        descRu = "Свайпни на вторую вкладку: там Компрессор, баланс, усиление выхода и DVC — обход системных эффектов Android.",
        descEn = "Swipe to the second tab for Soft-Knee Compressor, Balance, Output Boost and DVC system-FX bypass."
    )
)

@Composable
fun SpotlightTourOverlay(
    accent: Color,
    coverCornerDp: Float = 22f,
    onSwitchScreen: (TourTargetScreen) -> Unit,
    onClose: () -> Unit
) {
    val rc = LocalResonaColors.current
    val ctx = LocalContext.current
    val view = LocalView.current
    val en = LocalStrings.current.isEn
    val density = LocalDensity.current

    var index by remember { mutableIntStateOf(0) }
    var lastDir by remember { mutableIntStateOf(1) }
    val step = SPOTLIGHT_STEPS[index]

    LaunchedEffect(index) {
        if (step.screen == TourTargetScreen.EQUALIZER) TourAnchors.requestedEqPage.intValue = 0
        onSwitchScreen(step.screen)
        if (step.optional) {
            delay(230L)
            if (TourAnchors.rects[step.anchorKey] == null) {
                val next = index + lastDir
                if (next in SPOTLIGHT_STEPS.indices) index = next
                else if (lastDir > 0) onClose()
                else index = 0
            }
        }
    }
    DisposableEffect(Unit) {
        TourAnchors.isTracking = true
        onDispose {
            TourAnchors.isTracking = false
            TourAnchors.requestedEqPage.intValue = -1
        }
    }

    val inf = rememberInfiniteTransition(label = "spPulse")
    val pulse by inf.animateFloat(
        initialValue = 0.45f, targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "spGlow"
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent()
                        ev.changes.forEach { it.consume() }
                    }
                }
            }
    ) {
        val screenW = with(density) { maxWidth.toPx() }
        val screenH = with(density) { maxHeight.toPx() }
        val safeMargin = with(density) { 8.dp.toPx() }
        val padPx = with(density) { step.padDp.dp.toPx() }

        @Suppress("UNUSED_VARIABLE") val anchorVer = TourAnchors.version.intValue
        val rawRect = TourAnchors.rects[step.anchorKey]
        val targetRect = rawRect?.let {
            val l = (it.left - padPx).coerceIn(safeMargin, (screenW - safeMargin - 24f).coerceAtLeast(safeMargin))
            val r = (it.right + padPx).coerceIn(l + 16f, (screenW - safeMargin).coerceAtLeast(l + 16f))
            val tTop = (it.top - padPx).coerceIn(safeMargin, (screenH - safeMargin - 24f).coerceAtLeast(safeMargin))
            val bBot = (it.bottom + padPx).coerceIn(tTop + 16f, (screenH - safeMargin).coerceAtLeast(tTop + 16f))
            Rect(l, tTop, r, bBot)
        }

        val desiredCornerDp = if (step.anchorKey == "cover") (coverCornerDp + 2f) else step.cornerDp
        val animSpec = spring<Float>(dampingRatio = 0.84f, stiffness = 320f)
        val aLeft by animateFloatAsState(targetRect?.left ?: safeMargin, animSpec, label = "spL")
        val aTop by animateFloatAsState(targetRect?.top ?: safeMargin, animSpec, label = "spT")
        val aRight by animateFloatAsState(targetRect?.right ?: (screenW - safeMargin), animSpec, label = "spR")
        val aBottom by animateFloatAsState(targetRect?.bottom ?: (screenH * 0.4f), animSpec, label = "spB")
        val aCorner by animateFloatAsState(with(density) { desiredCornerDp.dp.toPx() }, animSpec, label = "spC")
        val hasHole by animateFloatAsState(if (targetRect != null) 1f else 0f, tween(200), label = "spH")

        val holeCenterY = if (targetRect != null) (aTop + aBottom) * 0.5f else screenH * 0.5f
        val placeCardTop = targetRect != null && holeCenterY > screenH * 0.48f

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        ) {
            drawRect(Color(0xFF060810).copy(alpha = 0.78f))
            if (hasHole > 0.02f && aRight > aLeft + 2f && aBottom > aTop + 2f) {
                val rectSize = Size(aRight - aLeft, aBottom - aTop)
                val maxR = minOf(rectSize.width, rectSize.height) * 0.5f
                val effCorner = aCorner.coerceAtMost(maxR)
                val cr = CornerRadius(effCorner, effCorner)
                drawRoundRect(
                    color = Color.Transparent,
                    topLeft = Offset(aLeft, aTop),
                    size = rectSize,
                    cornerRadius = cr,
                    blendMode = BlendMode.Clear
                )
                val haloPad = 2.5.dp.toPx()
                drawRoundRect(
                    color = accent.copy(alpha = 0.24f * pulse * hasHole),
                    topLeft = Offset(aLeft - haloPad, aTop - haloPad),
                    size = Size(rectSize.width + haloPad * 2f, rectSize.height + haloPad * 2f),
                    cornerRadius = CornerRadius(effCorner + haloPad, effCorner + haloPad),
                    style = Stroke(width = 3.5.dp.toPx())
                )
                drawRoundRect(
                    color = accent.copy(alpha = (0.78f + 0.22f * pulse) * hasHole),
                    topLeft = Offset(aLeft, aTop),
                    size = rectSize,
                    cornerRadius = cr,
                    style = Stroke(width = 1.9.dp.toPx())
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top))
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 16.dp)
        ) {
            Column(
                modifier = Modifier
                    .align(if (placeCardTop) Alignment.TopCenter else Alignment.BottomCenter)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(rc.dialogBg.copy(alpha = 0.97f))
                    .border(0.9.dp, accent.copy(alpha = 0.48f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50))
                            .background(accent.copy(alpha = 0.16f))
                            .padding(horizontal = 9.dp, vertical = 3.dp)
                    ) {
                        Text(
                            "${if (en) step.sectionEn else step.sectionRu} · ${index + 1}/${SPOTLIGHT_STEPS.size}",
                            color = accent, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.6.sp
                        )
                    }
                    Text(
                        if (en) "Skip" else "Пропустить",
                        color = rc.ink.copy(alpha = 0.56f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { Haptics.tick(ctx, view); onClose() }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                AnimatedContent(
                    targetState = index,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(110)) },
                    label = "spText"
                ) { curIdx ->
                    val s = SPOTLIGHT_STEPS[curIdx]
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            if (en) s.titleEn else s.titleRu,
                            color = rc.ink,
                            fontSize = 16.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            if (en) s.descEn else s.descRu,
                            color = rc.ink.copy(alpha = 0.84f),
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp
                        )
                        val hold = if (en) s.holdHintEn else s.holdHintRu
                        if (!hold.isNullOrBlank()) {
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                    .background(accent.copy(alpha = 0.11f))
                                    .border(0.6.dp, accent.copy(alpha = 0.30f), RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
                                Text(hold, color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, lineHeight = 15.sp)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(2.dp))
                LinearProgressIndicator(
                    progress = { (index + 1).toFloat() / SPOTLIGHT_STEPS.size },
                    color = accent,
                    trackColor = rc.ink.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(50))
                )

                Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (index > 0) {
                        OutlinedButton(
                            onClick = { Haptics.tick(ctx, view); lastDir = -1; index-- },
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            modifier = Modifier.height(40.dp)
                        ) { Text(if (en) "Back" else "Назад", color = rc.ink, fontSize = 12.5.sp) }
                    }
                    Spacer(Modifier.weight(1f))
                    val isLast = index == SPOTLIGHT_STEPS.lastIndex
                    Button(
                        onClick = {
                            Haptics.snap(ctx, view)
                            if (isLast) onClose() else { lastDir = 1; index++ }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                        modifier = Modifier.height(40.dp)
                    ) {
                        Text(
                            if (isLast) (if (en) "Done!" else "Готово!") else (if (en) "Next →" else "Дальше →"),
                            color = onAccentColor(accent),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
