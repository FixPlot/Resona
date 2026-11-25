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
    private val isPrimaryDeck: () -> Boolean = { true }
) : BaseAudioProcessor() {

    @Volatile var inputGain: Float = 1.0f

    companion object {
        private const val MAX_FILTERS = 34
        private const val PEAK_Q = 1.41
        private const val SHELF_SLOPE = 0.85
        private const val BASS_FREQ = 95.0
        private const val TREBLE_FREQ = 8500.0
        private const val DB_TO_LN = 0.11512925464970229
        private const val COMP_KNEE_DB = 4.0
        private const val LIM_CEILING = 0.89125 // -1.0 dBFS: clean headroom for BT & inter-sample peaks
        private const val SOFT_KNEE = 0.94
        private val IDENTITY = BiquadCoeffs(1.0, 0.0, 0.0, 0.0, 0.0)

        data class BiquadCoeffs(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double)

        class ChannelBank(
            val count: Int,
            val b0: DoubleArray, val b1: DoubleArray, val b2: DoubleArray,
            val a1: DoubleArray, val a2: DoubleArray
        )

        data class StereoBank(val left: ChannelBank, val right: ChannelBank)

        fun calcBiquad(type: EqFilterType, freqHz: Double, gainDb: Double, q: Double, fs: Double): BiquadCoeffs? {
            val fc = freqHz.coerceIn(20.0, fs * 0.45)
            val qSafe = q.coerceIn(0.1, 12.0)
            val w0 = 2.0 * PI * fc / fs
            val cs = cos(w0); val sn = sin(w0)
            return when (type) {
                EqFilterType.PEAKING -> {
                    if (abs(gainDb) < 0.04) return null
                    val a = 10.0.pow(gainDb / 40.0); val alpha = sn / (2.0 * qSafe); val a0 = 1.0 + alpha / a
                    BiquadCoeffs((1.0 + alpha * a) / a0, (-2.0 * cs) / a0, (1.0 - alpha * a) / a0, (-2.0 * cs) / a0, (1.0 - alpha / a) / a0)
                }
                EqFilterType.LOW_SHELF -> {
                    if (abs(gainDb) < 0.04) return null
                    val a = 10.0.pow(gainDb / 40.0); val alpha = sn / (2.0 * qSafe); val t = 2.0 * sqrt(a) * alpha
                    val a0 = (a + 1.0) + (a - 1.0) * cs + t
                    BiquadCoeffs((a * ((a + 1.0) - (a - 1.0) * cs + t)) / a0, (2.0 * a * ((a - 1.0) - (a + 1.0) * cs)) / a0, (a * ((a + 1.0) - (a - 1.0) * cs - t)) / a0, (-2.0 * ((a - 1.0) + (a + 1.0) * cs)) / a0, ((a + 1.0) + (a - 1.0) * cs - t) / a0)
                }
                EqFilterType.HIGH_SHELF -> {
                    if (abs(gainDb) < 0.04) return null
                    val a = 10.0.pow(gainDb / 40.0); val alpha = sn / (2.0 * qSafe); val t = 2.0 * sqrt(a) * alpha
                    val a0 = (a + 1.0) - (a - 1.0) * cs + t
                    BiquadCoeffs((a * ((a + 1.0) + (a - 1.0) * cs + t)) / a0, (-2.0 * a * ((a - 1.0) + (a + 1.0) * cs)) / a0, (a * ((a + 1.0) + (a - 1.0) * cs - t)) / a0, (2.0 * ((a - 1.0) - (a + 1.0) * cs)) / a0, ((a + 1.0) - (a - 1.0) * cs - t) / a0)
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

        private fun buildToneShelf(isBass: Boolean, gainDb: Double, fs: Double): BiquadCoeffs? {
            if (abs(gainDb) < 0.04) return null
            val fc = min(if (isBass) BASS_FREQ else TREBLE_FREQ, fs * 0.44)
            val a = 10.0.pow(gainDb / 40.0); val w0 = 2.0 * PI * fc / fs
            val cs = cos(w0); val sn = sin(w0)
            val alpha = (sn / 2.0) * sqrt(((a + 1.0 / a) * (1.0 / SHELF_SLOPE - 1.0) + 2.0).coerceAtLeast(0.01))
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
            val leftList = ArrayList<BiquadCoeffs>(16)
            val rightList = ArrayList<BiquadCoeffs>(16)
            // Keep slot count stable across 0.0 dB crossings via IDENTITY biquad -> zero state-reset clicks
            if (cfg.eqEnabled) {
                if (cfg.mode == EqMode.GRAPHIC) {
                    for (i in 0 until 10) {
                        val c = calcBiquad(EqFilterType.PEAKING, EqStore.BAND_FREQS[i], cfg.bands.getOrElse(i) { 0f }.toDouble(), PEAK_Q, fs) ?: IDENTITY
                        leftList.add(c); rightList.add(c)
                    }
                } else {
                    for (b in cfg.parametricBands.take(EqStore.MAX_PARAMETRIC_BANDS)) {
                        val c = calcBiquad(b.type, b.freqHz.toDouble(), b.gainDb.toDouble(), b.q.toDouble(), fs) ?: IDENTITY
                        if (b.channel == EqChannel.STEREO || b.channel == EqChannel.LEFT) leftList.add(c)
                        if (b.channel == EqChannel.STEREO || b.channel == EqChannel.RIGHT) rightList.add(c)
                    }
                }
            }
            if (cfg.toneEnabled) {
                val bs = buildToneShelf(true, cfg.bassDb.toDouble(), fs) ?: IDENTITY
                val ts = buildToneShelf(false, cfg.trebleDb.toDouble(), fs) ?: IDENTITY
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
            val maxF = min(18000.0, fs * 0.45)
            val ratio = maxF / 24.0
            var peak = 0.0
            for (p in 0 until 64) {
                val freq = 24.0 * ratio.pow(p / 63.0)
                val w = 2.0 * PI * freq / fs
                val c1 = cos(w); val s1 = sin(w); val c2 = cos(2.0 * w); val s2 = sin(2.0 * w)
                var dbL = 0.0
                val lb = bank.left
                for (k in 0 until lb.count) dbL += biquadMagDb(lb.b0[k], lb.b1[k], lb.b2[k], lb.a1[k], lb.a2[k], c1, s1, c2, s2)
                var dbR = 0.0
                val rb = bank.right
                for (k in 0 until rb.count) dbR += biquadMagDb(rb.b0[k], rb.b1[k], rb.b2[k], rb.a1[k], rb.a2[k], c1, s1, c2, s2)
                val m = max(dbL, dbR)
                if (m > peak) peak = m
            }
            return peak
        }

        fun computeBandCurve(band: EqBand, points: Int = 72): FloatArray {
            val fs = 48000.0
            val c = calcBiquad(band.type, band.freqHz.toDouble(), band.gainDb.toDouble(), band.q.toDouble(), fs) ?: return FloatArray(points)
            return FloatArray(points) { p ->
                val freq = 20.0 * 1000.0.pow(p.toDouble() / (points - 1).coerceAtLeast(1))
                val w = 2.0 * PI * freq / fs
                biquadMagDb(c.b0, c.b1, c.b2, c.a1, c.a2, cos(w), sin(w), cos(2.0 * w), sin(2.0 * w)).toFloat()
            }
        }

        fun computeResponseCurve(cfg: EqConfig, points: Int = 72, sampleRate: Int = 48000): FloatArray {
            val fs = sampleRate.coerceAtLeast(8000).toDouble()
            val list = ArrayList<BiquadCoeffs>(16)
            if (cfg.eqEnabled) {
                if (cfg.mode == EqMode.GRAPHIC) {
                    for (i in 0 until 10) calcBiquad(EqFilterType.PEAKING, EqStore.BAND_FREQS[i], cfg.bands.getOrElse(i) { 0f }.toDouble(), PEAK_Q, fs)?.let { list.add(it) }
                } else {
                    for (b in cfg.parametricBands.take(EqStore.MAX_PARAMETRIC_BANDS)) calcBiquad(b.type, b.freqHz.toDouble(), b.gainDb.toDouble(), b.q.toDouble(), fs)?.let { list.add(it) }
                }
            }
            if (cfg.toneEnabled) {
                buildToneShelf(true, cfg.bassDb.toDouble(), fs)?.let { list.add(it) }
                buildToneShelf(false, cfg.trebleDb.toDouble(), fs)?.let { list.add(it) }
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

    private var hasAnyEffect = false
    private var limiterEnabled = true
    private var targetPreampGain = 1.0
    private var targetStereoWidth = 1.0
    private var targetBalanceL = 1.0
    private var targetBalanceR = 1.0
    private var curInputGain = 1.0
    private var curPreampGain = 1.0
    private var curStereoWidth = 1.0
    private var curBalanceL = 1.0
    private var curBalanceR = 1.0
    private var paramSmooth = 0.002

    private var ditherEnabled = true
    private var rngState: Long = 0x2545F4914F6CDD1DL xor System.nanoTime()
    private var stereoBank = buildStereoBank(EqConfig(), 48000)
    private var lastMode = EqMode.GRAPHIC

    // RMS Compressor state
    private var compEnabled = false
    private var compAtt = 0.01
    private var compRel = 0.001
    private var compRmsAlpha = 0.002
    private var compRatio = 2.0
    private var compThreshDb = -15.0
    private var compMakeupDb = 0.0
    private var compScAlpha = 1.0
    private var compScL = 0.0
    private var compScR = 0.0
    private var compRmsSq = 0.0
    private var compEnvDb = 0.0

    // 64-bit DF2T filter states
    private var z1: Array<DoubleArray> = Array(2) { DoubleArray(MAX_FILTERS) }
    private var z2: Array<DoubleArray> = Array(2) { DoubleArray(MAX_FILTERS) }

    // 5ms True Lookahead Limiter with hold & smooth soft-guard
    private var limGain = 1.0
    private var limAttack = 0.04
    private var limRelease = 0.0001
    private var limHoldSamples = 96
    private var limHoldCnt = 0
    private var limDelayLen = 240
    private var limDelayL = DoubleArray(240)
    private var limDelayR = DoubleArray(240)
    private var limDelayPos = 0
    private var limSampleCounter = 0L
    private var mqMask = 511
    private var mqIdx = LongArray(512)
    private var mqVal = DoubleArray(512)
    private var mqHead = 0
    private var mqTail = 0

    private val specChunk = FloatArray(256)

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

        limDelayLen = (0.005 * sampleRate).roundToInt().coerceIn(40, 1024)
        limDelayL = DoubleArray(limDelayLen)
        limDelayR = DoubleArray(limDelayLen)
        var cap = 64
        while (cap <= limDelayLen + 8) cap = cap shl 1
        mqMask = cap - 1
        mqIdx = LongArray(cap)
        mqVal = DoubleArray(cap)
        resetLimiter()

        paramSmooth = 1.0 - exp(-1.0 / (0.012 * sampleRate))
        compRmsAlpha = 1.0 - exp(-1.0 / (0.010 * sampleRate))
        limAttack = 1.0 - exp(-1.0 / (0.00055 * sampleRate)) // 99.99% settled within 5ms lookahead
        limRelease = 1.0 - exp(-1.0 / (0.210 * sampleRate))  // 210ms smooth musical release
        limHoldSamples = (0.002 * sampleRate).roundToInt().coerceAtLeast(16)
        compEnvDb = 0.0; compRmsSq = 0.0; compScL = 0.0; compScR = 0.0
        curInputGain = inputGain.toDouble().coerceIn(0.1, 2.0)
        appliedVersion = -1L
        return input
    }

    private fun refreshConfig(cfg: EqConfig) {
        val wasLim = limiterEnabled
        val nextBank = buildStereoBank(cfg, sampleRate)
        val eqOrTone = cfg.eqEnabled || cfg.toneEnabled

        // Smart Auto-Preamp: only cuts the amount by which combined EQ+manual preamp exceeds 0 dB
        val rawPreDb = if (eqOrTone) cfg.preampDb.toDouble() else 0.0
        val peakBoostDb = if (eqOrTone && cfg.autoPreamp) computePeakBoostDb(nextBank, sampleRate) else 0.0
        val autoCutDb = if (eqOrTone && cfg.autoPreamp && rawPreDb + peakBoostDb > 0.0) -(rawPreDb + peakBoostDb) else 0.0
        val effPreDb = (rawPreDb + autoCutDb).coerceIn(-24.0, 12.0)
        if (isPrimaryDeck()) AudioSpectrumBus.autoPreampCutDb = (-autoCutDb).toFloat().coerceAtLeast(0f)

        hasAnyEffect = (nextBank.left.count > 0 || nextBank.right.count > 0) ||
            (eqOrTone && abs(effPreDb) > 0.04) ||
            (eqOrTone && abs(cfg.stereoWidth - 1f) > 0.005f) ||
            cfg.compEnabled || abs(cfg.balance) > 0.01f

        limiterEnabled = cfg.limiter
        targetPreampGain = if (eqOrTone) 10.0.pow(effPreDb / 20.0) else 1.0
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

        val structChanged = cfg.mode != lastMode ||
            nextBank.left.count != stereoBank.left.count ||
            nextBank.right.count != stereoBank.right.count
        lastMode = cfg.mode
        stereoBank = nextBank
        if (structChanged) {
            for (c in z1.indices) { z1[c].fill(0.0); z2[c].fill(0.0) }
        }
        if (!wasLim && limiterEnabled) resetLimiter()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val rem = inputBuffer.remaining()
        if (rem == 0) return

        val v = EqStore.version
        if (v != appliedVersion) {
            refreshConfig(EqStore.config.value)
            appliedVersion = v
        }

        val feedSpec = AudioSpectrumBus.isActive() && isPrimaryDeck()
        if (feedSpec) AudioSpectrumBus.beginInputChunk(sampleRate)
        val is16 = encoding == C.ENCODING_PCM_16BIT
        val frameBytes = (if (is16) 2 else 4) * channels
        val frames = rem / frameBytes
        val out = replaceOutputBuffer(rem)

        val tgtInGain = inputGain.toDouble().coerceIn(0.1, 2.0)
        val needProcess = hasAnyEffect || limiterEnabled ||
            abs(tgtInGain - 1.0) > 0.004 || abs(curInputGain - 1.0) > 0.002 ||
            abs(curPreampGain - 1.0) > 0.002

        if (!needProcess) {
            if (isPrimaryDeck()) AudioSpectrumBus.compGrDb = 0f
            if (feedSpec && frames > 0) {
                val savedPos = inputBuffer.position()
                var sc = 0
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until channels) sum += if (is16) inputBuffer.short / 32768f else inputBuffer.float
                    specChunk[sc++] = sum / channels
                    if (sc == specChunk.size) { AudioSpectrumBus.pushBlock(specChunk, sc); sc = 0 }
                }
                if (sc > 0) AudioSpectrumBus.pushBlock(specChunk, sc)
                inputBuffer.position(savedPos)
            }
            out.put(inputBuffer)
            out.flip()
            return
        }

        val lb = stereoBank.left; val rb = stereoBank.right
        val pSm = paramSmooth
        val tgtPre = targetPreampGain; val tgtWid = targetStereoWidth
        val tgtBalL = targetBalanceL; val tgtBalR = targetBalanceR
        var cIn = curInputGain; var cPre = curPreampGain; var cWid = curStereoWidth
        var cBalL = curBalanceL; var cBalR = curBalanceR

        val doComp = compEnabled
        val cAtt = compAtt; val cRel = compRel; val cRmsA = compRmsAlpha
        val cSlope = (1.0 / compRatio) - 1.0
        val cThresh = compThreshDb; val cMakeup = compMakeupDb; val cScA = compScAlpha
        val doLim = limiterEnabled
        val doDither = is16 && ditherEnabled
        val att = limAttack; val rel = limRelease; val holdMax = limHoldSamples

        if (channels == 2) {
            val z1L = z1[0]; val z2L = z2[0]; val z1R = z1[1]; val z2R = z2[1]
            val lCnt = lb.count; val rCnt = rb.count
            val lb0 = lb.b0; val lb1 = lb.b1; val lb2 = lb.b2; val la1 = lb.a1; val la2 = lb.a2
            val rb0 = rb.b0; val rb1 = rb.b1; val rb2 = rb.b2; val ra1 = rb.a1; val ra2 = rb.a2
            val dL = limDelayL; val dR = limDelayR; val dLen = limDelayLen
            val mIdx = mqIdx; val mVal = mqVal; val mask = mqMask
            var dPos = limDelayPos; var sCnt = limSampleCounter
            var qH = mqHead; var qT = mqTail
            var lg = limGain; var hCnt = limHoldCnt
            var cEnv = compEnvDb; var cRms = compRmsSq; var scL = compScL; var scR = compScR
            var scIdx = 0

            for (f in 0 until frames) {
                cIn += pSm * (tgtInGain - cIn)
                cPre += pSm * (tgtPre - cPre)
                cWid += pSm * (tgtWid - cWid)
                cBalL += pSm * (tgtBalL - cBalL)
                cBalR += pSm * (tgtBalR - cBalR)
                val gIn = cIn * cPre

                var l = (if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()) * gIn
                var r = (if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()) * gIn

                for (k in 0 until lCnt) {
                    val yl = lb0[k] * l + z1L[k]
                    z1L[k] = lb1[k] * l - la1[k] * yl + z2L[k]
                    z2L[k] = lb2[k] * l - la2[k] * yl
                    l = yl
                }
                for (k in 0 until rCnt) {
                    val yr = rb0[k] * r + z1R[k]
                    z1R[k] = rb1[k] * r - ra1[k] * yr + z2R[k]
                    z2R[k] = rb2[k] * r - ra2[k] * yr
                    r = yr
                }

                if (doComp) {
                    val dl: Double; val dr: Double
                    if (cScA < 0.999) { scL += cScA * (l - scL); scR += cScA * (r - scR); dl = scL; dr = scR }
                    else { dl = l; dr = r }
                    val instSq = max(dl * dl, dr * dr)
                    cRms += cRmsA * (instSq - cRms)
                    val detDb = 10.0 * log10(cRms.coerceAtLeast(1e-12))
                    val over = detDb - cThresh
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
                    val mid = 0.5 * (l + r); val side = 0.5 * (l - r) * cWid
                    l = mid + side; r = mid - side
                }
                l *= cBalL; r *= cBalR

                if (doLim) {
                    val inPeak = max(abs(l), abs(r))
                    val outL = dL[dPos]; val outR = dR[dPos]
                    dL[dPos] = l; dR[dPos] = r
                    dPos++; if (dPos >= dLen) dPos = 0

                    val idx = sCnt++
                    val expire = idx - dLen
                    // Strict '<' keeps outL/outR (age == dLen) inside sliding max window!
                    while (qH != qT && mIdx[qH] < expire) qH = (qH + 1) and mask
                    while (qH != qT && mVal[(qT - 1) and mask] <= inPeak) qT = (qT - 1) and mask
                    mIdx[qT] = idx; mVal[qT] = inPeak
                    qT = (qT + 1) and mask

                    val winPeak = mVal[qH]
                    val targetG = if (winPeak > LIM_CEILING) LIM_CEILING / winPeak else 1.0
                    if (targetG < lg) {
                        lg += att * (targetG - lg)
                        hCnt = holdMax
                    } else if (hCnt > 0) {
                        hCnt--
                    } else {
                        lg += rel * (targetG - lg)
                    }
                    l = softGuard(outL * lg)
                    r = softGuard(outR * lg)
                } else {
                    l = softGuard(l)
                    r = softGuard(r)
                }

                if (feedSpec) {
                    specChunk[scIdx++] = ((l + r) * 0.5).toFloat()
                    if (scIdx == specChunk.size) { AudioSpectrumBus.pushBlock(specChunk, scIdx); scIdx = 0 }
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
            if (feedSpec && scIdx > 0) AudioSpectrumBus.pushBlock(specChunk, scIdx)
            limDelayPos = dPos; limSampleCounter = sCnt; mqHead = qH; mqTail = qT
            limGain = lg; limHoldCnt = hCnt
            compEnvDb = cEnv; compRmsSq = cRms; compScL = scL; compScR = scR
        } else {
            val ch = channels; val lCnt = lb.count
            val lb0 = lb.b0; val lb1 = lb.b1; val lb2 = lb.b2; val la1 = lb.a1; val la2 = lb.a2
            var lg = limGain; var hCnt = limHoldCnt; var cEnv = compEnvDb; var cRms = compRmsSq
            val tmp = DoubleArray(ch); var scIdx = 0
            for (f in 0 until frames) {
                cIn += pSm * (tgtInGain - cIn); cPre += pSm * (tgtPre - cPre)
                val gIn = cIn * cPre
                var peak = 0.0
                for (c in 0 until ch) {
                    var x = (if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()) * gIn
                    val z1c = z1[c]; val z2c = z2[c]
                    for (k in 0 until lCnt) {
                        val y = lb0[k] * x + z1c[k]
                        z1c[k] = lb1[k] * x - la1[k] * y + z2c[k]
                        z2c[k] = lb2[k] * x - la2[k] * y
                        x = y
                    }
                    tmp[c] = x; val ax = abs(x); if (ax > peak) peak = ax
                }
                if (doComp) {
                    cRms += cRmsA * (peak * peak - cRms)
                    val over = 10.0 * log10(cRms.coerceAtLeast(1e-12)) - cThresh
                    val targetGr = if (over <= 0.0) 0.0 else over * cSlope
                    cEnv += (if (targetGr < cEnv) cAtt else cRel) * (targetGr - cEnv)
                    val cg = exp((cEnv + cMakeup) * DB_TO_LN)
                    peak = 0.0
                    for (c in 0 until ch) { tmp[c] *= cg; val ax = abs(tmp[c]); if (ax > peak) peak = ax }
                }
                if (doLim) {
                    val targetG = if (peak > LIM_CEILING) LIM_CEILING / peak else 1.0
                    if (targetG < lg) { lg += att * (targetG - lg); hCnt = holdMax }
                    else if (hCnt > 0) hCnt-- else lg += rel * (targetG - lg)
                }
                var monoSum = 0.0
                for (c in 0 until ch) {
                    val v = softGuard(if (doLim) tmp[c] * lg else tmp[c])
                    monoSum += v
                    if (is16) {
                        val dd = if (doDither) nextTpdfLsb() else 0.0
                        out.putShort((v * 32767.0 + dd).roundToInt().coerceIn(-32768, 32767).toShort())
                    } else out.putFloat(v.toFloat())
                }
                if (feedSpec) {
                    specChunk[scIdx++] = (monoSum / ch).toFloat()
                    if (scIdx == specChunk.size) { AudioSpectrumBus.pushBlock(specChunk, scIdx); scIdx = 0 }
                }
            }
            if (feedSpec && scIdx > 0) AudioSpectrumBus.pushBlock(specChunk, scIdx)
            limGain = lg; limHoldCnt = hCnt; compEnvDb = cEnv; compRmsSq = cRms
        }

        curInputGain = cIn; curPreampGain = cPre; curStereoWidth = cWid
        curBalanceL = cBalL; curBalanceR = cBalR
        if (isPrimaryDeck()) AudioSpectrumBus.compGrDb = if (doComp) (-compEnvDb).toFloat().coerceAtLeast(0f) else 0f
        if (inputBuffer.hasRemaining()) out.put(inputBuffer)
        sanitizeDenormals()
        out.flip()
    }

    private fun softGuard(x: Double): Double {
        val ax = abs(x)
        if (ax <= SOFT_KNEE) return x
        return sign(x) * (SOFT_KNEE + 0.045 * tanh((ax - SOFT_KNEE) / 0.045))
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
        }
        if (abs(compScL) < 1e-24) compScL = 0.0
        if (abs(compScR) < 1e-24) compScR = 0.0
        if (compRmsSq < 1e-24) compRmsSq = 0.0
    }

    private fun resetLimiter() {
        limGain = 1.0; limHoldCnt = 0
        limDelayL.fill(0.0); limDelayR.fill(0.0)
        limDelayPos = 0; limSampleCounter = 0L; mqHead = 0; mqTail = 0
    }

    private fun clearStates() {
        for (c in z1.indices) { z1[c].fill(0.0); z2[c].fill(0.0) }
        resetLimiter()
        compEnvDb = 0.0; compRmsSq = 0.0; compScL = 0.0; compScR = 0.0
    }

    override fun onFlush() {
        clearStates()
        if (isPrimaryDeck()) AudioSpectrumBus.clear()
    }

    override fun onReset() {
        z1 = Array(2) { DoubleArray(MAX_FILTERS) }
        z2 = Array(2) { DoubleArray(MAX_FILTERS) }
        resetLimiter()
        compEnvDb = 0.0; compRmsSq = 0.0; compScL = 0.0; compScR = 0.0
        appliedVersion = -1L
    }
}
