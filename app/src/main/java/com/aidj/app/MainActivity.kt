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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.absoluteValue
import kotlin.math.roundToInt


class MainActivity : ComponentActivity() {
    private val hasAudioPermState = mutableStateOf(false)
    private val isAppForegroundState = mutableStateOf(true)
    private var onboardingAtStart = false
    @Volatile private var updaterReady = false
    private var pendingBackupSecrets = false
    private val pendingBackupImportState = mutableStateOf<Pair<String, BackupPreview>?>(null)

    private val backupExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        if (uri != null) {
            val opts = BackupManager.pendingExportOptions.copy(secrets = pendingBackupSecrets)
            lifecycleScope.launch {
                val en = AppStrings.current().isEn
                AppToast.show(if (en) "Packing backup..." else "Собираю архив бэкапа...")
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            BackupManager.exportBackupToStream(this@MainActivity, out, opts)
                        } == true
                    }.getOrDefault(false)
                }
                AppToast.show(
                    if (ok) (if (en) "Backup saved (.resona)" else "Бэкап сохранён (.resona)")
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
                        val tmp = java.io.File(cacheDir, "pending_backup_restore.tmp")
                        contentResolver.openInputStream(uri)?.use { ins ->
                            tmp.outputStream().use { out -> ins.copyTo(out, 65536) }
                        } ?: return@runCatching null
                        val prev = BackupManager.inspectBackupFile(tmp) ?: run {
                            runCatching { tmp.delete() }
                            return@runCatching null
                        }
                        tmp.absolutePath to prev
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

    private val visualizerImportLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val imported = withContext(Dispatchers.IO) {
                    var dispName = uri.lastPathSegment?.substringAfterLast('/') ?: "Custom"
                    runCatching {
                        contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() }?.let { dispName = it }
                        }
                    }
                    VisualizerStore.importFromUri(this@MainActivity, uri, dispName)
                }
                val en = AppStrings.current().isEn
                AppToast.show(
                    if (imported != null) (if (en) "Loaded scene: ${imported.name}" else "Загружена сцена: ${imported.name}")
                    else (if (en) "Unsupported .glsl / .rvis file" else "Не удалось прочитать .glsl / .rvis"),
                    isError = imported == null
                )
            }
        }
    }

    private var pendingVisualizerExportText: String = ""
    private val visualizerExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val txt = pendingVisualizerExportText
        if (uri != null && txt.isNotEmpty()) {
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openOutputStream(uri)?.use { it.write(txt.toByteArray(Charsets.UTF_8)) } != null
                    }.getOrDefault(false)
                }
                val en = AppStrings.current().isEn
                AppToast.show(
                    if (ok) (if (en) "Preset .rvis exported" else "Пресет .rvis сохранён")
                    else (if (en) "Export failed" else "Ошибка экспорта"),
                    isError = !ok
                )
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

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (VolumeHudController.handleHardwareKey(this, event.keyCode, event.action, event.repeatCount)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        JamManager.handleDeepLink(intent.data)
    }

    override fun onStart() {
        super.onStart()
        isAppForegroundState.value = true
        PhoneConnectManager.setAppForeground(true)
        hasAudioPermState.value = hasAudioPermissionNow()
        DjEngine.checkLibraryUpdates(this)
        if (updaterReady) AppUpdater.checkIfDue(applicationContext)
    }

    override fun onStop() {
        super.onStop()
        isAppForegroundState.value = false
        PhoneConnectManager.setAppForeground(false)
        DjEngine.savePlaybackCheckpoint()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            val aggressive = level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
            ArtworkLoader.trimMemory(aggressive = aggressive)
            ArtistAvatarLoader.trimMemory()
            LbCoverCache.trimMemory(aggressive = aggressive)
            LyricsLoader.trimMemory(aggressive = aggressive)
            LyricsTranslator.trimMemory(aggressive = aggressive)
            LyricsForcedAligner.trimMemory(aggressive = aggressive)
            if (aggressive) TrackRepository.clearIndexCache()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        ThemeStore.init(this)
        VisualizerStore.init(this)
        EqStore.init(this)
        AiDjStore.init(this)
        DjEngine.init(this)
        val launchData = intent?.data
        lifecycleScope.launch(Dispatchers.IO) {
            val app = applicationContext
            AppIconManager.init(app)
            PlaylistStore.init(app)
            PhoneConnectManager.init(app)
            JamManager.init(app)
            AppUpdater.init(app)
            updaterReady = true
            LyricsForcedAligner.cleanupLegacyOnnxAsync(app)
            withContext(Dispatchers.Main) {
                if (launchData != null) JamManager.handleDeepLink(launchData)
                AppUpdater.checkIfDue(app)
            }
        }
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
            val themeCfg by ThemeStore.config.collectAsState()
            val customUiFont by CustomLyricsFontStore.fontFamily.collectAsState()
            val uiFontFamily = remember(themeCfg.applyFontToUi, themeCfg.lyricsFontFamily, customUiFont) {
                if (!themeCfg.applyFontToUi) FontFamily.Default
                else if (themeCfg.lyricsFontFamily == LyricsFontFamily.CUSTOM) (customUiFont ?: FontFamily.Default)
                else themeCfg.lyricsFontFamily.composeFamily
            }
            val appTypography = remember(uiFontFamily) {
                val d = Typography()
                if (uiFontFamily == FontFamily.Default) d else Typography(
                    displayLarge = d.displayLarge.copy(fontFamily = uiFontFamily),
                    displayMedium = d.displayMedium.copy(fontFamily = uiFontFamily),
                    displaySmall = d.displaySmall.copy(fontFamily = uiFontFamily),
                    headlineLarge = d.headlineLarge.copy(fontFamily = uiFontFamily),
                    headlineMedium = d.headlineMedium.copy(fontFamily = uiFontFamily),
                    headlineSmall = d.headlineSmall.copy(fontFamily = uiFontFamily),
                    titleLarge = d.titleLarge.copy(fontFamily = uiFontFamily),
                    titleMedium = d.titleMedium.copy(fontFamily = uiFontFamily),
                    titleSmall = d.titleSmall.copy(fontFamily = uiFontFamily),
                    bodyLarge = d.bodyLarge.copy(fontFamily = uiFontFamily),
                    bodyMedium = d.bodyMedium.copy(fontFamily = uiFontFamily),
                    bodySmall = d.bodySmall.copy(fontFamily = uiFontFamily),
                    labelLarge = d.labelLarge.copy(fontFamily = uiFontFamily),
                    labelMedium = d.labelMedium.copy(fontFamily = uiFontFamily),
                    labelSmall = d.labelSmall.copy(fontFamily = uiFontFamily)
                )
            }
            val isLightTheme = rememberIsLightTheme(themeCfg.themeMode)
            val resonaColors = if (isLightTheme) LightResonaColors else DarkResonaColors
            val appColorScheme = if (isLightTheme) {
                lightColorScheme(background = resonaColors.bgBase, surface = resonaColors.dialogBg, onBackground = resonaColors.ink, onSurface = resonaColors.ink)
            } else {
                darkColorScheme(background = resonaColors.bgBase, surface = resonaColors.dialogBg, onBackground = resonaColors.ink, onSurface = resonaColors.ink)
            }
            CompositionLocalProvider(LocalResonaColors provides resonaColors) {
            MaterialTheme(
                colorScheme = appColorScheme,
                typography = appTypography
            ) {
                ProvideTextStyle(value = TextStyle(fontFamily = uiFontFamily, color = resonaColors.ink)) {
                DjScreen(
                    hasAudioPerm = hasAudioPermState.value,
                    isForeground = isAppForegroundState.value,
                    initialOnboarding = onboardingAtStart,
                    onRequestAudioPerm = { requestAudioPermissions() },
                    onExportBackup = { incSec ->
                        pendingBackupSecrets = incSec
                        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                        backupExportLauncher.launch("Resona-backup-$stamp.resona")
                    },
                    onImportBackup = { backupImportLauncher.launch(arrayOf("*/*"))) },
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
                    onExportLyricsFile = { name, body -> pendingLyricsExportText = body; lyricsExportLauncher.launch(name) },
                    onImportVisualizerPreset = { visualizerImportLauncher.launch(arrayOf("*/*")) },
                    onExportVisualizerPreset = { name, body -> pendingVisualizerExportText = body; visualizerExportLauncher.launch(name) }
                )
                }
            }
            }
        }
    }
}
