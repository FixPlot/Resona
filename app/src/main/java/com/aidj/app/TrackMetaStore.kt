package com.aidj.app

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@Immutable
data class TrackMetaOverride(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val genre: String? = null,
    val year: String? = null,
    val trackNumber: String? = null,
    val discNumber: String? = null,
    val composer: String? = null,
    val comment: String? = null,
    val coverRemoved: Boolean = false
)

object TrackMetaStore {
    private val map = ConcurrentHashMap<Long, TrackMetaOverride>()
    private val removedBeforeLoad = ConcurrentHashMap.newKeySet<Long>()
    private val _artworkRevision = MutableStateFlow(0)
    val artworkRevision = _artworkRevision.asStateFlow()
    private val ioLock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var loaded = false
    @Volatile private var appCtx: Context? = null

    fun init(ctx: Context) {
        if (appCtx != null) return
        val app = ctx.applicationContext
        appCtx = app
        ioScope.launch { ensureLoaded(app) }
    }

    fun ensureLoaded(ctx: Context) {
        if (loaded) return
        synchronized(ioLock) {
            if (loaded) return
            loadFromDisk(ctx.applicationContext)
            loaded = true
        }
    }

    private fun saveToDiskAsync(ctx: Context) {
        val app = ctx.applicationContext
        ioScope.launch {
            ensureLoaded(app)
            saveToDisk(app)
        }
    }

    fun getOverride(trackId: Long): TrackMetaOverride? = map[trackId]

    fun applyOverride(t: Track): Track {
        val ov = map[t.id] ?: return t
        return t.copy(
            title = ov.title?.takeIf { it.isNotBlank() } ?: t.title,
            artist = ov.artist?.takeIf { it.isNotBlank() } ?: t.artist,
            album = ov.album ?: t.album,
            genre = ov.genre ?: t.genre
        )
    }

    fun coversDir(ctx: Context): File = File(ctx.applicationContext.filesDir, "custom_covers").apply { mkdirs() }
    fun customCoverFile(ctx: Context, trackId: Long): File = File(coversDir(ctx), "$trackId.jpg")
    fun hasCustomCover(ctx: Context, trackId: Long): Boolean {
        val f = customCoverFile(ctx, trackId)
        return f.exists() && f.length() > 128L
    }
    fun isCoverRemoved(trackId: Long): Boolean = map[trackId]?.coverRemoved == true

    fun saveOverride(ctx: Context, trackId: Long, ov: TrackMetaOverride) {
        val app = ctx.applicationContext
        appCtx = app
        removedBeforeLoad.remove(trackId)
        map[trackId] = ov
        saveToDiskAsync(app)
    }

    fun saveCustomCover(ctx: Context, trackId: Long, jpegBytes: ByteArray) {
        val app = ctx.applicationContext
        appCtx = app
        synchronized(ioLock) {
            runCatching {
                val f = customCoverFile(app, trackId)
                val tmp = File(f.parentFile, "${f.name}.tmp")
                tmp.writeBytes(jpegBytes)
                if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
            }
        }
        val prev = map[trackId]
        if (prev != null && prev.coverRemoved) {
            map[trackId] = prev.copy(coverRemoved = false)
            saveToDiskAsync(app)
        }
        ArtworkLoader.invalidate(trackId)
        bumpArtworkRevision()
    }

    fun setCoverRemoved(ctx: Context, trackId: Long, removed: Boolean) {
        val app = ctx.applicationContext
        appCtx = app
        if (removed) runCatching { customCoverFile(app, trackId).delete() }
        val prev = map[trackId] ?: TrackMetaOverride()
        map[trackId] = prev.copy(coverRemoved = removed)
        saveToDiskAsync(app)
        ArtworkLoader.invalidate(trackId)
        bumpArtworkRevision()
    }

    fun clearCustomCover(ctx: Context, trackId: Long) {
        val app = ctx.applicationContext
        appCtx = app
        runCatching { customCoverFile(app, trackId).delete() }
        val prev = map[trackId]
        if (prev != null && prev.coverRemoved) {
            map[trackId] = prev.copy(coverRemoved = false)
            saveToDiskAsync(app)
        }
        ArtworkLoader.invalidate(trackId)
        bumpArtworkRevision()
    }

    fun removeTrack(ctx: Context, trackId: Long) {
        val app = ctx.applicationContext
        removedBeforeLoad.add(trackId)
        map.remove(trackId)
        ioScope.launch {
            ensureLoaded(app)
            synchronized(ioLock) { runCatching { customCoverFile(app, trackId).delete() } }
            saveToDisk(app)
        }
        ArtworkLoader.invalidate(trackId)
    }

    fun bumpArtworkRevision() {
        _artworkRevision.value += 1
    }

    private fun storeFile(ctx: Context): File = File(ctx.filesDir, "track_overrides.json")

    private fun loadFromDisk(ctx: Context) {
        runCatching {
            val f = storeFile(ctx)
            if (!f.exists() || f.length() < 2L) return
            val root = JSONObject(f.readText(Charsets.UTF_8))
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val id = k.toLongOrNull() ?: continue
                val o = root.optJSONObject(k) ?: continue
                if (id !in removedBeforeLoad) map.putIfAbsent(id, fromJsonObj(o))
            }
        }
    }

    private fun saveToDisk(ctx: Context) {
        synchronized(ioLock) {
            runCatching {
                val root = JSONObject()
                map.forEach { (id, ov) -> root.put(id.toString(), toJsonObj(ov)) }
                val f = storeFile(ctx)
                val tmp = File(f.parentFile, "${f.name}.tmp")
                tmp.writeText(root.toString(), Charsets.UTF_8)
                if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
            }
        }
    }

    private fun toJsonObj(ov: TrackMetaOverride): JSONObject = JSONObject().apply {
        ov.title?.let { put("t", it) }
        ov.artist?.let { put("a", it) }
        ov.album?.let { put("al", it) }
        ov.albumArtist?.let { put("aa", it) }
        ov.genre?.let { put("g", it) }
        ov.year?.let { put("y", it) }
        ov.trackNumber?.let { put("tn", it) }
        ov.discNumber?.let { put("dn", it) }
        ov.composer?.let { put("cp", it) }
        ov.comment?.let { put("cm", it) }
        if (ov.coverRemoved) put("cr", true)
    }

    private fun fromJsonObj(o: JSONObject): TrackMetaOverride = TrackMetaOverride(
        title = if (o.has("t")) o.optString("t") else null,
        artist = if (o.has("a")) o.optString("a") else null,
        album = if (o.has("al")) o.optString("al") else null,
        albumArtist = if (o.has("aa")) o.optString("aa") else null,
        genre = if (o.has("g")) o.optString("g") else null,
        year = if (o.has("y")) o.optString("y") else null,
        trackNumber = if (o.has("tn")) o.optString("tn") else null,
        discNumber = if (o.has("dn")) o.optString("dn") else null,
        composer = if (o.has("cp")) o.optString("cp") else null,
        comment = if (o.has("cm")) o.optString("cm") else null,
        coverRemoved = o.optBoolean("cr", false)
    )

    fun exportBackupJson(): JSONObject = JSONObject().apply {
        map.forEach { (id, ov) -> put(id.toString(), toJsonObj(ov)) }
    }

    fun exportPortableBackupJson(allTracks: List<Track>): org.json.JSONArray {
        appCtx?.let { ensureLoaded(it) }
        val byId = allTracks.associateBy { it.id }
        return org.json.JSONArray().apply {
            map.forEach { (id, ov) ->
                val item = JSONObject().put("id", id).put("ov", toJsonObj(ov))
                byId[id]?.let { tr -> item.put("file", tr.fileName).put("folder", tr.folderPath).put("artist", tr.artist).put("title", tr.title) }
                put(item)
            }
        }
    }

    fun importPortableBackupJson(ctx: Context, arr: org.json.JSONArray, replace: Boolean, resolveTrackId: (JSONObject) -> Long?): Int {
        val app = ctx.applicationContext; appCtx = app
        ensureLoaded(app)
        if (replace) map.clear()
        var matched = 0
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val ovObj = item.optJSONObject("ov") ?: continue
            val targetId = resolveTrackId(item) ?: item.optLong("id", 0L).takeIf { it > 0L } ?: continue
            map[targetId] = fromJsonObj(ovObj); matched++
        }
        saveToDisk(app); bumpArtworkRevision(); return matched
    }

    fun importBackupJson(ctx: Context, obj: JSONObject, replace: Boolean) {
        val app = ctx.applicationContext
        appCtx = app
        ensureLoaded(app)
        if (replace) map.clear()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val id = k.toLongOrNull() ?: continue
            obj.optJSONObject(k)?.let { map[id] = fromJsonObj(it) }
        }
        saveToDisk(app)
        bumpArtworkRevision()
    }
}
