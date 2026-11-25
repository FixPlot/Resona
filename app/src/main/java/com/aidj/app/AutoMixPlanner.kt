package com.aidj.app

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import kotlin.math.*
import kotlin.random.Random

enum class MixVolCurve { EQUAL_POWER, OVERLAP_SMOOTH, RISE_BREAK }

data class TransitionPlan(
    val isShortBreak: Boolean,
    val fadeMs: Long,
    val tailMs: Long,
    val matchSpeed: Float,
    val volCurve: MixVolCurve,
    val bassSwapStart: Float,
    val bassSwapEnd: Float,
    val midDipOut: Float,
    val highEarlyIn: Boolean,
    val outHpfMaxHz: Float,
    val outHpfStartP: Float,
    val inLpfStartHz: Float,
    val useEchoOut: Boolean,
    val echoStartP: Float,
    val echoCutP: Float,
    val echoDelayMs: Float,
    val echoFeedback: Float,
    val echoMaxWet: Float
)

object AutoMixPlanner {

    private fun parseCamelot(k: String): Pair<Int, Char>? {
        if (k.length < 2) return null
        val letter = k.last().uppercaseChar()
        if (letter != 'A' && letter != 'B') return null
        val num = k.dropLast(1).toIntOrNull() ?: return null
        return if (num in 1..12) num to letter else null
    }

    /** 3 = harmonic match, 2 = energy boost, 1 = unknown, 0 = clash */
    private fun camelotCompat(k1: String, k2: String): Int {
        val c1 = parseCamelot(k1) ?: return 1
        val c2 = parseCamelot(k2) ?: return 1
        val step = (c2.first - c1.first + 12) % 12
        return when {
            c1.first == c2.first -> 3
            (step == 1 || step == 11) && c1.second == c2.second -> 3
            (step == 2 || step == 7) && c1.second == c2.second -> 2
            else -> 0
        }
    }

    /** Matches normal, half-time (87 <-> 174) and double-time tempos cleanly */
    private fun bestTempoMatch(curBpm: Float, nextBpm: Float): Pair<Float, Float> {
        if (curBpm <= 0f || nextBpm <= 0f) return 1f to 1f
        val candidates = floatArrayOf(
            curBpm / nextBpm,
            curBpm / (nextBpm * 2f),
            curBpm / (nextBpm * 0.5f)
        )
        var bestSp = 1f
        var bestDiff = Float.MAX_VALUE
        for (c in candidates) {
            val d = abs(c - 1f)
            if (d < bestDiff) { bestDiff = d; bestSp = c }
        }
        return bestSp to bestDiff
    }

    /** Lightweight lead-time estimator for the playback ticker (before cueOut) */
    fun estimateTriggerLeadMs(cur: Track, next: Track): Long {
        val (_, bpmDiff) = bestTempoMatch(cur.bpm, next.bpm)
        val compat = camelotCompat(cur.key, next.key)
        val energyJump = abs(next.energy - cur.energy)
        val incompatible = cur.bpm <= 0f || next.bpm <= 0f || bpmDiff > 0.068f || (compat == 0 && energyJump > 0.28f)
        if (incompatible) {
            val refBpm = if (cur.bpm > 0f) cur.bpm.toDouble() else 120.0
            val beatMs = 60_000.0 / refBpm
            return (beatMs * 3.5).roundToLong().coerceIn(1800L, 3000L)
        }
        val barMs = 240_000.0 / cur.bpm.toDouble()
        val targetBars = when {
            compat >= 2 && cur.bpm >= 148f -> 8
            compat >= 2 -> 4
            cur.bpm >= 148f -> 4
            else -> 3
        }
        return (barMs * targetBars).roundToLong().coerceIn(4500L, 12500L)
    }

    /** Phase-aligns incoming cueIn so the downbeats/kicks lock onto the outgoing beat grid */
    fun alignCueInMs(cur: Track, next: Track, curPosMs: Long): Long {
        val baseCue = next.cueInMs.takeIf { it > 600L && it < next.durationMs - 15000L } ?: 0L
        if (cur.bpm <= 0f || next.bpm <= 0f || cur.beatMs < 0L || next.beatMs < 0L) return baseCue

        val curPeriod = 60_000.0 / cur.bpm.toDouble()
        val nextPeriod = 60_000.0 / next.bpm.toDouble()
        val curPhaseFrac = (((curPosMs - cur.beatMs) % curPeriod) + curPeriod) % curPeriod / curPeriod
        val nextPhaseFrac = (((baseCue - next.beatMs) % nextPeriod) + nextPeriod) % nextPeriod / nextPeriod

        var deltaFrac = (curPhaseFrac - nextPhaseFrac + 1.0) % 1.0
        if (deltaFrac > 0.72 && baseCue > (nextPeriod * 0.35).toLong()) {
            deltaFrac -= 1.0
        }
        val shifted = baseCue + (deltaFrac * nextPeriod).roundToLong()
        return shifted.coerceIn(0L, (next.durationMs - 15000L).coerceAtLeast(0L))
    }

    fun plan(cur: Track, next: Track, tempoMatchEnabled: Boolean): TransitionPlan {
        val rng = Random(System.nanoTime() xor (cur.id * 31L) xor next.id)
        val (bestSp, bpmDiff) = bestTempoMatch(cur.bpm, next.bpm)
        val compat = camelotCompat(cur.key, next.key)
        val energyDelta = next.energy - cur.energy
        val incompatible = cur.bpm <= 0f || next.bpm <= 0f || bpmDiff > 0.068f || (compat == 0 && abs(energyDelta) > 0.28f)

        val refBpm = if (cur.bpm > 0f) cur.bpm.toDouble() else 120.0
        val beatMs = 60_000.0 / refBpm
        val barMs = beatMs * 4.0

        // Branch A: Incompatible BPM/Key -> crisp Spotify-style 2-4 beat break with subtle echo wash
        if (incompatible) {
            val beats = if (cur.outroBass > 0.55f || rng.nextBoolean()) 4.0 else 3.0
            val fadeMs = (beatMs * beats).roundToLong().coerceIn(1700L, 3000L)
            val echoDiv = if (refBpm >= 145.0) 1.0 else if (rng.nextFloat() < 0.65f) 0.5 else 0.75
            val echoMs = (beatMs * echoDiv).toFloat().coerceIn(140f, 520f)
            val useHpf = rng.nextFloat() < 0.85f
            return TransitionPlan(
                isShortBreak = true,
                fadeMs = fadeMs,
                tailMs = (echoMs * 2.6f).roundToLong().coerceIn(750L, 1450L),
                matchSpeed = 1f,
                volCurve = MixVolCurve.RISE_BREAK,
                bassSwapStart = 0.15f,
                bassSwapEnd = 0.62f,
                midDipOut = 0.18f,
                highEarlyIn = false,
                outHpfMaxHz = if (useHpf) (950f + rng.nextFloat() * 850f) else 20f,
                outHpfStartP = 0.14f,
                inLpfStartHz = 20000f,
                useEchoOut = true,
                echoStartP = 0.22f,
                echoCutP = 0.68f + rng.nextFloat() * 0.08f,
                echoDelayMs = echoMs,
                echoFeedback = 0.44f + rng.nextFloat() * 0.08f,
                echoMaxWet = 0.40f + rng.nextFloat() * 0.10f
            )
        }

        // Branch B: Tempo-compatible -> procedural beat-aligned Spotify Mix blend
        val matchSp = if (tempoMatchEnabled) bestSp.coerceIn(0.935f, 1.065f) else 1f
        val barOptions = when {
            compat >= 2 && cur.bpm >= 148f -> intArrayOf(6, 8, 8, 10)
            compat >= 2 -> intArrayOf(4, 4, 6, 8)
            cur.bpm >= 148f -> intArrayOf(4, 6)
            else -> intArrayOf(2, 4)
        }
        val chosenBars = barOptions[rng.nextInt(barOptions.size)]
        val fadeMs = (barMs * chosenBars).roundToLong().coerceIn(4200L, 13200L)

        // Procedural bass swap point based on real intro/outro low-end density
        val (swapStart, swapEnd) = when {
            next.introBass < 0.36f && cur.outroBass > 0.45f -> {
                val s = 0.50f + rng.nextFloat() * 0.12f
                s to (s + 0.20f).coerceAtMost(0.88f)
            }
            cur.outroBass < 0.36f && next.introBass > 0.45f -> {
                val s = 0.18f + rng.nextFloat() * 0.12f
                s to (s + 0.22f)
            }
            else -> {
                val s = 0.34f + rng.nextFloat() * 0.16f
                s to (s + 0.16f + rng.nextFloat() * 0.10f)
            }
        }

        val risingEnergy = energyDelta > 0.07f
        val coolingEnergy = energyDelta < -0.09f

        // Tasteful Spotify-style HPF sweep out (stronger on rises / dense outros, gentle or off on chill blends)
        val outHpfMax = when {
            risingEnergy && rng.nextFloat() < 0.85f -> 1400f + rng.nextFloat() * 1100f
            cur.outroBass > 0.52f && rng.nextFloat() < 0.72f -> 850f + rng.nextFloat() * 950f
            !coolingEnergy && rng.nextFloat() < 0.45f -> 520f + rng.nextFloat() * 580f
            else -> 20f
        }

        // Gentle warm LPF opening on incoming track when cooling down or ambient
        val inLpfStart = if ((coolingEnergy || next.introBass < 0.38f) && rng.nextFloat() < 0.42f) {
            2400f + rng.nextFloat() * 1800f
        } else 20000f

        // Subtle BPM-synced Echo Wash tail when rising into energy or cutting a dense outro
        val wantEcho = (risingEnergy && rng.nextFloat() < 0.65f) ||
            (cur.outroBass > 0.58f && rng.nextFloat() < 0.45f) ||
            (compat == 0 && rng.nextFloat() < 0.50f)
        val echoDiv = if (refBpm >= 145.0) 1.0 else if (rng.nextFloat() < 0.7f) 0.5 else 0.75
        val echoMs = (beatMs * echoDiv).toFloat().coerceIn(140f, 520f)

        val volCurve = when {
            wantEcho && risingEnergy -> MixVolCurve.RISE_BREAK
            compat >= 2 && rng.nextFloat() < 0.55f -> MixVolCurve.OVERLAP_SMOOTH
            else -> MixVolCurve.EQUAL_POWER
        }

        return TransitionPlan(
            isShortBreak = false,
            fadeMs = fadeMs,
            tailMs = if (wantEcho) (echoMs * 2.4f).roundToLong().coerceIn(650L, 1250L) else 0L,
            matchSpeed = matchSp,
            volCurve = volCurve,
            bassSwapStart = swapStart,
            bassSwapEnd = swapEnd,
            midDipOut = if (compat <= 1) (0.24f + rng.nextFloat() * 0.14f) else (0.12f + rng.nextFloat() * 0.12f),
            highEarlyIn = next.introBass < 0.55f || rng.nextBoolean(),
            outHpfMaxHz = outHpfMax,
            outHpfStartP = 0.24f + rng.nextFloat() * 0.22f,
            inLpfStartHz = inLpfStart,
            useEchoOut = wantEcho,
            echoStartP = 0.58f + rng.nextFloat() * 0.10f,
            echoCutP = 0.84f + rng.nextFloat() * 0.08f,
            echoDelayMs = echoMs,
            echoFeedback = 0.42f + rng.nextFloat() * 0.10f,
            echoMaxWet = 0.28f + rng.nextFloat() * 0.12f
        )
    }

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        if (e1 <= e0) return if (x >= e1) 1f else 0f
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Applies all DSP parameters for normalized progress p in 0..1; returns (outVol, inVol) */
    @OptIn(UnstableApi::class)
    fun applyAt(
        p: Float,
        plan: TransitionPlan,
        useBassSwap: Boolean,
        outP: BassSwapAudioProcessor,
        inP: BassSwapAudioProcessor
    ): Pair<Float, Float> {
        val x = p.coerceIn(0f, 1f)
        outP.echoDelayMs = plan.echoDelayMs
        outP.echoFeedback = plan.echoFeedback

        if (plan.isShortBreak) {
            val cut = plan.echoCutP
            val dryOut = 1f - smoothstep(cut - 0.16f, cut, x)
            outP.dryGain = dryOut
            outP.bassGain = if (useBassSwap) (1f - 0.85f * smoothstep(0.10f, cut - 0.04f, x)) else 1f
            outP.midGain = 1f - plan.midDipOut * smoothstep(0.18f, cut, x)
            outP.highGain = 1f
            outP.hpfFreqHz = if (plan.outHpfMaxHz > 30f) {
                val t = smoothstep(plan.outHpfStartP, cut, x)
                (20.0 * (plan.outHpfMaxHz / 20.0).pow(t.toDouble())).toFloat()
            } else 20f
            outP.echoSend = 0.68f * smoothstep(plan.echoStartP, cut - 0.10f, x) * (1f - smoothstep(cut - 0.06f, cut, x))
            outP.echoWet = plan.echoMaxWet * smoothstep(plan.echoStartP, cut, x)

            val inStart = (cut - 0.14f).coerceAtLeast(0.40f)
            val inFrac = smoothstep(inStart, (inStart + 0.24f).coerceAtMost(0.98f), x)
            inP.dryGain = 1f; inP.echoSend = 0f; inP.echoWet = 0f
            inP.hpfFreqHz = 20f; inP.lpfFreqHz = 20000f
            inP.bassGain = if (useBassSwap) (0.35f + 0.65f * smoothstep(cut - 0.06f, (cut + 0.12f).coerceAtMost(0.98f), x)) else 1f
            inP.midGain = 1f; inP.highGain = 1f

            val outVol = 1f - 0.18f * smoothstep(0.30f, 1f, x)
            val inVol = sin(inFrac * PI / 2.0).toFloat()
            return outVol to inVol
        }

        // Musical beat-aligned blend
        if (useBassSwap) {
            outP.bassGain = 1f - smoothstep(plan.bassSwapStart, plan.bassSwapEnd, x)
            inP.bassGain = smoothstep((plan.bassSwapStart + 0.04f).coerceAtMost(0.92f), (plan.bassSwapEnd + 0.06f).coerceAtMost(0.98f), x)
        } else {
            outP.bassGain = 1f; inP.bassGain = 1f
        }

        outP.midGain = 1f - plan.midDipOut * smoothstep(0.22f, 0.82f, x)
        inP.midGain = 0.86f + 0.14f * smoothstep(0.14f, 0.62f, x)
        outP.highGain = 1f - 0.16f * smoothstep(0.55f, 1.0f, x)
        inP.highGain = if (plan.highEarlyIn) {
            0.78f + 0.22f * smoothstep(0f, 0.34f, x)
        } else {
            0.62f + 0.38f * smoothstep(0.06f, 0.54f, x)
        }

        outP.hpfFreqHz = if (plan.outHpfMaxHz > 30f) {
            val endP = if (plan.useEchoOut) plan.echoCutP else 0.98f
            val t = smoothstep(plan.outHpfStartP, endP, x)
            (20.0 * (plan.outHpfMaxHz / 20.0).pow(t.toDouble())).toFloat()
        } else 20f
        outP.lpfFreqHz = 20000f

        inP.hpfFreqHz = 20f
        inP.lpfFreqHz = if (plan.inLpfStartHz < 19000f) {
            val t = smoothstep(0f, 0.56f, x)
            (plan.inLpfStartHz.toDouble() * (20000.0 / plan.inLpfStartHz).pow(t.toDouble())).toFloat()
        } else 20000f
        inP.dryGain = 1f; inP.echoSend = 0f; inP.echoWet = 0f

        var outVol: Float
        val inVol: Float
        when (plan.volCurve) {
            MixVolCurve.EQUAL_POWER -> {
                outVol = cos(x * PI / 2.0).toFloat()
                inVol = sin(x * PI / 2.0).toFloat()
            }
            MixVolCurve.OVERLAP_SMOOTH -> {
                outVol = 1f - smoothstep(0.42f, 1.0f, x)
                inVol = smoothstep(0.0f, 0.48f, x)
            }
            MixVolCurve.RISE_BREAK -> {
                outVol = 1f - 0.25f * smoothstep(0.40f, 0.95f, x)
                inVol = sin(smoothstep(0.0f, 0.72f, x) * PI / 2.0).toFloat()
            }
        }

        if (plan.useEchoOut) {
            val cut = plan.echoCutP
            outP.echoSend = 0.60f * smoothstep(plan.echoStartP, cut - 0.08f, x) * (1f - smoothstep(cut - 0.05f, cut, x))
            outP.echoWet = plan.echoMaxWet * smoothstep(plan.echoStartP, cut, x)
            outP.dryGain = 1f - smoothstep(cut - 0.14f, cut, x)
            outVol = maxOf(outVol, 0.76f)
        } else {
            outP.echoSend = 0f; outP.echoWet = 0f; outP.dryGain = 1f
        }

        return outVol to inVol
    }
}
