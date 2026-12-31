package com.aidj.app

import android.content.Context
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.ln
import kotlin.math.sqrt

object TasteGraph {
    private const val MANUAL_FILE = "taste_graph_manual.json"
    private const val MAX_MANUAL_TRACK_EDGES = 600
    private const val MAX_MANUAL_ARTIST_EDGES = 400
    private const val SESSION_GAP_MS = 25L * 60_000L

    private data class ManualEdge(val weight: Float, val lastMs: Long)

    internal class GraphSnapshot(
        val eventsSig: Long,
        val playlistsSig: Int,
        val manualRev: Int,
        val builtAtMs: Long,
        val trackNeighbors: Map<Long, Map<Long, Float>>,
        val artistNeighbors: Map<String, Map<String, Float>>,
        val trackToPlaylists: Map<Long, List<Int>>,
        val artistToPlaylists: Map<String, Map<Int, Int>>,
        val playlistWeights: FloatArray
    )

    class QueryContext internal constructor(
        internal val snap: GraphSnapshot,
        internal val curTrackId: Long,
        internal val curArtist: String,
        internal val directTracks: Map<Long, Float>,
        internal val secondHopTracks: Map<Long, Float>,
        internal val directArtists: Map<String, Float>,
        internal val secondHopArtists: Map<String, Float>,
        internal val queryPlaylists: Map<Int, Float>,
        internal val focusedFolder: String,
        internal val folderBonus: Float
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val manualLock = Any()
    private val buildLock = Any()
    private val fileLock = Any()
    private val loadedDeferred = CompletableDeferred<Unit>()

    private var appCtx: Context? = null
    private var saveJob: Job? = null
    private val manualTrackEdges = HashMap<Pair<Long, Long>, ManualEdge>()
    private val manualArtistEdges = HashMap<Pair<String, String>, ManualEdge>()
    @Volatile private var manualRev = 0
    @Volatile private var cachedSnap: GraphSnapshot? = null

    fun init(ctx: Context) {
        if (appCtx != null) return
        val app = ctx.applicationContext
        appCtx = app
        scope.launch {
            try {
                loadManualFile(app)
            } finally {
                loadedDeferred.complete(Unit)
            }
        }
    }

    private fun primaryArtistLow(artist: String): String =
        splitTrackArtists(artist).firstOrNull()?.trim()?.lowercase(Locale.ROOT)
            ?.takeUnless { it.isEmpty() || it == "unknown" }.orEmpty()

    fun recordManualTransition(from: Track, to: Track, weight: Float = 1.4f) {
        if (from.id == to.id || from.isRadio || to.isRadio || from.isRemoteJam || to.isRemoteJam) return
        val now = System.currentTimeMillis()
        val aFrom = primaryArtistLow(from.artist)
        val aTo = primaryArtistLow(to.artist)

        synchronized(manualLock) {
            bumpTrackEdgeLocked(from.id, to.id, weight, now)
            bumpTrackEdgeLocked(to.id, from.id, weight * 0.45f, now)
            if (aFrom.isNotEmpty() && aTo.isNotEmpty() && aFrom != aTo) {
                bumpArtistEdgeLocked(aFrom, aTo, weight * 0.85f, now)
                bumpArtistEdgeLocked(aTo, aFrom, weight * 0.45f, now)
            }
            trimManualLocked()
            manualRev++
        }
        scheduleSave()
    }

    private fun bumpTrackEdgeLocked(a: Long, b: Long, addW: Float, now: Long) {
        val k = a to b
        val prev = manualTrackEdges[k]
        val decayed = if (prev != null) {
            val ageDays = ((now - prev.lastMs).coerceAtLeast(0L) / 86_400_000f)
            prev.weight / (1f + ageDays / 45f)
        } else 0f
        manualTrackEdges[k] = ManualEdge((decayed + addW).coerceAtMost(12f), now)
    }

    private fun bumpArtistEdgeLocked(a: String, b: String, addW: Float, now: Long) {
        val k = a to b
        val prev = manualArtistEdges[k]
        val decayed = if (prev != null) {
            val ageDays = ((now - prev.lastMs).coerceAtLeast(0L) / 86_400_000f)
            prev.weight / (1f + ageDays / 45f)
        } else 0f
        manualArtistEdges[k] = ManualEdge((decayed + addW).coerceAtMost(14f), now)
    }

    private fun trimManualLocked() {
        if (manualTrackEdges.size > MAX_MANUAL_TRACK_EDGES + 60) {
            val keep = manualTrackEdges.entries.sortedByDescending { it.value.weight * 1000L + (it.value.lastMs / 86_400_000L) }
                .take(MAX_MANUAL_TRACK_EDGES)
            manualTrackEdges.clear()
            keep.forEach { manualTrackEdges[it.key] = it.value }
        }
        if (manualArtistEdges.size > MAX_MANUAL_ARTIST_EDGES + 50) {
            val keep = manualArtistEdges.entries.sortedByDescending { it.value.weight * 1000L + (it.value.lastMs / 86_400_000L) }
                .take(MAX_MANUAL_ARTIST_EDGES)
            manualArtistEdges.clear()
            keep.forEach { manualArtistEdges[it.key] = it.value }
        }
    }

    private fun ensureFresh(): GraphSnapshot {
        val now = System.currentTimeMillis()
        val evList = LocalStatsStore.events.value
        val plList = PlaylistStore.playlists.value
        val evSig = (evList.size.toLong() shl 32) xor (evList.firstOrNull()?.tsMs ?: 0L)
        var plSig = 17
        for (pl in plList) {
            plSig = plSig * 31 + pl.id.hashCode()
            plSig = plSig * 31 + pl.tracks.size
        }
        val mRev = manualRev

        val cur = cachedSnap
        if (cur != null && cur.eventsSig == evSig && cur.playlistsSig == plSig && cur.manualRev == mRev && (now - cur.builtAtMs) < 300_000L) {
            return cur
        }
        synchronized(buildLock) {
            val cur2 = cachedSnap
            if (cur2 != null && cur2.eventsSig == evSig && cur2.playlistsSig == plSig && cur2.manualRev == mRev && (now - cur2.builtAtMs) < 300_000L) {
                return cur2
            }
            val built = buildSnapshot(evList, plList, evSig, plSig, mRev, now)
            cachedSnap = built
            return built
        }
    }

    private fun buildSnapshot(
        evList: List<ListenEvent>,
        plList: List<UserPlaylist>,
        evSig: Long,
        plSig: Int,
        mRev: Int,
        now: Long
    ): GraphSnapshot {
        val tAdj = HashMap<Long, HashMap<Long, Float>>(256)
        val aAdj = HashMap<String, HashMap<String, Float>>(128)

        fun addT(src: Long, dst: Long, w: Float) {
            if (src == dst || src == 0L || dst == 0L || w <= 0.01f) return
            val m = tAdj.getOrPut(src) { HashMap() }
            m[dst] = (m[dst] ?: 0f) + w
        }

        fun addA(src: String, dst: String, w: Float) {
            if (src.isEmpty() || dst.isEmpty() || src == dst || w <= 0.01f) return
            val m = aAdj.getOrPut(src) { HashMap() }
            m[dst] = (m[dst] ?: 0f) + w
        }

        // 1. Co-session graph from local listening history (evList is newest-first)
        val limit = minOf(evList.size, 2500)
        val validEvs = ArrayList<Triple<ListenEvent, String, Float>>(minOf(limit, 1024))
        for (i in 0 until limit) {
            val ev = evList[i]
            if (ev.listenedMs < 20_000L) continue
            val ageDays = ((now - ev.tsMs).coerceAtLeast(0L) / 86_400_000f)
            val recW = 1f / (1f + ageDays / 45f)
            val durBoost = (ev.listenedMs / 150_000f).coerceIn(0.6f, 1.35f)
            validEvs.add(Triple(ev, primaryArtistLow(ev.artist), recW * durBoost))
        }

        for (i in validEvs.indices) {
            val (newer, artNew, wNew) = validEvs[i]
            val maxJ = minOf(validEvs.lastIndex, i + 3)
            for (j in (i + 1)..maxJ) {
                val (older, artOld, wOld) = validEvs[j]
                val dt = newer.tsMs - older.tsMs
                if (dt < 0L || dt > SESSION_GAP_MS) break
                val distMul = when (j - i) {
                    1 -> 1.0f
                    2 -> 0.55f
                    else -> 0.28f
                }
                val timeMul = 1f - (dt.toFloat() / SESSION_GAP_MS.toFloat()) * 0.45f
                val baseW = minOf(wNew, wOld) * distMul * timeMul
                // Chronologically: older -> newer gets slight forward bias
                addT(older.trackId, newer.trackId, baseW * 1.15f)
                addT(newer.trackId, older.trackId, baseW * 0.85f)
                if (artOld.isNotEmpty() && artNew.isNotEmpty() && artOld != artNew) {
                    addA(artOld, artNew, baseW * 0.75f)
                    addA(artNew, artOld, baseW * 0.58f)
                }
            }
        }

        // 2. Persistent manual transitions (direct user choices & Play Next)
        val (mTracksSnap, mArtistsSnap) = synchronized(manualLock) {
            manualTrackEdges.entries.map { it.key to it.value } to manualArtistEdges.entries.map { it.key to it.value }
        }
        for ((pair, edge) in mTracksSnap) {
            val ageDays = ((now - edge.lastMs).coerceAtLeast(0L) / 86_400_000f)
            val w = (edge.weight / (1f + ageDays / 60f)) * 1.65f
            addT(pair.first, pair.second, w)
        }
        for ((pair, edge) in mArtistsSnap) {
            val ageDays = ((now - edge.lastMs).coerceAtLeast(0L) / 86_400_000f)
            val w = (edge.weight / (1f + ageDays / 60f)) * 1.15f
            addA(pair.first, pair.second, w)
        }

        // Prune to top neighbors per node for compact memory & fast 2-hop lookup
        val prunedT = HashMap<Long, Map<Long, Float>>(tAdj.size)
        for ((k, m) in tAdj) {
            prunedT[k] = if (m.size <= 24) m else m.entries.sortedByDescending { it.value }.take(24).associate { it.key to it.value }
        }
        val prunedA = HashMap<String, Map<String, Float>>(aAdj.size)
        for ((k, m) in aAdj) {
            prunedA[k] = if (m.size <= 24) m else m.entries.sortedByDescending { it.value }.take(24).associate { it.key to it.value }
        }

        // 3. Inverted playlist index (O(N), skips giant catch-all "Liked" dumps)
        val trackToPl = HashMap<Long, MutableList<Int>>()
        val artToPl = HashMap<String, HashMap<Int, Int>>()
        val plWeightsList = ArrayList<Float>()
        for (pl in plList) {
            val sz = pl.tracks.size
            if (sz !in 2..250) continue
            val lowName = pl.name.lowercase(Locale.ROOT)
            val looksCatchAll = (lowName.contains("liked") || lowName.contains("любим") || lowName.contains("избран") || lowName.contains("fav")) && sz > 100
            if (looksCatchAll) continue
            val idx = plWeightsList.size
            val customMul = if (pl.isCustom) 1.25f else 1.0f
            val w = ((4.6f / sqrt(sz.toFloat())) * customMul).coerceIn(0.28f, 2.4f)
            plWeightsList.add(w)
            for (tr in pl.tracks) {
                trackToPl.getOrPut(tr.id) { ArrayList(2) }.add(idx)
                val a = primaryArtistLow(tr.artist)
                if (a.isNotEmpty()) {
                    val am = artToPl.getOrPut(a) { HashMap(2) }
                    am[idx] = (am[idx] ?: 0) + 1
                }
            }
        }

        return GraphSnapshot(
            eventsSig = evSig,
            playlistsSig = plSig,
            manualRev = mRev,
            builtAtMs = now,
            trackNeighbors = prunedT,
            artistNeighbors = prunedA,
            trackToPlaylists = trackToPl,
            artistToPlaylists = artToPl,
            playlistWeights = plWeightsList.toFloatArray()
        )
    }

    fun prepareQuery(current: Track, anchorList: List<Track>, pool: List<Track>): QueryContext {
        val snap = ensureFresh()
        val curArt = primaryArtistLow(current.artist)

        val directT = HashMap<Long, Float>()
        val directA = HashMap<String, Float>()
        val queryPls = HashMap<Int, Float>()

        fun absorbTrack(tr: Track, mult: Float) {
            snap.trackNeighbors[tr.id]?.forEach { (dst, w) ->
                if (dst != current.id) directT[dst] = (directT[dst] ?: 0f) + w * mult
            }
            val a = primaryArtistLow(tr.artist)
            if (a.isNotEmpty()) {
                snap.artistNeighbors[a]?.forEach { (dstA, w) ->
                    if (dstA != curArt) directA[dstA] = (directA[dstA] ?: 0f) + w * mult
                }
            }
            snap.trackToPlaylists[tr.id]?.forEach { plIdx ->
                val pw = snap.playlistWeights[plIdx] * mult
                queryPls[plIdx] = maxOf(queryPls[plIdx] ?: 0f, pw)
            }
        }

        absorbTrack(current, 1.0f)
        val anchorCount = anchorList.size
        for (i in anchorList.indices) {
            val tr = anchorList[i]
            if (tr.id == current.id) continue
            val recMul = 0.25f + 0.25f * ((i + 1f) / anchorCount.coerceAtLeast(1))
            absorbTrack(tr, recMul)
        }

        // 2-hop ("friend of a friend") expansion from top 6 direct neighbors
        val secondT = HashMap<Long, Float>()
        val topDirectT = directT.entries.sortedByDescending { it.value }.take(6)
        for ((midId, w1) in topDirectT) {
            val n1 = ln(1.0 + w1).toFloat().coerceAtMost(2.5f)
            snap.trackNeighbors[midId]?.entries?.sortedByDescending { it.value }?.take(6)?.forEach { (dst, w2) ->
                if (dst != current.id && dst !in directT) {
                    val contrib = n1 * ln(1.0 + w2).toFloat().coerceAtMost(2.5f) * 0.42f
                    secondT[dst] = (secondT[dst] ?: 0f) + contrib
                }
            }
        }

        val secondA = HashMap<String, Float>()
        val topDirectA = directA.entries.sortedByDescending { it.value }.take(6)
        for ((midArt, w1) in topDirectA) {
            val n1 = ln(1.0 + w1).toFloat().coerceAtMost(2.5f)
            snap.artistNeighbors[midArt]?.entries?.sortedByDescending { it.value }?.take(6)?.forEach { (dstA, w2) ->
                if (dstA != curArt && dstA !in directA) {
                    val contrib = n1 * ln(1.0 + w2).toFloat().coerceAtMost(2.5f) * 0.40f
                    secondA[dstA] = (secondA[dstA] ?: 0f) + contrib
                }
            }
        }

        // Soft focused-folder affinity (ignores root/giant dump folders)
        var fFolder = ""
        var fBonus = 0f
        val curFp = current.folderPath.trim()
        if (curFp.isNotEmpty() && pool.size >= 12) {
            var fCnt = 0
            for (tr in pool) if (tr.folderPath == curFp) fCnt++
            if (fCnt in 3..85 && fCnt < (pool.size * 0.35f).toInt()) {
                fFolder = curFp
                fBonus = (4.5f * (1f - fCnt / 110f).coerceIn(0.30f, 1f))
            }
        }

        return QueryContext(
            snap = snap,
            curTrackId = current.id,
            curArtist = curArt,
            directTracks = directT,
            secondHopTracks = secondT,
            directArtists = directA,
            secondHopArtists = secondA,
            queryPlaylists = queryPls,
            focusedFolder = fFolder,
            folderBonus = fBonus
        )
    }

    fun scoreCandidate(q: QueryContext, cand: Track, allowDrift: Boolean): Float {
        var score = 0f
        val candArt = primaryArtistLow(cand.artist)

        // 1. Direct track link (manual transitions & co-sessions)
        val dt = q.directTracks[cand.id] ?: 0f
        if (dt > 0f) {
            val s = (ln(1.0 + dt * 1.4).toFloat() * 7.5f).coerceAtMost(16f)
            score += if (allowDrift) s * 0.72f else s
        }

        // 2. Direct artist link
        if (candArt.isNotEmpty()) {
            val da = q.directArtists[candArt] ?: 0f
            if (da > 0f) {
                score += (ln(1.0 + da * 1.2).toFloat() * 5.2f).coerceAtMost(11f)
            }
        }

        // 3. 2-hop ("friend of a friend") bridge — especially great on drift slots
        val s2t = q.secondHopTracks[cand.id] ?: 0f
        val s2a = if (candArt.isNotEmpty()) (q.secondHopArtists[candArt] ?: 0f) else 0f
        val hop2 = (ln(1.0 + s2t * 1.5).toFloat() * 4.5f).coerceAtMost(7f) +
            (ln(1.0 + s2a * 1.3).toFloat() * 3.5f).coerceAtMost(5.5f)
        if (hop2 > 0f) {
            score += if (allowDrift) (hop2 * 1.35f).coerceAtMost(11f) else hop2.coerceAtMost(8.5f)
        }

        // 4. Shared user playlists (track-level + soft artist-level)
        if (q.queryPlaylists.isNotEmpty()) {
            var plScore = 0f
            q.snap.trackToPlaylists[cand.id]?.forEach { plIdx ->
                q.queryPlaylists[plIdx]?.let { pw -> plScore += pw * 5.5f }
            }
            if (plScore == 0f && candArt.isNotEmpty()) {
                q.snap.artistToPlaylists[candArt]?.forEach { (plIdx, cnt) ->
                    q.queryPlaylists[plIdx]?.let { pw ->
                        plScore += pw * (1.8f + minOf(cnt, 3) * 0.45f)
                    }
                }
            }
            score += plScore.coerceAtMost(12f)
        }

        // 5. Focused folder affinity
        if (q.focusedFolder.isNotEmpty() && cand.folderPath == q.focusedFolder) {
            score += q.folderBonus
        }

        return score.coerceIn(0f, 24f)
    }

    fun flushNow() {
        val app = appCtx ?: return
        synchronized(manualLock) {
            val pending = saveJob?.isActive == true
            saveJob?.cancel(); saveJob = null
            if (!pending) return
        }
        scope.launch {
            loadedDeferred.await()
            writeManualFileNow(app)
        }
    }

    private fun scheduleSave() {
        val app = appCtx ?: return
        synchronized(manualLock) {
            saveJob?.cancel()
            saveJob = scope.launch {
                loadedDeferred.await()
                delay(1500L)
                writeManualFileNow(app)
            }
        }
    }

    private fun writeManualFileNow(app: Context) {
        val (tList, aList) = synchronized(manualLock) {
            manualTrackEdges.entries.map { Triple(it.key.first, it.key.second, it.value) } to
                manualArtistEdges.entries.map { Triple(it.key.first, it.key.second, it.value) }
        }
        synchronized(fileLock) {
            runCatching {
                val tArr = JSONArray()
                tList.forEach { (a, b, e) ->
                    tArr.put(JSONObject().put("a", a).put("b", b).put("w", e.weight.toDouble()).put("t", e.lastMs))
                }
                val aArr = JSONArray()
                aList.forEach { (a, b, e) ->
                    aArr.put(JSONObject().put("a", a).put("b", b).put("w", e.weight.toDouble()).put("t", e.lastMs))
                }
                val root = JSONObject().put("t", tArr).put("a", aArr)
                val f = File(app.filesDir, MANUAL_FILE)
                val tmp = File(app.filesDir, "$MANUAL_FILE.tmp")
                tmp.writeText(root.toString(), Charsets.UTF_8)
                if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
            }
        }
    }

    fun reloadFromDisk(ctx: Context, clearFirst: Boolean = false) {
        val app = ctx.applicationContext
        appCtx = app
        if (clearFirst) {
            synchronized(manualLock) {
                manualArtistEdges.clear()
                manualTrackEdges.clear()
            }
        }
        loadManualFile(app)
        cachedSnap = null
    }

    private fun loadManualFile(app: Context) {
        runCatching {
            val f = File(app.filesDir, MANUAL_FILE)
            if (!f.exists() || f.length() < 4L) return
            val root = JSONObject(f.readText(Charsets.UTF_8))
            val tArr = root.optJSONArray("t")
            val aArr = root.optJSONArray("a")
            synchronized(manualLock) {
                if (tArr != null) {
                    for (i in 0 until tArr.length()) {
                        val o = tArr.optJSONObject(i) ?: continue
                        val a = o.optLong("a", 0L); val b = o.optLong("b", 0L)
                        val w = o.optDouble("w", 0.0).toFloat(); val ts = o.optLong("t", 0L)
                        if (a != 0L && b != 0L && w > 0.05f) {
                            manualTrackEdges.putIfAbsent(a to b, ManualEdge(w, ts))
                        }
                    }
                }
                if (aArr != null) {
                    for (i in 0 until aArr.length()) {
                        val o = aArr.optJSONObject(i) ?: continue
                        val a = o.optString("a", "").trim(); val b = o.optString("b", "").trim()
                        val w = o.optDouble("w", 0.0).toFloat(); val ts = o.optLong("t", 0L)
                        if (a.isNotEmpty() && b.isNotEmpty() && w > 0.05f) {
                            manualArtistEdges.putIfAbsent(a to b, ManualEdge(w, ts))
                        }
                    }
                }
                manualRev++
            }
        }
    }
}
