package com.aidj.app

import android.content.Context
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF17223B), Color(0xFF0E1426))
                )
            )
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

            drawCircle(
                color = Color(0xFF38D4F5),
                radius = ringR,
                center = Offset(cx, cy),
                style = Stroke(width = w * 0.082f)
            )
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OnboardingOverlay(
    hasAudioPerm: Boolean,
    accent: Color,
    onRequestAudioPerm: () -> Unit,
    onLoadLibrary: (resetQueue: Boolean) -> Unit,
    onFinish: () -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val theme by ThemeStore.config.collectAsState()
    val en = theme.appLanguage == AppLanguage.EN

    var step by remember { mutableIntStateOf(0) } // 0 = welcome+perm, 1 = folders, 2 = quick guide
    var folders by remember { mutableStateOf<List<AudioFolder>>(emptyList()) }
    var loadingFolders by remember { mutableStateOf(false) }
    var folderMode by remember { mutableStateOf(TrackRepository.getFolderMode(ctx)) }
    var selectedFolders by remember { mutableStateOf(TrackRepository.getSelectedFolders(ctx)) }

    LaunchedEffect(step, hasAudioPerm) {
        if (step == 1 && hasAudioPerm) {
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

    fun finishAll(ensureScan: Boolean) {
        OnboardingStore.markDone(ctx)
        if (ensureScan && hasAudioPerm && DjEngine.state.value.allTracks.isEmpty()) {
            onLoadLibrary(false)
        }
        onFinish()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0E1322), Color(0xFF0A0C14), Color(0xFF07090F))
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 12.dp)) {
            // Top bar: step indicator + language switcher + skip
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
                                .background(if (i <= step) accent else Color.White.copy(alpha = 0.18f))
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.08f))
                            .padding(2.dp)
                    ) {
                        listOf(AppLanguage.RU to "RU", AppLanguage.EN to "EN").forEach { (lg, lbl) ->
                            val sel = theme.appLanguage == lg
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(if (sel) accent else Color.Transparent)
                                    .clickable {
                                        Haptics.tick(ctx, view)
                                        ThemeStore.update { it.copy(appLanguage = lg) }
                                    }
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    lbl,
                                    color = if (sel) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.72f),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    Text(
                        if (en) "Skip" else "Пропустить",
                        color = Color.White.copy(alpha = 0.56f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { Haptics.tick(ctx, view); finishAll(ensureScan = true) }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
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
                    0 -> {
                        Column(
                            Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            ResonaBrandMark(86.dp)
                            Spacer(Modifier.height(18.dp))
                            Text(
                                "Resona",
                                color = Color.White,
                                fontSize = 30.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 0.5.sp
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                if (en) "Hi-Res local player with C++ 64-bit DSP,\nAuto-Mix DJ engine and Spicy Lyrics"
                                else "Локальный плеер с C++ 64-bit DSP,\nумным Auto-Mix и послоговыми текстами",
                                color = Color.White.copy(alpha = 0.68f),
                                fontSize = 13.5.sp,
                                lineHeight = 20.sp,
                                textAlign = TextAlign.Center
                            )

                            Spacer(Modifier.height(18.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                listOf("64-bit DSP", "Auto-Mix", "Spicy Lyrics").forEach { tag ->
                                    Box(
                                        Modifier
                                            .clip(RoundedCornerShape(50))
                                            .background(accent.copy(alpha = 0.12f))
                                            .border(0.7.dp, accent.copy(alpha = 0.36f), RoundedCornerShape(50))
                                            .padding(horizontal = 11.dp, vertical = 5.dp)
                                    ) {
                                        Text(tag, color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }

                            Spacer(Modifier.height(28.dp))

                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color.White.copy(alpha = 0.045f))
                                    .border(
                                        0.8.dp,
                                        if (hasAudioPerm) Color(0xFF34D399).copy(alpha = 0.5f) else Color.White.copy(alpha = 0.11f),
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
                                            .background(if (hasAudioPerm) Color(0xFF34D399).copy(alpha = 0.18f) else accent.copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (hasAudioPerm) IconCheck(Color(0xFF34D399), 18.dp)
                                        else IconFolder(accent, 19.dp)
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            if (hasAudioPerm) (if (en) "Audio access granted" else "Доступ к музыке выдан")
                                            else (if (en) "Step 1 · Music access" else "Шаг 1 · Доступ к музыке"),
                                            color = Color.White,
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            if (hasAudioPerm) (if (en) "Ready to pick your music folders" else "Можно выбрать папки с библиотекой")
                                            else (if (en) "Needed to scan your local audio & show playback controls" else "Нужен для поиска треков и медиа-уведомления"),
                                            color = Color.White.copy(alpha = 0.58f),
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
                                            color = Color(0xFF0A0B0F),
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(18.dp))
                            Button(
                                onClick = { Haptics.tick(ctx, view); step = 1 },
                                enabled = hasAudioPerm,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = accent,
                                    disabledContainerColor = Color.White.copy(alpha = 0.10f)
                                ),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth().height(50.dp)
                            ) {
                                Text(
                                    if (en) "Choose music folders →" else "Выбрать папки с музыкой →",
                                    color = if (hasAudioPerm) Color(0xFF0A0B0F) else Color.White.copy(alpha = 0.35f),
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    1 -> {
                        Column(Modifier.fillMaxSize()) {
                            Text(
                                if (en) "Music Folders" else "Папки с музыкой",
                                color = Color.White,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                if (en) "Pick where your tracks live — you can change this anytime in Settings"
                                else "Выбери папки с треками — потом можно изменить в Настройках",
                                color = Color.White.copy(alpha = 0.58f),
                                fontSize = 12.sp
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
                                ) { Text(if (en) "Auto" else "Авто", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }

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
                                        color = Color.White.copy(alpha = 0.56f), fontSize = 13.sp
                                    )
                                }
                            } else {
                                LazyColumn(
                                    Modifier.weight(1f).fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    items(folders, key = { it.path }) { f ->
                                        val checked = f.path in selectedFolders
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(if (checked) accent.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.045f))
                                                .border(
                                                    0.6.dp,
                                                    if (checked) accent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.09f),
                                                    RoundedCornerShape(12.dp)
                                                )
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
                                                colors = CheckboxDefaults.colors(
                                                    checkedColor = accent,
                                                    checkmarkColor = Color(0xFF0A0B0F),
                                                    uncheckedColor = Color.White.copy(alpha = 0.45f)
                                                )
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(f.displayName, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(f.path, color = Color.White.copy(alpha = 0.52f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            Text("${f.trackCount}", color = if (checked) accent else Color.White.copy(alpha = 0.6f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.height(12.dp))
                            val totalSel = folders.filter { it.path in selectedFolders }.sumOf { it.trackCount }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(
                                    onClick = { Haptics.tick(ctx, view); step = 0 },
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.weight(0.75f).height(48.dp)
                                ) { Text(if (en) "Back" else "Назад", color = Color.White) }

                                Button(
                                    onClick = {
                                        Haptics.snap(ctx, view)
                                        val finalMode = when {
                                            selectedFolders.isEmpty() || selectedFolders.size == folders.size -> FolderMode.ALL
                                            else -> FolderMode.CUSTOM
                                        }
                                        TrackRepository.setFolders(ctx, finalMode, if (finalMode == FolderMode.CUSTOM) selectedFolders else emptySet())
                                        onLoadLibrary(true)
                                        step = 2
                                    },
                                    enabled = !loadingFolders,
                                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.weight(1.45f).height(48.dp)
                                ) {
                                    Text(
                                        if (totalSel > 0) (if (en) "Continue ($totalSel) →" else "Далее ($totalSel) →")
                                        else (if (en) "Continue →" else "Далее →"),
                                        color = Color(0xFF0A0B0F),
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        QuickGuidePagerBody(
                            accent = accent,
                            finishLabel = if (en) "Open Player" else "Открыть плеер",
                            onDone = { finishAll(ensureScan = true) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun QuickGuideOverlay(
    accent: Color,
    onClose: () -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val en = LocalStrings.current.isEn

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0E1322), Color(0xFF0A0C14), Color(0xFF07090F))
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ResonaBrandMark(34.dp)
                    Text(
                        if (en) "Quick Guide" else "Быстрый гид",
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.09f))
                        .clickable { Haptics.tick(ctx, view); onClose() },
                    contentAlignment = Alignment.Center
                ) { IconClose(Color.White, 15.dp) }
            }

            Spacer(Modifier.height(14.dp))

            QuickGuidePagerBody(
                accent = accent,
                finishLabel = if (en) "Got it!" else "Понятно!",
                onDone = onClose,
                modifier = Modifier.weight(1f).fillMaxWidth()
            )
        }
    }
}

private data class GuideTip(val title: String, val desc: String)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickGuidePagerBody(
    accent: Color,
    finishLabel: String,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val en = LocalStrings.current.isEn
    val pager = rememberPagerState(initialPage = 0, pageCount = { 4 })
    val scope = rememberCoroutineScope()

    val titles = remember(en) {
        if (en) listOf(
            "Player & Gestures",
            "Hidden Long-Presses",
            "64-bit DSP & Equalizer",
            "Lyrics, Last.fm & PC"
        ) else listOf(
            "Плеер и жесты",
            "Секретные долгие тапы",
            "C++ DSP и Эквалайзер",
            "Тексты, Last.fm и ПК"
        )
    }
    val subs = remember(en) {
        if (en) listOf(
            "Everything on the main screen is designed for one-handed swipes",
            "Hold the action icons to unlock power-user shortcuts",
            "Studio-grade sound engine running natively in C++",
            "Turn local FLACs into a connected streaming-like experience"
        ) else listOf(
            "Главный экран заточен под быстрые свайпы одной рукой",
            "Зажми кнопки под обложкой — там спрятаны главные фишки",
            "Собственный 64-битный аудиодвижок на C++ без системного мыла",
            "Максимум от локальной библиотеки: тексты, скробблинг и ПК"
        )
    }
    val pages = remember(en) {
        if (en) listOf(
            listOf(
                GuideTip("Swipe artwork left / right", "Switch tracks smoothly — works on the mini-player too"),
                GuideTip("Swipe artwork up or down", "Instantly jump into your Library"),
                GuideTip("Poweramp tape waveform", "Drag the moving waveform left or right for exact seeking"),
                GuideTip("Queue counter & Heart", "Tap «20 / 1300» for Play Queue; tap Heart to favorite (hold to add to playlist)")
            ),
            listOf(
                GuideTip("Sparkle (Vibe) — hold", "Opens AI DJ prompt & Discovery Radio controls"),
                GuideTip("Shuffle icon — hold", "Opens menu for Order, Repeat Track, Auto-Mix toggle & Mix Now"),
                GuideTip("Sleep Timer — hold", "Tap to pick 15/30/60m or End of Track; hold to cancel fast"),
                GuideTip("Settings icon — hold", "Jumps straight into Look & Lyrics theme settings")
            ),
            listOf(
                GuideTip("Graphic & Parametric EQ", "Double-tap any fader to reset to 0 dB; tap value badges to type exact numbers"),
                GuideTip("Import Poweramp / AutoEQ", "Load .json or .txt headphone presets right from the Equalizer screen"),
                GuideTip("Limit + Auto-Preamp + DVC", "Prevents clipping at any boost; DVC bypasses Android effects & uses volume headroom"),
                GuideTip("Device Profiles", "Remembers separate EQ, DVC and Bluetooth delay for BT, Wired and Speaker")
            ),
            listOf(
                GuideTip("Spicy Lyrics (Syllable Sync)", "Tap any lyric line to seek; tap Translate for line + word-by-word gloss"),
                GuideTip("Native Last.fm Scrobbling", "Connect once in Settings — works offline with auto-sync"),
                GuideTip("Auto-Mix & BPM Analyzer", "Detects BPM, Camelot key & LUFS in the background for seamless DJ transitions"),
                GuideTip("PC Connect over Wi-Fi", "Stream your phone library to Resona Desktop or control PC playback from phone")
            )
        ) else listOf(
            listOf(
                GuideTip("Свайп обложки влево / вправо", "Переключает треки — так же работает и на мини-плеере"),
                GuideTip("Свайп обложки вверх или вниз", "Мгновенно открывает Библиотеку"),
                GuideTip("Лента-волна как в Poweramp", "Потяни волну пальцем в сторону для точной перемотки"),
                GuideTip("Счётчик очереди и Сердечко", "Тап по «20 / 1300» — очередь; сердечко — в избранное (зажать — в плейлист)")
            ),
            listOf(
                GuideTip("Искорка (Вайб) — зажать", "Открывает запрос для AI DJ и режим Discovery Радио"),
                GuideTip("Шафл — зажать", "Меню порядка треков, Повтор трека, Auto-Mix и «Свести сейчас»"),
                GuideTip("Таймер сна — тап / зажать", "15/30/60 мин или «До конца трека» с 10с затуханием; зажать — сброс"),
                GuideTip("Иконка меню снизу — зажать", "Сразу открывает настройки темы и внешнего вида")
            ),
            listOf(
                GuideTip("Графический и Параметрик", "Двойной тап по фейдеру — сброс в 0 dB; тап по цифре — точный ввод"),
                GuideTip("Импорт пресетов", "Поддерживает JSON-пресеты Poweramp и текстовые профили AutoEQ"),
                GuideTip("Limit + Auto-Preamp + DVC", "Убирают хрип на любом бусте; DVC обходит системные улучшайзеры Android"),
                GuideTip("Профили устройств", "Отдельные настройки EQ, DVC и задержки спектра для BT, провода и динамика")
            ),
            listOf(
                GuideTip("Послоговые Spicy Lyrics", "Тап по строке перематывает трек; кнопка перевода даёт перевод + разбор слов"),
                GuideTip("Нативный Last.fm", "Скробблит сам прямо из плеера и копит офлайн-очередь без интернета"),
                GuideTip("Auto-Mix и анализ BPM", "В фоне считает BPM, ключ Camelot и LUFS для плавных сведений с Bass Swap"),
                GuideTip("PC Connect по Wi-Fi", "Раздаёт треки на Resona для ПК и работает как пульт управления")
            )
        )
    }

    Column(modifier = modifier) {
        HorizontalPager(
            state = pager,
            beyondViewportPageCount = 1,
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) { page ->
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(accent.copy(alpha = 0.16f))
                            .border(0.7.dp, accent.copy(alpha = 0.42f), RoundedCornerShape(13.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        when (page) {
                            0 -> IconHeart(accent, filled = true, size = 21.dp)
                            1 -> IconSparkle(accent, 22.dp)
                            2 -> IconEqBars(accent, 22.dp)
                            else -> IconLyrics(accent, 21.dp)
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(titles[page], color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text(subs[page], color = Color.White.copy(alpha = 0.58f), fontSize = 12.sp, lineHeight = 16.sp)
                    }
                }

                Spacer(Modifier.height(2.dp))

                pages[page].forEach { tip ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.048f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(tip.title, color = accent, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                        Text(tip.desc, color = Color.White.copy(alpha = 0.84f), fontSize = 12.sp, lineHeight = 17.sp)
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            repeat(4) { i ->
                val sel = pager.currentPage == i
                val w by animateDpAsState(if (sel) 22.dp else 7.dp, tween(200), label = "gDot")
                Box(
                    Modifier
                        .padding(horizontal = 3.dp)
                        .height(6.dp)
                        .width(w)
                        .clip(RoundedCornerShape(50))
                        .background(if (sel) accent else Color.White.copy(alpha = 0.22f))
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (pager.currentPage > 0) {
                OutlinedButton(
                    onClick = {
                        Haptics.tick(ctx, view)
                        scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(0.75f).height(48.dp)
                ) { Text(if (en) "Back" else "Назад", color = Color.White) }
            }
            val isLast = pager.currentPage == 3
            Button(
                onClick = {
                    Haptics.snap(ctx, view)
                    if (isLast) onDone()
                    else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
                },
                colors = ButtonDefaults.buttonColors(containerColor = accent),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1.4f).height(48.dp)
            ) {
                Text(
                    if (isLast) finishLabel else (if (en) "Next →" else "Дальше →"),
                    color = Color(0xFF0A0B0F),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
