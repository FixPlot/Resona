package com.aidj.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.platform.LocalView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

private enum class ActiveScreen { PLAYER, LIBRARY, EQUALIZER, SEARCH, LYRICS, SETTINGS }

class MainActivity : ComponentActivity() {
    private val hasAudioPermState = mutableStateOf(false)
    private var onboardingAtStart = false
    private var pendingBackupSecrets = false
    private val pendingBackupImportState = mutableStateOf<Pair<String, BackupPreview>?>(null)

    private val backupExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val incSec = pendingBackupSecrets
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val json = BackupManager.buildBackupJson(this@MainActivity, incSec)
                        contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) } != null
                    }.getOrDefault(false)
                }
                val en = AppStrings.current().isEn
                AppToast.show(
                    if (ok) (if (en) "Backup saved" else "Бэкап сохранён")
                    else (if (en) "Failed to write backup" else "Не удалось сохранить бэкап"),
                    isError = !ok
                )
            }
        }
    }

    private val backupImportLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val parsed = withContext(Dispatchers.IO) {
                    runCatching {
                        val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                            ?: return@runCatching null
                        val prev = BackupManager.inspectBackupJson(raw) ?: return@runCatching null
                        raw to prev
                    }.getOrNull()
                }
                if (parsed != null) {
                    pendingBackupImportState.value = parsed
                } else {
                    val en = AppStrings.current().isEn
                    AppToast.show(if (en) "Invalid Resona backup file" else "Неверный файл бэкапа Resona", isError = true)
                }
            }
        }
    }

    private fun audioPermName(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasAudioPermissionNow(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(this, audioPermName()) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun requestAudioPermissions() {
        val toAsk = buildList {
            if (!hasAudioPermissionNow()) add(audioPermName())
            if (Build.VERSION.SDK_INT >= 33 &&
                androidx.core.content.ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (toAsk.isNotEmpty()) permLauncher.launch(toAsk.toTypedArray())
        else hasAudioPermState.value = true
    }

    private val indexPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val cnt = withContext(Dispatchers.IO) { runCatching { TrackRepository.importIndexFromUri(this@MainActivity, uri) }.getOrDefault(0) }
                val s = AppStrings.current()
                AppToast.show(if (cnt > 0) String.format(s.indexLoadedFmt, cnt) else s.indexReadError, isError = cnt <= 0)
                if (cnt > 0) DjEngine.loadLibrary(this@MainActivity)
            }
        }
    }

    private val eqPresetPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val imported = withContext(Dispatchers.IO) { EqStore.importPresetFromUri(this@MainActivity, uri, "Imported") }
                val en = AppStrings.current().isEn
                AppToast.show(
                    if (imported != null) (if (en) "Preset imported: ${imported.name}" else "Импортирован пресет: ${imported.name}")
                    else (if (en) "Unsupported preset file" else "Не удалось прочитать пресет"),
                    isError = imported == null
                )
            }
        }
    }

    private var pendingWriteCallback: ((Boolean) -> Unit)? = null
    private val writeRequestLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val cb = pendingWriteCallback; pendingWriteCallback = null
        cb?.invoke(res.resultCode == RESULT_OK)
    }

    private var pendingDeleteCallback: ((Boolean) -> Unit)? = null
    private val deleteRequestLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val cb = pendingDeleteCallback; pendingDeleteCallback = null
        cb?.invoke(res.resultCode == RESULT_OK)
    }

    private var pendingCoverPickCallback: ((Uri) -> Unit)? = null
    private val coverImagePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val cb = pendingCoverPickCallback; pendingCoverPickCallback = null
        if (uri != null) cb?.invoke(uri)
    }

    private fun requestMediaWrite(uri: Uri, onResult: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val pi = MediaStore.createWriteRequest(contentResolver, listOf(uri))
                pendingWriteCallback = onResult
                writeRequestLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            }.onFailure { onResult(false) }
        } else onResult(true)
    }

    private fun requestMediaDelete(uri: Uri, onResult: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val pi = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
                pendingDeleteCallback = onResult
                deleteRequestLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            }.onFailure { onResult(false) }
        } else {
            val ok = runCatching { contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
            onResult(ok)
        }
    }

    private var pendingLyricsExportText: String = ""
    private val lyricsExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val txt = pendingLyricsExportText
        if (uri != null && txt.isNotEmpty()) {
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openOutputStream(uri)?.use { it.write(txt.toByteArray(Charsets.UTF_8)) } != null
                    }.getOrDefault(false)
                }
                val en = AppStrings.current().isEn
                AppToast.show(if (ok) (if (en) "Lyrics exported" else "Текст экспортирован") else (if (en) "Export failed" else "Ошибка экспорта"), isError = !ok)
            }
        }
    }

    private var lrcTargetTrackId: Long = -1L

    private val lrcPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val tid = lrcTargetTrackId
        if (uri != null && tid > 0L) {
            lifecycleScope.launch {
                val ok = LyricsLoader.importLrcForTrack(this@MainActivity, tid, uri)
                val en = AppStrings.current().isEn
                AppToast.show(
                    if (ok) (if (en) "Lyrics imported" else "Текст загружен")
                    else (if (en) "Couldn't read .lrc file" else "Не удалось прочитать .lrc"),
                    isError = !ok
                )
            }
        }
    }

    private val playlistFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            PlaylistStore.addFolderUri(this, uri, DjEngine.state.value.allTracks)
            val en = AppStrings.current().isEn
            AppToast.show(if (en) "Playlist folder added" else "Папка .m3u8 подключена")
        }
    }

    private val playlistFilePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            PlaylistStore.addFileUri(this, uri, DjEngine.state.value.allTracks)
            val en = AppStrings.current().isEn
            AppToast.show(if (en) "Playlist added" else "Плейлист .m3u8 добавлен")
        }
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val ok = hasAudioPermissionNow()
        hasAudioPermState.value = ok
        if (ok && !onboardingAtStart && DjEngine.state.value.allTracks.isEmpty()) DjEngine.loadLibrary(this)
    }

    override fun onStart() {
        super.onStart()
        hasAudioPermState.value = hasAudioPermissionNow()
        DjEngine.checkLibraryUpdates(this)
    }

    override fun onStop() {
        super.onStop()
        DjEngine.savePlaybackCheckpoint()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            ArtworkLoader.trimMemory(aggressive = level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            ArtistAvatarLoader.trimMemory()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        ThemeStore.init(this)
        AppIconManager.init(this)
        FavoritesStore.init(this)
        TrackMetaStore.init(this)
        PlaylistStore.init(this)
        PlaybackStatsStore.init(this)
        GenreStore.init(this)
        EqStore.init(this)
        LastFmStore.init(this)
        AiDjStore.init(this)
        AiDjController.init(this)
        RadioStore.init(this)
        RadioEngine.init(this)
        DjEngine.init(this)
        PhoneConnectManager.init(this)
        AppUpdater.init(this)
        AppUpdater.checkIfDue(this)
        val hasAudio = hasAudioPermissionNow()
        hasAudioPermState.value = hasAudio
        onboardingAtStart = OnboardingStore.shouldShowOnLaunch(this, hasAudio)
        val permPr = getSharedPreferences("ai_dj_mixer", Context.MODE_PRIVATE)
        if (!onboardingAtStart) {
            val toAsk = buildList {
                if (!hasAudio) add(audioPermName())
                if (Build.VERSION.SDK_INT >= 33 && !permPr.getBoolean("notif_asked", false) &&
                    androidx.core.content.ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    permPr.edit().putBoolean("notif_asked", true).apply()
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            if (hasAudio && DjEngine.state.value.allTracks.isEmpty()) DjEngine.loadLibrary(this)
            if (toAsk.isNotEmpty()) permLauncher.launch(toAsk.toTypedArray())
        }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Color(0xFF0A0B0F), surface = Color(0xFF141720))) {
                DjScreen(
                    hasAudioPerm = hasAudioPermState.value,
                    initialOnboarding = onboardingAtStart,
                    onRequestAudioPerm = { requestAudioPermissions() },
                    onExportBackup = { incSec ->
                        pendingBackupSecrets = incSec
                        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                        backupExportLauncher.launch("Resona-backup-$stamp.json")
                    },
                    onImportBackup = { backupImportLauncher.launch(arrayOf("application/json", "text/*", "*/*")) },
                    pendingBackupImport = pendingBackupImportState.value,
                    onClearPendingBackup = { pendingBackupImportState.value = null },
                    onToggle = { DjService.send(this, DjService.ACT_TOGGLE) },
                    onPrev = { DjService.send(this, DjService.ACT_PREV) },
                    onNextQuick = { DjService.send(this, DjService.ACT_NEXT) },
                    onMix = { DjService.send(this, DjService.ACT_MIX) },
                    onVibe = { DjService.send(this, DjService.ACT_VIBE) },
                    onSeek = { DjEngine.seekTo(it) },
                    onRescan = { DjEngine.loadLibrary(this) },
                    onImportIndex = { indexPicker.launch(arrayOf("application/json", "*/*")) },
                    onImportLrc = { tr -> lrcTargetTrackId = tr.id; lrcPicker.launch(arrayOf("text/*", "application/octet-stream", "*/*")) },
                    onImportEqPreset = { eqPresetPicker.launch(arrayOf("application/json", "text/*", "*/*")) },
                    onAddPlaylistFolder = { playlistFolderPicker.launch(null) },
                    onAddPlaylistFile = { playlistFilePicker.launch(arrayOf("audio/x-mpegurl", "application/vnd.apple.mpegurl", "text/*", "*/*")) },
                    onRequestFileWrite = { u, cb -> requestMediaWrite(u, cb) },
                    onRequestFileDelete = { u, cb -> requestMediaDelete(u, cb) },
                    onPickCoverImage = { cb -> pendingCoverPickCallback = cb; coverImagePicker.launch(arrayOf("image/*")) },
                    onExportLyricsFile = { name, body -> pendingLyricsExportText = body; lyricsExportLauncher.launch(name) }
                )
            }
        }
    }
}

@Composable
private fun PlayerBackground(
    trackId: Long, bgBitmap: Bitmap?, defaultBlurBg: ImageBitmap?,
    theme: ThemeConfig, bgTop: Color, bgMid: Color, accent: Color,
    isPlayerScreen: Boolean = true
) {
    val blurLvl = theme.bgBlurLevel
    val detLvl = theme.bgDetails
    val blurred by produceState(initialValue = defaultBlurBg, keys = arrayOf(trackId, bgBitmap, blurLvl, detLvl)) {
        val src = bgBitmap ?: run { value = null; return@produceState }
        val cached = ArtworkLoader.getCachedBlur(trackId, blurLvl, detLvl)
        if (cached != null) value = cached
        else value = withContext(Dispatchers.Default) { ArtworkLoader.getBlurredBg(trackId, src, blurLvl, detLvl) }
    }
    val blurColorFilter = remember(theme.bgSaturation, theme.bgIntensity) {
        val satM = ColorMatrix().apply { setToSaturation(theme.bgSaturation.coerceIn(0f, 2f)) }
        val k = (theme.bgIntensity * 0.88f).coerceIn(0.15f, 1.25f)
        satM.timesAssign(ColorMatrix(floatArrayOf(k,0f,0f,0f,0f, 0f,k,0f,0f,0f, 0f,0f,k,0f,0f, 0f,0f,0f,1f,0f)))
        ColorFilter.colorMatrix(satM)
    }

    val baseBg by animateColorAsState(
        if (theme.colorMode == ThemeColorMode.AMOLED) Color.Black else Color(0xFF0A0B0F),
        tween(380), label = "basebg"
    )
    val showBlur = theme.bgStyle == BgStyle.BLUR_COVER && blurred != null
    val showGrad = theme.bgStyle == BgStyle.GRADIENT || (theme.bgStyle == BgStyle.BLUR_COVER && blurred == null)
    val showSolid = theme.bgStyle == BgStyle.SOLID && theme.colorMode != ThemeColorMode.AMOLED

    val blurAlpha by animateFloatAsState(if (showBlur) 1f else 0f, tween(380), label = "ba")
    val gradAlpha by animateFloatAsState(if (showGrad) 1f else 0f, tween(380), label = "ga")
    val solidAlpha by animateFloatAsState(if (showSolid) 1f else 0f, tween(380), label = "sa")

    Box(Modifier.fillMaxSize().background(baseBg)) {
        if (blurAlpha > 0.01f && blurred != null) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = blurAlpha }) {
                Crossfade(targetState = blurred, animationSpec = tween(420), label = "bgblur") { img ->
                    if (img != null) {
                        Image(
                            bitmap = img, contentDescription = null, contentScale = ContentScale.Crop,
                            filterQuality = FilterQuality.Low,
                            colorFilter = blurColorFilter,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.24f),
                            0.28f to Color.Transparent,
                            0.68f to Color.Black.copy(alpha = 0.08f),
                            1f to Color.Black.copy(alpha = 0.44f)
                        )
                    )
                )
            }
        }
        if (gradAlpha > 0.01f) {
            val topC = lerp(bgTop, accent, (theme.gradientTint * 0.35f).coerceIn(0f, 0.45f))
            val botC = Color.Black.copy(alpha = (0.35f + theme.scrimDarkness * 0.65f).coerceIn(0.3f, 1f))
            val grad = if (theme.gradientAngled) Brush.linearGradient(listOf(topC, bgMid, botC), Offset.Zero, Offset(1100f, 2200f))
            else Brush.verticalGradient(0f to topC, 0.55f to bgMid, 1f to botC)
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = gradAlpha }.background(grad))
        }
        if (solidAlpha > 0.01f) {
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = solidAlpha }
                    .background(Brush.verticalGradient(0f to bgTop.copy(alpha = 0.28f), 0.45f to Color(0xFF0A0B0F)))
            )
        }
        val showBotGrad = theme.bottomGradStrength > 0 && (isPlayerScreen || theme.bottomGradForLists)
        val botTarget = remember(theme.bottomGradColor, bgTop, accent) {
            if (theme.bottomGradColor != 0) Color(theme.bottomGradColor) else lerp(bgTop, accent, 0.22f)
        }
        val botColor by animateColorAsState(botTarget, tween(380), label = "botgcol")
        val botFrac by animateFloatAsState(if (showBotGrad) theme.bottomGradStrength / 10f else 0f, tween(320), label = "botgfrac")
        if (botFrac > 0.005f) {
            val startY = (0.74f - botFrac * 0.68f).coerceIn(0.02f, 0.74f)
            val maxA = (0.84f + botFrac * 0.16f).coerceIn(0.84f, 1.0f)
            val span = 1f - startY
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        startY to Color.Transparent,
                        (startY + span * 0.28f) to botColor.copy(alpha = maxA * 0.18f),
                        (startY + span * 0.56f) to botColor.copy(alpha = maxA * 0.56f),
                        (startY + span * 0.82f) to botColor.copy(alpha = maxA * 0.88f),
                        1f to botColor.copy(alpha = maxA)
                    )
                )
            )
        }
    }
}

@Composable
private fun OnAirCoverOverlay(accent: Color, isRequestBusy: Boolean = false, modifier: Modifier = Modifier) {
    val s = LocalStrings.current
    val aiUi by AiDjController.uiState.collectAsState()
    val aiCfg by AiDjStore.config.collectAsState()

    Column(
        modifier = modifier.fillMaxWidth().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AnimatedVisibility(
            visible = aiUi.isSpeaking || aiUi.isLiveLoading || isRequestBusy,
            enter = fadeIn(tween(220)) + scaleIn(tween(220), initialScale = 0.88f),
            exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.88f)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.76f))
                    .border(0.8.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(50))
                    .clickable { DjEngine.cancelDjRequest(); AiDjController.stopSpeaking(startPendingTrack = true) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (aiUi.isSpeaking) Color(0xFFEF4444) else accent))
                Text(
                    if (aiUi.isSpeaking) s.onAirTapMute else if (isRequestBusy) (if (s.isEn) "AI DJ is curating wave..." else "AI DJ собирает волну...") else s.aiDjPrepping,
                    color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold
                )
            }
        }

        AnimatedVisibility(
            visible = aiUi.isSpeaking && aiCfg.showSubtitles && aiUi.currentScript.isNotBlank(),
            enter = fadeIn(tween(240)) + slideInVertically(tween(240)) { -it / 6 },
            exit = fadeOut(tween(180))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black.copy(alpha = 0.68f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                    .clickable { AiDjController.stopSpeaking(startPendingTrack = true) }
                    .padding(horizontal = 12.dp, vertical = 9.dp)
            ) {
                Text(
                    text = aiUi.currentScript,
                    color = Color.White.copy(alpha = 0.96f),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun MixBadge(accent: Color, styleLabel: String = "", modifier: Modifier = Modifier) {
    val progress by DjEngine.mixProgress.collectAsState()
    val pct = (progress * 100).toInt()
    val lbl = if (styleLabel.isNotBlank()) "MIX · $styleLabel · $pct%" else "MIX · $pct%"
    Box(
        modifier.clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.74f))
            .border(0.6.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 5.dp)
    ) {
        Text(lbl, color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DjScreen(
    hasAudioPerm: Boolean = true,
    initialOnboarding: Boolean = false,
    onRequestAudioPerm: () -> Unit = {},
    onExportBackup: (Boolean) -> Unit = {},
    onImportBackup: () -> Unit = {},
    pendingBackupImport: Pair<String, BackupPreview>? = null,
    onClearPendingBackup: () -> Unit = {},
    onToggle: () -> Unit, onPrev: () -> Unit, onNextQuick: () -> Unit,
    onMix: () -> Unit, onVibe: () -> Unit, onSeek: (Long) -> Unit,
    onRescan: () -> Unit, onImportIndex: () -> Unit, onImportLrc: (Track) -> Unit, onImportEqPreset: () -> Unit,
    onAddPlaylistFolder: () -> Unit, onAddPlaylistFile: () -> Unit,
    onRequestFileWrite: (Uri, (Boolean) -> Unit) -> Unit = { _, cb -> cb(false) },
    onRequestFileDelete: (Uri, (Boolean) -> Unit) -> Unit = { _, cb -> cb(false) },
    onPickCoverImage: ((Uri) -> Unit) -> Unit = {},
    onExportLyricsFile: (String, String) -> Unit = { _, _ -> }
) {
    val st by DjEngine.state.collectAsState()
    val sleepTimer by DjEngine.sleepTimer.collectAsState()
    val updState by AppUpdater.state.collectAsState()
    val favIds by FavoritesStore.ids.collectAsState()
    val theme by ThemeStore.config.collectAsState()
    val eqCfg by EqStore.config.collectAsState()
    val conn by PhoneConnectManager.state.collectAsState()
    val outState by AudioProfileManager.state.collectAsState()
    val radioCfg by RadioStore.config.collectAsState()
    val radioUi by RadioEngine.uiState.collectAsState()
    val s = remember(theme.appLanguage) { stringsFor(theme.appLanguage) }
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var activeScreen by remember { mutableStateOf(ActiveScreen.PLAYER) }
    var libraryTab by remember { mutableIntStateOf(1) }
    var settingsSection by UiSessionState.settingsSectionState
    var trackModal by remember { mutableStateOf<Triple<Track, TrackModalKind, UserPlaylist?>?>(null) }
    var showLyricsEditor by remember { mutableStateOf(false) }
    var showFolders by remember { mutableStateOf(false) }
    var showDjRequest by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var showOrderMenu by remember { mutableStateOf(false) }
    var showSleepTimer by remember { mutableStateOf(false) }
    var showOutputSheet by remember { mutableStateOf(false) }
    var showOnboarding by remember { mutableStateOf(initialOnboarding) }
    var showSpotlightTour by remember { mutableStateOf(false) }
    var showUpdateSheet by remember { mutableStateOf(false) }
    var addToPlaylistTrack by remember { mutableStateOf<Track?>(null) }

    fun openSettings(sec: SettingsSection? = null) {
        settingsSection = sec
        activeScreen = ActiveScreen.SETTINGS
    }

    BackHandler(enabled = showLyricsEditor || showOnboarding || showSpotlightTour || activeScreen != ActiveScreen.PLAYER) {
        when {
            showLyricsEditor -> showLyricsEditor = false
            showOnboarding -> {} // block accidental back navigation into underlying UI
            showSpotlightTour -> { showSpotlightTour = false; activeScreen = ActiveScreen.PLAYER }
            activeScreen == ActiveScreen.SETTINGS && settingsSection != null -> settingsSection = null
            activeScreen == ActiveScreen.LIBRARY && UiSessionState.libDrillState.value != null -> {
                UiSessionState.libDrillState.value = null
                if (UiSessionState.libReturnToSearch) {
                    UiSessionState.libReturnToSearch = false
                    activeScreen = ActiveScreen.SEARCH
                }
            }
            else -> activeScreen = ActiveScreen.PLAYER
        }
    }

    val pageCount = st.queue.size.coerceAtLeast(1)
    val pagerState = rememberPagerState(initialPage = st.queueIndex.coerceIn(0, pageCount - 1), pageCount = { pageCount })
    var syncing by remember { mutableStateOf(false) }
    var userSwiped by remember { mutableStateOf(false) }
    LaunchedEffect(st.libraryRev) { if (st.allTracks.isNotEmpty()) { PlaylistStore.refresh(ctx, st.allTracks); GenreStore.ensureResolved(ctx, st.allTracks) } }
    val hasQueue = st.queue.isNotEmpty()
    val curScreenState by rememberUpdatedState(activeScreen)

    LaunchedEffect(pagerState.interactionSource) {
        pagerState.interactionSource.interactions.collect { inter ->
            if (inter is androidx.compose.foundation.interaction.DragInteraction.Start) {
                userSwiped = true
            }
        }
    }

    LaunchedEffect(st.queueIndex, hasQueue, activeScreen) {
        if (hasQueue && st.queueIndex in st.queue.indices &&
            (pagerState.currentPage != st.queueIndex || abs(pagerState.currentPageOffsetFraction) > 0.001f)
        ) {
            syncing = true
            userSwiped = false
            try {
                if (activeScreen != ActiveScreen.PLAYER || abs(pagerState.currentPage - st.queueIndex) > 2) {
                    pagerState.scrollToPage(st.queueIndex)
                } else {
                    pagerState.animateScrollToPage(st.queueIndex)
                }
            } finally {
                syncing = false
            }
        }
    }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.isScrollInProgress to pagerState.settledPage }.collect { (scrolling, page) ->
            if (!scrolling && userSwiped) {
                userSwiped = false
                if (!syncing && curScreenState == ActiveScreen.PLAYER) {
                    val cur = DjEngine.state.value
                    if (cur.queue.isNotEmpty() && page in cur.queue.indices && page != cur.queueIndex) {
                        Haptics.snap(ctx, view)
                        DjEngine.skipToIndex(page)
                    }
                }
            }
        }
    }

    val shownTrack = if (activeScreen == ActiveScreen.PLAYER) {
        st.queue.getOrNull(pagerState.currentPage) ?: st.current
    } else {
        st.current
    }
    val lyricsRev by LyricsLoader.revision.collectAsState()
    val artRev by TrackMetaStore.artworkRevision.collectAsState()
    var visuals by remember(shownTrack?.id, artRev) { mutableStateOf(shownTrack?.let { ArtworkLoader.getCached(it.id) } ?: TrackVisuals()) }
    var lyrics by remember(shownTrack?.id, lyricsRev) { mutableStateOf(shownTrack?.let { LyricsLoader.getCached(it.id) }) }

    LaunchedEffect(shownTrack?.id, artRev, lyricsRev, theme.lyricsOnlineRich) {
        if (shownTrack != null) {
            val visDef = async { ArtworkLoader.load(ctx, shownTrack) }
            val localLyr = LyricsLoader.load(ctx, shownTrack, allowOnline = false)
            visuals = visDef.await()
            lyrics = localLyr
            if (theme.lyricsOnlineRich && !localLyr.isRichSynced) {
                if (shownTrack.id != st.current?.id) kotlinx.coroutines.delay(450L)
                lyrics = LyricsLoader.load(ctx, shownTrack, allowOnline = true)
            }
        } else {
            lyrics = TrackLyrics()
            if (activeScreen == ActiveScreen.LYRICS) activeScreen = ActiveScreen.PLAYER
        }
    }

    val palette = remember(theme.colorMode, visuals.bgTop, visuals.bgMid, visuals.accent) {
        when (theme.colorMode) {
            ThemeColorMode.COVER -> Triple(visuals.bgTop, visuals.bgMid, visuals.accent)
            ThemeColorMode.AMOLED -> Triple(Color.Black, Color.Black, visuals.accent)
            ThemeColorMode.MATERIAL_YOU -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val dyn = dynamicDarkColorScheme(ctx)
                Triple(dyn.primaryContainer, dyn.secondaryContainer, dyn.primary)
            } else Triple(Color(0xFF2B2340), Color(0xFF171324), Color(0xFFD0BCFF))
        }
    }
    val bgTop by animateColorAsState(palette.first, tween(420), label = "top")
    val bgMid by animateColorAsState(palette.second, tween(420), label = "mid")
    val accent by animateColorAsState(palette.third, tween(420), label = "acc")
    val dockBg by animateColorAsState(
        when {
            activeScreen == ActiveScreen.PLAYER && theme.bottomGradStrength > 0 -> Color.Black.copy(alpha = 0.20f)
            activeScreen == ActiveScreen.PLAYER -> Color.Black.copy(alpha = 0.28f)
            theme.bottomGradStrength > 0 && theme.bottomGradForLists -> Color(0xFF0A0D14).copy(alpha = 0.52f)
            else -> Color(0xFF0A0D14).copy(alpha = 0.96f)
        },
        tween(220), label = "dockbg"
    )

    CompositionLocalProvider(LocalStrings provides s) {
        Box(Modifier.fillMaxSize().background(bgMid)) {
            if (!(activeScreen == ActiveScreen.LYRICS && theme.lyricsFluidBg)) {
                PlayerBackground(shownTrack?.id ?: 0L, visuals.bgBitmap, visuals.defaultBlurBg, theme, bgTop, bgMid, accent, activeScreen == ActiveScreen.PLAYER)
            }

            Column(Modifier.fillMaxSize()) {
                // Main screen area above Mini-Player + Bottom Bar
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    AnimatedContent(
                        targetState = activeScreen,
                        transitionSpec = {
                            if (targetState == ActiveScreen.LYRICS || initialState == ActiveScreen.LYRICS) {
                                (fadeIn(tween(250, easing = FastOutSlowInEasing)) +
                                    scaleIn(tween(250, easing = FastOutSlowInEasing), initialScale = 0.96f)) togetherWith
                                    (fadeOut(tween(180, easing = FastOutSlowInEasing)) +
                                        scaleOut(tween(180, easing = FastOutSlowInEasing), targetScale = 0.97f))
                            } else {
                                fadeIn(tween(200, easing = FastOutSlowInEasing)) togetherWith
                                    fadeOut(tween(140, easing = FastOutSlowInEasing))
                            }
                        },
                        label = "mainScreen"
                    ) { screen ->
                        when (screen) {
                            ActiveScreen.PLAYER -> if (conn.controlPcMode && conn.pcConnected) {
                                PcRemotePlayerView(
                                    conn = conn,
                                    outState = outState,
                                    theme = theme,
                                    accent = accent,
                                    onOpenOutputSheet = { Haptics.tick(ctx, view); showOutputSheet = true },
                                    onOpenConnectSettings = { openSettings(SettingsSection.PC_CONNECT) }
                                )
                            } else {
                                BoxWithConstraints(
                                    Modifier.fillMaxSize().statusBarsPadding().padding(top = 6.dp, bottom = 6.dp)
                                ) {
                                    val coverSize = (maxWidth - 24.dp).coerceAtMost(maxHeight * 0.54f)
                                    val horizPad = ((maxWidth - coverSize) / 2f).coerceAtLeast(12.dp)

                                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                                        HorizontalPager(
                                            state = pagerState,
                                            contentPadding = PaddingValues(horizontal = horizPad),
                                            pageSpacing = 12.dp,
                                            beyondViewportPageCount = 1,
                                            modifier = Modifier.fillMaxWidth().height(coverSize).pointerInput(Unit) {
                                                var dy = 0f
                                                detectVerticalDragGestures(
                                                    onDragStart = { dy = 0f },
                                                    onVerticalDrag = { _, a -> dy += a },
                                                    onDragEnd = {
                                                        if (dy < -100f || dy > 100f) {
                                                            libraryTab = 1
                                                            activeScreen = ActiveScreen.LIBRARY
                                                        }
                                                    }
                                                )
                                            }
                                        ) { page ->
                                            val pageTrack = st.queue.getOrNull(page)
                                            var pageVis by remember(pageTrack?.id, artRev) { mutableStateOf(pageTrack?.let { ArtworkLoader.getCached(it.id) } ?: TrackVisuals()) }
                                            LaunchedEffect(pageTrack?.id, artRev) { if (pageTrack != null) pageVis = ArtworkLoader.load(ctx, pageTrack) }
                                            val shape = RoundedCornerShape(theme.coverCornerDp.dp)
                                            Box(
                                                Modifier.fillMaxSize().graphicsLayer {
                                                    val off = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
                                                    val sc = 1f - 0.05f * off
                                                    scaleX = sc; scaleY = sc; alpha = 1f - 0.22f * off
                                                },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Box(
                                                    modifier = Modifier.fillMaxSize()
                                                        .then(if (page == pagerState.currentPage) Modifier.tourTarget("cover") else Modifier)
                                                        .shadow(14.dp, shape, ambientColor = Color.Black, spotColor = Color.Black).clip(shape)
                                                        .border(
                                                            if (st.isMixing && page == st.queueIndex) 2.dp else 0.5.dp,
                                                            if (st.isMixing && page == st.queueIndex) accent else Color.White.copy(alpha = 0.14f),
                                                            shape
                                                        )
                                                        .background(Color(0xFF161A25))
                                                ) {
                                                    val img = pageVis.imageBitmap
                                                    if (img != null) Image(img, "Cover", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                                    else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(bgTop, Color(0xFF10131C)))), contentAlignment = Alignment.Center) {
                                                        Text("RESONA", color = Color.White.copy(alpha = 0.25f), fontSize = 34.sp, fontWeight = FontWeight.Black, letterSpacing = 5.sp)
                                                    }

                                                    if (page == st.queueIndex) {
                                                        OnAirCoverOverlay(accent, st.isRequestBusy, Modifier.align(Alignment.TopStart))
                                                    }
                                                    if (pageTrack?.isRadio == true) {
                                                        Row(Modifier.align(Alignment.TopEnd).padding(12.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.68f)).border(0.7.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                                            IconRadio(accent, 12.dp); Text("RADIO", color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                                                        }
                                                    }
                                                    if (st.isMixing && page == st.queueIndex) {
                                                        MixBadge(accent, st.activeMixStyleLabel, Modifier.align(Alignment.BottomStart).padding(12.dp))
                                                    }

                                                    Row(
                                                        modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        AnimatedVisibility(
                                                            visible = page == pagerState.currentPage && lyrics?.hasLyrics == true,
                                                            enter = fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 0.85f),
                                                            exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.85f)
                                                        ) {
                                                            Box(
                                                                modifier = Modifier.size(34.dp).clip(CircleShape)
                                                                    .background(Color.Black.copy(alpha = 0.30f))
                                                                    .clickable { activeScreen = ActiveScreen.LYRICS },
                                                                contentAlignment = Alignment.Center
                                                            ) { IconLyrics(Color.White, 17.dp) }
                                                        }
                                                        Box(
                                                            modifier = Modifier.size(34.dp).clip(CircleShape)
                                                                .background(Color.Black.copy(alpha = 0.30f))
                                                                .clickable { shownTrack?.let { Haptics.tick(ctx, view); trackModal = Triple(it, TrackModalKind.MENU, null) } },
                                                            contentAlignment = Alignment.Center
                                                        ) { IconMoreVert(Color.White, 18.dp) }
                                                    }
                                                }
                                            }
                                        }

                                        Spacer(Modifier.height(14.dp))

                                        Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(shownTrack?.title ?: s.readyToPlay, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Spacer(Modifier.height(2.dp))
                                                Text(shownTrack?.artist ?: st.status, color = Color.White.copy(alpha = 0.78f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            if (shownTrack?.isRadio == true) {
                                                val isLiked = RadioStore.normKey(shownTrack.artist, shownTrack.title) in radioUi.likedKeys
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp)) {
                                                    Box(Modifier.size(38.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.09f)).border(0.6.dp, Color.White.copy(alpha = 0.14f), CircleShape).clickable { Haptics.snap(ctx, view); RadioEngine.dislikeTrack(ctx, shownTrack); AppToast.show(if (s.isEn) "Skipped & hidden" else "Пропущено и скрыто") }, contentAlignment = Alignment.Center) { IconThumbDown(Color.White.copy(alpha = 0.84f), 17.dp) }
                                                    Box(Modifier.size(38.dp).clip(CircleShape).background(if (isLiked) Color(0xFFF43F5E).copy(alpha = 0.22f) else Color.White.copy(alpha = 0.09f)).border(0.7.dp, if (isLiked) Color(0xFFF43F5E).copy(alpha = 0.65f) else Color.White.copy(alpha = 0.14f), CircleShape).clickable { Haptics.snap(ctx, view); RadioEngine.likeTrack(ctx, shownTrack) }, contentAlignment = Alignment.Center) { IconHeart(if (isLiked) Color(0xFFF43F5E) else Color.White.copy(alpha = 0.90f), filled = isLiked, size = 18.dp) }
                                                }
                                            }
                                        }

                                        Spacer(Modifier.height(10.dp))

                                        Row(
                                            Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            val moodActive = st.activeMoodLabel.isNotEmpty() || radioCfg.mode != RadioMode.OFF
                                            Box(
                                                modifier = Modifier.size(44.dp).tourTarget("vibe").clip(CircleShape)
                                                    .then(if (moodActive) Modifier.background(accent.copy(alpha = 0.18f)).border(0.8.dp, accent.copy(alpha = 0.52f), CircleShape) else Modifier)
                                                    .combinedClickable(
                                                        onClick = onVibe,
                                                        onLongClick = { Haptics.snap(ctx, view); showDjRequest = true }
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) { IconSparkle(accent, 22.dp) }
                                            val likeTarget = shownTrack
                                            val isFavNow = when {
                                                likeTarget == null -> false
                                                likeTarget.isRadio -> RadioStore.normKey(likeTarget.artist, likeTarget.title) in radioUi.likedKeys
                                                else -> likeTarget.id in favIds
                                            }
                                            val heartScale by animateFloatAsState(
                                                targetValue = if (isFavNow) 1.12f else 1.0f,
                                                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                                                label = "favScale"
                                            )
                                            Box(
                                                modifier = Modifier.size(44.dp).tourTarget("fav").clip(CircleShape).combinedClickable(
                                                    enabled = likeTarget != null,
                                                    onClick = {
                                                        val tr = likeTarget ?: return@combinedClickable
                                                        Haptics.snap(ctx, view)
                                                        if (tr.isRadio) {
                                                            RadioEngine.likeTrack(ctx, tr)
                                                        } else {
                                                            val added = FavoritesStore.toggle(tr.id)
                                                            AppToast.show(
                                                                if (added) (if (s.isEn) "Added to Favorites" else "Добавлено в избранное")
                                                                else (if (s.isEn) "Removed from Favorites" else "Убрано из избранного")
                                                            )
                                                        }
                                                    },
                                                    onLongClick = {
                                                        val tr = likeTarget ?: return@combinedClickable
                                                        if (!tr.isRadio) {
                                                            Haptics.snap(ctx, view)
                                                            addToPlaylistTrack = tr
                                                        }
                                                    }
                                                ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Box(Modifier.graphicsLayer { scaleX = heartScale; scaleY = heartScale }) {
                                                    IconHeart(
                                                        tint = when {
                                                            likeTarget == null -> Color.White.copy(alpha = 0.28f)
                                                            isFavNow -> Color(0xFFF43F5E)
                                                            else -> Color.White.copy(alpha = 0.68f)
                                                        },
                                                        filled = isFavNow,
                                                        size = 21.dp
                                                    )
                                                }
                                            }
                                            Box(Modifier.tourTarget("queue").clip(RoundedCornerShape(50)).clickable { showQueueSheet = true }.padding(horizontal = 10.dp, vertical = 4.dp)) {
                                                val ctxCnt = st.activeContextCount
                                                val cntText = if (ctxCnt > 0) "${(st.queueIndex % ctxCnt) + 1} / $ctxCnt" else "${st.queueIndex + 1} / ${st.tracksCount}"
                                                Text(cntText, color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .size(44.dp)
                                                    .tourTarget("sleep")
                                                    .clip(CircleShape)
                                                    .then(
                                                        if (sleepTimer.isActive) Modifier
                                                            .background(accent.copy(alpha = 0.18f))
                                                            .border(0.8.dp, accent.copy(alpha = 0.52f), CircleShape)
                                                        else Modifier
                                                    )
                                                    .combinedClickable(
                                                        onClick = { Haptics.tick(ctx, view); showSleepTimer = true },
                                                        onLongClick = {
                                                            if (sleepTimer.isActive) {
                                                                Haptics.snap(ctx, view)
                                                                DjEngine.cancelSleepTimer()
                                                                AppToast.show(if (s.isEn) "Sleep timer off" else "Таймер сна отключён")
                                                            } else {
                                                                Haptics.tick(ctx, view)
                                                                showSleepTimer = true
                                                            }
                                                        }
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (sleepTimer.isActive) {
                                                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                                        IconClock(accent, 15.dp)
                                                        Text(
                                                            text = formatSleepBadge(sleepTimer),
                                                            color = accent,
                                                            fontSize = 8.sp,
                                                            fontWeight = FontWeight.ExtraBold,
                                                            lineHeight = 9.sp,
                                                            maxLines = 1
                                                        )
                                                    }
                                                } else {
                                                    IconClock(Color.White.copy(alpha = 0.65f), 21.dp)
                                                }
                                            }
                                            Box {
                                                Box(
                                                    modifier = Modifier.size(44.dp).tourTarget("shuffle").clip(CircleShape).combinedClickable(
                                                        onClick = {
                                                            Haptics.tick(ctx, view)
                                                            val m = DjEngine.cycleOrderMode()
                                                            val lbl = when (m) {
                                                                DjOrderMode.SEQUENTIAL -> if (s.isEn) "Play in order" else "По порядку"
                                                                DjOrderMode.SHUFFLE -> if (s.isEn) "Standard Shuffle" else "Обычный шафл"
                                                                DjOrderMode.SMART_SHUFFLE -> if (s.isEn) "Smart Shuffle" else "Умный шафл"
                                                            }
                                                            AppToast.show(lbl)
                                                        },
                                                        onLongClick = { Haptics.snap(ctx, view); showOrderMenu = true }
                                                    ),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    when (st.orderMode) {
                                                        DjOrderMode.SEQUENTIAL -> IconShuffle(Color.White.copy(alpha = 0.42f), 21.dp)
                                                        DjOrderMode.SHUFFLE -> IconShuffle(accent, 21.dp)
                                                        DjOrderMode.SMART_SHUFFLE -> IconSmartShuffle(accent, 22.dp)
                                                    }
                                                    if (st.repeatMode == DjRepeatMode.ONE) {
                                                        Box(
                                                            Modifier
                                                                .align(Alignment.BottomEnd)
                                                                .padding(7.dp)
                                                                .size(7.dp)
                                                                .clip(CircleShape)
                                                                .background(accent)
                                                        )
                                                    }
                                                }
                                                DropdownMenu(
                                                    expanded = showOrderMenu,
                                                    onDismissRequest = { showOrderMenu = false },
                                                    containerColor = Color(0xFF151924),
                                                    shape = RoundedCornerShape(16.dp)
                                                ) {
                                                    val opts = listOf(
                                                        Triple(DjOrderMode.SEQUENTIAL, if (s.isEn) "In order" else "По порядку", if (s.isEn) "Folder order" else "По очереди в папке"),
                                                        Triple(DjOrderMode.SHUFFLE, if (s.isEn) "Standard Shuffle" else "Обычный шафл", if (s.isEn) "Random & classic fade" else "Рандом и обычный фейд"),
                                                        Triple(DjOrderMode.SMART_SHUFFLE, if (s.isEn) "Smart Shuffle" else "Умный шафл", if (s.isEn) "BPM, key & Auto-Mix" else "BPM, ключ и Auto-Mix")
                                                    )
                                                    opts.forEach { (mode, title, sub) ->
                                                        val sel = st.orderMode == mode
                                                        DropdownMenuItem(
                                                            text = {
                                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                                    when (mode) {
                                                                        DjOrderMode.SEQUENTIAL -> IconOrderList(if (sel) accent else Color.White.copy(alpha = 0.78f), 19.dp)
                                                                        DjOrderMode.SHUFFLE -> IconShuffle(if (sel) accent else Color.White.copy(alpha = 0.78f), 19.dp)
                                                                        DjOrderMode.SMART_SHUFFLE -> IconSmartShuffle(if (sel) accent else Color.White.copy(alpha = 0.78f), 20.dp)
                                                                    }
                                                                    Column(Modifier.weight(1f)) {
                                                                        Text(title, color = if (sel) accent else Color.White, fontSize = 13.5.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.SemiBold)
                                                                        Text(sub, color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
                                                                    }
                                                                    if (sel) IconCheck(accent, 14.dp)
                                                                }
                                                            },
                                                            onClick = { Haptics.tick(ctx, view); DjEngine.setOrderMode(mode); AppToast.show(title); showOrderMenu = false }
                                                        )
                                                    }
                                                    Box(
                                                        Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = 12.dp, vertical = 4.dp)
                                                            .height(0.6.dp)
                                                            .background(Color.White.copy(alpha = 0.10f))
                                                    )
                                                    val repOn = st.repeatMode == DjRepeatMode.ONE
                                                    DropdownMenuItem(
                                                        text = {
                                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                                IconRepeat(if (repOn) accent else Color.White.copy(alpha = 0.78f), one = repOn, size = 19.dp)
                                                                Column(Modifier.weight(1f)) {
                                                                    Text(
                                                                        if (s.isEn) "Repeat track" else "Повтор трека",
                                                                        color = if (repOn) accent else Color.White,
                                                                        fontSize = 13.5.sp,
                                                                        fontWeight = if (repOn) FontWeight.Bold else FontWeight.SemiBold
                                                                    )
                                                                    Text(
                                                                        if (repOn) (if (s.isEn) "Looping current track" else "Зациклен текущий трек")
                                                                        else (if (s.isEn) "Off" else "Выключен"),
                                                                        color = Color.White.copy(alpha = 0.55f),
                                                                        fontSize = 11.sp
                                                                    )
                                                                }
                                                                if (repOn) IconCheck(accent, 14.dp)
                                                            }
                                                        },
                                                        onClick = {
                                                            Haptics.tick(ctx, view)
                                                            val rm = DjEngine.toggleRepeat()
                                                            AppToast.show(
                                                                if (rm == DjRepeatMode.ONE) (if (s.isEn) "Repeat track: On" else "Повтор трека: Вкл")
                                                                else (if (s.isEn) "Repeat: Off" else "Повтор: Выкл")
                                                            )
                                                            showOrderMenu = false
                                                        }
                                                    )
                                                    DropdownMenuItem(
                                                        text = {
                                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                                IconCrossfade(if (st.autoMix || st.isMixing) accent else Color.White.copy(alpha = 0.78f), 19.dp)
                                                                Column(Modifier.weight(1f)) {
                                                                    Text(
                                                                        "Auto-Mix",
                                                                        color = if (st.autoMix) accent else Color.White,
                                                                        fontSize = 13.5.sp,
                                                                        fontWeight = if (st.autoMix) FontWeight.Bold else FontWeight.SemiBold
                                                                    )
                                                                    Text(
                                                                        if (st.autoMix) (if (s.isEn) "Smart DJ transitions" else "Умные переходы")
                                                                        else (if (s.isEn) "Classic fade" else "Обычный фейд"),
                                                                        color = Color.White.copy(alpha = 0.55f),
                                                                        fontSize = 11.sp
                                                                    )
                                                                }
                                                                if (st.autoMix) IconCheck(accent, 14.dp)
                                                            }
                                                        },
                                                        onClick = {
                                                            Haptics.tick(ctx, view)
                                                            val on = DjEngine.toggleAutoMix()
                                                            AppToast.show(if (on) s.autoMixOnToast else s.autoMixOffToast)
                                                            showOrderMenu = false
                                                        }
                                                    )
                                                    DropdownMenuItem(
                                                        text = {
                                                            val mlLabel = when (st.mixLengthMode) {
                                                                MixLengthMode.FULL -> if (s.isEn) "Mix mode: Full tracks" else "Режим: Полные треки"
                                                                MixLengthMode.CLUB_MID -> if (s.isEn) "Mix mode: Club Set" else "Режим: Клубный сет"
                                                                MixLengthMode.DYNAMIC_AI -> if (s.isEn) "Mix mode: AI DJ Set" else "Режим: AI DJ сет"
                                                            }
                                                            val mlSub = when (st.mixLengthMode) {
                                                                MixLengthMode.FULL -> if (s.isEn) "Full track to outro" else "Сведение в концовке"
                                                                MixLengthMode.CLUB_MID -> if (s.isEn) "Mid-track mix at breakdown" else "Перехват в середине на яме"
                                                                MixLengthMode.DYNAMIC_AI -> if (s.isEn) "Dynamic full & mid-track" else "Динамика: полные и перехват"
                                                            }
                                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                                IconEqBars(if (st.mixLengthMode != MixLengthMode.FULL) accent else Color.White.copy(alpha = 0.78f), 19.dp)
                                                                Column(Modifier.weight(1f)) {
                                                                    Text(mlLabel, color = if (st.mixLengthMode != MixLengthMode.FULL) accent else Color.White, fontSize = 13.5.sp, fontWeight = if (st.mixLengthMode != MixLengthMode.FULL) FontWeight.Bold else FontWeight.SemiBold)
                                                                    Text(mlSub, color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
                                                                }
                                                            }
                                                        },
                                                        onClick = {
                                                            Haptics.tick(ctx, view)
                                                            val nxt = DjEngine.cycleMixLengthMode()
                                                            val msg = when (nxt) {
                                                                MixLengthMode.FULL -> if (s.isEn) "Mix mode: Full tracks" else "Сведение: Полные треки"
                                                                MixLengthMode.CLUB_MID -> if (s.isEn) "Club Set: Mid-track mix" else "Клубный сет: сведение в середине"
                                                                MixLengthMode.DYNAMIC_AI -> if (s.isEn) "AI DJ Set: Dynamic mix" else "Динамический AI DJ сет"
                                                            }
                                                            AppToast.show(msg)
                                                            showOrderMenu = false
                                                        }
                                                    )
                                                    DropdownMenuItem(
                                                        text = {
                                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                                IconSparkle(accent, 18.dp)
                                                                Column(Modifier.weight(1f)) {
                                                                    Text(
                                                                        if (s.isEn) "Mix now" else "Свести сейчас",
                                                                        color = Color.White,
                                                                        fontSize = 13.5.sp,
                                                                        fontWeight = FontWeight.SemiBold
                                                                    )
                                                                    Text(
                                                                        if (s.isEn) "Transition to next track" else "Плавный переход к следующему",
                                                                        color = Color.White.copy(alpha = 0.55f),
                                                                        fontSize = 11.sp
                                                                    )
                                                                }
                                                            }
                                                        },
                                                        onClick = {
                                                            Haptics.snap(ctx, view)
                                                            onMix()
                                                            showOrderMenu = false
                                                        }
                                                    )
                                                }
                                            }
                                        }

                                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                            Box(Modifier.fillMaxWidth().tourTarget("wave")) {
                                                if (theme.waveformStyle == WaveformStyle.TAPE) {
                                                    PowerampTapeWaveform(
                                                        trackId = st.current?.id ?: 0L,
                                                        peaks = st.current?.waveform ?: "",
                                                        durationMs = st.durationMs,
                                                        isPlaying = st.isPlaying,
                                                        isMixing = st.isMixing,
                                                        accent = accent,
                                                        showRemaining = theme.showRemaining,
                                                        mixMarkerMs = st.activeMidOutMs,
                                                        onToggle = onToggle, onPrev = onPrev, onNext = onNextQuick, onSeek = onSeek
                                                    )
                                                } else {
                                                    StaticWaveformControls(
                                                        trackId = st.current?.id ?: 0L,
                                                        peaks = st.current?.waveform ?: "",
                                                        durationMs = st.durationMs,
                                                        isPlaying = st.isPlaying,
                                                        isMixing = st.isMixing,
                                                        accent = accent,
                                                        showRemaining = theme.showRemaining,
                                                        mixMarkerMs = st.activeMidOutMs,
                                                        onToggle = onToggle, onPrev = onPrev, onNext = onNextQuick, onSeek = onSeek
                                                    )
                                                }
                                            }
                                        }

                                        AnimatedVisibility(
                                            visible = outState.hasExternalDevices || conn.pcConnected,
                                            enter = fadeIn(tween(200)) + expandVertically(tween(200)),
                                            exit = fadeOut(tween(150)) + shrinkVertically(tween(150))
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.Start
                                            ) {
                                                PlayerOutputPill(
                                                    outState = outState,
                                                    conn = conn,
                                                    accent = accent,
                                                    onClick = { Haptics.tick(ctx, view); showOutputSheet = true }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            ActiveScreen.LIBRARY -> {
                                LibraryScreenContent(
                                    st = st,
                                    accent = accent,
                                    tab = libraryTab,
                                    onTabChange = { libraryTab = it },
                                    onJumpQueue = { DjEngine.skipToIndex(it, autoPlayIfPaused = true) },
                                    onRemoveQueue = { DjEngine.removeFromQueue(it) },
                                    onPlayTrack = { DjEngine.playTrackFromLibrary(it) },
                                    onPlayFromList = { list, idx, label -> DjEngine.playTrackInContext(list, idx, label) },
                                    onEnqueueNext = { tr ->
                                        DjEngine.enqueueNext(tr)
                                        AppToast.show("${s.upNextPrefix}${tr.title}")
                                    },
                                    onVibe = onVibe,
                                    onRegenQueue = { DjEngine.regenerateQueue() },
                                    onAddPlaylistFolder = onAddPlaylistFolder,
                                    onAddPlaylistFile = onAddPlaylistFile,
                                    onOpenPlayer = { activeScreen = ActiveScreen.PLAYER },
                                    onBackToSearch = { activeScreen = ActiveScreen.SEARCH },
                                    onOpenTrackModal = { tr, kind -> trackModal = Triple(tr, kind, null) },
                                    onOpenTrackMenu = { tr, pl -> trackModal = Triple(tr, TrackModalKind.MENU, pl) }
                                )
                            }

                            ActiveScreen.EQUALIZER -> {
                                EqualizerScreenContent(
                                    accent = accent,
                                    isPlaying = st.isPlaying,
                                    onOpenExternalEq = { openEqualizer(ctx) },
                                    onImportPreset = onImportEqPreset,
                                    onOpenAudioSettings = { openSettings(SettingsSection.AUDIO_OUTPUT) }
                                )
                            }

                            ActiveScreen.SEARCH -> {
                                SearchScreenContent(
                                    allTracks = st.allTracks,
                                    currentId = st.current?.id,
                                    accent = accent,
                                    onPlayTrack = { DjEngine.playTrackFromLibrary(it) },
                                    onEnqueueNext = { tr ->
                                        DjEngine.enqueueNext(tr)
                                        AppToast.show("${s.upNextPrefix}${tr.title}")
                                    },
                                    onOpenPlayer = { activeScreen = ActiveScreen.PLAYER },
                                    onOpenArtist = { artName ->
                                        UiSessionState.libCategoryState.value = LibCategory.ARTISTS
                                        UiSessionState.libDrillState.value = LibDrillDown.ArtistView(artName)
                                        UiSessionState.libReturnToSearch = true
                                        activeScreen = ActiveScreen.LIBRARY
                                    },
                                    onOpenAlbum = { albName, albSub ->
                                        UiSessionState.libCategoryState.value = LibCategory.ALBUMS
                                        UiSessionState.libDrillState.value = LibDrillDown.AlbumView(albName, albSub)
                                        UiSessionState.libReturnToSearch = true
                                        activeScreen = ActiveScreen.LIBRARY
                                    },
                                    onOpenTrackMenu = { tr -> trackModal = Triple(tr, TrackModalKind.MENU, null) }
                                )
                            }

                            ActiveScreen.LYRICS -> {
                                val tr = shownTrack ?: st.current
                                if (tr != null) {
                                    LyricsOverlay(
                                        track = tr,
                                        visuals = visuals,
                                        lyrics = lyrics,
                                        theme = theme,
                                        isPlaying = st.isPlaying,
                                        bgTop = bgTop,
                                        bgMid = bgMid,
                                        accent = accent,
                                        onSeek = onSeek,
                                        onImportLrc = { onImportLrc(tr) },
                                        onRefresh = { LyricsLoader.invalidateForRefresh(ctx, tr.id, hardClear = false) },
                                        onHardRefresh = { LyricsLoader.invalidateForRefresh(ctx, tr.id, hardClear = true) },
                                        onOpenEditor = { showLyricsEditor = true },
                                        onClose = { activeScreen = ActiveScreen.PLAYER }
                                    )
                                }
                            }

                            ActiveScreen.SETTINGS -> {
                                SettingsScreenContent(
                                    st = st,
                                    theme = theme,
                                    accent = accent,
                                    section = settingsSection,
                                    onSelectSection = { settingsSection = it },
                                    onRescan = onRescan,
                                    onImportIndex = onImportIndex,
                                    onOpenFolders = { showFolders = true },
                                    onOpenGuide = { activeScreen = ActiveScreen.PLAYER; showSpotlightTour = true },
                                    onOpenOnboarding = { showOnboarding = true },
                                    onExportBackup = onExportBackup,
                                    onImportBackup = onImportBackup,
                                    onOpenUpdateSheet = { showUpdateSheet = true },
                                    onPickIconImage = onPickCoverImage
                                )
                            }
                        }
                    }
                }

                // Persistent swipeable Mini-Player above the bottom bar on all non-player screens
                AnimatedVisibility(
                    visible = activeScreen != ActiveScreen.PLAYER && st.current != null,
                    enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(130))
                ) {
                    MiniPlayerBar(
                        st = st,
                        accent = accent,
                        onToggle = onToggle,
                        onExpand = { activeScreen = ActiveScreen.PLAYER }
                    )
                }

                // Full-width permanent Poweramp-style Bottom Navigation Bar
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(dockBg)
                        .navigationBarsPadding()
                ) {
                    Box(Modifier.fillMaxWidth().height(0.6.dp).background(Color.White.copy(alpha = 0.09f)))
                    Row(
                        modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp).tourTarget("nav"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        BottomNavItem(
                            selected = activeScreen == ActiveScreen.LIBRARY,
                            accent = accent,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                UiSessionState.libReturnToSearch = false
                                if (activeScreen == ActiveScreen.LIBRARY) {
                                    activeScreen = ActiveScreen.PLAYER
                                } else {
                                    libraryTab = 1
                                    activeScreen = ActiveScreen.LIBRARY
                                }
                            }
                        ) { tint -> IconGrid(tint, 22.dp) }

                        BottomNavItem(
                            selected = activeScreen == ActiveScreen.EQUALIZER,
                            showDot = eqCfg.anyDspActive && activeScreen != ActiveScreen.EQUALIZER,
                            accent = accent,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                activeScreen = if (activeScreen == ActiveScreen.EQUALIZER) ActiveScreen.PLAYER else ActiveScreen.EQUALIZER
                            }
                        ) { tint -> IconEqBars(tint, 22.dp) }

                        BottomNavItem(
                            selected = activeScreen == ActiveScreen.SEARCH,
                            accent = accent,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                activeScreen = if (activeScreen == ActiveScreen.SEARCH) ActiveScreen.PLAYER else ActiveScreen.SEARCH
                            }
                        ) { tint -> IconSearch(tint, 22.dp) }

                        BottomNavItem(
                            selected = activeScreen == ActiveScreen.SETTINGS,
                            showDot = updState.hasUpdate && activeScreen != ActiveScreen.SETTINGS,
                            accent = accent,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                activeScreen = if (activeScreen == ActiveScreen.SETTINGS) ActiveScreen.PLAYER else ActiveScreen.SETTINGS
                            },
                            onLongClick = { openSettings(SettingsSection.APPEARANCE) }
                        ) { tint -> IconMenu(tint, 22.dp) }
                    }
                }
            }

            val toastBottomPad by animateDpAsState(
                targetValue = if (activeScreen != ActiveScreen.PLAYER && st.current != null) 136.dp else 72.dp,
                animationSpec = tween(220, easing = FastOutSlowInEasing),
                label = "toastBottomPad"
            )
            AnimatedVisibility(
                visible = showSpotlightTour && !showOnboarding,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(180))
            ) {
                SpotlightTourOverlay(
                    accent = accent,
                    coverCornerDp = theme.coverCornerDp,
                    onSwitchScreen = { isEq ->
                        activeScreen = if (isEq) ActiveScreen.EQUALIZER else ActiveScreen.PLAYER
                    },
                    onClose = {
                        showSpotlightTour = false
                        activeScreen = ActiveScreen.PLAYER
                    }
                )
            }

            AnimatedVisibility(
                visible = showOnboarding,
                enter = fadeIn(tween(240)),
                exit = fadeOut(tween(200))
            ) {
                OnboardingOverlay(
                    hasAudioPerm = hasAudioPerm,
                    accent = accent,
                    onRequestAudioPerm = onRequestAudioPerm,
                    onLoadLibrary = { reset -> DjEngine.loadLibrary(ctx, resetQueue = reset) },
                    onFinish = { startTour ->
                        showOnboarding = false
                        activeScreen = ActiveScreen.PLAYER
                        if (startTour) showSpotlightTour = true
                    }
                )
            }

            AppToastHost(
                accent = accent,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = toastBottomPad, start = 20.dp, end = 20.dp)
            )
        }

        if (showOutputSheet) {
            AudioOutputModalSheet(
                st = st,
                outState = outState,
                conn = conn,
                accent = accent,
                onOpenPcSettings = { showOutputSheet = false; openSettings(SettingsSection.PC_CONNECT) },
                onDismiss = { showOutputSheet = false }
            )
        }
        if (showQueueSheet) {
            QueueModalSheet(
                st = st, accent = accent,
                onJumpQueue = { DjEngine.skipToIndex(it, autoPlayIfPaused = true) },
                onMoveQueue = { f, t -> DjEngine.moveQueueItem(f, t) },
                onRemoveQueue = { DjEngine.removeFromQueue(it) },
                onRegenQueue = { DjEngine.regenerateQueue() },
                onVibe = onVibe,
                onDismiss = { showQueueSheet = false }
            )
        }
        if (showSleepTimer) {
            val plLeft = remember(st.queueIndex, st.queue.size, st.activeContextCount) { DjEngine.sleepPlaylistRemainingTracks() }
            val qLeft = remember(st.queueIndex, st.queue.size) { DjEngine.sleepQueueRemainingTracks() }
            SleepTimerModalSheet(
                timer = sleepTimer,
                hasCurrentTrack = st.current != null,
                playlistLabel = st.activeContextLabel.ifBlank { st.activeMoodLabel },
                playlistTracksLeft = plLeft,
                queueTracksLeft = qLeft,
                accent = accent,
                onSetAtTime = { h, m ->
                    DjEngine.setSleepTimerAtTime(h, m)
                    val hhmm = String.format(java.util.Locale.US, "%02d:%02d", h, m)
                    AppToast.show(if (s.isEn) "Sleep timer set for $hhmm" else "Таймер сна на $hhmm")
                },
                onSetMinutes = { mins ->
                    DjEngine.setSleepTimerMinutes(mins)
                    AppToast.show(if (s.isEn) "Sleep timer: $mins min" else "Таймер сна: $mins мин")
                },
                onAddMinutes = { delta ->
                    DjEngine.addSleepTimerMinutes(delta)
                    AppToast.show(if (s.isEn) "+$delta min added" else "+$delta мин к таймеру")
                },
                onSetEndOfTrack = {
                    DjEngine.setSleepTimerEndOfTrack()
                    AppToast.show(if (s.isEn) "Sleep timer: end of track" else "Таймер сна: до конца трека")
                },
                onSetEndOfPlaylist = {
                    DjEngine.setSleepTimerEndOfPlaylist()
                    AppToast.show(if (s.isEn) "Sleep timer: end of playlist" else "Таймер сна: до конца плейлиста")
                },
                onSetEndOfQueue = {
                    DjEngine.setSleepTimerEndOfQueue()
                    AppToast.show(if (s.isEn) "Sleep timer: end of queue" else "Таймер сна: до конца очереди")
                },
                onCancel = {
                    DjEngine.cancelSleepTimer()
                    AppToast.show(if (s.isEn) "Sleep timer off" else "Таймер сна отключён")
                },
                onDismiss = { showSleepTimer = false }
            )
        }
        if (showFolders) {
            FoldersModalSheet(accent = accent, onApplied = { DjEngine.loadLibrary(ctx, resetQueue = true) }) { showFolders = false }
        }
        if (showDjRequest) {
            DjRequestModalSheet(
                st = st, accent = accent,
                onSubmit = { req -> showDjRequest = false; DjEngine.applyDjRequest(ctx, req) },
                onClearMood = { DjEngine.clearActiveMood() },
                onSummonDj = { showDjRequest = false; DjEngine.summonDjNow(); AppToast.show(s.summoningDj) },
                onOpenAiSettings = { showDjRequest = false; openSettings(SettingsSection.AI_DJ) },
                onOpenRadioSettings = { showDjRequest = false; openSettings(SettingsSection.RADIO) },
                onDismiss = { showDjRequest = false }
            )
        }
        if (showLyricsEditor) {
            val edTr = shownTrack ?: st.current
            if (edTr != null) {
                LyricsEditorScreen(
                    track = edTr,
                    visuals = visuals,
                    initialLyrics = lyrics,
                    theme = theme,
                    bgTop = bgTop,
                    bgMid = bgMid,
                    accent = accent,
                    onExportFile = onExportLyricsFile,
                    onClose = { showLyricsEditor = false }
                )
            } else { showLyricsEditor = false }
        }

        trackModal?.let { (rawTr, modalKind, fromPl) ->
            val liveTr = st.allTracks.firstOrNull { it.id == rawTr.id } ?: rawTr
            fun openLibDrill(cat: LibCategory, drill: LibDrillDown) {
                trackModal = null
                UiSessionState.libReturnToSearch = false
                UiSessionState.libCategoryState.value = cat
                UiSessionState.libDrillState.value = drill
                activeScreen = ActiveScreen.LIBRARY
            }
            when (modalKind) {
                TrackModalKind.MENU -> TrackActionMenuSheet(
                    track = liveTr, spec = visuals.audioSpec, accent = accent,
                    onAddToPlaylist = { trackModal = null; addToPlaylistTrack = liveTr },
                    onOpenCoverPicker = { trackModal = Triple(liveTr, TrackModalKind.COVER_PICKER, fromPl) },
                    onOpenInfo = { trackModal = Triple(liveTr, TrackModalKind.INFO, fromPl) },
                    onOpenEditTags = { trackModal = Triple(liveTr, TrackModalKind.EDIT_TAGS, fromPl) },
                    onOpenLyrics = {
                        trackModal = null
                        if (liveTr.id != st.current?.id) DjEngine.playTrackFromLibrary(liveTr)
                        activeScreen = ActiveScreen.LYRICS
                    },
                    onGoArtist = { a -> openLibDrill(LibCategory.ARTISTS, LibDrillDown.ArtistView(a)) },
                    onGoAlbum = { al -> openLibDrill(LibCategory.ALBUMS, LibDrillDown.AlbumView(al, "")) },
                    onGoFolder = { fp -> openLibDrill(LibCategory.FOLDERS, LibDrillDown.FolderView(fp)) },
                    onGoGenre = { g -> openLibDrill(LibCategory.GENRES, LibDrillDown.GenreView(g)) },
                    onDeleteTrack = {
                        trackModal = null
                        onRequestFileDelete(liveTr.uri) { ok ->
                            if (ok) {
                                DjEngine.removeDeletedTrack(ctx, liveTr.id)
                                AppToast.show(if (s.isEn) "File deleted" else "Файл удалён")
                            }
                        }
                    },
                    onPlayNext = {
                        DjEngine.enqueueNext(liveTr)
                        AppToast.show("${s.upNextPrefix}${liveTr.title}")
                        trackModal = null
                    },
                    removeFromPlaylistName = fromPl?.name,
                    onRemoveFromPlaylist = fromPl?.let { pl ->
                        {
                            PlaylistStore.removeTrackFromCustomPlaylist(ctx, pl.id, liveTr.id, st.allTracks)
                            AppToast.show(if (s.isEn) "Removed from playlist" else "Убрано из плейлиста")
                            trackModal = null
                        }
                    },
                    onDismiss = { trackModal = null }
                )
                TrackModalKind.INFO -> TrackInfoDetailsSheet(
                    track = liveTr, accent = accent,
                    onOpenEditTags = { trackModal = Triple(liveTr, TrackModalKind.EDIT_TAGS, fromPl) },
                    onOpenCoverPicker = { trackModal = Triple(liveTr, TrackModalKind.COVER_PICKER, fromPl) },
                    onGoArtist = { a -> openLibDrill(LibCategory.ARTISTS, LibDrillDown.ArtistView(a)) },
                    onGoAlbum = { al -> openLibDrill(LibCategory.ALBUMS, LibDrillDown.AlbumView(al, "")) },
                    onGoGenre = { g -> openLibDrill(LibCategory.GENRES, LibDrillDown.GenreView(g)) },
                    onRequestFileWrite = onRequestFileWrite,
                    onTrackUpdated = { upd -> trackModal = Triple(upd, TrackModalKind.INFO, fromPl) },
                    onDismiss = { trackModal = null }
                )
                TrackModalKind.EDIT_TAGS -> TrackTagEditorSheet(
                    track = liveTr, accent = accent,
                    onRequestFileWrite = onRequestFileWrite,
                    onSaved = { _ -> },
                    onDismiss = { trackModal = null }
                )
                TrackModalKind.COVER_PICKER -> CoverArtPickerSheet(
                    track = liveTr, accent = accent,
                    onRequestFileWrite = onRequestFileWrite,
                    onPickGalleryImage = onPickCoverImage,
                    onDismiss = { trackModal = null }
                )
            }
        }
        addToPlaylistTrack?.let { tr ->
            AddToPlaylistSheet(track = tr, allTracks = st.allTracks, accent = accent, onDismiss = { addToPlaylistTrack = null })
        }
        pendingBackupImport?.let { (rawJson, preview) ->
            BackupImportDialog(
                preview = preview,
                accent = accent,
                onConfirm = { opts ->
                    onClearPendingBackup()
                    scope.launch {
                        val rep = withContext(Dispatchers.IO) {
                            runCatching { BackupManager.restoreBackup(ctx, rawJson, opts) }.getOrNull()
                        }
                        if (rep == null) {
                            AppToast.show(if (s.isEn) "Failed to restore backup" else "Ошибка восстановления бэкапа", isError = true)
                            return@launch
                        }
                        if (rep.needDeckRecreate) DjEngine.recreateDecksForAudioConfig()
                        if (rep.needLibraryRescan) DjEngine.loadLibrary(ctx, resetQueue = true)
                        val msg = buildString {
                            append(if (s.isEn) "Restored (${rep.sectionsApplied})" else "Восстановлено (${rep.sectionsApplied})")
                            if (rep.matchedFavorites > 0) append(" · ♥ ${rep.matchedFavorites}")
                            if (rep.playlistsImported > 0) append(if (s.isEn) " · PL ${rep.playlistsImported}" else " · ПЛ ${rep.playlistsImported}")
                        }
                        AppToast.show(msg)
                    }
                },
                onDismiss = onClearPendingBackup
            )
        }
        if (showUpdateSheet) {
            UpdateModalSheet(
                accent = accent,
                onDismiss = { showUpdateSheet = false }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BottomNavItem(
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    showDot: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    icon: @Composable (Color) -> Unit
) {
    val pillBg by animateColorAsState(
        if (selected) accent.copy(alpha = 0.16f) else Color.Transparent,
        tween(180), label = "navpill"
    )
    val tint by animateColorAsState(
        if (selected) accent else Color.White.copy(alpha = 0.84f),
        tween(180), label = "navtint"
    )
    val clickMod = if (onLongClick != null) {
        Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
    } else {
        Modifier.clickable(onClick = onClick)
    }
    Box(
        modifier = modifier
            .fillMaxHeight()
            .padding(horizontal = 6.dp, vertical = 7.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(pillBg)
            .then(clickMod),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            icon(tint)
            if (showDot) {
                Spacer(Modifier.height(3.dp))
                Box(Modifier.size(4.dp).clip(CircleShape).background(accent))
            }
        }
    }
}

private fun openEqualizer(ctx: Context) {
    val pm = ctx.packageManager
    val launched = pm.getLaunchIntentForPackage("com.maxmpz.equalizer")?.let {
        runCatching { ctx.startActivity(it); true }.getOrDefault(false)
    } ?: false
    if (launched) return
    val sys = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
        putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName); putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        val sid = DjEngine.activeAudioSessionId(); if (sid > 0) putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid)
    }
    val sysOk = sys.resolveActivity(pm) != null && runCatching { ctx.startActivity(sys); true }.getOrDefault(false)
    if (!sysOk) AppToast.show(AppStrings.current().eqNotFound, isError = true)
}
