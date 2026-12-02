package com.aidj.app

import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.media3.common.util.UnstableApi
import kotlin.math.*
import kotlin.random.Random

enum class MixLengthMode { FULL, CLUB_MID, DYNAMIC_AI }

enum class AiMixStyle(val badge: String, val midBadge: String) {
    BASS_SWAP_LONG("BASS SWAP", "MID SWAP"),
    FILTER_WASH("FILTER WASH", "MID WASH"),
    ECHO_DROP("ECHO FREEZE", "MID FREEZE"),
    VINYL_BRAKE("VINYL BRAKE", "TAPE STOP"),
    DROP_SWAP("DROP SWAP", "PHRASE CUT"),
    QUICK_CUT("QUICK CUT", "MID CUT")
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
    val inLpfEndP: Float = 0.56f,
    val inStartP: Float = 0.42f,
    val filterQMax: Float = 0.7071f,
    val useVinylBrake: Boolean = false,
    val brakeStartP: Float = 0.02f,
    val brakeDurationMs: Int = 0,
    val style: AiMixStyle = AiMixStyle.BASS_SWAP_LONG,
    val styleLabel: String = "BASS SWAP",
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

    @Volatile private var lastUsedStyle: AiMixStyle? = null
    fun recordUsedStyle(style: AiMixStyle) { lastUsedStyle = style }

    private fun isClubBlendFriendly(t: Track): Boolean {
        val g = GenreStore.genreFor(t)
        if (g in CLUB_GENRES) return true
        if (g in VOCAL_OPEN_FORMAT_GENRES) return false
        return t.bpm in 118f..185f && t.energy >= 0.48f && (t.introBass >= 0.36f || t.outroBass >= 0.36f)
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
        directive: AiMixDirective? = null
    ): Long {
        val key = "${cur.id}:${next.id}:${directive?.mixStyle?.name}:${directive?.bars}:$isMidCut:${lastUsedStyle?.name}"
        val leadMs = if (key == lastTrigKey) {
            lastTrigLeadMs
        } else {
            val p = plan(cur, next, true, directive, isMidCut)
            val computed = if (!isMidCut) {
                p.fadeMs + 350L
            } else {
                when {
                    p.isShortBreak -> (p.fadeMs * p.inStartP).roundToLong() + 180L
                    p.style == AiMixStyle.QUICK_CUT -> (p.fadeMs * 0.35f).roundToLong() + 150L
                    else -> {
                        val refBpm = if (cur.bpm > 60f) cur.bpm.toDouble() else 124.0
                        ((60_000.0 / refBpm) * 4.0).roundToLong().coerceIn(1400L, 2600L)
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
        isMidTrackMix: Boolean = false
    ): TransitionPlan {
        val rng = Random((cur.id * 1000003L) xor (next.id * 2654435761L))
        val (bestSp, bpmDiff) = bestTempoMatch(cur.bpm, next.bpm)
        val compat = camelotCompat(cur.key, next.key)
        val eDelta = next.energy - cur.energy
        val bothClub = isClubBlendFriendly(cur) && isClubBlendFriendly(next)
        val energyMismatch = abs(eDelta) > 0.24f || (minOf(cur.energy, next.energy) < 0.44f && maxOf(cur.energy, next.energy) > 0.70f)
        val tempoIncompat = cur.bpm <= 0f || next.bpm <= 0f || bpmDiff > 0.062f
        val openFormat = !bothClub || tempoIncompat || energyMismatch || (compat == 0 && abs(eDelta) > 0.20f)

        val refBpm = if (cur.bpm > 60f) cur.bpm.toDouble() else 124.0
        val beatMs = 60_000.0 / refBpm
        val barMs = beatMs * 4.0
        val dubEchoMs = (beatMs * if (refBpm >= 145.0) 1.0 else 0.75).toFloat().coerceIn(190f, 540f)

        val chosenStyle: AiMixStyle = directive?.mixStyle?.let { req ->
            if (req == AiMixStyle.BASS_SWAP_LONG && (tempoIncompat || energyMismatch)) {
                if (eDelta < -0.15f) AiMixStyle.VINYL_BRAKE else AiMixStyle.ECHO_DROP
            } else req
        } ?: when {
            openFormat -> {
                val pool = when {
                    eDelta <= -0.18f -> listOf(AiMixStyle.VINYL_BRAKE, AiMixStyle.ECHO_DROP, AiMixStyle.VINYL_BRAKE)
                    eDelta >= 0.18f -> listOf(AiMixStyle.DROP_SWAP, AiMixStyle.ECHO_DROP, AiMixStyle.VINYL_BRAKE)
                    tempoIncompat -> listOf(AiMixStyle.ECHO_DROP, AiMixStyle.VINYL_BRAKE, AiMixStyle.DROP_SWAP, AiMixStyle.QUICK_CUT)
                    else -> listOf(AiMixStyle.ECHO_DROP, AiMixStyle.DROP_SWAP, AiMixStyle.FILTER_WASH, AiMixStyle.VINYL_BRAKE, AiMixStyle.QUICK_CUT)
                }
                pickAvoidRepeat(pool, rng)
            }
            isMidTrackMix -> {
                val pool = listOf(AiMixStyle.FILTER_WASH, AiMixStyle.ECHO_DROP, AiMixStyle.BASS_SWAP_LONG, AiMixStyle.DROP_SWAP, AiMixStyle.VINYL_BRAKE)
                pickAvoidRepeat(pool, rng)
            }
            compat >= 2 && abs(eDelta) <= 0.14f -> {
                pickAvoidRepeat(listOf(AiMixStyle.BASS_SWAP_LONG, AiMixStyle.FILTER_WASH, AiMixStyle.BASS_SWAP_LONG, AiMixStyle.DROP_SWAP), rng)
            }
            else -> {
                pickAvoidRepeat(listOf(AiMixStyle.FILTER_WASH, AiMixStyle.ECHO_DROP, AiMixStyle.DROP_SWAP, AiMixStyle.BASS_SWAP_LONG), rng)
            }
        }

        val entryPoint = directive?.entryPoint ?: if (
            chosenStyle == AiMixStyle.ECHO_DROP || chosenStyle == AiMixStyle.DROP_SWAP ||
            chosenStyle == AiMixStyle.VINYL_BRAKE || isMidTrackMix
        ) MixEntryPoint.PRE_DROP else MixEntryPoint.INTRO

        val label = if (isMidTrackMix) chosenStyle.midBadge else chosenStyle.badge
        val matchSp = if (tempoMatchEnabled && !tempoIncompat && !energyMismatch) bestSp.coerceIn(0.94f, 1.06f) else 1f

        return when (chosenStyle) {
            AiMixStyle.BASS_SWAP_LONG -> {
                val defBars = if (isMidTrackMix) 6 else if (compat >= 2 && cur.bpm >= 145f) intArrayOf(8, 10)[rng.nextInt(2)] else 8
                val bars = (directive?.bars ?: defBars).coerceIn(4, 10)
                val fadeMs = (barMs * bars).roundToLong().coerceIn(5800L, 12800L)
                TransitionPlan(
                    isShortBreak = false, fadeMs = fadeMs, tailMs = 0L, matchSpeed = matchSp,
                    bassSwapStart = 0.42f, bassSwapEnd = 0.54f, midDipOut = 0.28f,
                    outHpfMaxHz = 820f + rng.nextFloat() * 480f, outHpfStartP = 0.36f,
                    inLpfStartHz = 920f + rng.nextFloat() * 450f, inLpfEndP = 0.48f,
                    useEchoOut = false, echoStartP = 0.72f, echoCutP = 0.94f,
                    echoDelayMs = dubEchoMs, echoFeedback = 0.48f, echoMaxWet = 0f,
                    inStartP = 0.0f, filterQMax = 1.25f,
                    style = chosenStyle, styleLabel = label, entryPoint = entryPoint, isMidCut = isMidTrackMix
                )
            }
            AiMixStyle.FILTER_WASH -> {
                val defBars = if (openFormat || isMidTrackMix) 4 else intArrayOf(6, 8)[rng.nextInt(2)]
                val bars = (directive?.bars ?: defBars).coerceIn(4, 8)
                val fadeMs = (barMs * bars).roundToLong().coerceIn(4200L, 9600L)
                val tailMs = (dubEchoMs * 3.0f).roundToLong().coerceIn(900L, 1650L)
                TransitionPlan(
                    isShortBreak = false, fadeMs = fadeMs, tailMs = tailMs, matchSpeed = matchSp,
                    bassSwapStart = 0.26f, bassSwapEnd = 0.46f, midDipOut = 0.32f,
                    outHpfMaxHz = 2600f + rng.nextFloat() * 1400f, outHpfStartP = 0.08f,
                    inLpfStartHz = 300f + rng.nextFloat() * 240f, inLpfEndP = 0.62f,
                    useEchoOut = true, echoStartP = 0.44f, echoCutP = 0.80f,
                    echoDelayMs = dubEchoMs, echoFeedback = 0.66f + rng.nextFloat() * 0.08f, echoMaxWet = 0.46f + rng.nextFloat() * 0.12f,
                    inStartP = 0.0f, filterQMax = 1.75f,
                    style = chosenStyle, styleLabel = label, entryPoint = entryPoint, isMidCut = isMidTrackMix
                )
            }
            AiMixStyle.ECHO_DROP -> {
                val fadeMs = (beatMs * 4.5).roundToLong().coerceIn(2200L, 3200L)
                val tailMs = (dubEchoMs * 4.2f).roundToLong().coerceIn(1350L, 2150L)
                TransitionPlan(
                    isShortBreak = true, fadeMs = fadeMs, tailMs = tailMs, matchSpeed = 1f,
                    bassSwapStart = 0.02f, bassSwapEnd = 0.34f, midDipOut = 0.22f,
                    outHpfMaxHz = 1850f + rng.nextFloat() * 950f, outHpfStartP = 0.05f, inLpfStartHz = 20000f,
                    useEchoOut = true, echoStartP = 0.02f, echoCutP = 0.40f,
                    echoDelayMs = dubEchoMs, echoFeedback = 0.72f + rng.nextFloat() * 0.07f, echoMaxWet = 0.74f + rng.nextFloat() * 0.14f,
                    inLpfEndP = 0.30f, inStartP = 0.40f, filterQMax = 1.45f,
                    style = chosenStyle, styleLabel = label, entryPoint = entryPoint, isMidCut = isMidTrackMix
                )
            }
            AiMixStyle.VINYL_BRAKE -> {
                val brakeMs = (740 + rng.nextInt(320)).coerceIn(720, 1080)
                val fadeMs = (brakeMs + 820L).coerceIn(1550L, 2050L)
                val tailMs = (dubEchoMs * 2.4f).roundToLong().coerceIn(650L, 1150L)
                val inStart = ((brakeMs.toFloat() - 60f) / fadeMs.toFloat()).coerceIn(0.42f, 0.58f)
                TransitionPlan(
                    isShortBreak = true, fadeMs = fadeMs, tailMs = tailMs, matchSpeed = 1f,
                    bassSwapStart = 0.0f, bassSwapEnd = 0.50f, midDipOut = 0.0f,
                    outHpfMaxHz = 20f, outHpfStartP = 0.9f, inLpfStartHz = 20000f,
                    useEchoOut = true, echoStartP = 0.02f, echoCutP = inStart + 0.08f,
                    echoDelayMs = dubEchoMs, echoFeedback = 0.48f, echoMaxWet = 0.24f,
                    inLpfEndP = 0.30f, inStartP = inStart, filterQMax = 0.7071f,
                    useVinylBrake = true, brakeStartP = 0.0f, brakeDurationMs = brakeMs,
                    style = chosenStyle, styleLabel = label, entryPoint = entryPoint, isMidCut = isMidTrackMix
                )
            }
            AiMixStyle.DROP_SWAP -> {
                val fadeMs = (beatMs * 4.0).roundToLong().coerceIn(1850L, 2750L)
                val tailMs = (dubEchoMs * 2.5f).roundToLong().coerceIn(750L, 1300L)
                TransitionPlan(
                    isShortBreak = true, fadeMs = fadeMs, tailMs = tailMs, matchSpeed = matchSp,
                    bassSwapStart = 0.02f, bassSwapEnd = 0.42f, midDipOut = 0.14f,
                    outHpfMaxHz = 3100f + rng.nextFloat() * 1400f, outHpfStartP = 0.04f, inLpfStartHz = 20000f,
                    useEchoOut = true, echoStartP = 0.28f, echoCutP = 0.64f,
                    echoDelayMs = dubEchoMs, echoFeedback = 0.56f, echoMaxWet = 0.44f,
                    inLpfEndP = 0.20f, inStartP = 0.62f, filterQMax = 1.92f,
                    style = chosenStyle, styleLabel = label, entryPoint = entryPoint, isMidCut = isMidTrackMix
                )
            }
            AiMixStyle.QUICK_CUT -> {
                val fadeMs = (beatMs * 4.2).roundToLong().coerceIn(1900L, 2900L)
                val tailMs = (dubEchoMs * 2.2f).roundToLong().coerceIn(600L, 1050L)
                TransitionPlan(
                    isShortBreak = true, fadeMs = fadeMs, tailMs = tailMs, matchSpeed = matchSp,
                    bassSwapStart = 0.12f, bassSwapEnd = 0.44f, midDipOut = 0.24f,
                    outHpfMaxHz = 1350f + rng.nextFloat() * 550f, outHpfStartP = 0.10f, inLpfStartHz = 20000f,
                    useEchoOut = true, echoStartP = 0.18f, echoCutP = 0.54f,
                    echoDelayMs = dubEchoMs, echoFeedback = 0.52f, echoMaxWet = 0.34f,
                    inLpfEndP = 0.30f, inStartP = 0.46f, filterQMax = 1.30f,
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
            val inFull = (inStart + 0.16f).coerceAtMost(0.95f)
            outP.bassGain = 1f; outP.midGain = 1f; outP.highGain = 1f
            outP.hpfFreqHz = 20f; outP.lpfFreqHz = 20000f; outP.filterQ = 0.7071f
            outP.dryGain = 1f - ss(inStart, (inStart + 0.12f).coerceAtMost(0.95f), x)
            outP.echoSend = 0.42f * ss(0.02f, 0.22f, x) * (1f - ss(0.28f, inStart, x))
            outP.echoWet = plan.echoMaxWet * ss(0.06f, 0.34f, x)
            inP.bassGain = 1f; inP.midGain = 1f; inP.highGain = 1f
            inP.hpfFreqHz = 20f; inP.lpfFreqHz = 20000f; inP.filterQ = 0.7071f
            inP.dryGain = 1f; inP.echoSend = 0f; inP.echoWet = 0f
            val outVol = 0.92f
            val inVol = sin(ss(inStart, inFull, x) * PI / 2.0).toFloat()
            return outVol to inVol
        }

        if (plan.isShortBreak) {
            val cut = plan.echoCutP
            val inStart = plan.inStartP
            val inFull = (inStart + when (plan.style) {
                AiMixStyle.DROP_SWAP -> 0.10f
                AiMixStyle.ECHO_DROP -> 0.14f
                else -> 0.24f
            }).coerceAtMost(0.94f)
            val sweepPos = ss(plan.outHpfStartP, cut, x)
            val resoBell = sin(sweepPos * PI).toFloat().coerceIn(0f, 1f)

            outP.bassGain = if (useBassSwap) (1f - ss(plan.bassSwapStart, (cut - 0.06f).coerceAtLeast(plan.bassSwapStart + 0.05f), x)) else 1f
            outP.midGain = 1f - plan.midDipOut * ss(0.10f, cut, x)
            outP.highGain = 1f
            outP.hpfFreqHz = if (plan.outHpfMaxHz > 30f) (20.0 * (plan.outHpfMaxHz / 20.0).pow(sweepPos.toDouble())).toFloat() else 20f
            outP.lpfFreqHz = 20000f
            outP.filterQ = 0.7071f + (plan.filterQMax - 0.7071f) * (0.35f + 0.65f * resoBell)

            // Crisp DJ dry-cut right on the beat so echo rings cleanly into open space
            val dryCutWidth = if (plan.style == AiMixStyle.ECHO_DROP || plan.style == AiMixStyle.DROP_SWAP) 0.06f else 0.14f
            outP.dryGain = 1f - ss((cut - dryCutWidth).coerceAtLeast(0.02f), cut, x)
            val sendLevel = if (plan.style == AiMixStyle.ECHO_DROP) 1.05f else 0.72f
            outP.echoSend = sendLevel * ss(plan.echoStartP, (cut - 0.12f).coerceAtLeast(plan.echoStartP + 0.04f), x) * (1f - ss((cut - 0.05f).coerceAtLeast(0.02f), cut, x))
            outP.echoWet = plan.echoMaxWet * ss(plan.echoStartP, cut, x)

            inP.bassGain = if (useBassSwap && plan.style == AiMixStyle.QUICK_CUT) (0.55f + 0.45f * ss(inStart, inFull, x)) else 1f
            inP.midGain = 1f; inP.highGain = 1f; inP.hpfFreqHz = 20f; inP.lpfFreqHz = 20000f; inP.filterQ = 0.7071f
            inP.dryGain = 1f; inP.echoSend = 0f; inP.echoWet = 0f

            val outVol = if (plan.style == AiMixStyle.ECHO_DROP) 0.92f else (1f - 0.22f * ss(cut, 1f, x))
            val inVol = sin(ss(inStart, inFull, x) * PI / 2.0).toFloat()
            return outVol to inVol
        }

        // Club blend styles: BASS_SWAP_LONG & FILTER_WASH
        if (useBassSwap) {
            outP.bassGain = 1f - ss(plan.bassSwapStart, plan.bassSwapEnd, x)
            inP.bassGain = ss((plan.bassSwapStart + 0.02f).coerceAtMost(0.90f), (plan.bassSwapEnd + 0.03f).coerceAtMost(0.96f), x)
        } else { outP.bassGain = 1f; inP.bassGain = 1f }

        val outSweep = ss(plan.outHpfStartP, if (plan.useEchoOut) plan.echoCutP else 0.96f, x)
        val inSweep = ss(0f, plan.inLpfEndP, x)
        val outQ = 0.7071f + (plan.filterQMax - 0.7071f) * sin(outSweep * PI).toFloat().coerceIn(0f, 1f)
        val inQ = 0.7071f + ((plan.filterQMax - 0.7071f) * 0.75f) * sin(inSweep * PI).toFloat().coerceIn(0f, 1f)

        outP.midGain = 1f - plan.midDipOut * ss(0.18f, 0.80f, x)
        inP.midGain = 0.88f + 0.12f * ss(0.10f, 0.50f, x)
        outP.highGain = 1f - 0.16f * ss(0.55f, 1.0f, x)
        inP.highGain = 0.86f + 0.14f * ss(0f, 0.35f, x)

        outP.hpfFreqHz = if (plan.outHpfMaxHz > 30f) (20.0 * (plan.outHpfMaxHz / 20.0).pow(outSweep.toDouble())).toFloat() else 20f
        outP.lpfFreqHz = 20000f
        outP.filterQ = outQ

        inP.hpfFreqHz = 20f
        inP.lpfFreqHz = if (plan.inLpfStartHz < 19000f) (plan.inLpfStartHz.toDouble() * (20000.0 / plan.inLpfStartHz).pow(inSweep.toDouble())).toFloat() else 20000f
        inP.filterQ = inQ
        inP.dryGain = 1f; inP.echoSend = 0f; inP.echoWet = 0f

        val outBase = cos(x * PI / 2.0).toFloat()
        val inVol = sin(x * PI / 2.0).toFloat()
        val outVol = if (plan.useEchoOut) {
            val cut = plan.echoCutP
            outP.echoSend = 0.78f * ss(plan.echoStartP, (cut - 0.08f).coerceAtLeast(plan.echoStartP + 0.04f), x) * (1f - ss((cut - 0.06f).coerceAtLeast(0.02f), cut, x))
            outP.echoWet = plan.echoMaxWet * ss(plan.echoStartP, cut, x)
            outP.dryGain = 1f - ss((cut - 0.12f).coerceAtLeast(0.02f), cut, x)
            maxOf(outBase, 0.76f * ss(plan.echoStartP, cut, x))
        } else {
            outP.echoSend = 0f; outP.echoWet = 0f; outP.dryGain = 1f; outBase
        }
        return outVol to inVol
    }
}
