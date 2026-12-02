package com.aidj.app

import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.media3.common.util.UnstableApi
import kotlin.math.*
import kotlin.random.Random

enum class MixLengthMode { FULL, CLUB_MID, DYNAMIC_AI }
enum class MixFxProfile { SMOOTH, CLUB_FX }

enum class AiMixStyle(val badge: String, val midBadge: String) {
    BASS_SWAP_LONG("SMOOTH MIX", "MID MIX"),
    FILTER_WASH("SOFT WASH", "MID WASH"),
    ECHO_DROP("ECHO OUT", "MID ECHO"),
    VINYL_BRAKE("VINYL BRAKE", "TAPE STOP"),
    DROP_SWAP("DROP SWAP", "PHRASE CUT"),
    QUICK_CUT("CLEAN MIX", "MID CUT")
}

enum class MixExitPoint { MID_BREAKDOWN, OUTRO }
enum class MixEntryPoint { INTRO, PRE_DROP }

@Immutable
data class AiMixDirective(
    val sourceTrackId: Long = -1L,
    val targetTrackId: Long = -1L,
    val mixStyle: AiMixStyle? = null,
    val exitPoint: MixExitPoint? = null,
    val entryPoint: MixEntryPoint? = null,
    val bars: Int? = null,
    val speech: String = ""
)

data class TransitionPlan(
    val isShortBreak: Boolean, val fadeMs: Long, val tailMs: Long, val matchSpeed: Float,
    val bassSwapStart: Float, val bassSwapEnd: Float, val midDipOut: Float,
    val outHpfMaxHz: Float, val outHpfStartP: Float, val inLpfStartHz: Float,
    val useEchoOut: Boolean, val echoStartP: Float, val echoCutP: Float,
    val echoDelayMs: Float, val echoFeedback: Float, val echoMaxWet: Float,
    val inLpfEndP: Float = 0.45f,
    val inStartP: Float = 0.34f,
    val inFullSpan: Float = 0.36f,
    val dryCutWidth: Float = 0.24f,
    val filterQMax: Float = 0.7071f,
    val useVinylBrake: Boolean = false,
    val brakeStartP: Float = 0.02f,
    val brakeDurationMs: Int = 0,
    val style: AiMixStyle = AiMixStyle.BASS_SWAP_LONG,
    val styleLabel: String = "SMOOTH MIX",
    val entryPoint: MixEntryPoint = MixEntryPoint.INTRO,
    val isMidCut: Boolean = false
)

object AutoMixPlanner {
    private val CLUB_GENRES = setOf(
        "Drum & Bass", "Dubstep / Bass", "Future Bass", "House", "Techno / Hard",
        "Trance", "Electronic", "Synthwave", "Phonk", "Hyperpop / Glitch",
        "Lo-Fi / Chill", "Ambient"
    )
    private val VOCAL_OPEN_FORMAT_GENRES = setOf(
        "Rock", "Metal", "Punk / Emo", "Alternative", "Indie", "Pop",
        "Hip-Hop / Rap", "R&B / Funk", "Folk / Acoustic", "Jazz / Blues",
        "Soundtrack / OST"
    )
    private val VOCAL_KW = listOf("rock", "pop", "alt", "indie", "rap", "hip", "metal", "punk", "soul", "альтерн", "рок", "поп", "инди", "рэп", "хип")

    @Volatile private var lastUsedStyle: AiMixStyle? = null
    @Volatile private var transitionsSinceBrake: Int = 6
    @Volatile private var transitionsSinceDrop: Int = 3

    fun recordUsedStyle(style: AiMixStyle) {
        lastUsedStyle = style
        transitionsSinceBrake = if (style == AiMixStyle.VINYL_BRAKE) 0 else (transitionsSinceBrake + 1).coerceAtMost(99)
        transitionsSinceDrop = if (style == AiMixStyle.DROP_SWAP) 0 else (transitionsSinceDrop + 1).coerceAtMost(99)
    }

    private fun isClubBlendFriendly(t: Track): Boolean {
        val g = GenreStore.genreFor(t)
        if (g in CLUB_GENRES) return true
        if (g in VOCAL_OPEN_FORMAT_GENRES) return false
        val gl = g.lowercase()
        if (gl.isNotEmpty() && VOCAL_KW.any { gl.contains(it) }) return false
        return t.bpm in 120f..185f && t.energy >= 0.50f && (t.introBass >= 0.38f || t.outroBass >= 0.38f)
    }

    private fun parseCamelot(k: String): Pair<Int, Char>? {
        if (k.length < 2) return null
        val l = k.last().uppercaseChar(); if (l != 'A' && l != 'B') return null
        return k.dropLast(1).toIntOrNull()?.takeIf { it in 1..12 }?.let { it to l }
    }

    private fun camelotCompat(k1: String, k2: String): Int {
        val c1 = parseCamelot(k1) ?: return 1; val c2 = parseCamelot(k2) ?: return 1
        val st = (c2.first - c1.first + 12) % 12
        return when {
            c1.first == c2.first -> 3
            (st == 1 || st == 11) && c1.second == c2.second -> 3
            (st == 2 || st == 7) && c1.second == c2.second -> 2
            else -> 0
        }
    }

    private fun bestTempoMatch(curBpm: Float, nextBpm: Float): Pair<Float, Float> {
        if (curBpm <= 0f || nextBpm <= 0f) return 1f to 1f
        var bestSp = 1f; var bestD = Float.MAX_VALUE
        for (c in floatArrayOf(curBpm / nextBpm, curBpm / (nextBpm * 2f), curBpm / (nextBpm * 0.5f))) {
            val d = abs(c - 1f); if (d < bestD) { bestD = d; bestSp = c }
        }
        return bestSp to bestD
    }

    fun resolveMidOutMs(cur: Track, durMs: Long): Long {
        if (durMs < 85_000L) return 0L
        val minAllowed = maxOf(32_000L, cur.cueInMs + 26_000L)
        val maxAllowed = durMs - 20_000L
        if (maxAllowed <= minAllowed + 4_000L) return 0L
        if (cur.midOutMs in minAllowed..maxAllowed) return cur.midOutMs
        val raw = (durMs * 0.54).toLong().coerceIn(minAllowed, maxAllowed)
        if (cur.bpm > 60f && cur.beatMs >= 0L) {
            val barMs = (60_000.0 / cur.bpm.toDouble()) * 4.0
            val k = ((raw - cur.beatMs) / barMs).roundToInt().coerceAtLeast(1)
            val snapped = (cur.beatMs + k * barMs).roundToLong()
            if (snapped in minAllowed..maxAllowed) return snapped
        }
        return raw
    }

    fun resolveExitPoint(
        cur: Track,
        durMs: Long,
        mode: MixLengthMode,
        directive: AiMixDirective?,
        isFavorite: Boolean,
        playCount: Int,
        midOutBypassed: Boolean
    ): Pair<Long, Boolean> {
        val cueOut = cur.cueOutMs.takeIf { it > 15_000L && it < durMs } ?: durMs
        if (mode == MixLengthMode.FULL || midOutBypassed || durMs < 85_000L) return cueOut to false
        val midMs = resolveMidOutMs(cur, durMs)
        if (midMs <= 0L || midMs >= cueOut - 14_000L) return cueOut to false
        if (mode == MixLengthMode.CLUB_MID) return midMs to true

        if (directive?.exitPoint == MixExitPoint.MID_BREAKDOWN) return midMs to true
        if (directive?.exitPoint == MixExitPoint.OUTRO) return cueOut to false

        val keepFull = durMs < 110_000L || isFavorite || playCount >= 4 || cur.energy < 0.36f ||
            ((abs(cur.id xor 0x5A3CL)) % 10L) < 3L
        return if (keepFull) cueOut to false else midMs to true
    }

    fun resolveStartCueMs(target: Track, entryPoint: MixEntryPoint, preferEarlyIn: Boolean): Long {
        val normalCue = target.cueInMs.takeIf { it > 600L && it < target.durationMs - 15_000L } ?: 0L
        val wantEarly = entryPoint == MixEntryPoint.PRE_DROP || (preferEarlyIn && target.earlyInMs > normalCue + 5_000L)
        if (wantEarly && target.earlyInMs in 2_000L..(target.durationMs - 24_000L)) {
            return target.earlyInMs
        }
        return normalCue
    }

    @Volatile private var lastTrigKey = ""
    @Volatile private var lastTrigLeadMs = 2400L

    fun computeTriggerPosMs(
        cur: Track,
        next: Track,
        exitPointMs: Long,
        isMidCut: Boolean,
        directive: AiMixDirective? = null,
        fxProfile: MixFxProfile = MixFxProfile.SMOOTH
    ): Long {
        val key = "${cur.id}:${next.id}:${directive?.mixStyle?.name}:${directive?.bars}:$isMidCut:${fxProfile.name}:${lastUsedStyle?.name}:$transitionsSinceBrake"
        val leadMs = if (key == lastTrigKey) {
            lastTrigLeadMs
        } else {
            val p = plan(cur, next, true, directive, isMidCut, fxProfile)
            val computed = if (!isMidCut) {
                p.fadeMs + 350L
            } else {
                when {
                    p.isShortBreak -> (p.fadeMs * p.inStartP).roundToLong() + 180L
                    else -> {
                        val refBpm = if (cur.bpm > 60f) cur.bpm.toDouble() else 120.0
                        ((60_000.0 / refBpm) * 2.0).roundToLong().coerceIn(850L, 1600L)
                    }
                }
            }
            lastTrigKey = key
            lastTrigLeadMs = computed
            computed
        }
        return (exitPointMs - leadMs).coerceAtLeast(5000L)
    }

    fun waitForBeatPhaseMs(cur: Track, next: Track, curPosMs: Long, nextStartMs: Long): Long {
        if (cur.bpm <= 0f || next.bpm <= 0f || cur.beatMs < 0L || next.beatMs < 0L) return 0L
        val cp = 60_000.0 / cur.bpm.toDouble()
        val rawNp = 60_000.0 / next.bpm.toDouble()
        val np = when {
            next.bpm < cur.bpm * 0.72f -> rawNp * 0.5
            next.bpm > cur.bpm * 1.38f -> rawNp * 2.0
            else -> rawNp
        }
        val cPh = (((curPosMs - cur.beatMs) % cp) + cp) % cp / cp
        val nPh = (((nextStartMs - next.beatMs) % np) + np) % np / np
        val w = (((nPh - cPh + 1.0) % 1.0) * cp).roundToLong()
        return if (w in 12L..650L) w else 0L
    }

    private fun pickAvoidRepeat(options: List<AiMixStyle>, rng: Random): AiMixStyle {
        val prev = lastUsedStyle
        val filtered = if (prev != null && options.size > 1) options.filter { it != prev } else options
        return filtered[rng.nextInt(filtered.size)]
    }

    fun plan(
        cur: Track,
        next: Track,
        tempoMatchEnabled: Boolean,
        directive: AiMixDirective? = null,
        isMidTrackMix: Boolean = false,
        fxProfile: MixFxProfile = MixFxProfile.SMOOTH
    ): TransitionPlan {
        val rng = Random((cur.id * 1000003L) xor (next.id * 2654435761L))
        val smooth = fxProfile == MixFxProfile.SMOOTH
        val (bestSp, bpmDiff) = bestTempoMatch(cur.bpm, next.bpm)
        val compat = camelotCompat(cur.key, next.key)
        val eDelta = next.energy - cur.energy
        val bothClub = isClubBlendFriendly(cur) && isClubBlendFriendly(next)
        val energyMismatch = abs(eDelta) > 0.28f || (minOf(cur.energy, next.energy) < 0.42f && maxOf(cur.energy, next.energy) > 0.74f)
        val tempoIncompat = cur.bpm <= 0f || next.bpm <= 0f || bpmDiff > 0.068f
        val bigContrast = tempoIncompat || energyMismatch

        val refBpm = if (cur.bpm > 60f) cur.bpm.toDouble() else 120.0
        val beatMs = 60_000.0 / refBpm
        val barMs = beatMs * 4.0
        val dubEchoMs = (beatMs * if (refBpm >= 145.0) 1.0 else 0.75).toFloat().coerceIn(210f, 520f)

        val allowBrake = !smooth && transitionsSinceBrake >= 7 && (tempoIncompat || abs(eDelta) > 0.24f) && cur.energy >= 0.48f
        val allowDrop = !smooth && transitionsSinceDrop >= 3 && next.energy >= 0.62f

        fun sanitizeStyle(req: AiMixStyle): AiMixStyle {
            var s = req
            if (s == AiMixStyle.VINYL_BRAKE && !allowBrake) {
                s = if (bigContrast) AiMixStyle.ECHO_DROP else AiMixStyle.FILTER_WASH
            }
            if (s == AiMixStyle.DROP_SWAP && !allowDrop) {
                s = if (bigContrast) AiMixStyle.ECHO_DROP else AiMixStyle.FILTER_WASH
            }
            if (s == AiMixStyle.BASS_SWAP_LONG && bigContrast) {
                s = AiMixStyle.ECHO_DROP
            }
            if (s == lastUsedStyle) {
                val alts = when {
                    bigContrast -> listOf(AiMixStyle.ECHO_DROP, AiMixStyle.FILTER_WASH, AiMixStyle.QUICK_CUT)
                    bothClub -> listOf(AiMixStyle.BASS_SWAP_LONG, AiMixStyle.FILTER_WASH, AiMixStyle.ECHO_DROP)
                    else -> listOf(AiMixStyle.FILTER_WASH, AiMixStyle.BASS_SWAP_LONG, AiMixStyle.ECHO_DROP, AiMixStyle.QUICK_CUT)
                }.filter { it != lastUsedStyle }
                if (alts.isNotEmpty()) s = alts[rng.nextInt(alts.size)]
            }
            return s
        }

        val chosenStyle: AiMixStyle = directive?.mixStyle?.let { sanitizeStyle(it) } ?: when {
            bigContrast -> {
                val pool = buildList {
                    add(AiMixStyle.ECHO_DROP); add(AiMixStyle.ECHO_DROP)
                    add(AiMixStyle.FILTER_WASH)
                    add(AiMixStyle.QUICK_CUT)
                    if (allowBrake && rng.nextFloat() < 0.35f) add(AiMixStyle.VINYL_BRAKE)
                    if (allowDrop && eDelta >= 0.18f) add(AiMixStyle.DROP_SWAP)
                }
                pickAvoidRepeat(pool, rng)
            }
            bothClub -> {
                val pool = buildList {
                    add(AiMixStyle.BASS_SWAP_LONG); add(AiMixStyle.BASS_SWAP_LONG)
                    add(AiMixStyle.FILTER_WASH); add(AiMixStyle.FILTER_WASH)
                    add(AiMixStyle.ECHO_DROP)
                    if (allowDrop) add(AiMixStyle.DROP_SWAP)
                }
                pickAvoidRepeat(pool, rng)
            }
            else -> {
                // Close BPM pop / alternative / indie: musical, gentle blends — no harsh abrupt cuts!
                val pool = buildList {
                    add(AiMixStyle.FILTER_WASH); add(AiMixStyle.FILTER_WASH)
                    add(AiMixStyle.BASS_SWAP_LONG); add(AiMixStyle.BASS_SWAP_LONG)
                    add(AiMixStyle.ECHO_DROP)
                    add(AiMixStyle.QUICK_CUT)
                }
                pickAvoidRepeat(pool, rng)
            }
        }

        val entryPoint = directive?.entryPoint ?: if (
            isMidTrackMix && (chosenStyle == AiMixStyle.ECHO_DROP || chosenStyle == AiMixStyle.DROP_SWAP || chosenStyle == AiMixStyle.VINYL_BRAKE)
        ) MixEntryPoint.PRE_DROP else MixEntryPoint.INTRO

        val label = when {
            chosenStyle == AiMixStyle.BASS_SWAP_LONG && bothClub -> if (isMidTrackMix) "MID SWAP" else "BASS SWAP"
            isMidTrackMix -> chosenStyle.midBadge
            else -> chosenStyle.badge
        }
        val matchSp = if (tempoMatchEnabled && !tempoIncompat && !energyMismatch) bestSp.coerceIn(0.94f, 1.06f) else 1f

        return when (chosenStyle) {
            AiMixStyle.BASS_SWAP_LONG -> {
                val fadeMs = if (bothClub) {
                    val defBars = if (isMidTrackMix) 6 else 8
                    val bars = (directive?.bars ?: defBars).coerceIn(4, 10)
                    (barMs * bars).roundToLong().coerceIn(5800L, 10500L)
                } else {
                    // Tight, clean blend for vocal/pop/alt so voices never pile up for 12s
                    (barMs * if (isMidTrackMix) 2.5 else 3.0).roundToLong().coerceIn(4200L, 6200L)
                }
                TransitionPlan(
                    isShortBreak = false, fadeMs = fadeMs, tailMs = 0L, matchSpeed = matchSp,
                    bassSwapStart = 0.36f, bassSwapEnd = 0.56f, midDipOut = if (bothClub) 0.24f else 0.42f,
                    outHpfMaxHz = if (bothClub) (540f + rng.nextFloat() * 340f) else (420f + rng.nextFloat() * 240f),
                    outHpfStartP = 0.34f,
                    inLpfStartHz = if (bothClub && !smooth) (1100f + rng.nextFloat() * 600f) else (3200f + rng.nextFloat() * 1400f),
                    inLpfEndP = 0.42f,
                    useEchoOut = !bothClub, echoStartP = 0.58f, echoCutP = 0.90f,
                    echoDelayMs = dubEchoMs, echoFeedback = 0.46f, echoMaxWet = if (bothClub) 0f else 0.18f,
                    inStartP = 0.0f, filterQMax = if (smooth) 0.86f else 1.15f,
                    style = chosenStyle, styleLabel = label, entryPoint = entryPoint, isMidCut = isMidTrackMix
                )
            }
            AiMixStyle.FILTER_WASH -> {
                val fadeMs = if (bothClub) {
                    val defBars = if (isMidTrackMix) 4 else 6
                    val bars = (directive?.bars ?: defBars).coerceIn(4, 8)
                    (barMs * bars).roundToLong().coerceIn(4500L, 8200L)
                } else {
                    (barMs * 2.5).roundToLong().coerceIn(3800L, 5600L)
                }
                val tailMs = (dubEchoMs * 2.6f).roundToLong().coerceIn(850L, 1450L)
                TransitionPlan(
                    isShortBreak = false, fadeMs = fadeMs, tailMs = tailMs, matchSpeed = matchSp,
                    bassSwapStart = 0.24f, bassSwapEnd = 0.48f, midDipOut = 0.36f,
                    outHpfMaxHz = if (smooth) (1050f + rng.nextFloat() * 550f) else (1950f + rng.nextFloat() * 1050f),
                    outHpfStartP = 0.12f,
                    inLpfStartHz = if (smooth) (1900f + rng.nextFloat() * 900f) else (550f + rng.nextFloat() * 350f),
                    inLpfEndP = if (smooth) 0.48f else 0.58f,
                    useEchoOut = true, echoStartP = 0.46f, echoCutP = 0.84f,
                    echoDelayMs = dubEchoMs, echoFeedback = if (smooth) 0.54f else 0.64f,
                    echoMaxWet = if (smooth) (0.26f + rng.nextFloat() * 0.08f) else (0.38f + rng.nextFloat() * 0.10f),
                    inStartP = 0.0f, filterQMax = if (smooth) 1.05f else 1.48f,
                    style = chosenStyle, styleLabel = label, entryPoint = entryPoint, isMidCut = isMidTrackMix
                )
            }
            AiMixStyle.ECHO_DROP -> {
                // Soft airy echo-out in SMOOTH; tighter beat echo-freeze in CLUB_FX
                val fadeMs = if (smooth) (beatMs * 6.0).roundToLong().coerceIn(3000L, 4100L)
                else (beatMs * 4.5).roundToLong().coerceIn(2300L, 3200L)
                val tailMs = (dubEchoMs * if (smooth) 3.4f else 4.0f).roundToLong().coerceIn(1150L, 1900L)
                TransitionPlan(
                    isShortBreak = true, fadeMs = fadeMs, tailMs = tailMs, matchSpeed = 1f,
                    bassSwapStart = 0.04f, bassSwapEnd = 0.42f, midDipOut = 0.26f,
                    outHpfMaxHz = if (smooth) (900f + rng.nextFloat() * 450f) else (1650f + rng.nextFloat() * 850f),
                    outHpfStartP = 0.06f, inLpfStartHz = 20000f,
                    useEchoOut = true, echoStartP = 0.04f, echoCutP = if (smooth) 0.56f else 0.44f,
                    echoDelayMs = dubEchoMs,
                    echoFeedback = if (smooth) (0.58f + rng.nextFloat() * 0.06f) else (0.68f + rng.nextFloat() * 0.07f),
                    echoMaxWet = if (smooth) (0.44f + rng.nextFloat() * 0.10f) else (0.66f + rng.nextFloat() * 0.12f),
                    inLpfEndP = 0.30f,
                    inStartP = if (smooth) 0.34f else 0.42f,
                    inFullSpan = if (smooth) 0.42f else 0.18f,
                    dryCutWidth = if (smooth) 0.30f else 0.09f,
                    filterQMax = if (smooth) 0.92f else 1.32f,
                    style = chosenStyle, styleLabel = label, entryPoint = entryPoint, isMidCut = isMidTrackMix
                )
            }
            AiMixStyle.VINYL_BRAKE -> {
                val brakeMs = (680 + rng.nextInt(260)).coerceIn(660, 960)
                val fadeMs = (brakeMs + 850L).coerceIn(1550L, 1950L)
                val tailMs = (dubEchoMs * 2.2f).roundToLong().coerceIn(600L, 1050L)
                val inStart = ((brakeMs.toFloat() - 80f) / fadeMs.toFloat()).coerceIn(0.40f, 0.54f)
                TransitionPlan(
                    isShortBreak = true, fadeMs = fadeMs, tailMs = tailMs, matchSpeed = 1f,
                    bassSwapStart = 0.0f, bassSwapEnd = 0.50f, midDipOut = 0.0f,
                    outHpfMaxHz = 20f, outHpfStartP = 0.9f, inLpfStartHz = 20000f,
                    useEchoOut = true, echoStartP = 0.02f, echoCutP = inStart + 0.08f,
                    echoDelayMs = dubEchoMs, echoFeedback = 0.46f, echoMaxWet = 0.20f,
                    inLpfEndP = 0.30f, inStartP = inStart, inFullSpan = 0.22f, dryCutWidth = 0.14f,
                    filterQMax = 0.7071f,
                    useVinylBrake = true, brakeStartP = 0.0f, brakeDurationMs = brakeMs,
                    style = chosenStyle, styleLabel = label, entryPoint = entryPoint, isMidCut = isMidTrackMix
                )
            }
            AiMixStyle.DROP_SWAP -> {
                val fadeMs = (beatMs * 4.0).roundToLong().coerceIn(2000L, 2900L)
                val tailMs = (dubEchoMs * 2.4f).roundToLong().coerceIn(750L, 1250L)
                TransitionPlan(
                    isShortBreak = true, fadeMs = fadeMs, tailMs = tailMs, matchSpeed = matchSp,
                    bassSwapStart = 0.04f, bassSwapEnd = 0.44f, midDipOut = 0.18f,
                    outHpfMaxHz = 2200f + rng.nextFloat() * 1000f, outHpfStartP = 0.05f, inLpfStartHz = 20000f,
                    useEchoOut = true, echoStartP = 0.28f, echoCutP = 0.62f,
                    echoDelayMs = dubEchoMs, echoFeedback = 0.54f, echoMaxWet = 0.38f,
                    inLpfEndP = 0.20f, inStartP = 0.58f, inFullSpan = 0.16f, dryCutWidth = 0.10f,
                    filterQMax = 1.55f,
                    style = chosenStyle, styleLabel = label, entryPoint = entryPoint, isMidCut = isMidTrackMix
                )
            }
            AiMixStyle.QUICK_CUT -> {
                val fadeMs = (beatMs * if (smooth) 5.5 else 4.5).roundToLong().coerceIn(2600L, 3800L)
                val tailMs = (dubEchoMs * 2.0f).roundToLong().coerceIn(550L, 950L)
                TransitionPlan(
                    isShortBreak = true, fadeMs = fadeMs, tailMs = tailMs, matchSpeed = matchSp,
                    bassSwapStart = 0.08f, bassSwapEnd = 0.46f, midDipOut = 0.32f,
                    outHpfMaxHz = if (smooth) 520f else 1050f, outHpfStartP = 0.14f, inLpfStartHz = 20000f,
                    useEchoOut = true, echoStartP = 0.22f, echoCutP = 0.64f,
                    echoDelayMs = dubEchoMs, echoFeedback = 0.48f, echoMaxWet = if (smooth) 0.22f else 0.30f,
                    inLpfEndP = 0.30f,
                    inStartP = if (smooth) 0.24f else 0.42f,
                    inFullSpan = if (smooth) 0.48f else 0.30f,
                    dryCutWidth = if (smooth) 0.36f else 0.20f,
                    filterQMax = if (smooth) 0.85f else 1.15f,
                    style = chosenStyle, styleLabel = label, entryPoint = entryPoint, isMidCut = isMidTrackMix
                )
            }
        }
    }

    private fun ss(e0: Float, e1: Float, x: Float): Float {
        if (e1 <= e0) return if (x >= e1) 1f else 0f
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f); return t * t * (3f - 2f * t)
    }

    @OptIn(UnstableApi::class)
    fun applyAt(p: Float, plan: TransitionPlan, useBassSwap: Boolean, outP: DeckFxBridge, inP: DeckFxBridge): Pair<Float, Float> {
        val x = p.coerceIn(0f, 1f)
        outP.echoDelayMs = plan.echoDelayMs
        outP.echoFeedback = plan.echoFeedback

        if (plan.useVinylBrake) {
            val inStart = plan.inStartP
            val inFull = (inStart + plan.inFullSpan).coerceAtMost(0.96f)
            outP.bassGain = 1f; outP.midGain = 1f; outP.highGain = 1f
            outP.hpfFreqHz = 20f; outP.lpfFreqHz = 20000f; outP.filterQ = 0.7071f
            outP.dryGain = 1f - ss(inStart, (inStart + plan.dryCutWidth).coerceAtMost(0.95f), x)
            outP.echoSend = 0.36f * ss(0.02f, 0.22f, x) * (1f - ss(0.28f, inStart, x))
            outP.echoWet = plan.echoMaxWet * ss(0.06f, 0.34f, x)
            inP.bassGain = 1f; inP.midGain = 1f; inP.highGain = 1f
            inP.hpfFreqHz = 20f; inP.lpfFreqHz = 20000f; inP.filterQ = 0.7071f
            inP.dryGain = 1f; inP.echoSend = 0f; inP.echoWet = 0f
            val outVol = 0.90f
            val inVol = sin(ss(inStart, inFull, x) * PI / 2.0).toFloat()
            return outVol to inVol
        }

        if (plan.isShortBreak) {
            val cut = plan.echoCutP
            val inStart = plan.inStartP
            val inFull = (inStart + plan.inFullSpan).coerceAtMost(0.96f)
            val sweepPos = ss(plan.outHpfStartP, cut, x)
            val resoBell = sin(sweepPos * PI).toFloat().coerceIn(0f, 1f)

            outP.bassGain = if (useBassSwap) (1f - ss(plan.bassSwapStart, (cut - 0.04f).coerceAtLeast(plan.bassSwapStart + 0.05f), x)) else 1f
            outP.midGain = 1f - plan.midDipOut * ss(0.08f, cut, x)
            outP.highGain = 1f - 0.14f * ss(0.35f, cut, x)
            outP.hpfFreqHz = if (plan.outHpfMaxHz > 30f) (20.0 * (plan.outHpfMaxHz / 20.0).pow(sweepPos.toDouble())).toFloat() else 20f
            outP.lpfFreqHz = 20000f
            outP.filterQ = 0.7071f + (plan.filterQMax - 0.7071f) * (0.25f + 0.75f * resoBell)

            outP.dryGain = 1f - ss((cut - plan.dryCutWidth).coerceAtLeast(0.02f), cut, x)
            val sendLevel = if (plan.style == AiMixStyle.ECHO_DROP) 0.84f else 0.62f
            outP.echoSend = sendLevel * ss(plan.echoStartP, (cut - 0.14f).coerceAtLeast(plan.echoStartP + 0.04f), x) * (1f - ss((cut - 0.06f).coerceAtLeast(0.02f), cut, x))
            outP.echoWet = plan.echoMaxWet * ss(plan.echoStartP, cut, x)

            inP.bassGain = if (useBassSwap && plan.style == AiMixStyle.QUICK_CUT) (0.55f + 0.45f * ss(inStart, inFull, x)) else 1f
            inP.midGain = 1f; inP.highGain = 1f; inP.hpfFreqHz = 20f; inP.lpfFreqHz = 20000f; inP.filterQ = 0.7071f
            inP.dryGain = 1f; inP.echoSend = 0f; inP.echoWet = 0f

            val outVol = if (plan.style == AiMixStyle.ECHO_DROP) 0.88f else (1f - 0.26f * ss(cut, 1f, x))
            val inVol = sin(ss(inStart, inFull, x) * PI / 2.0).toFloat()
            return outVol to inVol
        }

        // Musical blend styles: BASS_SWAP_LONG (Smooth Mix) & FILTER_WASH (Soft Wash)
        if (useBassSwap) {
            outP.bassGain = 1f - ss(plan.bassSwapStart, plan.bassSwapEnd, x)
            inP.bassGain = ss((plan.bassSwapStart + 0.02f).coerceAtMost(0.90f), (plan.bassSwapEnd + 0.04f).coerceAtMost(0.96f), x)
        } else { outP.bassGain = 1f; inP.bassGain = 1f }

        val outSweep = ss(plan.outHpfStartP, if (plan.useEchoOut) plan.echoCutP else 0.96f, x)
        val inSweep = ss(0f, plan.inLpfEndP, x)
        val outQ = 0.7071f + (plan.filterQMax - 0.7071f) * sin(outSweep * PI).toFloat().coerceIn(0f, 1f)
        val inQ = 0.7071f + ((plan.filterQMax - 0.7071f) * 0.65f) * sin(inSweep * PI).toFloat().coerceIn(0f, 1f)

        outP.midGain = 1f - plan.midDipOut * ss(0.14f, 0.78f, x)
        inP.midGain = 0.90f + 0.10f * ss(0.10f, 0.48f, x)
        outP.highGain = 1f - 0.16f * ss(0.50f, 1.0f, x)
        inP.highGain = 0.88f + 0.12f * ss(0f, 0.35f, x)

        outP.hpfFreqHz = if (plan.outHpfMaxHz > 30f) (20.0 * (plan.outHpfMaxHz / 20.0).pow(outSweep.toDouble())).toFloat() else 20f
        outP.lpfFreqHz = 20000f
        outP.filterQ = outQ

        inP.hpfFreqHz = 20f
        inP.lpfFreqHz = if (plan.inLpfStartHz < 19000f) (plan.inLpfStartHz.toDouble() * (20000.0 / plan.inLpfStartHz).pow(inSweep.toDouble())).toFloat() else 20000f
        inP.filterQ = inQ
        inP.dryGain = 1f; inP.echoSend = 0f; inP.echoWet = 0f

        val outBase = cos(x * PI / 2.0).toFloat()
        val inVol = sin(x * PI / 2.0).toFloat()
        val outVol = if (plan.useEchoOut && plan.echoMaxWet > 0.01f) {
            val cut = plan.echoCutP
            outP.echoSend = 0.68f * ss(plan.echoStartP, (cut - 0.10f).coerceAtLeast(plan.echoStartP + 0.04f), x) * (1f - ss((cut - 0.08f).coerceAtLeast(0.02f), cut, x))
            outP.echoWet = plan.echoMaxWet * ss(plan.echoStartP, cut, x)
            outP.dryGain = 1f - ss((cut - 0.22f).coerceAtLeast(0.02f), cut, x)
            maxOf(outBase, 0.72f * ss(plan.echoStartP, cut, x))
        } else {
            outP.echoSend = 0f; outP.echoWet = 0f; outP.dryGain = 1f; outBase
        }
        return outVol to inVol
    }
}
