package com.aidj.app

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import kotlin.math.*
import kotlin.random.Random

data class TransitionPlan(
    val isShortBreak: Boolean, val fadeMs: Long, val tailMs: Long, val matchSpeed: Float,
    val bassSwapStart: Float, val bassSwapEnd: Float, val midDipOut: Float,
    val outHpfMaxHz: Float, val outHpfStartP: Float, val inLpfStartHz: Float,
    val useEchoOut: Boolean, val echoStartP: Float, val echoCutP: Float,
    val echoDelayMs: Float, val echoFeedback: Float, val echoMaxWet: Float
)

object AutoMixPlanner {
    private fun parseCamelot(k: String): Pair<Int, Char>? {
        if (k.length < 2) return null
        val l = k.last().uppercaseChar(); if (l != 'A' && l != 'B') return null
        return k.dropLast(1).toIntOrNull()?.takeIf { it in 1..12 }?.let { it to l }
    }

    private fun camelotCompat(k1: String, k2: String): Int {
        val c1 = parseCamelot(k1) ?: return 1; val c2 = parseCamelot(k2) ?: return 1
        val st = (c2.first - c1.first + 12) % 12
        return when { c1.first == c2.first -> 3; (st == 1 || st == 11) && c1.second == c2.second -> 3; (st == 2 || st == 7) && c1.second == c2.second -> 2; else -> 0 }
    }

    private fun bestTempoMatch(curBpm: Float, nextBpm: Float): Pair<Float, Float> {
        if (curBpm <= 0f || nextBpm <= 0f) return 1f to 1f
        var bestSp = 1f; var bestD = Float.MAX_VALUE
        for (c in floatArrayOf(curBpm / nextBpm, curBpm / (nextBpm * 2f), curBpm / (nextBpm * 0.5f))) {
            val d = abs(c - 1f); if (d < bestD) { bestD = d; bestSp = c }
        }
        return bestSp to bestD
    }

    @Volatile private var lastLeadCurId = -1L
    @Volatile private var lastLeadNextId = -1L
    @Volatile private var lastLeadMs = 5300L

    fun estimateTriggerLeadMs(cur: Track, next: Track): Long {
        if (cur.id == lastLeadCurId && next.id == lastLeadNextId) return lastLeadMs
        val lead = plan(cur, next, true).fadeMs + 500L
        lastLeadCurId = cur.id
        lastLeadNextId = next.id
        lastLeadMs = lead
        return lead
    }

    fun waitForBeatPhaseMs(cur: Track, next: Track, curPosMs: Long, nextStartMs: Long): Long {
        if (cur.bpm <= 0f || next.bpm <= 0f || cur.beatMs < 0L || next.beatMs < 0L) return 0L
        val cp = 60_000.0 / cur.bpm.toDouble()
        val rawNp = 60_000.0 / next.bpm.toDouble()
        val np = when { next.bpm < cur.bpm * 0.72f -> rawNp * 0.5; next.bpm > cur.bpm * 1.38f -> rawNp * 2.0; else -> rawNp }
        val cPh = (((curPosMs - cur.beatMs) % cp) + cp) % cp / cp
        val nPh = (((nextStartMs - next.beatMs) % np) + np) % np / np
        val w = (((nPh - cPh + 1.0) % 1.0) * cp).roundToLong()
        return if (w in 12L..650L) w else 0L
    }

    fun plan(cur: Track, next: Track, tempoMatchEnabled: Boolean): TransitionPlan {
        val rng = Random((cur.id * 1000003L) xor (next.id * 2654435761L))
        val (bestSp, bpmDiff) = bestTempoMatch(cur.bpm, next.bpm)
        val compat = camelotCompat(cur.key, next.key)
        val eDelta = next.energy - cur.energy
        val incompat = cur.bpm <= 0f || next.bpm <= 0f || bpmDiff > 0.065f || (compat == 0 && abs(eDelta) > 0.30f)
        val refBpm = if (cur.bpm > 0f) cur.bpm.toDouble() else 124.0
        val beatMs = 60_000.0 / refBpm; val barMs = beatMs * 4.0
        val echoMs = (beatMs * if (refBpm >= 145.0) 1.0 else 0.5).toFloat().coerceIn(150f, 460f)

        if (incompat) {
            return TransitionPlan(
                isShortBreak = true, fadeMs = (beatMs * 4.5).roundToLong().coerceIn(2200L, 3100L),
                tailMs = (echoMs * 2.2f).roundToLong().coerceIn(600L, 1050L), matchSpeed = 1f,
                bassSwapStart = 0.08f, bassSwapEnd = 0.44f, midDipOut = 0.16f,
                outHpfMaxHz = 520f + rng.nextFloat() * 320f, outHpfStartP = 0.14f, inLpfStartHz = 20000f,
                useEchoOut = true, echoStartP = 0.18f, echoCutP = 0.62f,
                echoDelayMs = echoMs, echoFeedback = 0.38f + rng.nextFloat() * 0.06f, echoMaxWet = 0.26f + rng.nextFloat() * 0.08f
            )
        }
        val matchSp = if (tempoMatchEnabled) bestSp.coerceIn(0.94f, 1.06f) else 1f
        val barOpts = when { compat >= 2 && cur.bpm >= 148f -> intArrayOf(6, 8); compat >= 2 || cur.bpm >= 148f -> intArrayOf(4, 6); else -> intArrayOf(4) }
        val fadeMs = (barMs * barOpts[rng.nextInt(barOpts.size)]).roundToLong().coerceIn(4800L, 10800L)
        val (s0, s1) = when {
            next.introBass < 0.36f && cur.outroBass > 0.48f -> 0.46f to 0.72f
            cur.outroBass < 0.36f && next.introBass > 0.48f -> 0.22f to 0.48f
            else -> 0.34f to 0.62f
        }
        val rising = eDelta > 0.08f; val cooling = eDelta < -0.10f
        val outHpf = when {
            rising && rng.nextFloat() < 0.75f -> 480f + rng.nextFloat() * 320f
            cur.outroBass > 0.56f && rng.nextFloat() < 0.55f -> 360f + rng.nextFloat() * 260f
            else -> 20f
        }
        val wantEcho = rising && rng.nextFloat() < 0.45f
        return TransitionPlan(
            isShortBreak = false, fadeMs = fadeMs, tailMs = if (wantEcho) (echoMs * 2.0f).roundToLong().coerceIn(500L, 900L) else 0L,
            matchSpeed = matchSp, bassSwapStart = s0, bassSwapEnd = s1, midDipOut = if (compat <= 1) 0.18f else 0.10f,
            outHpfMaxHz = outHpf, outHpfStartP = 0.34f, inLpfStartHz = if (cooling && rng.nextFloat() < 0.35f) (7200f + rng.nextFloat() * 2800f) else 20000f,
            useEchoOut = wantEcho, echoStartP = 0.56f, echoCutP = 0.90f,
            echoDelayMs = echoMs, echoFeedback = 0.36f + rng.nextFloat() * 0.06f, echoMaxWet = 0.16f + rng.nextFloat() * 0.06f
        )
    }

    private fun ss(e0: Float, e1: Float, x: Float): Float {
        if (e1 <= e0) return if (x >= e1) 1f else 0f
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f); return t * t * (3f - 2f * t)
    }

    @OptIn(UnstableApi::class)
    fun applyAt(p: Float, plan: TransitionPlan, useBassSwap: Boolean, outP: DeckFxBridge, inP: DeckFxBridge): Pair<Float, Float> {
        val x = p.coerceIn(0f, 1f)
        outP.echoDelayMs = plan.echoDelayMs; outP.echoFeedback = plan.echoFeedback
        if (plan.isShortBreak) {
            val cut = plan.echoCutP
            outP.bassGain = if (useBassSwap) (1f - ss(0.06f, cut - 0.10f, x)) else 1f
            outP.midGain = 1f - 0.16f * ss(0.14f, cut, x); outP.highGain = 1f
            outP.hpfFreqHz = if (plan.outHpfMaxHz > 30f) (20.0 * (plan.outHpfMaxHz / 20.0).pow(ss(plan.outHpfStartP, cut, x).toDouble())).toFloat() else 20f
            outP.lpfFreqHz = 20000f
            outP.dryGain = 1f - ss(cut - 0.20f, cut, x)
            outP.echoSend = 0.56f * ss(plan.echoStartP, cut - 0.12f, x) * (1f - ss(cut - 0.08f, cut, x))
            outP.echoWet = plan.echoMaxWet * ss(plan.echoStartP, cut, x)
            inP.bassGain = if (useBassSwap) (0.45f + 0.55f * ss(0.42f, 0.72f, x)) else 1f
            inP.midGain = 1f; inP.highGain = 1f; inP.hpfFreqHz = 20f; inP.lpfFreqHz = 20000f
            inP.dryGain = 1f; inP.echoSend = 0f; inP.echoWet = 0f
            val outVol = 1f - 0.42f * ss(0.32f, 1f, x)
            val inVol = sin(ss(0.40f, 0.78f, x) * PI / 2.0).toFloat()
            return outVol to inVol
        }
        if (useBassSwap) {
            outP.bassGain = 1f - ss(plan.bassSwapStart, plan.bassSwapEnd, x)
            inP.bassGain = ss((plan.bassSwapStart + 0.03f).coerceAtMost(0.90f), (plan.bassSwapEnd + 0.05f).coerceAtMost(0.96f), x)
        } else { outP.bassGain = 1f; inP.bassGain = 1f }
        outP.midGain = 1f - plan.midDipOut * ss(0.24f, 0.84f, x); inP.midGain = 0.92f + 0.08f * ss(0.12f, 0.55f, x)
        outP.highGain = 1f - 0.12f * ss(0.60f, 1.0f, x); inP.highGain = 0.88f + 0.12f * ss(0f, 0.36f, x)
        outP.hpfFreqHz = if (plan.outHpfMaxHz > 30f) (20.0 * (plan.outHpfMaxHz / 20.0).pow(ss(plan.outHpfStartP, 0.96f, x).toDouble())).toFloat() else 20f
        outP.lpfFreqHz = 20000f; inP.hpfFreqHz = 20f
        inP.lpfFreqHz = if (plan.inLpfStartHz < 19000f) (plan.inLpfStartHz.toDouble() * (20000.0 / plan.inLpfStartHz).pow(ss(0f, 0.38f, x).toDouble())).toFloat() else 20000f
        inP.dryGain = 1f; inP.echoSend = 0f; inP.echoWet = 0f
        val outBase = cos(x * PI / 2.0).toFloat(); val inVol = sin(x * PI / 2.0).toFloat()
        val outVol = if (plan.useEchoOut) {
            val cut = plan.echoCutP
            outP.echoSend = 0.48f * ss(plan.echoStartP, cut - 0.10f, x) * (1f - ss(cut - 0.06f, cut, x))
            outP.echoWet = plan.echoMaxWet * ss(plan.echoStartP, cut, x)
            outP.dryGain = 1f - ss(cut - 0.18f, cut, x)
            maxOf(outBase, 0.42f * ss(plan.echoStartP, cut, x))
        } else { outP.echoSend = 0f; outP.echoWet = 0f; outP.dryGain = 1f; outBase }
        return outVol to inVol
    }
}
