import re, sys
def patch(path, reps):
    s = open(path, encoding="utf-8").read()
    for a, b, l in reps:
        if a not in s: sys.exit(f"MISS {path}: {l}")
        s = s.replace(a, b, 1); print(f"OK {path}: {l}")
    open(path, "w", encoding="utf-8").write(s)

patch("app/src/main/java/com/aidj/app/MainActivity.kt", [
    ('''    private val permLauncher = registerForActivityResult(''',
     '''    private val playlistFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            PlaylistStore.addFolderUri(this, uri, DjEngine.state.value.allTracks)
            val en = AppStrings.current().isEn
            Toast.makeText(this, if (en) "Playlist folder added" else "Папка .m3u8 подключена", Toast.LENGTH_SHORT).show()
        }
    }

    private val playlistFilePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            PlaylistStore.addFileUri(this, uri, DjEngine.state.value.allTracks)
            val en = AppStrings.current().isEn
            Toast.makeText(this, if (en) "Playlist added" else "Плейлист .m3u8 добавлен", Toast.LENGTH_SHORT).show()
        }
    }

    private val permLauncher = registerForActivityResult(''', "pl_pickers"),
    ("        FavoritesStore.init(this)",
     "        FavoritesStore.init(this)\n        PlaylistStore.init(this)", "pl_init"),
    ('''onImportEqPreset = { eqPresetPicker.launch(arrayOf("application/json", "text/*", "*/*")) }''',
     '''onImportEqPreset = { eqPresetPicker.launch(arrayOf("application/json", "text/*", "*/*")) },
                    onAddPlaylistFolder = { playlistFolderPicker.launch(null) },
                    onAddPlaylistFile = { playlistFilePicker.launch(arrayOf("audio/x-mpegurl", "application/vnd.apple.mpegurl", "text/*", "*/*")) }''', "pl_call"),
    ('''onRescan: () -> Unit, onImportIndex: () -> Unit, onImportLrc: (Track) -> Unit, onImportEqPreset: () -> Unit''',
     '''onRescan: () -> Unit, onImportIndex: () -> Unit, onImportLrc: (Track) -> Unit, onImportEqPreset: () -> Unit,
    onAddPlaylistFolder: () -> Unit, onAddPlaylistFile: () -> Unit''', "pl_sig"),
    ('''    val hasQueue = st.queue.isNotEmpty()''',
     '''    LaunchedEffect(st.allTracks) { if (st.allTracks.isNotEmpty()) PlaylistStore.refresh(ctx, st.allTracks) }
    val hasQueue = st.queue.isNotEmpty()''', "pl_refresh"),
    ('''                                    onPlayTrack = { DjEngine.playTrackFromLibrary(it) },
                                    onEnqueueNext = { tr ->''',
     '''                                    onPlayTrack = { DjEngine.playTrackFromLibrary(it) },
                                    onPlayFromList = { list, idx -> DjEngine.playTrackInContext(list, idx) },
                                    onEnqueueNext = { tr ->''', "pl_ctx"),
    ('''                                    onRegenQueue = { DjEngine.regenerateQueue() },
                                    onOpenPlayer = { activeScreen = ActiveScreen.PLAYER }''',
     '''                                    onRegenQueue = { DjEngine.regenerateQueue() },
                                    onAddPlaylistFolder = onAddPlaylistFolder,
                                    onAddPlaylistFile = onAddPlaylistFile,
                                    onOpenPlayer = { activeScreen = ActiveScreen.PLAYER }''', "pl_wire"),
])

gp = "app/build.gradle.kts"
gs = open(gp, encoding="utf-8").read()
gs = re.sub(r'versionCode = \d+', 'versionCode = 80', gs, count=1)
gs = re.sub(r'versionName = "[^"]+"', 'versionName = "4.24"', gs, count=1)
open(gp, "w", encoding="utf-8").write(gs)
print("OK build.gradle.kts -> 4.24")
