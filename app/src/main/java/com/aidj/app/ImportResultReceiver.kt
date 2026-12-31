package com.aidj.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

class ImportResultReceiver : BroadcastReceiver() {
    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ResonaPluginContract.ACTION_IMPORT_RESULT) return
        val plName = intent.getStringExtra("playlistName")?.trim()?.take(48).orEmpty()
        val filesJson = intent.getStringExtra("filesJson").orEmpty()
        val refsJson = intent.getStringExtra("tracksJson").orEmpty()
        if (plName.isEmpty() && filesJson.isEmpty()) return

        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                val paths = parseStringArray(filesJson)
                if (paths.isNotEmpty()) {
                    awaitMediaScan(app, paths)
                }
                val scanned = runCatching { TrackRepository.scanTracks(app) }
                    .getOrElse { DjEngine.state.value.allTracks }
                if (plName.isNotEmpty() && scanned.isNotEmpty()) {
                    val matched = matchImportedTracks(scanned, paths, refsJson)
                    if (matched.isNotEmpty()) {
                        val existing = PlaylistStore.playlists.value.firstOrNull {
                            it.isCustom && it.name.equals(plName, ignoreCase = true)
                        }
                        val addedCount = if (existing != null) {
                            PlaylistStore.addTracksToCustomPlaylist(app, existing.id, matched, scanned)
                        } else {
                            PlaylistStore.createCustomPlaylist(app, plName, matched, scanned)?.tracks?.size ?: 0
                        }
                        withContext(Dispatchers.Main) {
                            DjEngine.loadLibrary(app, resetQueue = false)
                            val en = AppStrings.current().isEn
                            val msg = if (existing != null) {
                                if (en) "Updated «$plName» (+$addedCount)" else "Обновлён «$plName» (+$addedCount)"
                            } else {
                                if (en) "Playlist «$plName» created (${matched.size})" else "Создан плейлист «$plName» (${matched.size})"
                            }
                            AppToast.show(msg)
                        }
                    } else if (paths.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            DjEngine.loadLibrary(app, resetQueue = false)
                        }
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    private fun parseStringArray(raw: String): List<String> = runCatching {
        if (raw.length < 3) return emptyList()
        val arr = JSONArray(raw)
        List(arr.length()) { arr.optString(it).trim() }.filter { it.isNotEmpty() }
    }.getOrDefault(emptyList())

    private fun matchImportedTracks(
        allTracks: List<Track>,
        paths: List<String>,
        refsJson: String
    ): List<Track> {
        val byFile = HashMap<String, Track>(allTracks.size)
        val byMeta = HashMap<String, Track>(allTracks.size)
        for (t in allTracks) {
            if (t.isRadio || t.isRemoteJam) continue
            val fn = t.fileName.trim().lowercase(Locale.ROOT)
            if (fn.isNotEmpty()) byFile.putIfAbsent(fn, t)
            val mk = RadioStore.normKey(t.artist, t.title)
            if (mk.isNotEmpty()) byMeta.putIfAbsent(mk, t)
        }
        val out = ArrayList<Track>()
        val seenIds = HashSet<Long>()
        fun push(tr: Track?) {
            if (tr != null && seenIds.add(tr.id)) out.add(tr)
        }

        // Preserve exact playlist order from refsJson when provided
        if (refsJson.length > 2) {
            runCatching {
                val arr = JSONArray(refsJson)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val fn = o.optString("fn", "").trim().lowercase(Locale.ROOT)
                    val a = o.optString("a", o.optString("artist", ""))
                    val t = o.optString("t", o.optString("title", ""))
                    val hit = (fn.takeIf { it.isNotEmpty() }?.let { byFile[it] })
                        ?: byMeta[RadioStore.normKey(a, t)]
                    push(hit)
                }
            }
        }
        // Include any newly saved file path not already matched by refsJson
        for (path in paths) {
            val fn = path.substringAfterLast('/').trim().lowercase(Locale.ROOT)
            push(byFile[fn])
        }
        return out
    }

    private suspend fun awaitMediaScan(app: Context, paths: List<String>) {
        withTimeoutOrNull(4_500L) {
            suspendCancellableCoroutine<Unit> { cont ->
                val left = AtomicInteger(paths.size)
                MediaScannerConnection.scanFile(app, paths.toTypedArray(), null) { _, _ ->
                    if (left.decrementAndGet() <= 0 && cont.isActive) cont.resume(Unit)
                }
            }
        }
    }
}
