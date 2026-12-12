package com.aidj.app

import android.net.Uri
import androidx.compose.runtime.Immutable
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs

enum class JamRole { NONE, HOST, GUEST }
enum class JamMemberRank { HOST, CO_DJ, LISTENER }

@Immutable
data class JamPeer(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val pin: String,
    val rank: JamMemberRank = JamMemberRank.CO_DJ,
    val trackCount: Int = 0,
    val lastSeenMs: Long = 0L
) {
    fun toPublicJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("rank", rank.name)
        .put("tracks", trackCount)
}

@Immutable
data class DiscoveredJam(
    val name: String,
    val host: String,
    val port: Int,
    val memberCount: Int,
    val pinRequired: Boolean
) {
    val address: String get() = "$host:$port"
}

@Immutable
data class JamTrackDto(
    val ownerId: String,
    val ownerName: String,
    val ownerHost: String,
    val ownerPort: Int,
    val ownerPin: String,
    val ownerTrackId: Long,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val fileName: String = "",
    val bpm: Float = 0f,
    val key: String = "",
    val energy: Float = 0.5f,
    val lufs: Float = -14f,
    val cueInMs: Long = 0L,
    val cueOutMs: Long = 0L,
    val waveform: String = "",
    val beatMs: Long = -1L,
    val introBass: Float = 0.5f,
    val outroBass: Float = 0.5f,
    val peak: Float = 0f,
    val midOutMs: Long = 0L,
    val earlyInMs: Long = 0L,
    val genre: String = ""
) {
    val uid: String get() = "$ownerId:$ownerTrackId"

    fun toJson(includeWaveform: Boolean = true): JSONObject = JSONObject()
        .put("oid", ownerId)
        .put("onm", ownerName)
        .put("oh", ownerHost)
        .put("op", ownerPort)
        .put("opin", ownerPin)
        .put("otid", ownerTrackId)
        .put("t", title)
        .put("a", artist)
        .put("al", album)
        .put("d", durationMs)
        .put("fn", fileName)
        .put("bpm", bpm.toDouble())
        .put("k", key)
        .put("e", energy.toDouble())
        .put("lufs", lufs.toDouble())
        .put("ci", cueInMs)
        .put("co", cueOutMs)
        .put("wf", if (includeWaveform) waveform else "")
        .put("bm", beatMs)
        .put("ib", introBass.toDouble())
        .put("ob", outroBass.toDouble())
        .put("pk", peak.toDouble())
        .put("mo", midOutMs)
        .put("ei", earlyInMs)
        .put("g", genre)

    fun toRemoteTrack(localTracks: List<Track>, selfId: String): Track {
        if (ownerId == selfId) {
            localTracks.firstOrNull { it.id == ownerTrackId }?.let { return it }
        }
        val cleanArtist = artist.trim()
        val cleanTitle = title.trim()
        val matchKey = "${cleanArtist.lowercase(Locale.ROOT)}::${cleanTitle.lowercase(Locale.ROOT)}"
        localTracks.firstOrNull {
            fileName.isNotBlank() && it.fileName.equals(fileName, ignoreCase = true) &&
                (durationMs <= 1000L || it.durationMs <= 1000L || abs(it.durationMs - durationMs) <= 5000L)
        }?.let { return it }
        if (cleanTitle.isNotEmpty() && cleanArtist.isNotEmpty() && !cleanArtist.equals("Unknown", true)) {
            localTracks.firstOrNull {
                "${it.artist.trim().lowercase(Locale.ROOT)}::${it.title.trim().lowercase(Locale.ROOT)}" == matchKey
            }?.let { return it }
        }

        val pinSuffix = if (ownerPin.isNotBlank()) "?pin=${URLEncoder.encode(ownerPin, "UTF-8")}" else ""
        val safeHost = if (ownerHost.contains(':') && !ownerHost.startsWith("[")) "[$ownerHost]" else ownerHost
        val safePort = if (ownerPort in 1..65535) ownerPort else PhoneConnectManager.PHONE_HTTP_PORT
        val base = "http://$safeHost:$safePort"
        val streamUri = Uri.parse("$base/track/$ownerTrackId$pinSuffix")
        val artUrl = "$base/art/$ownerTrackId$pinSuffix"
        val lyrUrl = "$base/lyrics/$ownerTrackId$pinSuffix"
        return Track(
            id = stableRemoteJamId(ownerId, ownerTrackId),
            uri = streamUri,
            title = title.ifBlank { "Track" },
            artist = artist.ifBlank { "Unknown" },
            durationMs = durationMs.coerceAtLeast(1000L),
            fileName = fileName,
            bpm = bpm,
            key = key,
            energy = energy,
            lufs = lufs,
            cueInMs = cueInMs,
            cueOutMs = cueOutMs,
            waveform = waveform,
            folderPath = "Jam · $ownerName",
            album = album,
            beatMs = beatMs,
            introBass = introBass,
            outroBass = outroBass,
            peak = peak,
            wfVer = if (waveform.length >= 16) TrackAnalyzer.WAVE_VER else 0,
            midOutMs = midOutMs,
            earlyInMs = earlyInMs,
            structVer = TrackAnalyzer.STRUCT_VER,
            isRadio = false,
            artworkUrl = artUrl,
            genre = genre,
            isRemoteJam = true,
            jamOwnerName = ownerName,
            jamLyricsUrl = lyrUrl
        )
    }

    companion object {
        fun stableRemoteJamId(ownerId: String, ownerTrackId: Long): Long {
            var h = -3750763034362895579L
            val key = "$ownerId:$ownerTrackId"
            for (c in key) { h = h xor c.code.toLong(); h *= 1099511628211L }
            val safe = if (h == Long.MIN_VALUE) 0L else abs(h)
            return -(1_100_000_000L + (safe % 800_000_000L))
        }

        fun fromLocalTrack(
            t: Track,
            ownerId: String,
            ownerName: String,
            ownerHost: String,
            ownerPort: Int,
            ownerPin: String
        ): JamTrackDto = JamTrackDto(
            ownerId = ownerId,
            ownerName = ownerName,
            ownerHost = ownerHost,
            ownerPort = ownerPort,
            ownerPin = ownerPin,
            ownerTrackId = t.id,
            title = t.title,
            artist = t.artist,
            album = t.album,
            durationMs = t.durationMs,
            fileName = t.fileName,
            bpm = t.bpm,
            key = t.key,
            energy = t.energy,
            lufs = t.lufs,
            cueInMs = t.cueInMs,
            cueOutMs = t.cueOutMs,
            waveform = t.waveform,
            beatMs = t.beatMs,
            introBass = t.introBass,
            outroBass = t.outroBass,
            peak = t.peak,
            midOutMs = t.midOutMs,
            earlyInMs = t.earlyInMs,
            genre = t.genre
        )

        fun fromJson(
            o: JSONObject,
            fallbackHost: String = "",
            fallbackPin: String = "",
            fallbackPort: Int = PhoneConnectManager.PHONE_HTTP_PORT,
            hostOwnerId: String = ""
        ): JamTrackDto {
            val oid = o.optString("oid", "")
            val forceHost = hostOwnerId.isNotBlank() && oid == hostOwnerId && fallbackHost.isNotBlank()
            val rawHost = o.optString("oh", "").trim()
            val h = when {
                forceHost -> fallbackHost
                rawHost.isBlank() || rawHost.startsWith("127.") -> fallbackHost
                else -> rawHost
            }
            val rawPort = o.optInt("op", fallbackPort)
            val port = if (forceHost && fallbackPort in 1..65535) fallbackPort else if (rawPort in 1..65535) rawPort else fallbackPort
            val rawPin = o.optString("opin", "").trim()
            val p = if (forceHost && rawPin.isEmpty()) fallbackPin else rawPin.ifEmpty { fallbackPin }
            return JamTrackDto(
                ownerId = oid,
                ownerName = o.optString("onm", "Peer"),
                ownerHost = h,
                ownerPort = port,
                ownerPin = p,
                ownerTrackId = o.optLong("otid", 0L),
                title = o.optString("t", ""),
                artist = o.optString("a", ""),
                album = o.optString("al", ""),
                durationMs = o.optLong("d", 0L),
                fileName = o.optString("fn", ""),
                bpm = o.optDouble("bpm", 0.0).toFloat(),
                key = o.optString("k", ""),
                energy = o.optDouble("e", 0.5).toFloat(),
                lufs = o.optDouble("lufs", -14.0).toFloat(),
                cueInMs = o.optLong("ci", 0L),
                cueOutMs = o.optLong("co", 0L),
                waveform = o.optString("wf", ""),
                beatMs = o.optLong("bm", -1L),
                introBass = o.optDouble("ib", 0.5).toFloat(),
                outroBass = o.optDouble("ob", 0.5).toFloat(),
                peak = o.optDouble("pk", 0.0).toFloat(),
                midOutMs = o.optLong("mo", 0L),
                earlyInMs = o.optLong("ei", 0L),
                genre = o.optString("g", "")
            )
        }
    }
}

data class JamActiveTransition(
    val id: Long,
    val fromTrack: JamTrackDto,
    val toTrack: JamTrackDto,
    val startedHostMs: Long,
    val fadeMs: Long,
    val isAutoMix: Boolean,
    val useBassSwap: Boolean,
    val useVocalDuck: Boolean,
    val nextStartCueMs: Long,
    val matchSpeed: Float,
    val plan: TransitionPlan?
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("from", fromTrack.toJson())
        .put("to", toTrack.toJson())
        .put("startedHostMs", startedHostMs)
        .put("fadeMs", fadeMs)
        .put("isAutoMix", isAutoMix)
        .put("useBassSwap", useBassSwap)
        .put("useVocalDuck", useVocalDuck)
        .put("nextStartCueMs", nextStartCueMs)
        .put("matchSpeed", matchSpeed.toDouble())
        .apply { if (plan != null) put("plan", planToJson(plan)) }

    companion object {
        fun planToJson(p: TransitionPlan): JSONObject = JSONObject()
            .put("isShortBreak", p.isShortBreak)
            .put("fadeMs", p.fadeMs)
            .put("tailMs", p.tailMs)
            .put("matchSpeed", p.matchSpeed.toDouble())
            .put("bassSwapStart", p.bassSwapStart.toDouble())
            .put("bassSwapEnd", p.bassSwapEnd.toDouble())
            .put("midDipOut", p.midDipOut.toDouble())
            .put("outHpfMaxHz", p.outHpfMaxHz.toDouble())
            .put("outHpfStartP", p.outHpfStartP.toDouble())
            .put("inLpfStartHz", p.inLpfStartHz.toDouble())
            .put("useEchoOut", p.useEchoOut)
            .put("echoStartP", p.echoStartP.toDouble())
            .put("echoCutP", p.echoCutP.toDouble())
            .put("echoDelayMs", p.echoDelayMs.toDouble())
            .put("echoFeedback", p.echoFeedback.toDouble())
            .put("echoMaxWet", p.echoMaxWet.toDouble())
            .put("inLpfEndP", p.inLpfEndP.toDouble())
            .put("inStartP", p.inStartP.toDouble())
            .put("inFullSpan", p.inFullSpan.toDouble())
            .put("dryCutWidth", p.dryCutWidth.toDouble())
            .put("filterQMax", p.filterQMax.toDouble())
            .put("vocalDuckOut", p.vocalDuckOut.toDouble())
            .put("useVinylBrake", p.useVinylBrake)
            .put("brakeStartP", p.brakeStartP.toDouble())
            .put("brakeDurationMs", p.brakeDurationMs)
            .put("style", p.style.name)
            .put("styleLabel", p.styleLabel)
            .put("entryPoint", p.entryPoint.name)
            .put("isMidCut", p.isMidCut)

        fun planFromJson(o: JSONObject): TransitionPlan = TransitionPlan(
            isShortBreak = o.optBoolean("isShortBreak", false),
            fadeMs = o.optLong("fadeMs", 5000L),
            tailMs = o.optLong("tailMs", 800L),
            matchSpeed = o.optDouble("matchSpeed", 1.0).toFloat(),
            bassSwapStart = o.optDouble("bassSwapStart", 0.34).toFloat(),
            bassSwapEnd = o.optDouble("bassSwapEnd", 0.56).toFloat(),
            midDipOut = o.optDouble("midDipOut", 0.45).toFloat(),
            outHpfMaxHz = o.optDouble("outHpfMaxHz", 450.0).toFloat(),
            outHpfStartP = o.optDouble("outHpfStartP", 0.30).toFloat(),
            inLpfStartHz = o.optDouble("inLpfStartHz", 3500.0).toFloat(),
            useEchoOut = o.optBoolean("useEchoOut", true),
            echoStartP = o.optDouble("echoStartP", 0.56).toFloat(),
            echoCutP = o.optDouble("echoCutP", 0.90).toFloat(),
            echoDelayMs = o.optDouble("echoDelayMs", 320.0).toFloat(),
            echoFeedback = o.optDouble("echoFeedback", 0.46).toFloat(),
            echoMaxWet = o.optDouble("echoMaxWet", 0.22).toFloat(),
            inLpfEndP = o.optDouble("inLpfEndP", 0.45).toFloat(),
            inStartP = o.optDouble("inStartP", 0.0).toFloat(),
            inFullSpan = o.optDouble("inFullSpan", 0.36).toFloat(),
            dryCutWidth = o.optDouble("dryCutWidth", 0.24).toFloat(),
            filterQMax = o.optDouble("filterQMax", 0.7071).toFloat(),
            vocalDuckOut = o.optDouble("vocalDuckOut", 0.90).toFloat(),
            useVinylBrake = o.optBoolean("useVinylBrake", false),
            brakeStartP = o.optDouble("brakeStartP", 0.02).toFloat(),
            brakeDurationMs = o.optInt("brakeDurationMs", 0),
            style = runCatching { AiMixStyle.valueOf(o.optString("style", "BASS_SWAP_LONG")) }.getOrDefault(AiMixStyle.BASS_SWAP_LONG),
            styleLabel = o.optString("styleLabel", "SMOOTH MIX"),
            entryPoint = runCatching { MixEntryPoint.valueOf(o.optString("entryPoint", "INTRO")) }.getOrDefault(MixEntryPoint.INTRO),
            isMidCut = o.optBoolean("isMidCut", false)
        )

        fun fromJson(
            o: JSONObject,
            fallbackHost: String,
            fallbackPin: String,
            fallbackPort: Int = PhoneConnectManager.PHONE_HTTP_PORT,
            hostOwnerId: String = ""
        ): JamActiveTransition? {
            val fromObj = o.optJSONObject("from") ?: return null
            val toObj = o.optJSONObject("to") ?: return null
            return JamActiveTransition(
                id = o.optLong("id", 0L),
                fromTrack = JamTrackDto.fromJson(fromObj, fallbackHost, fallbackPin, fallbackPort, hostOwnerId),
                toTrack = JamTrackDto.fromJson(toObj, fallbackHost, fallbackPin, fallbackPort, hostOwnerId),
                startedHostMs = o.optLong("startedHostMs", 0L),
                fadeMs = o.optLong("fadeMs", 5000L),
                isAutoMix = o.optBoolean("isAutoMix", true),
                useBassSwap = o.optBoolean("useBassSwap", true),
                useVocalDuck = o.optBoolean("useVocalDuck", true),
                nextStartCueMs = o.optLong("nextStartCueMs", 0L),
                matchSpeed = o.optDouble("matchSpeed", 1.0).toFloat(),
                plan = o.optJSONObject("plan")?.let { planFromJson(it) }
            )
        }
    }
}

@Immutable
data class JamUiState(
    val role: JamRole = JamRole.NONE,
    val hostName: String = "",
    val hostAddress: String = "",
    val hostPin: String = "",
    val peers: List<JamPeer> = emptyList(),
    val myRank: JamMemberRank = JamMemberRank.CO_DJ,
    val allowAiDj: Boolean = false,
    val sharedPool: Boolean = true,
    val isScanning: Boolean = false,
    val isConnecting: Boolean = false,
    val isBufferingTrack: Boolean = false,
    val globalQueueIndex: Int = 0,
    val queueTotal: Int = 0,
    val discoveredJams: List<DiscoveredJam> = emptyList(),
    val syncOffsetMs: Int = 0,
    val rttMs: Int = 0,
    val lastDriftMs: Int = 0,
    val lastError: String? = null
) {
    val isActive: Boolean get() = role != JamRole.NONE
    val isHost: Boolean get() = role == JamRole.HOST
    val isGuest: Boolean get() = role == JamRole.GUEST
    val canControlPlayback: Boolean get() = role == JamRole.HOST || (role == JamRole.GUEST && myRank != JamMemberRank.LISTENER)
    val memberCount: Int
        get() = when (role) {
            JamRole.NONE -> 0
            JamRole.HOST -> 1 + peers.size
            JamRole.GUEST -> (1 + peers.size).coerceAtLeast(2)
        }
}
