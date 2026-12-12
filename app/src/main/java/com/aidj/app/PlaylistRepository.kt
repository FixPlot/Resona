package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder
import java.util.Locale

@Immutable
data class UserPlaylist(
    val id: String,
    val name: String,
    val sourceLabel: String,
    val tracks: List<Track>,
    val totalEntries: Int,
    val isCustom: Boolean = false
)

private data class CustomTrackRef(val id: Long, val fileName: String)
private data class CustomPlaylistDef(val id: String, val name: String, val createdAt: Long, val refs: List<CustomTrackRef>)

object PlaylistStore {
    private val _playlists = MutableStateFlow<List<UserPlaylist>>(emptyList())
    val playlists = _playlists.asStateFlow()
    private val _customCount = MutableStateFlow(0)
    val customCount = _customCount.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val fileLock = Any()
    private var saveSeq = 0L
    private var lastSavedSeq = 0L
    private var prefs: SharedPreferences? = null
    private var appCtx: Context? = null
    private var scanJob: Job? = null
    private var customDefs: List<CustomPlaylistDef> = emptyList()
    private var lastM3uList: List<UserPlaylist> = emptyList()
    @Volatile private var customLoaded = false

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        var needLoad = false
        synchronized(lock) {
            if (prefs != null) return
            appCtx = app
            val p = app.getSharedPreferences("ai_dj_playlists", Context.MODE_PRIVATE)
            prefs = p
            updateCustomCount(p)
            needLoad = true
        }
        if (needLoad) scope.launch { ensureCustomLoaded(app) }
    }

    private fun ensureCustomLoaded(ctx: Context) {
        if (customLoaded) return
        synchronized(fileLock) {
            if (customLoaded) return
            val disk = loadCustomDefs(ctx)
            synchronized(lock) {
                if (!customLoaded) {
                    if (customDefs.isEmpty()) {
                        customDefs = disk
                    } else {
                        val ids = customDefs.mapTo(HashSet()) { it.id }
                        customDefs = customDefs + disk.filter { it.id !in ids }
                    }
                    customLoaded = true
                }
            }
        }
    }

    private fun saveCustomDefsAsync(ctx: Context, @Suppress("UNUSED_PARAMETER") snap: List<CustomPlaylistDef>) {
        saveSeq++
        val app = ctx.applicationContext
        scope.launch { flushCustomDefsNow(app) }
    }

    private fun flushCustomDefsNow(app: Context) {
        synchronized(fileLock) {
            val (seq, latest) = synchronized(lock) {
                if (saveSeq <= lastSavedSeq) return
                saveSeq to customDefs
            }
            saveCustomDefs(app, latest)
            synchronized(lock) { if (seq > lastSavedSeq) lastSavedSeq = seq }
        }
    }

    private fun updateCustomCount(p: SharedPreferences) {
        val trees = p.getStringSet("tree_uris", emptySet())?.size ?: 0
        val files = p.getStringSet("file_uris", emptySet())?.size ?: 0
        _customCount.value = trees + files
    }

    fun addFolderUri(ctx: Context, uri: Uri, allTracks: List<Track>) {
        init(ctx)
        val p = prefs ?: return
        val cur = HashSet(p.getStringSet("tree_uris", emptySet()) ?: emptySet())
        cur.add(uri.toString())
        p.edit().putStringSet("tree_uris", cur).apply()
        updateCustomCount(p)
        refresh(ctx, allTracks)
    }

    fun addFileUri(ctx: Context, uri: Uri, allTracks: List<Track>) {
        init(ctx)
        val p = prefs ?: return
        val cur = HashSet(p.getStringSet("file_uris", emptySet()) ?: emptySet())
        cur.add(uri.toString())
        p.edit().putStringSet("file_uris", cur).apply()
        updateCustomCount(p)
        refresh(ctx, allTracks)
    }

    fun clearCustomSources(ctx: Context, allTracks: List<Track>) {
        init(ctx)
        prefs?.edit()?.remove("tree_uris")?.remove("file_uris")?.apply()
        _customCount.value = 0
        refresh(ctx, allTracks)
    }

    fun createCustomPlaylist(ctx: Context, rawName: String, initialTracks: List<Track> = emptyList(), allTracks: List<Track>): UserPlaylist? {
        init(ctx)
        val name = rawName.trim().take(48)
        if (name.isEmpty()) return null
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        val id = "custom_${now}_${(Math.random() * 9999).toInt()}"
        val refs = initialTracks.distinctBy { it.id }.map { CustomTrackRef(it.id, it.fileName) }
        val def = CustomPlaylistDef(id, name, now, refs)
        ensureCustomLoaded(app)
        synchronized(lock) {
            customDefs = listOf(def) + customDefs
            saveCustomDefsAsync(app, customDefs)
            publishMergedLocked(allTracks)
        }
        return _playlists.value.firstOrNull { it.id == id }
    }

    fun renameCustomPlaylist(ctx: Context, playlistId: String, rawName: String, allTracks: List<Track>): Boolean {
        init(ctx)
        val name = rawName.trim().take(48)
        if (name.isEmpty()) return false
        val app = ctx.applicationContext
        ensureCustomLoaded(app)
        synchronized(lock) {
            if (customDefs.none { it.id == playlistId }) return false
            customDefs = customDefs.map { if (it.id == playlistId) it.copy(name = name) else it }
            saveCustomDefsAsync(app, customDefs)
            publishMergedLocked(allTracks)
        }
        return true
    }

    fun deleteCustomPlaylist(ctx: Context, playlistId: String, allTracks: List<Track>): Boolean {
        init(ctx)
        val app = ctx.applicationContext
        ensureCustomLoaded(app)
        synchronized(lock) {
            val next = customDefs.filterNot { it.id == playlistId }
            if (next.size == customDefs.size) return false
            customDefs = next
            saveCustomDefsAsync(app, customDefs)
            publishMergedLocked(allTracks)
        }
        return true
    }

    fun addTrackToCustomPlaylist(ctx: Context, playlistId: String, track: Track, allTracks: List<Track>): Boolean {
        return addTracksToCustomPlaylist(ctx, playlistId, listOf(track), allTracks) > 0
    }

    fun addTracksToCustomPlaylist(ctx: Context, playlistId: String, tracksToAdd: List<Track>, allTracks: List<Track>): Int {
        init(ctx)
        if (tracksToAdd.isEmpty()) return 0
        val app = ctx.applicationContext
        var added = 0
        ensureCustomLoaded(app)
        synchronized(lock) {
            customDefs = customDefs.map { def ->
                if (def.id != playlistId) def
                else {
                    val existingIds = def.refs.mapTo(HashSet()) { it.id }
                    val existingFiles = def.refs.mapNotNullTo(HashSet()) { it.fileName.lowercase(Locale.ROOT).takeIf { fn -> fn.isNotEmpty() } }
                    val nextRefs = def.refs.toMutableList()
                    for (t in tracksToAdd) {
                        val fnLow = t.fileName.lowercase(Locale.ROOT)
                        if (t.id !in existingIds && (fnLow.isEmpty() || fnLow !in existingFiles)) {
                            nextRefs.add(CustomTrackRef(t.id, t.fileName))
                            existingIds.add(t.id)
                            if (fnLow.isNotEmpty()) existingFiles.add(fnLow)
                            added++
                        }
                    }
                    def.copy(refs = nextRefs)
                }
            }
            if (added > 0) {
                saveCustomDefsAsync(app, customDefs)
                publishMergedLocked(allTracks)
            }
        }
        return added
    }

    fun removeTrackFromCustomPlaylist(ctx: Context, playlistId: String, trackId: Long, allTracks: List<Track>): Boolean {
        init(ctx)
        val app = ctx.applicationContext
        val targetFile = allTracks.firstOrNull { it.id == trackId }?.fileName?.lowercase(Locale.ROOT).orEmpty()
        var removed = false
        ensureCustomLoaded(app)
        synchronized(lock) {
            customDefs = customDefs.map { def ->
                if (def.id != playlistId) def
                else {
                    val nextRefs = def.refs.filterNot { r ->
                        r.id == trackId || (targetFile.isNotEmpty() && r.fileName.equals(targetFile, ignoreCase = true))
                    }
                    if (nextRefs.size != def.refs.size) removed = true
                    def.copy(refs = nextRefs)
                }
            }
            if (removed) {
                saveCustomDefsAsync(app, customDefs)
                publishMergedLocked(allTracks)
            }
        }
        return removed
    }

    fun refresh(ctx: Context, allTracks: List<Track>) {
        init(ctx)
        val app = ctx.applicationContext
        val snap = allTracks.toList()
        synchronized(lock) { if (customLoaded) publishMergedLocked(snap) }
        scanJob?.cancel()
        scanJob = scope.launch {
            ensureCustomLoaded(app)
            synchronized(lock) { publishMergedLocked(snap) }
            val scanned = scanAllM3u(app, snap)
            synchronized(lock) {
                lastM3uList = scanned
                publishMergedLocked(snap)
            }
        }
    }

    fun exportCustomPlaylistsJson(allTracks: List<Track>): JSONArray {
        appCtx?.let { ensureCustomLoaded(it) }
        val byId = allTracks.associateBy { it.id }
        val byFile = HashMap<String, Track>(allTracks.size).apply {
            allTracks.forEach { t -> t.fileName.lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }?.let { putIfAbsent(it, t) } }
        }
        return synchronized(lock) {
            JSONArray().apply {
                customDefs.forEach { d ->
                    val tArr = JSONArray()
                    d.refs.forEach { r ->
                        val tr = byId[r.id] ?: r.fileName.lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }?.let { byFile[it] }
                        val to = JSONObject()
                            .put("file", tr?.fileName ?: r.fileName)
                            .put("folder", tr?.folderPath ?: "")
                            .put("artist", tr?.artist ?: "")
                            .put("title", tr?.title ?: "")
                        tArr.put(to)
                    }
                    put(
                        JSONObject()
                            .put("id", d.id)
                            .put("name", d.name)
                            .put("createdAt", d.createdAt)
                            .put("tracks", tArr)
                    )
                }
            }
        }
    }

    fun importCustomPlaylistsJson(ctx: Context, arr: JSONArray, allTracks: List<Track>, replace: Boolean): Pair<Int, Int> {
        init(ctx)
        val app = ctx.applicationContext
        ensureCustomLoaded(app)
        val byRel = HashMap<String, Track>(allTracks.size)
        val byFile = HashMap<String, Track>(allTracks.size)
        val byMeta = HashMap<String, Track>(allTracks.size)
        for (t in allTracks) {
            val fn = t.fileName.lowercase(Locale.ROOT)
            if (t.folderPath.isNotBlank() && fn.isNotEmpty()) byRel.putIfAbsent("${t.folderPath.lowercase(Locale.ROOT)}/$fn", t)
            if (fn.isNotEmpty()) byFile.putIfAbsent(fn, t)
            norm("${t.artist}::${t.title}").takeIf { it.isNotEmpty() }?.let { byMeta.putIfAbsent(it, t) }
        }
        val imported = ArrayList<CustomPlaylistDef>()
        var matchedTracks = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name", "").trim().take(48)
            if (name.isEmpty()) continue
            val id = o.optString("id", "").ifBlank { "custom_${System.currentTimeMillis()}_$i" }
            val createdAt = o.optLong("createdAt", System.currentTimeMillis())
            val tArr = o.optJSONArray("tracks")
            val refs = ArrayList<CustomTrackRef>()
            val seen = HashSet<String>()
            if (tArr != null) {
                for (j in 0 until tArr.length()) {
                    val to = tArr.optJSONObject(j) ?: continue
                    val fn = to.optString("file", "").trim()
                    val fp = to.optString("folder", "").trim()
                    val art = to.optString("artist", "").trim()
                    val tit = to.optString("title", "").trim()
                    val fnLow = fn.lowercase(Locale.ROOT)
                    val hit = (if (fp.isNotEmpty() && fnLow.isNotEmpty()) byRel["${fp.lowercase(Locale.ROOT)}/$fnLow"] else null)
                        ?: fnLow.takeIf { it.isNotEmpty() }?.let { byFile[it] }
                        ?: norm("$art::$tit").takeIf { it.isNotEmpty() }?.let { byMeta[it] }
                    if (hit != null) {
                        if (seen.add("id:${hit.id}")) {
                            refs.add(CustomTrackRef(hit.id, hit.fileName))
                            matchedTracks++
                        }
                    } else if (fn.isNotEmpty() && seen.add("fn:$fnLow")) {
                        refs.add(CustomTrackRef(0L, fn))
                    }
                }
            }
            imported.add(CustomPlaylistDef(id, name, createdAt, refs))
        }
        synchronized(lock) {
            customDefs = if (replace) imported else {
                val map = LinkedHashMap<String, CustomPlaylistDef>()
                customDefs.forEach { map[it.name.lowercase(Locale.ROOT)] = it }
                imported.forEach { map[it.name.lowercase(Locale.ROOT)] = it }
                map.values.toList()
            }
            saveSeq++
            publishMergedLocked(allTracks)
        }
        flushCustomDefsNow(app)
        return imported.size to matchedTracks
    }

    private fun publishMergedLocked(allTracks: List<Track>) {
        val byId = HashMap<Long, Track>(allTracks.size)
        val byFile = HashMap<String, Track>(allTracks.size)
        for (t in allTracks) {
            byId[t.id] = t
            t.fileName.lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }?.let { byFile.putIfAbsent(it, t) }
        }
        val en = AppStrings.current().isEn
        val customLabel = if (en) "Custom" else "Свой"
        val resolvedCustom = customDefs.map { def ->
            val seen = HashSet<Long>()
            val matched = ArrayList<Track>(def.refs.size)
            for (r in def.refs) {
                val hit = byId[r.id] ?: r.fileName.lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }?.let { byFile[it] }
                if (hit != null && seen.add(hit.id)) matched.add(hit)
            }
            UserPlaylist(def.id, def.name, customLabel, matched, def.refs.size, isCustom = true)
        }
        _playlists.value = resolvedCustom + lastM3uList
    }

    private fun customFile(ctx: Context): File = File(ctx.filesDir, "custom_playlists.json")

    private fun loadCustomDefs(ctx: Context): List<CustomPlaylistDef> = runCatching {
        val f = customFile(ctx)
        if (!f.exists() || f.length() < 2L) return emptyList()
        val arr = JSONArray(f.readText(Charsets.UTF_8))
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val tArr = o.optJSONArray("tracks")
            val refs = if (tArr != null) List(tArr.length()) { j ->
                val to = tArr.getJSONObject(j)
                CustomTrackRef(to.optLong("id", 0L), to.optString("file", ""))
            } else emptyList()
            CustomPlaylistDef(
                id = o.optString("id", "custom_$i"),
                name = o.optString("name", "Playlist").trim().ifEmpty { "Playlist" },
                createdAt = o.optLong("createdAt", 0L),
                refs = refs
            )
        }
    }.getOrDefault(emptyList())

    private fun saveCustomDefs(ctx: Context, list: List<CustomPlaylistDef>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { d ->
                val tArr = JSONArray()
                d.refs.forEach { r -> tArr.put(JSONObject().put("id", r.id).put("file", r.fileName)) }
                arr.put(JSONObject().put("id", d.id).put("name", d.name).put("createdAt", d.createdAt).put("tracks", tArr))
            }
            val target = customFile(ctx)
            val tmp = File(ctx.filesDir, "custom_playlists.json.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
        }
    }

    private fun norm(s: String): String = s.lowercase(Locale.ROOT).replace('ё', 'е').filter { it.isLetterOrDigit() }

    private fun isM3u(name: String): Boolean {
        val l = name.lowercase(Locale.ROOT)
        return l.endsWith(".m3u8") || l.endsWith(".m3u")
    }

    private data class RawPlaylist(val id: String, val name: String, val src: String, val text: String)

    private fun scanAllM3u(ctx: Context, allTracks: List<Track>): List<UserPlaylist> {
        val rawList = ArrayList<RawPlaylist>()
        val seenNames = HashSet<String>()
        val p = prefs

        fun addRaw(id: String, fileName: String, src: String, text: String?) {
            if (text.isNullOrBlank()) return
            val cleanName = fileName.substringBeforeLast('.').trim().ifEmpty { fileName }
            if (seenNames.add(cleanName.lowercase(Locale.ROOT))) {
                rawList.add(RawPlaylist(id, cleanName, src, text))
            }
        }

        p?.getStringSet("tree_uris", emptySet())?.forEach { rawUri ->
            runCatching {
                val treeUri = Uri.parse(rawUri)
                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                scanSafDir(ctx, treeUri, rootDocId, 0) { docId, dispName ->
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    val txt = runCatching { ctx.contentResolver.openInputStream(docUri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } }.getOrNull()
                    addRaw("saf:$docId", dispName, ".m3u8 folder", txt)
                }
            }
        }

        p?.getStringSet("file_uris", emptySet())?.forEach { rawUri ->
            runCatching {
                val uri = Uri.parse(rawUri)
                var dispName = uri.lastPathSegment?.substringAfterLast('/') ?: "Playlist"
                ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() }?.let { dispName = it }
                }
                val txt = ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                addRaw("file:$rawUri", dispName, ".m3u8 file", txt)
            }
        }

        runCatching {
            val cols = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME)
            val sel = "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE '%.m3u8' OR ${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE '%.m3u'"
            ctx.contentResolver.query(MediaStore.Files.getContentUri("external"), cols, sel, null, null)?.use { c ->
                val idI = c.getColumnIndexOrThrow(cols[0]); val nI = c.getColumnIndexOrThrow(cols[1])
                while (c.moveToNext()) {
                    val id = c.getLong(idI); val dn = c.getString(nI) ?: continue
                    if (!isM3u(dn)) continue
                    val u = Uri.withAppendedPath(MediaStore.Files.getContentUri("external"), id.toString())
                    val txt = runCatching { ctx.contentResolver.openInputStream(u)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } }.getOrNull()
                    addRaw("ms:$id", dn, "MediaStore", txt)
                }
            }
        }

        @Suppress("DEPRECATION")
        runCatching {
            val root = Environment.getExternalStorageDirectory()
            val dirs = LinkedHashSet<File>().apply {
                allTracks.mapNotNull { it.folderPath.takeIf { fp -> fp.isNotBlank() } }.forEach { add(File(root, it)) }
                add(File(root, "Music")); add(File(root, "Music/Playlists")); add(File(root, "Music/SpotifyFLAC")); add(File(root, "Playlists"))
            }
            for (d in dirs) {
                d.listFiles { f -> f.isFile && isM3u(f.name) && f.length() in 5..5_000_000 }?.forEach { f ->
                    val txt = runCatching { f.readText(Charsets.UTF_8) }.getOrNull()
                    addRaw("fs:${f.absolutePath}", f.name, d.name, txt)
                }
            }
        }

        if (rawList.isEmpty()) return emptyList()

        val byRel = HashMap<String, Track>(allTracks.size)
        val byFile = HashMap<String, Track>(allTracks.size)
        val byBase = HashMap<String, Track>(allTracks.size)
        val byNormBase = HashMap<String, Track>(allTracks.size)
        val byNormMeta = HashMap<String, Track>(allTracks.size * 2)
        for (t in allTracks) {
            val fn = t.fileName.lowercase(Locale.ROOT)
            val base = t.fileName.substringBeforeLast('.').lowercase(Locale.ROOT)
            if (t.folderPath.isNotBlank()) byRel.putIfAbsent("${t.folderPath.lowercase(Locale.ROOT)}/$fn", t)
            byFile.putIfAbsent(fn, t)
            byBase.putIfAbsent(base, t)
            norm(base).takeIf { it.isNotEmpty() }?.let { byNormBase.putIfAbsent(it, t) }
            norm("${t.artist} ${t.title}").takeIf { it.isNotEmpty() }?.let { byNormMeta.putIfAbsent(it, t) }
            norm("${t.title} ${t.artist}").takeIf { it.isNotEmpty() }?.let { byNormMeta.putIfAbsent(it, t) }
        }

        return rawList.map { rp ->
            val matched = ArrayList<Track>()
            val usedIds = HashSet<Long>()
            var entries = 0
            var pendingExtInf: String? = null
            val lines = rp.text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
            for (rawLine in lines) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                if (line.startsWith("#")) {
                    if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                        val comma = line.indexOf(',')
                        if (comma >= 0 && comma + 1 < line.length) pendingExtInf = line.substring(comma + 1).trim()
                    }
                    continue
                }
                entries++
                val cleanPath = line.removePrefix("file:///").removePrefix("file://").replace('\\', '/')
                val decoded = runCatching { URLDecoder.decode(cleanPath, "UTF-8") }.getOrDefault(cleanPath)
                val fnRaw = cleanPath.substringAfterLast('/').lowercase(Locale.ROOT)
                val fnDec = decoded.substringAfterLast('/').lowercase(Locale.ROOT)
                val baseRaw = fnRaw.substringBeforeLast('.')
                val baseDec = fnDec.substringBeforeLast('.')

                var hit: Track? = byFile[fnRaw] ?: byFile[fnDec] ?: byBase[baseRaw] ?: byBase[baseDec]
                if (hit == null && decoded.contains('/')) {
                    val lowDec = decoded.lowercase(Locale.ROOT)
                    hit = byRel.entries.firstOrNull { lowDec.endsWith(it.key) }?.value
                }
                if (hit == null) hit = byNormBase[norm(baseDec)] ?: byNormBase[norm(baseRaw)]
                if (hit == null && !pendingExtInf.isNullOrBlank()) {
                    hit = byNormMeta[norm(pendingExtInf!!)]
                }
                if (hit == null) hit = byNormMeta[norm(baseDec)]
                pendingExtInf = null

                if (hit != null && usedIds.add(hit.id)) matched.add(hit)
            }
            UserPlaylist(rp.id, rp.name, rp.src, matched, entries, isCustom = false)
        }.sortedWith(compareByDescending<UserPlaylist> {
            val l = it.name.lowercase(Locale.ROOT)
            l.contains("liked") || l.contains("любим") || l.contains("fav")
        }.thenBy { it.name.lowercase(Locale.ROOT) })
    }

    private fun scanSafDir(ctx: Context, treeUri: Uri, parentDocId: String, depth: Int, onFile: (String, String) -> Unit) {
        if (depth > 2) return
        val childUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        runCatching {
            ctx.contentResolver.query(childUri, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        scanSafDir(ctx, treeUri, id, depth + 1, onFile)
                    } else if (isM3u(name)) {
                        onFile(id, name)
                    }
                }
            }
        }
    }
}
