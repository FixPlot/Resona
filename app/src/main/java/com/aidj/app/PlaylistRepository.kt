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
import java.io.File
import java.net.URLDecoder
import java.util.Locale

@Immutable
data class UserPlaylist(
    val id: String,
    val name: String,
    val sourceLabel: String,
    val tracks: List<Track>,
    val totalEntries: Int
)

object PlaylistStore {
    private val _playlists = MutableStateFlow<List<UserPlaylist>>(emptyList())
    val playlists = _playlists.asStateFlow()
    private val _customCount = MutableStateFlow(0)
    val customCount = _customCount.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var prefs: SharedPreferences? = null
    private var scanJob: Job? = null

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("ai_dj_playlists", Context.MODE_PRIVATE)
        prefs = p
        updateCustomCount(p)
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

    fun refresh(ctx: Context, allTracks: List<Track>) {
        init(ctx)
        val app = ctx.applicationContext
        val snap = allTracks.toList()
        scanJob?.cancel()
        scanJob = scope.launch {
            _playlists.value = scanAll(app, snap)
        }
    }

    private fun norm(s: String): String = s.lowercase(Locale.ROOT).replace('ё', 'е').filter { it.isLetterOrDigit() }

    private fun isM3u(name: String): Boolean {
        val l = name.lowercase(Locale.ROOT)
        return l.endsWith(".m3u8") || l.endsWith(".m3u")
    }

    private data class RawPlaylist(val id: String, val name: String, val src: String, val text: String)

    private fun scanAll(ctx: Context, allTracks: List<Track>): List<UserPlaylist> {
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

        // 1. User-selected SAF folders (OpenDocumentTree)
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

        // 2. User-selected single .m3u8 files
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

        // 3. Auto-discover via MediaStore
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

        // 4. Auto-discover via direct File scan in music folders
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

        // Fast indexes over library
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
            UserPlaylist(rp.id, rp.name, rp.src, matched, entries)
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
