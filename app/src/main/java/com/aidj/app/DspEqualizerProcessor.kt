package com.aidj.app

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.*

@OptIn(UnstableApi::class)
class DspEqualizerProcessor(
    private val deckLane: Int = 0,
    private val isPrimaryDeck: () -> Boolean = { true }
) : BaseAudioProcessor() {

    @Volatile var inputGain: Float = 1.0f
    @Volatile var spectrumGain: Float = 1.0f

    companion object {
        private const val MAX_FILTERS = 34
        private const val PEAK_Q = 1.65
        private const val DB_TO_LN = 0.11512925464970229
        private const val COMP_KNEE_DB = 4.0
        private val IDENTITY = BiquadCoeffs(1.0, 0.0, 0.0, 0.0, 0.0)

        data class BiquadCoeffs(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double)

        class ChannelBank(
            val count: Int,
            val b0: DoubleArray, val b1: DoubleArray, val b2: DoubleArray,
            val a1: DoubleArray, val a2: DoubleArray
        )

        data class StereoBank(val left: ChannelBank, val right: ChannelBank)

        private fun calcMatchedPeaking(fc: Double, gainDb: Double, q: Double, fs: Double): BiquadCoeffs? {
            val w0 = 2.0 * PI * fc.coerceIn(20.0, fs * 0.485) / fs
            val g = 10.0.pow(gainDb / 20.0)
            val rtG = sqrt(g)
            val qd = 1.0 / (2.0 * q * rtG)
            val a2 = exp(-2.0 * qd * w0)
            val a1 = if (qd <= 1.0) {
                -2.0 * exp(-qd * w0) * cos(w0 * sqrt(1.0 - qd * qd))
            } else {
                -2.0 * exp(-qd * w0) * cosh(w0 * sqrt(qd * qd - 1.0))
            }
            val a0Sq = (1.0 + a1 + a2).let { it * it }
            val a1Sq = (1.0 - a1 + a2).let { it * it }
            val a2Term = -4.0 * a2
            val sHalf = sin(w0 * 0.5)
            val phi1 = sHalf * sHalf
            val phi0 = 1.0 - phi1
            val phi2 = 4.0 * phi0 * phi1
            if (phi2 < 1e-8) return null

            val omNyq = PI / w0
            val u = 1.0 - omNyq * omNyq
            val v = omNyq / q
            val nyqMagSq = (u * u + g * v * v) / (u * u + (v * v) / g)
            val b0Sq = a0Sq
            val b1Sq = a1Sq * nyqMagSq
            val numW0 = g * g * (a0Sq * phi0 + a1Sq * phi1 + a2Term * phi2)
            val b2Term = (numW0 - b0Sq * phi0 - b1Sq * phi1) / phi2

            val rtB0 = sqrt(b0Sq.coerceAtLeast(0.0))
            val rtB1 = sqrt(b1Sq.coerceAtLeast(0.0))
            val wSum = 0.5 * (rtB0 + rtB1)
            val disc = wSum * wSum + b2Term
            if (disc < 0.0) return null
            val sd = sqrt(disc)
            val b0 = 0.5 * (wSum + sd)
            val b2 = 0.5 * (wSum - sd)
            val b1 = 0.5 * (rtB0 - rtB1)
            if (!b0.isFinite() || !b1.isFinite() || !b2.isFinite() || !a1.isFinite() || !a2.isFinite()) return null
            return BiquadCoeffs(b0, b1, b2, a1, a2)
        }

        private fun calcMatchedHighShelf(fc: Double, gainDb: Double, q: Double, fs: Double): BiquadCoeffs? {
            val w0 = 2.0 * PI * fc.coerceIn(20.0, fs * 0.485) / fs
            val a = 10.0.pow(gainDb / 40.0)
            val wp = min(w0 * sqrt(a), PI * 0.96)
            val zeta = 1.0 / (2.0 * q.coerceIn(0.35, 4.0))
            val a2 = exp(-2.0 * zeta * wp)
            val a1 = if (zeta <= 1.0) {
                -2.0 * exp(-zeta * wp) * cos(wp * sqrt(1.0 - zeta * zeta))
            } else {
                -2.0 * exp(-zeta * wp) * cosh(wp * sqrt(zeta * zeta - 1.0))
            }
            val a0Sq = (1.0 + a1 + a2).let { it * it }
            val a1Sq = (1.0 - a1 + a2).let { it * it }
            val a2Term = -4.0 * a2
            val sHalf = sin(w0 * 0.5)
            val phi1 = sHalf * sHalf
            val phi0 = 1.0 - phi1
            val phi2 = 4.0 * phi0 * phi1
            if (phi2 < 1e-8) return null

            val om = PI / w0
            val om2 = om * om
            val qTerm = a * om2 / (q * q)
            val nyqNum = (1.0 - a * om2).let { it * it } + qTerm
            val nyqDen = (a - om2).let { it * it } + qTerm
            val nyqMagSq = (a * a) * (nyqNum / nyqDen.coerceAtLeast(1e-12))

            val b0Sq = a0Sq
            val b1Sq = a1Sq * nyqMagSq
            val numW0 = (a * a) * (a0Sq * phi0 + a1Sq * phi1 + a2Term * phi2)
            val b2Term = (numW0 - b0Sq * phi0 - b1Sq * phi1) / phi2

            val rtB0 = sqrt(b0Sq.coerceAtLeast(0.0))
            val rtB1 = sqrt(b1Sq.coerceAtLeast(0.0))
            val wSum = 0.5 * (rtB0 + rtB1)
            val disc = wSum * wSum + b2Term
            if (disc < 0.0) return null
            val sd = sqrt(disc)
            val b0 = 0.5 * (wSum + sd)
            val b2 = 0.5 * (wSum - sd)
            val b1 = 0.5 * (rtB0 - rtB1)
            if (!b0.isFinite() || !b1.isFinite() || !b2.isFinite() || !a1.isFinite() || !a2.isFinite()) return null
            return BiquadCoeffs(b0, b1, b2, a1, a2)
        }

        fun calcBiquad(
            type: EqFilterType,
            freqHz: Double,
            gainDb: Double,
            q: Double,
            fs: Double,
            filterMode: EqFilterMode = EqFilterMode.CLASSIC_RBJ
        ): BiquadCoeffs? {
            val fc = freqHz.coerceIn(20.0, fs * 0.485)
            val qSafe = q.coerceIn(0.1, 12.0)
            val w0 = 2.0 * PI * fc.coerceAtMost(fs * 0.45) / fs
            val cs = cos(w0); val sn = sin(w0)
            val useMatched = filterMode == EqFilterMode.MATCHED_VICANEK
            return when (type) {
                EqFilterType.PEAKING -> {
                    if (abs(gainDb) < 0.04) return null
                    (if (useMatched) calcMatchedPeaking(fc, gainDb, qSafe, fs) else null) ?: run {
                        val a = 10.0.pow(gainDb / 40.0); val alpha = sn / (2.0 * qSafe); val a0 = 1.0 + alpha / a
                        BiquadCoeffs((1.0 + alpha * a) / a0, (-2.0 * cs) / a0, (1.0 - alpha * a) / a0, (-2.0 * cs) / a0, (1.0 - alpha / a) / a0)
                    }
                }
                EqFilterType.LOW_SHELF -> {
                    if (abs(gainDb) < 0.04) return null
                    val a = 10.0.pow(gainDb / 40.0); val alpha = sn / (2.0 * qSafe); val t = 2.0 * sqrt(a) * alpha
                    val a0 = (a + 1.0) + (a - 1.0) * cs + t
                    BiquadCoeffs((a * ((a + 1.0) - (a - 1.0) * cs + t)) / a0, (2.0 * a * ((a - 1.0) - (a + 1.0) * cs)) / a0, (a * ((a + 1.0) - (a - 1.0) * cs - t)) / a0, (-2.0 * ((a - 1.0) + (a + 1.0) * cs)) / a0, ((a + 1.0) + (a - 1.0) * cs - t) / a0)
                }
                EqFilterType.HIGH_SHELF -> {
                    if (abs(gainDb) < 0.04) return null
                    (if (useMatched) calcMatchedHighShelf(fc, gainDb, qSafe, fs) else null) ?: run {
                        val a = 10.0.pow(gainDb / 40.0); val alpha = sn / (2.0 * qSafe); val t = 2.0 * sqrt(a) * alpha
                        val a0 = (a + 1.0) - (a - 1.0) * cs + t
                        BiquadCoeffs((a * ((a + 1.0) + (a - 1.0) * cs + t)) / a0, (-2.0 * a * ((a - 1.0) + (a + 1.0) * cs)) / a0, (a * ((a + 1.0) + (a - 1.0) * cs - t)) / a0, (2.0 * ((a - 1.0) - (a + 1.0) * cs)) / a0, ((a + 1.0) - (a - 1.0) * cs - t) / a0)
                    }
                }
                EqFilterType.LOW_PASS -> {
                    val alpha = sn / (2.0 * qSafe); val a0 = 1.0 + alpha
                    BiquadCoeffs(((1.0 - cs) / 2.0) / a0, (1.0 - cs) / a0, ((1.0 - cs) / 2.0) / a0, (-2.0 * cs) / a0, (1.0 - alpha) / a0)
                }
                EqFilterType.HIGH_PASS -> {
                    val alpha = sn / (2.0 * qSafe); val a0 = 1.0 + alpha
                    BiquadCoeffs(((1.0 + cs) / 2.0) / a0, (-(1.0 + cs)) / a0, ((1.0 + cs) / 2.0) / a0, (-2.0 * cs) / a0, (1.0 - alpha) / a0)
                }
                EqFilterType.BAND_PASS -> {
                    val alpha = sn / (2.0 * qSafe); val a0 = 1.0 + alpha
                    BiquadCoeffs(alpha / a0, 0.0, -alpha / a0, (-2.0 * cs) / a0, (1.0 - alpha) / a0)
                }
            }
        }

        private fun buildToneShelf(
            isBass: Boolean,
            gainDb: Double,
            freqHz: Double,
            slopeQ: Double,
            fs: Double,
            filterMode: EqFilterMode = EqFilterMode.CLASSIC_RBJ
        ): BiquadCoeffs? {
            if (abs(gainDb) < 0.04) return null
            val fc = freqHz.coerceIn(25.0, fs * 0.47)
            val a = 10.0.pow(gainDb / 40.0)
            val s = slopeQ.coerceIn(0.4, 1.5)
            val qEff = 1.0 / sqrt(((a + 1.0 / a) * (1.0 / s - 1.0) + 2.0).coerceAtLeast(0.05))
            if (!isBass && filterMode == EqFilterMode.MATCHED_VICANEK) {
                calcMatchedHighShelf(fc, gainDb, qEff, fs)?.let { return it }
            }
            val w0 = 2.0 * PI * fc.coerceAtMost(fs * 0.44) / fs
            val cs = cos(w0); val sn = sin(w0)
            val alpha = (sn / 2.0) * sqrt(((a + 1.0 / a) * (1.0 / s - 1.0) + 2.0).coerceAtLeast(0.01))
            val t = 2.0 * sqrt(a) * alpha
            return if (isBass) {
                val a0 = (a + 1.0) + (a - 1.0) * cs + t
                BiquadCoeffs((a * ((a + 1.0) - (a - 1.0) * cs + t)) / a0, (2.0 * a * ((a - 1.0) - (a + 1.0) * cs)) / a0, (a * ((a + 1.0) - (a - 1.0) * cs - t)) / a0, (-2.0 * ((a - 1.0) + (a + 1.0) * cs)) / a0, ((a + 1.0) + (a - 1.0) * cs - t) / a0)
            } else {
                val a0 = (a + 1.0) - (a - 1.0) * cs + t
                BiquadCoeffs((a * ((a + 1.0) + (a - 1.0) * cs + t)) / a0, (-2.0 * a * ((a - 1.0) + (a + 1.0) * cs)) / a0, (a * ((a + 1.0) + (a - 1.0) * cs - t)) / a0, (2.0 * ((a - 1.0) - (a + 1.0) * cs)) / a0, ((a + 1.0) - (a - 1.0) * cs - t) / a0)
            }
        }

        private fun packBank(list: List<BiquadCoeffs>): ChannelBank {
            val n = list.size.coerceAtMost(MAX_FILTERS)
            val b0 = DoubleArray(n); val b1 = DoubleArray(n); val b2 = DoubleArray(n)
            val a1 = DoubleArray(n); val a2 = DoubleArray(n)
            for (i in 0 until n) { val c = list[i]; b0[i] = c.b0; b1[i] = c.b1; b2[i] = c.b2; a1[i] = c.a1; a2[i] = c.a2 }
            return ChannelBank(n, b0, b1, b2, a1, a2)
        }

        fun buildStereoBank(cfg: EqConfig, sampleRate: Int): StereoBank {
            val fs = sampleRate.coerceAtLeast(8000).toDouble()
            val fm = cfg.eqFilterMode
            val leftList = ArrayList<BiquadCoeffs>(16)
            val rightList = ArrayList<BiquadCoeffs>(16)
            if (cfg.eqEnabled) {
                if (cfg.mode == EqMode.GRAPHIC) {
                    for (i in 0 until 10) {
                        val c = calcBiquad(EqFilterType.PEAKING, EqStore.BAND_FREQS[i], cfg.bands.getOrElse(i) { 0f }.toDouble(), PEAK_Q, fs, fm) ?: IDENTITY
                        leftList.add(c); rightList.add(c)
                    }
                } else {
                    for (b in cfg.parametricBands.take(EqStore.MAX_PARAMETRIC_BANDS)) {
                        val c = calcBiquad(b.type, b.freqHz.toDouble(), b.gainDb.toDouble(), b.q.toDouble(), fs, fm) ?: IDENTITY
                        if (b.channel == EqChannel.STEREO || b.channel == EqChannel.LEFT) leftList.add(c)
                        if (b.channel == EqChannel.STEREO || b.channel == EqChannel.RIGHT) rightList.add(c)
                    }
                }
            }
            if (cfg.toneEnabled) {
                val bs = buildToneShelf(true, cfg.bassDb.toDouble(), cfg.bassFreqHz.toDouble(), cfg.bassQ.toDouble(), fs, fm) ?: IDENTITY
                val ts = buildToneShelf(false, cfg.trebleDb.toDouble(), cfg.trebleFreqHz.toDouble(), cfg.trebleQ.toDouble(), fs, fm) ?: IDENTITY
                leftList.add(bs); rightList.add(bs); leftList.add(ts); rightList.add(ts)
            }
            return StereoBank(packBank(leftList), packBank(rightList))
        }

        private fun biquadMagDb(b0: Double, b1: Double, b2: Double, a1: Double, a2: Double, c1: Double, s1: Double, c2: Double, s2: Double): Double {
            val nRe = b0 + b1 * c1 + b2 * c2; val nIm = -b1 * s1 - b2 * s2
            val dRe = 1.0 + a1 * c1 + a2 * c2; val dIm = -a1 * s1 - a2 * s2
            val magSq = (nRe * nRe + nIm * nIm) / (dRe * dRe + dIm * dIm).coerceAtLeast(1e-18)
            return 10.0 * log10(magSq.coerceAtLeast(1e-12))
        }

        private fun computePeakBoostDb(bank: StereoBank, sampleRate: Int): Double {
            if (bank.left.count == 0 && bank.right.count == 0) return 0.0
            val fs = sampleRate.coerceAtLeast(8000).toDouble()
            val maxF = min(19500.0, fs * 0.46)
            val ratio = maxF / 24.0
            var peak = 0.0
            for (p in 0 until 96) {
                val freq = 24.0 * ratio.pow(p / 95.0)
                val w = 2.0 * PI * freq / fs
                val c1 = cos(w); val s1 = sin(w); val c2 = cos(2.0 * w); val s2 = sin(2.0 * w)
                var dbL = 0.0; val lb = bank.left
                for (k in 0 until lb.count) dbL += biquadMagDb(lb.b0[k], lb.b1[k], lb.b2[k], lb.a1[k], lb.a2[k], c1, s1, c2, s2)
                var dbR = 0.0; val rb = bank.right
                for (k in 0 until rb.count) dbR += biquadMagDb(rb.b0[k], rb.b1[k], rb.b2[k], rb.a1[k], rb.a2[k], c1, s1, c2, s2)
                val m = max(dbL, dbR); if (m > peak) peak = m
            }
            return peak
        }

        fun computeNeededDvcHeadroomDb(cfg: EqConfig, sampleRate: Int = 48000): Float {
            val eqOrTone = cfg.eqEnabled || cfg.toneEnabled
            val peakBoost = if (eqOrTone) computePeakBoostDb(buildStereoBank(cfg, sampleRate), sampleRate) else 0.0
            val pre = if (eqOrTone) cfg.preampDb.toDouble() else 0.0
            val outBoost = cfg.outputBoostDb.toDouble().coerceAtLeast(0.0)
            val compBoost = if (cfg.compEnabled) (cfg.compGainDb.toDouble() * 0.5).coerceAtLeast(0.0) else 0.0
            val totalNeed = peakBoost + pre + outBoost + compBoost
            return when (cfg.dvcHeadroomMode) {
                DvcHeadroomMode.AUTO -> if (totalNeed > 0.1) (totalNeed + 0.5).coerceIn(1.0, 16.0).toFloat() else 0f
                else -> if (totalNeed > 0.1 || eqOrTone || cfg.compEnabled || outBoost > 0.05) cfg.dvcHeadroomMode.fixedDb else 0f
            }
        }

        fun computeAutoPreampCutDb(cfg: EqConfig, sampleRate: Int = 48000): Float {
            val eqOrTone = cfg.eqEnabled || cfg.toneEnabled
            if (!eqOrTone) return 0f
            val mult = when (cfg.autoPreampMode) {
                AutoPreampMode.OFF -> 0.0
                AutoPreampMode.HALF -> 0.5
                AutoPreampMode.FULL -> 1.0
            }
            if (mult <= 0.0) return 0f
            val dvcHead = if (cfg.dvcEnabled && DvcManager.isDvcActive) DvcManager.activeHeadroomDb.toDouble().coerceAtLeast(0.0) else 0.0
            val over = cfg.preampDb.toDouble() + computePeakBoostDb(buildStereoBank(cfg, sampleRate), sampleRate) + cfg.outputBoostDb.toDouble().coerceAtLeast(0.0) - dvcHead
            return if (over > 0.0) (over * mult).toFloat() else 0f
        }

        fun computeBandCurve(
            band: EqBand,
            points: Int = 72,
            filterMode: EqFilterMode = EqFilterMode.CLASSIC_RBJ,
            sampleRate: Int = 48000
        ): FloatArray {
            val fs = sampleRate.coerceAtLeast(8000).toDouble()
            val c = calcBiquad(band.type, band.freqHz.toDouble(), band.gainDb.toDouble(), band.q.toDouble(), fs, filterMode) ?: return FloatArray(points)
            return FloatArray(points) { p ->
                val freq = 20.0 * 1000.0.pow(p.toDouble() / (points - 1).coerceAtLeast(1))
                val w = 2.0 * PI * freq / fs
                biquadMagDb(c.b0, c.b1, c.b2, c.a1, c.a2, cos(w), sin(w), cos(2.0 * w), sin(2.0 * w)).toFloat()
            }
        }

        fun computeResponseCurve(cfg: EqConfig, points: Int = 72, sampleRate: Int = 48000): FloatArray {
            val fs = sampleRate.coerceAtLeast(8000).toDouble()
            val fm = cfg.eqFilterMode
            val list = ArrayList<BiquadCoeffs>(16)
            if (cfg.eqEnabled) {
                if (cfg.mode == EqMode.GRAPHIC) {
                    for (i in 0 until 10) calcBiquad(EqFilterType.PEAKING, EqStore.BAND_FREQS[i], cfg.bands.getOrElse(i) { 0f }.toDouble(), PEAK_Q, fs, fm)?.let { list.add(it) }
                } else {
                    for (b in cfg.parametricBands.take(EqStore.MAX_PARAMETRIC_BANDS)) calcBiquad(b.type, b.freqHz.toDouble(), b.gainDb.toDouble(), b.q.toDouble(), fs, fm)?.let { list.add(it) }
                }
            }
            if (cfg.toneEnabled) {
                buildToneShelf(true, cfg.bassDb.toDouble(), cfg.bassFreqHz.toDouble(), cfg.bassQ.toDouble(), fs, fm)?.let { list.add(it) }
                buildToneShelf(false, cfg.trebleDb.toDouble(), cfg.trebleFreqHz.toDouble(), cfg.trebleQ.toDouble(), fs, fm)?.let { list.add(it) }
            }
            val preamp = if (cfg.eqEnabled || cfg.toneEnabled) cfg.preampDb.toDouble() else 0.0
            return FloatArray(points) { p ->
                val freq = 20.0 * 1000.0.pow(p.toDouble() / (points - 1).coerceAtLeast(1))
                val w = 2.0 * PI * freq / fs
                val c1 = cos(w); val s1 = sin(w); val c2 = cos(2.0 * w); val s2 = sin(2.0 * w)
                var db = preamp
                for (c in list) db += biquadMagDb(c.b0, c.b1, c.b2, c.a1, c.a2, c1, s1, c2, s2)
                db.toFloat()
            }
        }
    }

    private var sampleRate = 48000
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT
    private var appliedVersion = -1L
    private var appliedDvcVersion = -1L
    private var dvcHeadroomDb = 0.0
    private var targetDvcGain = 1.0
    private var curDvcGain = 1.0
    private var targetDvcCeilLin = 1.0
    private var curDvcCeilLin = 1.0
    private var lastCfg = EqConfig()
    private var cachedPeakBoostDb = 0.0
    private var lastAutoPreInGain = 1.0

    private var hasAnyEffect = false
    private var wasProcessing = false
    private var limiterEnabled = true
    private var limCeiling = 0.94406
    private var softKnee = 0.985
    private var targetPreampGain = 1.0
    private var targetOutBoost = 1.0
    private var targetStereoWidth = 1.0
    private var targetBalanceL = 1.0
    private var targetBalanceR = 1.0
    private var curInputGain = 1.0
    private var curPreampGain = 1.0
    private var curOutBoost = 1.0
    private var curStereoWidth = 1.0
    private var curBalanceL = 1.0
    private var curBalanceR = 1.0
    private var paramSmooth = 0.002
    private var coeffSmooth = 0.005
    private var coeffRampLeft = 0

    private var curLCount = 0; private var curRCount = 0
    private val curLB0 = DoubleArray(MAX_FILTERS); private val curLB1 = DoubleArray(MAX_FILTERS); private val curLB2 = DoubleArray(MAX_FILTERS)
    private val curLA1 = DoubleArray(MAX_FILTERS); private val curLA2 = DoubleArray(MAX_FILTERS)
    private val curRB0 = DoubleArray(MAX_FILTERS); private val curRB1 = DoubleArray(MAX_FILTERS); private val curRB2 = DoubleArray(MAX_FILTERS)
    private val curRA1 = DoubleArray(MAX_FILTERS); private val curRA2 = DoubleArray(MAX_FILTERS)
    private var stereoBank = buildStereoBank(EqConfig(), 48000)
    private var lastMode = EqMode.GRAPHIC

    private var dcR = 0.9993
    private var dcX = DoubleArray(2); private var dcY = DoubleArray(2)
    private var ditherEnabled = true
    private var rngState: Long = 0x2545F4914F6CDD1DL xor System.nanoTime()

    private var compEnabled = false
    private var compAtt = 0.01; private var compRel = 0.001; private var compRmsAlpha = 0.002
    private var compRatio = 2.0; private var compThreshDb = -15.0; private var compMakeupDb = 0.0
    private var compScAlpha = 1.0; private var compScL = 0.0; private var compScR = 0.0
    private var compRmsSq = 0.0; private var compEnvDb = 0.0

    private var z1: Array<DoubleArray> = Array(2) { DoubleArray(MAX_FILTERS) }
    private var z2: Array<DoubleArray> = Array(2) { DoubleArray(MAX_FILTERS) }

    private var swAlpha = 0.02; private var swSideLp = 0.0
    private var xoCoeff = 0.014
    private var xoL1 = 0.0; private var xoL2 = 0.0; private var xoH2L = 0.0
    private var xoR1 = 0.0; private var xoR2 = 0.0; private var xoH2R = 0.0

    private var limGain = 1.0; private var limGrSlow = 0.0; private var limHoldCnt = 0
    private var limGainL = 1.0; private var limGrSlowL = 0.0; private var limHoldCntL = 0
    private var limMasterGain = 1.0
    private var limAttHi = 0.04; private var limRelHiF = 0.0012; private var limRelHiS = 0.0006
    private var limAttLo = 0.025; private var limRelLoF = 0.0006; private var limRelLoS = 0.0003
    private var limAttMaster = 0.08; private var limRelMaster = 0.0012
    private var limSustainAlpha = 0.0003; private var limHoldHi = 20; private var limHoldLo = 40
    private var limDelayLen = 96
    private var limDelayLL = DoubleArray(96); private var limDelayLR = DoubleArray(96)
    private var limDelayHL = DoubleArray(96); private var limDelayHR = DoubleArray(96)
    private var limDelayPos = 0; private var limSampleCounter = 0L
    private var tpL1 = 0.0; private var tpL2 = 0.0; private var tpL3 = 0.0
    private var tpR1 = 0.0; private var tpR2 = 0.0; private var tpR3 = 0.0
    private var osL1 = 0.0; private var osL2 = 0.0; private var osR1 = 0.0; private var osR2 = 0.0
    private var mqMask = 255
    private var mqIdx = LongArray(256); private var mqVal = DoubleArray(256)
    private var mqHead = 0; private var mqTail = 0
    private var mqLIdx = LongArray(256); private var mqLVal = DoubleArray(256)
    private var mqLHead = 0; private var mqLTail = 0
    private val specChunk = FloatArray(256)
    private var multiChTmp = DoubleArray(2)

    override fun onConfigure(input: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (input.encoding != C.ENCODING_PCM_16BIT && input.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(input)
        }
        sampleRate = input.sampleRate.coerceAtLeast(8000)
        channels = input.channelCount.coerceAtLeast(1)
        encoding = input.encoding
        if (isPrimaryDeck()) AudioSpectrumBus.sampleRate = sampleRate
        z1 = Array(channels) { DoubleArray(MAX_FILTERS) }
        z2 = Array(channels) { DoubleArray(MAX_FILTERS) }
        dcX = DoubleArray(channels); dcY = DoubleArray(channels)
        multiChTmp = DoubleArray(channels)
        dcR = exp(-2.0 * PI * 5.0 / sampleRate)

        swAlpha = 1.0 - exp(-2.0 * PI * 150.0 / sampleRate)
        val xoG = tan(PI * 220.0 / sampleRate)
        xoCoeff = xoG / (1.0 + xoG)

        limDelayLen = (0.002 * sampleRate).roundToInt().coerceIn(24, 512)
        limDelayLL = DoubleArray(limDelayLen); limDelayLR = DoubleArray(limDelayLen)
        limDelayHL = DoubleArray(limDelayLen); limDelayHR = DoubleArray(limDelayLen)
        var cap = 64
        while (cap <= limDelayLen + 8) cap = cap shl 1
        mqMask = cap - 1
        mqIdx = LongArray(cap); mqVal = DoubleArray(cap)
        mqLIdx = LongArray(cap); mqLVal = DoubleArray(cap)
        resetLimiter()

        paramSmooth = 1.0 - exp(-1.0 / (0.012 * sampleRate))
        coeffSmooth = 1.0 - exp(-1.0 / (0.0025 * sampleRate))
        compRmsAlpha = 1.0 - exp(-1.0 / (0.010 * sampleRate))
        limAttHi = 1.0 - exp(-1.0 / (0.0005 * sampleRate))
        limRelHiF = 1.0 - exp(-1.0 / (0.016 * sampleRate))
        limRelHiS = 1.0 - exp(-1.0 / (0.036 * sampleRate))
        limAttLo = 1.0 - exp(-1.0 / (0.0009 * sampleRate))
        limRelLoF = 1.0 - exp(-1.0 / (0.030 * sampleRate))
        limRelLoS = 1.0 - exp(-1.0 / (0.068 * sampleRate))
        limAttMaster = 1.0 - exp(-1.0 / (0.00025 * sampleRate))
        limRelMaster = 1.0 - exp(-1.0 / (0.018 * sampleRate))
        limSustainAlpha = 1.0 - exp(-1.0 / (0.055 * sampleRate))
        limHoldHi = (0.0004 * sampleRate).roundToInt().coerceAtLeast(6)
        limHoldLo = (0.0009 * sampleRate).roundToInt().coerceAtLeast(12)
        compEnvDb = 0.0; compRmsSq = 0.0; compScL = 0.0; compScR = 0.0
        curInputGain = inputGain.toDouble().coerceIn(0.1, 2.0)
        curDvcGain = 1.0; targetDvcGain = 1.0
        curDvcCeilLin = 1.0; targetDvcCeilLin = 1.0
        appliedVersion = -1L; appliedDvcVersion = -1L
        return input
    }

    private fun snapCoeffsToBank(bank: StereoBank) {
        val lc = bank.left.count; val rc = bank.right.count
        curLCount = lc; curRCount = rc
        System.arraycopy(bank.left.b0, 0, curLB0, 0, lc); System.arraycopy(bank.left.b1, 0, curLB1, 0, lc); System.arraycopy(bank.left.b2, 0, curLB2, 0, lc)
        System.arraycopy(bank.left.a1, 0, curLA1, 0, lc); System.arraycopy(bank.left.a2, 0, curLA2, 0, lc)
        System.arraycopy(bank.right.b0, 0, curRB0, 0, rc); System.arraycopy(bank.right.b1, 0, curRB1, 0, rc); System.arraycopy(bank.right.b2, 0, curRB2, 0, rc)
        System.arraycopy(bank.right.a1, 0, curRA1, 0, rc); System.arraycopy(bank.right.a2, 0, curRA2, 0, rc)
        coeffRampLeft = 0
    }

    private fun recalcPreamp(cfg: EqConfig, inGain: Double) {
        val eqOrTone = cfg.eqEnabled || cfg.toneEnabled
        val rawPreDb = if (eqOrTone) cfg.preampDb.toDouble() else 0.0
        val dvcOn = cfg.dvcEnabled && DvcManager.isDvcActive && encoding == C.ENCODING_PCM_FLOAT
        val dvcGainDb = if (dvcOn) DvcManager.activeGainDb.toDouble().coerceIn(0.0, 6.0) else 0.0
        val dvcHead = if (dvcOn) DvcManager.activeHeadroomDb.toDouble().coerceIn(0.0, 16.0) else 0.0
        val dvcTotalCeilDb = if (dvcOn) DvcManager.activeTotalCeilDb.toDouble().coerceIn(0.0, 18.0) else 0.0
        dvcHeadroomDb = dvcHead
        targetDvcGain = 10.0.pow(dvcGainDb / 20.0)
        targetDvcCeilLin = 10.0.pow(dvcTotalCeilDb / 20.0)
        targetOutBoost = 10.0.pow(cfg.outputBoostDb.toDouble().coerceIn(-6.0, 6.0) / 20.0)

        val mult = when (cfg.autoPreampMode) {
            AutoPreampMode.OFF -> 0.0
            AutoPreampMode.HALF -> 0.5
            AutoPreampMode.FULL -> 1.0
        }
        val inHeadroomDb = if (inGain < 0.995) (-20.0 * log10(inGain.coerceAtLeast(0.1))) else 0.0
        // With DVC active, only cut excess above available DVC headroom (0 dB cut at normal volumes!)
        val overDb = rawPreDb + cachedPeakBoostDb + cfg.outputBoostDb.toDouble().coerceAtLeast(0.0) - inHeadroomDb - dvcHead
        val autoCutDb = if (eqOrTone && mult > 0.0 && overDb > 0.0) -(overDb * mult) else 0.0
        val effPreDb = (rawPreDb + autoCutDb).coerceIn(-24.0, 12.0)
        if (isPrimaryDeck()) AudioSpectrumBus.autoPreampCutDb = (-autoCutDb).toFloat().coerceAtLeast(0f)
        targetPreampGain = if (eqOrTone) 10.0.pow(effPreDb / 20.0) else 1.0
        lastAutoPreInGain = inGain
    }

    private fun refreshConfig(cfg: EqConfig, inGain: Double) {
        val wasLim = limiterEnabled
        val firstInit = appliedVersion == -1L
        val nextBank = buildStereoBank(cfg, sampleRate)
        val eqOrTone = cfg.eqEnabled || cfg.toneEnabled
        lastCfg = cfg
        cachedPeakBoostDb = if (eqOrTone) computePeakBoostDb(nextBank, sampleRate) else 0.0
        recalcPreamp(cfg, inGain)

        hasAnyEffect = (nextBank.left.count > 0 || nextBank.right.count > 0) ||
            (eqOrTone && abs(targetPreampGain - 1.0) > 0.004) ||
            (eqOrTone && abs(cfg.stereoWidth - 1f) > 0.005f) ||
            cfg.compEnabled || abs(cfg.balance) > 0.01f || abs(cfg.outputBoostDb) > 0.04f

        limiterEnabled = cfg.limiter
        limCeiling = cfg.limiterCeiling.linear
        softKnee = if (limiterEnabled) 0.985 else 0.992
        targetStereoWidth = if (eqOrTone) cfg.stereoWidth.toDouble().coerceIn(0.0, 1.5) else 1.0
        val bal = cfg.balance.toDouble().coerceIn(-1.0, 1.0)
        targetBalanceL = if (bal > 0.0) 1.0 - bal else 1.0
        targetBalanceR = if (bal < 0.0) 1.0 + bal else 1.0
        ditherEnabled = cfg.ditherEnabled

        compEnabled = cfg.compEnabled
        compAtt = 1.0 - exp(-1.0 / (cfg.compAttackMs.toDouble().coerceIn(0.5, 200.0) / 1000.0 * sampleRate))
        compRel = 1.0 - exp(-1.0 / (cfg.compReleaseMs.toDouble().coerceIn(5.0, 1000.0) / 1000.0 * sampleRate))
        compRatio = cfg.compRatio.toDouble().coerceIn(1.0, 20.0)
        compThreshDb = cfg.compThresholdDb.toDouble().coerceIn(-40.0, 0.0)
        compMakeupDb = cfg.compGainDb.toDouble().coerceIn(0.0, 24.0)
        val scFreq = cfg.compFreqHz.toDouble()
        compScAlpha = if (scFreq >= sampleRate * 0.42) 1.0 else (1.0 - exp(-2.0 * PI * scFreq.coerceAtLeast(20.0) / sampleRate))

        val structChanged = firstInit || cfg.mode != lastMode || nextBank.left.count != curLCount || nextBank.right.count != curRCount
        lastMode = cfg.mode
        stereoBank = nextBank
        if (structChanged) {
            snapCoeffsToBank(nextBank)
            for (c in z1.indices) { z1[c].fill(0.0); z2[c].fill(0.0) }
        } else {
            coeffRampLeft = (0.010 * sampleRate).roundToInt().coerceAtLeast(64)
        }
        if (!wasLim && limiterEnabled) resetLimiter()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val rem = inputBuffer.remaining()
        if (rem == 0) return

        val tgtInGain = inputGain.toDouble().coerceIn(0.1, 2.0)
        val v = EqStore.version
        val dv = DvcManager.version
        if (v != appliedVersion) {
            refreshConfig(EqStore.config.value, tgtInGain)
            appliedVersion = v
            appliedDvcVersion = dv
        } else if (dv != appliedDvcVersion) {
            recalcPreamp(lastCfg, tgtInGain)
            appliedDvcVersion = dv
        } else if (lastCfg.autoPreampMode != AutoPreampMode.OFF && abs(tgtInGain - lastAutoPreInGain) > 0.02) {
            recalcPreamp(lastCfg, tgtInGain)
        }

        if (isPrimaryDeck() && AudioSpectrumBus.sampleRate != sampleRate) AudioSpectrumBus.sampleRate = sampleRate
        val sg = spectrumGain.coerceIn(0f, 1f)
        val feedSpec = AudioSpectrumBus.isActive() && sg >= 0.005f
        if (feedSpec) AudioSpectrumBus.beginInputChunk(sampleRate, deckLane)
        val is16 = encoding == C.ENCODING_PCM_16BIT
        val frameBytes = (if (is16) 2 else 4) * channels
        val frames = rem / frameBytes
        val out = replaceOutputBuffer(rem)

        val needDsp = hasAnyEffect || abs(curPreampGain - 1.0) > 0.002 || abs(curOutBoost - 1.0) > 0.002
        val dvcGainActive = abs(targetDvcGain - 1.0) > 0.003 || abs(curDvcGain - 1.0) > 0.002

        // 1. True bit-perfect bypass when DSP, LUFS and DVC gain are neutral
        if (!needDsp && !dvcGainActive && abs(tgtInGain - 1.0) <= 0.003 && abs(curInputGain - 1.0) <= 0.002) {
            wasProcessing = false
            if (isPrimaryDeck()) { AudioSpectrumBus.compGrDb = 0f; AudioSpectrumBus.limGrDb = 0f }
            if (feedSpec && frames > 0) {
                val savedPos = inputBuffer.position()
                var sc = 0
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until channels) sum += if (is16) inputBuffer.short / 32768f else inputBuffer.float
                    specChunk[sc++] = (sum / channels) * sg
                    if (sc == specChunk.size) { AudioSpectrumBus.pushBlock(specChunk, sc, deckLane); sc = 0 }
                }
                if (sc > 0) AudioSpectrumBus.pushBlock(specChunk, sc, deckLane)
                inputBuffer.position(savedPos)
            }
            out.put(inputBuffer)
            out.flip()
            return
        }

        // 2. Pure 64-bit Gain-Only path when only LUFS and/or DVC loudness boost are active (zero filters, zero limiter!)
        if (!needDsp) {
            wasProcessing = false
            if (isPrimaryDeck()) { AudioSpectrumBus.compGrDb = 0f; AudioSpectrumBus.limGrDb = 0f }
            var cIn = curInputGain
            var cDvcG = curDvcGain
            var cCeil = curDvcCeilLin
            val tgtDvcG = targetDvcGain
            val tgtCeil = targetDvcCeilLin
            val pSm = paramSmooth
            val doDither = is16 && ditherEnabled
            val ch = channels
            var scIdx = 0
            for (f in 0 until frames) {
                cIn += pSm * (tgtInGain - cIn)
                cDvcG += pSm * (tgtDvcG - cDvcG)
                cCeil += pSm * (tgtCeil - cCeil)
                val g = cIn * cDvcG
                val guardKnee = 0.994 * cCeil
                val guardSpan = (0.005 * cCeil).coerceAtLeast(0.004)
                var monoSum = 0.0
                for (c in 0 until ch) {
                    val raw = if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()
                    var y = raw * g
                    val ay = abs(y)
                    if (ay > guardKnee) y = sign(y) * (guardKnee + guardSpan * tanh((ay - guardKnee) / guardSpan))
                    monoSum += y
                    if (is16) {
                        val dd = if (doDither) nextTpdfLsb() else 0.0
                        out.putShort((y * 32767.0 + dd).roundToInt().coerceIn(-32768, 32767).toShort())
                    } else out.putFloat(y.toFloat())
                }
                if (feedSpec) {
                    specChunk[scIdx++] = ((monoSum / ch) * sg).toFloat()
                    if (scIdx == specChunk.size) { AudioSpectrumBus.pushBlock(specChunk, scIdx, deckLane); scIdx = 0 }
                }
            }
            if (feedSpec && scIdx > 0) AudioSpectrumBus.pushBlock(specChunk, scIdx, deckLane)
            curInputGain = cIn; curDvcGain = cDvcG; curDvcCeilLin = cCeil
            if (inputBuffer.hasRemaining()) out.put(inputBuffer)
            out.flip()
            return
        }

        // 3. Full 64-bit DSP path (EQ + Tone + Compressor + DVC + Lookahead 2-Band & Master True-Peak Limiter)
        val lb = stereoBank.left; val rb = stereoBank.right
        val pSm = paramSmooth; val cSm = coeffSmooth
        val tgtPre = targetPreampGain; val tgtBoost = targetOutBoost; val tgtWid = targetStereoWidth
        val tgtBalL = targetBalanceL; val tgtBalR = targetBalanceR
        val tgtDvcG = targetDvcGain; val tgtCeil = targetDvcCeilLin
        var cIn = curInputGain; var cPre = curPreampGain; var cBoost = curOutBoost; var cWid = curStereoWidth
        var cBalL = curBalanceL; var cBalR = curBalanceR
        var cDvcG = curDvcGain; var cCeil = curDvcCeilLin
        var ramp = coeffRampLeft

        val doComp = compEnabled
        val cAtt = compAtt; val cRel = compRel; val cRmsA = compRmsAlpha
        val cSlope = (1.0 / compRatio) - 1.0
        val cThresh = compThreshDb; val cMakeup = compMakeupDb; val cScA = compScAlpha
        if (!wasProcessing) { wasProcessing = true; resetLimiter() }
        val doLim = limiterEnabled
        val ceil = limCeiling
        val doDither = is16 && ditherEnabled
        val att = limAttHi; val relF = limRelHiF; val relS = limRelHiS; val susA = limSustainAlpha; val holdMax = limHoldHi
        val attLo = limAttLo; val relLoF = limRelLoF; val relLoS = limRelLoS; val holdLo = limHoldLo
        val attM = limAttMaster; val relM = limRelMaster
        val dcr = dcR; val swA = swAlpha; val xoC = xoCoeff
        var minLimGain = 1.0

        if (channels == 2) {
            val z1L = z1[0]; val z2L = z2[0]; val z1R = z1[1]; val z2R = z2[1]
            val lCnt = curLCount; val rCnt = curRCount
            val dLL = limDelayLL; val dLR = limDelayLR; val dHL = limDelayHL; val dHR = limDelayHR; val dLen = limDelayLen
            val mIdx = mqIdx; val mVal = mqVal; val mLIdx = mqLIdx; val mLVal = mqLVal; val mask = mqMask
            var dPos = limDelayPos; var sCnt = limSampleCounter
            var qH = mqHead; var qT = mqTail; var qLH = mqLHead; var qLT = mqLTail
            var lgHi = limGain; var grSHi = limGrSlow; var hCntHi = limHoldCnt
            var lgLo = limGainL; var grSLo = limGrSlowL; var hCntLo = limHoldCntL
            var lgMaster = limMasterGain
            var sLp = swSideLp
            var xL1 = xoL1; var xL2 = xoL2; var xH2L = xoH2L
            var xR1 = xoR1; var xR2 = xoR2; var xH2R = xoH2R
            var oL1 = osL1; var oL2 = osL2; var oR1 = osR1; var oR2 = osR2
            var cEnv = compEnvDb; var cRms = compRmsSq; var scL = compScL; var scR = compScR
            var dxL = dcX[0]; var dyL = dcY[0]; var dxR = dcX[1]; var dyR = dcY[1]
            var tL1 = tpL1; var tL2 = tpL2; var tL3 = tpL3
            var tR1 = tpR1; var tR2 = tpR2; var tR3 = tpR3
            var scIdx = 0

            for (f in 0 until frames) {
                if (ramp > 0) {
                    for (k in 0 until lCnt) {
                        curLB0[k] += cSm * (lb.b0[k] - curLB0[k]); curLB1[k] += cSm * (lb.b1[k] - curLB1[k]); curLB2[k] += cSm * (lb.b2[k] - curLB2[k])
                        curLA1[k] += cSm * (lb.a1[k] - curLA1[k]); curLA2[k] += cSm * (lb.a2[k] - curLA2[k])
                    }
                    for (k in 0 until rCnt) {
                        curRB0[k] += cSm * (rb.b0[k] - curRB0[k]); curRB1[k] += cSm * (rb.b1[k] - curRB1[k]); curRB2[k] += cSm * (rb.b2[k] - curRB2[k])
                        curRA1[k] += cSm * (rb.a1[k] - curRA1[k]); curRA2[k] += cSm * (rb.a2[k] - curRA2[k])
                    }
                    if (--ramp == 0) snapCoeffsToBank(stereoBank)
                }

                cIn += pSm * (tgtInGain - cIn); cPre += pSm * (tgtPre - cPre); cBoost += pSm * (tgtBoost - cBoost)
                cDvcG += pSm * (tgtDvcG - cDvcG); cCeil += pSm * (tgtCeil - cCeil)
                cWid += pSm * (tgtWid - cWid); cBalL += pSm * (tgtBalL - cBalL); cBalR += pSm * (tgtBalR - cBalR)
                val gIn = cIn * cPre

                val rawL = if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()
                val rawR = if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()
                val dcOutL = rawL - dxL + dcr * dyL; dxL = rawL; dyL = dcOutL
                val dcOutR = rawR - dxR + dcr * dyR; dxR = rawR; dyR = dcOutR
                var l = dcOutL * gIn; var r = dcOutR * gIn

                for (k in 0 until lCnt) {
                    val yl = curLB0[k] * l + z1L[k]
                    z1L[k] = curLB1[k] * l - curLA1[k] * yl + z2L[k]
                    z2L[k] = curLB2[k] * l - curLA2[k] * yl
                    l = yl
                }
                for (k in 0 until rCnt) {
                    val yr = curRB0[k] * r + z1R[k]
                    z1R[k] = curRB1[k] * r - curRA1[k] * yr + z2R[k]
                    z2R[k] = curRB2[k] * r - curRA2[k] * yr
                    r = yr
                }

                if (doComp) {
                    val dl: Double; val dr: Double
                    if (cScA < 0.999) { scL += cScA * (l - scL); scR += cScA * (r - scR); dl = scL; dr = scR } else { dl = l; dr = r }
                    cRms += cRmsA * (max(dl * dl, dr * dr) - cRms)
                    val over = 10.0 * log10(cRms.coerceAtLeast(1e-12)) - cThresh
                    val targetGr = when {
                        over <= -COMP_KNEE_DB * 0.5 -> 0.0
                        over >= COMP_KNEE_DB * 0.5 -> over * cSlope
                        else -> { val x = over + COMP_KNEE_DB * 0.5; cSlope * (x * x) / (2.0 * COMP_KNEE_DB) }
                    }
                    cEnv += (if (targetGr < cEnv) cAtt else cRel) * (targetGr - cEnv)
                    val cg = exp((cEnv + cMakeup) * DB_TO_LN)
                    l *= cg; r *= cg
                }

                if (abs(cWid - 1.0) > 0.003) {
                    val mid = 0.5 * (l + r); val side = 0.5 * (l - r)
                    sLp += swA * (side - sLp)
                    val sideOut = if (cWid > 1.0) sLp + (side - sLp) * cWid else side * cWid
                    l = mid + sideOut; r = mid - sideOut
                }
                val outG = cBoost * cDvcG
                l *= (cBalL * outG); r *= (cBalR * outG)

                if (doLim) {
                    // LR2 220 Hz phase-coherent split (low + high = unity allpass)
                    val v1L = (l - xL1) * xoC; val lp1L = v1L + xL1; xL1 = lp1L + v1L; val hp1L = l - lp1L
                    val v2L = (lp1L - xL2) * xoC; val lowL = v2L + xL2; xL2 = lowL + v2L
                    val v3L = (hp1L - xH2L) * xoC; val lpHL = v3L + xH2L; xH2L = lpHL + v3L; val highL = -(hp1L - lpHL)

                    val v1R = (r - xR1) * xoC; val lp1R = v1R + xR1; xR1 = lp1R + v1R; val hp1R = r - lp1R
                    val v2R = (lp1R - xR2) * xoC; val lowR = v2R + xR2; xR2 = lowR + v2R
                    val v3R = (hp1R - xH2R) * xoC; val lpHR = v3R + xH2R; xH2R = lpHR + v3R; val highR = -(hp1R - lpHR)

                    val midHL = 0.5625 * (tL1 + tL2) - 0.0625 * (highL + tL3)
                    val midHR = 0.5625 * (tR1 + tR2) - 0.0625 * (highR + tR3)
                    val hiPeak = maxOf(abs(highL), abs(highR), abs(midHL), abs(midHR))
                    val loPeak = max(abs(lowL), abs(lowR))
                    tL3 = tL2; tL2 = tL1; tL1 = highL
                    tR3 = tR2; tR2 = tR1; tR1 = highR

                    val delLL = dLL[dPos]; val delLR = dLR[dPos]; val delHL = dHL[dPos]; val delHR = dHR[dPos]
                    dLL[dPos] = lowL; dLR[dPos] = lowR; dHL[dPos] = highL; dHR[dPos] = highR
                    dPos++; if (dPos >= dLen) dPos = 0

                    val idx = sCnt++; val expire = idx - dLen
                    while (qH != qT && mIdx[qH] < expire) qH = (qH + 1) and mask
                    while (qH != qT && mVal[(qT - 1) and mask] <= hiPeak) qT = (qT - 1) and mask
                    mIdx[qT] = idx; mVal[qT] = hiPeak; qT = (qT + 1) and mask

                    while (qLH != qLT && mLIdx[qLH] < expire) qLH = (qLH + 1) and mask
                    while (qLH != qLT && mLVal[(qLT - 1) and mask] <= loPeak) qLT = (qLT - 1) and mask
                    mLIdx[qLT] = idx; mLVal[qLT] = loPeak; qLT = (qLT + 1) and mask

                    val masterCeil = ceil * cCeil
                    val hiCeil = masterCeil * 0.98
                    val lowCeil = masterCeil * 0.96
                    val tgtHi = if (mVal[qH] > hiCeil) hiCeil / mVal[qH] else 1.0
                    grSHi += susA * ((1.0 - tgtHi) - grSHi)
                    if (tgtHi < lgHi) { lgHi += att * (tgtHi - lgHi); hCntHi = holdMax }
                    else if (hCntHi > 0) hCntHi--
                    else lgHi += (relF + (grSHi / 0.14).coerceIn(0.0, 1.0) * (relS - relF)) * (tgtHi - lgHi)

                    val tgtLo = if (mLVal[qLH] > lowCeil) lowCeil / mLVal[qLH] else 1.0
                    grSLo += susA * ((1.0 - tgtLo) - grSLo)
                    if (tgtLo < lgLo) { lgLo += attLo * (tgtLo - lgLo); hCntLo = holdLo }
                    else if (hCntLo > 0) hCntLo--
                    else lgLo += (relLoF + (grSLo / 0.16).coerceIn(0.0, 1.0) * (relLoS - relLoF)) * (tgtLo - lgLo)

                    val rawSumL = delLL * lgLo + delHL * lgHi
                    val rawSumR = delLR * lgLo + delHR * lgHi

                    // Broadband master peak catch so (low + high) never slams into the soft guard
                    val sumPk = max(abs(rawSumL), abs(rawSumR))
                    val tgtMaster = if (sumPk > masterCeil) masterCeil / sumPk else 1.0
                    lgMaster += (if (tgtMaster < lgMaster) attM else relM) * (tgtMaster - lgMaster)
                    val sumL = rawSumL * lgMaster
                    val sumR = rawSumR * lgMaster

                    val gMin = min(min(lgHi, lgLo), lgMaster); if (gMin < minLimGain) minLimGain = gMin

                    // Residual 2x-oversampled safety guard right at full float ceiling
                    val clipKnee = 0.985 * cCeil
                    val clipLim = 0.997 * cCeil
                    val hardMax = 0.999 * cCeil
                    val m0L = 0.5 * (oL2 + oL1); val m1L = 0.5 * (oL1 + sumL)
                    val cdL = 0.25 * softClipDelta(m0L, clipKnee, clipLim) + 0.50 * softClipDelta(oL1, clipKnee, clipLim) + 0.25 * softClipDelta(m1L, clipKnee, clipLim)
                    l = (oL1 + cdL).coerceIn(-hardMax, hardMax); oL2 = oL1; oL1 = sumL

                    val m0R = 0.5 * (oR2 + oR1); val m1R = 0.5 * (oR1 + sumR)
                    val cdR = 0.25 * softClipDelta(m0R, clipKnee, clipLim) + 0.50 * softClipDelta(oR1, clipKnee, clipLim) + 0.25 * softClipDelta(m1R, clipKnee, clipLim)
                    r = (oR1 + cdR).coerceIn(-hardMax, hardMax); oR2 = oR1; oR1 = sumR
                } else {
                    // Limiter OFF: 100% linear pass-through up to full AudioFlinger safe float ceiling!
                    val guardKnee = 0.992 * cCeil
                    val guardLim = 0.999 * cCeil
                    if (abs(l) > guardKnee) l = (l + softClipDelta(l, guardKnee, guardLim)).coerceIn(-guardLim, guardLim)
                    if (abs(r) > guardKnee) r = (r + softClipDelta(r, guardKnee, guardLim)).coerceIn(-guardLim, guardLim)
                }

                if (feedSpec) {
                    specChunk[scIdx++] = ((l + r) * 0.5 * sg).toFloat()
                    if (scIdx == specChunk.size) { AudioSpectrumBus.pushBlock(specChunk, scIdx, deckLane); scIdx = 0 }
                }
                if (is16) {
                    val dl = if (doDither) nextTpdfLsb() else 0.0
                    val dr = if (doDither) nextTpdfLsb() else 0.0
                    out.putShort((l * 32767.0 + dl).roundToInt().coerceIn(-32768, 32767).toShort())
                    out.putShort((r * 32767.0 + dr).roundToInt().coerceIn(-32768, 32767).toShort())
                } else {
                    out.putFloat(l.toFloat()); out.putFloat(r.toFloat())
                }
            }
            if (feedSpec && scIdx > 0) AudioSpectrumBus.pushBlock(specChunk, scIdx, deckLane)
            limDelayPos = dPos; limSampleCounter = sCnt; mqHead = qH; mqTail = qT; mqLHead = qLH; mqLTail = qLT
            limGain = lgHi; limGrSlow = grSHi; limHoldCnt = hCntHi
            limGainL = lgLo; limGrSlowL = grSLo; limHoldCntL = hCntLo
            limMasterGain = lgMaster
            swSideLp = sLp; xoL1 = xL1; xoL2 = xL2; xoH2L = xH2L; xoR1 = xR1; xoR2 = xR2; xoH2R = xH2R
            osL1 = oL1; osL2 = oL2; osR1 = oR1; osR2 = oR2
            tpL1 = tL1; tpL2 = tL2; tpL3 = tL3; tpR1 = tR1; tpR2 = tR2; tpR3 = tR3
            dcX[0] = dxL; dcY[0] = dyL; dcX[1] = dxR; dcY[1] = dyR
            compEnvDb = cEnv; compRmsSq = cRms; compScL = scL; compScR = scR
        } else {
            val ch = channels; val lCnt = curLCount
            var lg = limGain; var grS = limGrSlow; var hCnt = limHoldCnt; var cEnv = compEnvDb; var cRms = compRmsSq
            val tmp = if (multiChTmp.size >= ch) multiChTmp else DoubleArray(ch).also { multiChTmp = it }; var scIdx = 0
            for (f in 0 until frames) {
                if (ramp > 0) {
                    for (k in 0 until lCnt) {
                        curLB0[k] += cSm * (lb.b0[k] - curLB0[k]); curLB1[k] += cSm * (lb.b1[k] - curLB1[k]); curLB2[k] += cSm * (lb.b2[k] - curLB2[k])
                        curLA1[k] += cSm * (lb.a1[k] - curLA1[k]); curLA2[k] += cSm * (lb.a2[k] - curLA2[k])
                    }
                    if (--ramp == 0) snapCoeffsToBank(stereoBank)
                }
                cIn += pSm * (tgtInGain - cIn); cPre += pSm * (tgtPre - cPre); cBoost += pSm * (tgtBoost - cBoost)
                cDvcG += pSm * (tgtDvcG - cDvcG); cCeil += pSm * (tgtCeil - cCeil)
                val gIn = cIn * cPre; val outG = cBoost * cDvcG
                var peak = 0.0
                for (c in 0 until ch) {
                    val raw = if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()
                    val dcOut = raw - dcX[c] + dcr * dcY[c]; dcX[c] = raw; dcY[c] = dcOut
                    var x = dcOut * gIn
                    val z1c = z1[c]; val z2c = z2[c]
                    for (k in 0 until lCnt) {
                        val y = curLB0[k] * x + z1c[k]
                        z1c[k] = curLB1[k] * x - curLA1[k] * y + z2c[k]
                        z2c[k] = curLB2[k] * x - curLA2[k] * y
                        x = y
                    }
                    tmp[c] = x * outG; val ax = abs(tmp[c]); if (ax > peak) peak = ax
                }
                if (doComp) {
                    cRms += cRmsA * (peak * peak - cRms)
                    val over = 10.0 * log10(cRms.coerceAtLeast(1e-12)) - cThresh
                    val targetGr = when {
                        over <= -COMP_KNEE_DB * 0.5 -> 0.0
                        over >= COMP_KNEE_DB * 0.5 -> over * cSlope
                        else -> { val x = over + COMP_KNEE_DB * 0.5; cSlope * (x * x) / (2.0 * COMP_KNEE_DB) }
                    }
                    cEnv += (if (targetGr < cEnv) cAtt else cRel) * (targetGr - cEnv)
                    val cg = exp((cEnv + cMakeup) * DB_TO_LN)
                    peak = 0.0
                    for (c in 0 until ch) { tmp[c] *= cg; val ax = abs(tmp[c]); if (ax > peak) peak = ax }
                }
                if (doLim) {
                    val dynCeil = ceil * cCeil
                    val targetG = if (peak > dynCeil) dynCeil / peak else 1.0
                    grS += susA * ((1.0 - targetG) - grS)
                    if (targetG < lg) { lg += att * (targetG - lg); hCnt = holdMax }
                    else if (hCnt > 0) hCnt-- else {
                        lg += (relF + (grS / 0.14).coerceIn(0.0, 1.0) * (relS - relF)) * (targetG - lg)
                    }
                    if (lg < minLimGain) minLimGain = lg
                }
                var monoSum = 0.0
                for (c in 0 until ch) {
                    val v = softGuard(if (doLim) tmp[c] * lg else tmp[c], cCeil)
                    monoSum += v
                    if (is16) {
                        val dd = if (doDither) nextTpdfLsb() else 0.0
                        out.putShort((v * 32767.0 + dd).roundToInt().coerceIn(-32768, 32767).toShort())
                    } else out.putFloat(v.toFloat())
                }
                if (feedSpec) {
                    specChunk[scIdx++] = ((monoSum / ch) * sg).toFloat()
                    if (scIdx == specChunk.size) { AudioSpectrumBus.pushBlock(specChunk, scIdx, deckLane); scIdx = 0 }
                }
            }
            if (feedSpec && scIdx > 0) AudioSpectrumBus.pushBlock(specChunk, scIdx, deckLane)
            limGain = lg; limGrSlow = grS; limHoldCnt = hCnt; compEnvDb = cEnv; compRmsSq = cRms
        }

        curInputGain = cIn; curPreampGain = cPre; curOutBoost = cBoost; curStereoWidth = cWid
        curBalanceL = cBalL; curBalanceR = cBalR; curDvcGain = cDvcG; curDvcCeilLin = cCeil; coeffRampLeft = ramp
        if (isPrimaryDeck()) {
            AudioSpectrumBus.compGrDb = if (doComp) (-compEnvDb).toFloat().coerceAtLeast(0f) else 0f
            AudioSpectrumBus.limGrDb = if (doLim && minLimGain < 0.999) (-20.0 * log10(minLimGain.coerceAtLeast(0.05))).toFloat() else 0f
        }
        if (inputBuffer.hasRemaining()) out.put(inputBuffer)
        sanitizeDenormals()
        out.flip()
    }

    private fun softClipDelta(x: Double, knee: Double, limit: Double): Double {
        val ax = abs(x)
        if (ax <= knee) return 0.0
        val span = (limit - knee).coerceAtLeast(0.004)
        return sign(x) * (knee + span * tanh((ax - knee) / span)) - x
    }

    private fun softGuard(x: Double, scale: Double = 1.0): Double {
        val ax = abs(x); val sk = softKnee * scale
        if (ax <= sk) return x
        val span = (0.999 * scale - sk).coerceAtLeast(0.005 * scale)
        return sign(x) * (sk + span * tanh((ax - sk) / span))
    }

    private fun nextUniformHalf(): Double {
        var x = rngState
        if (x == 0L) x = 0x2545F4914F6CDD1DL
        x = x xor (x ushr 12); x = x xor (x shl 25); x = x xor (x ushr 27)
        rngState = x
        return (((x * 2685821657736338717L) ushr 32).toDouble() / 4294967296.0) - 0.5
    }

    private fun nextTpdfLsb(): Double = nextUniformHalf() - nextUniformHalf()

    private fun sanitizeDenormals() {
        for (c in z1.indices) {
            val a = z1[c]; val b = z2[c]
            for (k in 0 until MAX_FILTERS) {
                if (abs(a[k]) < 1e-24) a[k] = 0.0
                if (abs(b[k]) < 1e-24) b[k] = 0.0
            }
            if (abs(dcY[c]) < 1e-24) dcY[c] = 0.0
        }
        if (abs(compScL) < 1e-24) compScL = 0.0
        if (abs(compScR) < 1e-24) compScR = 0.0
        if (compRmsSq < 1e-24) compRmsSq = 0.0
        if (abs(swSideLp) < 1e-24) swSideLp = 0.0
        if (abs(xoL1) < 1e-24) xoL1 = 0.0; if (abs(xoL2) < 1e-24) xoL2 = 0.0; if (abs(xoH2L) < 1e-24) xoH2L = 0.0
        if (abs(xoR1) < 1e-24) xoR1 = 0.0; if (abs(xoR2) < 1e-24) xoR2 = 0.0; if (abs(xoH2R) < 1e-24) xoH2R = 0.0
    }

    private fun resetLimiter() {
        limGain = 1.0; limGrSlow = 0.0; limHoldCnt = 0
        limGainL = 1.0; limGrSlowL = 0.0; limHoldCntL = 0
        limMasterGain = 1.0
        swSideLp = 0.0; xoL1 = 0.0; xoL2 = 0.0; xoH2L = 0.0; xoR1 = 0.0; xoR2 = 0.0; xoH2R = 0.0
        osL1 = 0.0; osL2 = 0.0; osR1 = 0.0; osR2 = 0.0
        limDelayLL.fill(0.0); limDelayLR.fill(0.0); limDelayHL.fill(0.0); limDelayHR.fill(0.0)
        tpL1 = 0.0; tpL2 = 0.0; tpL3 = 0.0; tpR1 = 0.0; tpR2 = 0.0; tpR3 = 0.0
        limDelayPos = 0; limSampleCounter = 0L; mqHead = 0; mqTail = 0; mqLHead = 0; mqLTail = 0
    }

    private fun clearStates() {
        for (c in z1.indices) { z1[c].fill(0.0); z2[c].fill(0.0) }
        dcX.fill(0.0); dcY.fill(0.0)
        resetLimiter()
        wasProcessing = false; compEnvDb = 0.0; compRmsSq = 0.0; compScL = 0.0; compScR = 0.0
    }

    override fun onFlush() { clearStates(); AudioSpectrumBus.clearLane(deckLane) }
    override fun onReset() {
        z1 = Array(2) { DoubleArray(MAX_FILTERS) }; z2 = Array(2) { DoubleArray(MAX_FILTERS) }
        dcX = DoubleArray(2); dcY = DoubleArray(2)
        resetLimiter(); compEnvDb = 0.0; compRmsSq = 0.0; compScL = 0.0; compScR = 0.0
        appliedVersion = -1L; appliedDvcVersion = -1L; dvcHeadroomDb = 0.0
        targetDvcGain = 1.0; curDvcGain = 1.0; targetDvcCeilLin = 1.0; curDvcCeilLin = 1.0
    }
}
