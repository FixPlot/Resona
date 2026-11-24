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

    companion object {
        private const val MAX_FILTERS = 34
        private const val PEAK_Q = 1.41
        private const val SHELF_SLOPE = 0.85
        private const val BASS_FREQ = 95.0
        private const val TREBLE_FREQ = 8500.0
        private const val DB_TO_LN = 0.11512925464970229
        private const val COMP_KNEE_DB = 4.0
        private const val LIM_CEILING = 0.985 // -0.13 dBFS: completely transparent below clipping
        private const val LIM_HARD_GUARD = 0.996

        data class BiquadCoeffs(
            val b0: Double,
            val b1: Double,
            val b2: Double,
            val a1: Double,
            val a2: Double
        )

        class ChannelBank(
            val count: Int,
            val b0: DoubleArray,
            val b1: DoubleArray,
            val b2: DoubleArray,
            val a1: DoubleArray,
            val a2: DoubleArray
        )

        data class StereoBank(val left: ChannelBank, val right: ChannelBank)

        fun calcBiquad(
            type: EqFilterType,
            freqHz: Double,
            gainDb: Double,
            q: Double,
            fs: Double
        ): BiquadCoeffs? {
            val fc = freqHz.coerceIn(20.0, fs * 0.45)
            val qSafe = q.coerceIn(0.1, 12.0)
            val w0 = 2.0 * PI * fc / fs
            val cs = cos(w0)
            val sn = sin(w0)

            return when (type) {
                EqFilterType.PEAKING -> {
                    if (abs(gainDb) < 0.04) return null
                    val a = 10.0.pow(gainDb / 40.0)
                    val alpha = sn / (2.0 * qSafe)
                    val a0 = 1.0 + alpha / a
                    BiquadCoeffs(
                        (1.0 + alpha * a) / a0,
                        (-2.0 * cs) / a0,
                        (1.0 - alpha * a) / a0,
                        (-2.0 * cs) / a0,
                        (1.0 - alpha / a) / a0
                    )
                }
                EqFilterType.LOW_SHELF -> {
                    if (abs(gainDb) < 0.04) return null
                    val a = 10.0.pow(gainDb / 40.0)
                    val alpha = sn / (2.0 * qSafe)
                    val t = 2.0 * sqrt(a) * alpha
                    val a0 = (a + 1.0) + (a - 1.0) * cs + t
                    BiquadCoeffs(
                        (a * ((a + 1.0) - (a - 1.0) * cs + t)) / a0,
                        (2.0 * a * ((a - 1.0) - (a + 1.0) * cs)) / a0,
                        (a * ((a + 1.0) - (a - 1.0) * cs - t)) / a0,
                        (-2.0 * ((a - 1.0) + (a + 1.0) * cs)) / a0,
                        ((a + 1.0) + (a - 1.0) * cs - t) / a0
                    )
                }
                EqFilterType.HIGH_SHELF -> {
                    if (abs(gainDb) < 0.04) return null
                    val a = 10.0.pow(gainDb / 40.0)
                    val alpha = sn / (2.0 * qSafe)
                    val t = 2.0 * sqrt(a) * alpha
                    val a0 = (a + 1.0) - (a - 1.0) * cs + t
                    BiquadCoeffs(
                        (a * ((a + 1.0) + (a - 1.0) * cs + t)) / a0,
                        (-2.0 * a * ((a - 1.0) + (a + 1.0) * cs)) / a0,
                        (a * ((a + 1.0) + (a - 1.0) * cs - t)) / a0,
                        (2.0 * ((a - 1.0) - (a + 1.0) * cs)) / a0,
                        ((a + 1.0) - (a - 1.0) * cs - t) / a0
                    )
                }
                EqFilterType.LOW_PASS -> {
                    val alpha = sn / (2.0 * qSafe)
                    val a0 = 1.0 + alpha
                    BiquadCoeffs(((1.0 - cs) / 2.0) / a0, (1.0 - cs) / a0, ((1.0 - cs) / 2.0) / a0, (-2.0 * cs) / a0, (1.0 - alpha) / a0)
                }
                EqFilterType.HIGH_PASS -> {
                    val alpha = sn / (2.0 * qSafe)
                    val a0 = 1.0 + alpha
                    BiquadCoeffs(((1.0 + cs) / 2.0) / a0, (-(1.0 + cs)) / a0, ((1.0 + cs) / 2.0) / a0, (-2.0 * cs) / a0, (1.0 - alpha) / a0)
                }
                EqFilterType.BAND_PASS -> {
                    val alpha = sn / (2.0 * qSafe)
                    val a0 = 1.0 + alpha
                    BiquadCoeffs(alpha / a0, 0.0, -alpha / a0, (-2.0 * cs) / a0, (1.0 - alpha) / a0)
                }
            }
        }

        private fun buildToneShelf(isBass: Boolean, gainDb: Double, fs: Double): BiquadCoeffs? {
            if (abs(gainDb) < 0.04) return null
            val fc = min(if (isBass) BASS_FREQ else TREBLE_FREQ, fs * 0.44)
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * fc / fs
            val cs = cos(w0); val sn = sin(w0)
            val alpha = (sn / 2.0) * sqrt(((a + 1.0 / a) * (1.0 / SHELF_SLOPE - 1.0) + 2.0).coerceAtLeast(0.01))
            val t = 2.0 * sqrt(a) * alpha
            return if (isBass) {
                val a0 = (a + 1.0) + (a - 1.0) * cs + t
                BiquadCoeffs(
                    (a * ((a + 1.0) - (a - 1.0) * cs + t)) / a0,
                    (2.0 * a * ((a - 1.0) - (a + 1.0) * cs)) / a0,
                    (a * ((a + 1.0) - (a - 1.0) * cs - t)) / a0,
                    (-2.0 * ((a - 1.0) + (a + 1.0) * cs)) / a0,
                    ((a + 1.0) + (a - 1.0) * cs - t) / a0
                )
            } else {
                val a0 = (a + 1.0) - (a - 1.0) * cs + t
                BiquadCoeffs(
                    (a * ((a + 1.0) + (a - 1.0) * cs + t)) / a0,
                    (-2.0 * a * ((a - 1.0) + (a + 1.0) * cs)) / a0,
                    (a * ((a + 1.0) + (a - 1.0) * cs - t)) / a0,
                    (2.0 * ((a - 1.0) - (a + 1.0) * cs)) / a0,
                    ((a + 1.0) - (a - 1.0) * cs - t) / a0
                )
            }
        }

        private fun packBank(list: List<BiquadCoeffs>): ChannelBank {
            val n = list.size.coerceAtMost(MAX_FILTERS)
            val b0 = DoubleArray(n); val b1 = DoubleArray(n); val b2 = DoubleArray(n)
            val a1 = DoubleArray(n); val a2 = DoubleArray(n)
            for (i in 0 until n) {
                val c = list[i]
                b0[i] = c.b0; b1[i] = c.b1; b2[i] = c.b2; a1[i] = c.a1; a2[i] = c.a2
            }
            return ChannelBank(n, b0, b1, b2, a1, a2)
        }

        fun buildStereoBank(cfg: EqConfig, sampleRate: Int): StereoBank {
            val fs = sampleRate.coerceAtLeast(8000).toDouble()
            val leftList = ArrayList<BiquadCoeffs>(16)
            val rightList = ArrayList<BiquadCoeffs>(16)

            if (cfg.eqEnabled) {
                if (cfg.mode == EqMode.GRAPHIC) {
                    for (i in 0 until 10) {
                        val g = cfg.bands.getOrElse(i) { 0f }.toDouble()
                        calcBiquad(EqFilterType.PEAKING, EqStore.BAND_FREQS[i], g, PEAK_Q, fs)?.let {
                            leftList.add(it); rightList.add(it)
                        }
                    }
                } else {
                    for (b in cfg.parametricBands.take(EqStore.MAX_PARAMETRIC_BANDS)) {
                        val c = calcBiquad(b.type, b.freqHz.toDouble(), b.gainDb.toDouble(), b.q.toDouble(), fs) ?: continue
                        if (b.channel == EqChannel.STEREO || b.channel == EqChannel.LEFT) leftList.add(c)
                        if (b.channel == EqChannel.STEREO || b.channel == EqChannel.RIGHT) rightList.add(c)
                    }
                }
            }

            if (cfg.toneEnabled) {
                buildToneShelf(true, cfg.bassDb.toDouble(), fs)?.let { leftList.add(it); rightList.add(it) }
                buildToneShelf(false, cfg.trebleDb.toDouble(), fs)?.let { leftList.add(it); rightList.add(it) }
            }

            return StereoBank(packBank(leftList), packBank(rightList))
        }

        private fun biquadMagDb(c: BiquadCoeffs, c1: Double, s1: Double, c2: Double, s2: Double): Double {
            val nRe = c.b0 + c.b1 * c1 + c.b2 * c2
            val nIm = -c.b1 * s1 - c.b2 * s2
            val dRe = 1.0 + c.a1 * c1 + c.a2 * c2
            val dIm = -c.a1 * s1 - c.a2 * s2
            val magSq = (nRe * nRe + nIm * nIm) / (dRe * dRe + dIm * dIm).coerceAtLeast(1e-18)
            return 10.0 * log10(magSq.coerceAtLeast(1e-12))
        }

        fun computeBandCurve(band: EqBand, points: Int = 72): FloatArray {
            val fs = 48000.0
            val c = calcBiquad(band.type, band.freqHz.toDouble(), band.gainDb.toDouble(), band.q.toDouble(), fs)
                ?: return FloatArray(points)
            val out = FloatArray(points)
            for (p in 0 until points) {
                val frac = p.toDouble() / (points - 1).coerceAtLeast(1)
                val freq = 20.0 * 1000.0.pow(frac)
                val w = 2.0 * PI * freq / fs
                out[p] = biquadMagDb(c, cos(w), sin(w), cos(2.0 * w), sin(2.0 * w)).toFloat()
            }
            return out
        }

        fun computeResponseCurve(cfg: EqConfig, points: Int = 72): FloatArray {
            val fs = 48000.0
            val list = ArrayList<BiquadCoeffs>(16)
            if (cfg.eqEnabled) {
                if (cfg.mode == EqMode.GRAPHIC) {
                    for (i in 0 until 10) {
                        calcBiquad(EqFilterType.PEAKING, EqStore.BAND_FREQS[i], cfg.bands.getOrElse(i) { 0f }.toDouble(), PEAK_Q, fs)
                            ?.let { list.add(it) }
                    }
                } else {
                    for (b in cfg.parametricBands.take(EqStore.MAX_PARAMETRIC_BANDS)) {
                        calcBiquad(b.type, b.freqHz.toDouble(), b.gainDb.toDouble(), b.q.toDouble(), fs)?.let { list.add(it) }
                    }
                }
            }
            if (cfg.toneEnabled) {
                buildToneShelf(true, cfg.bassDb.toDouble(), fs)?.let { list.add(it) }
                buildToneShelf(false, cfg.trebleDb.toDouble(), fs)?.let { list.add(it) }
            }

            val out = FloatArray(points)
            val preamp = if (cfg.eqEnabled || cfg.toneEnabled) cfg.preampDb.toDouble() else 0.0
            for (p in 0 until points) {
                val frac = p.toDouble() / (points - 1).coerceAtLeast(1)
                val freq = 20.0 * 1000.0.pow(frac)
                val w = 2.0 * PI * freq / fs
                val c1 = cos(w); val s1 = sin(w); val c2 = cos(2.0 * w); val s2 = sin(2.0 * w)
                var db = preamp
                for (c in list) db += biquadMagDb(c, c1, s1, c2, s2)
                out[p] = db.toFloat()
            }
            return out
        }
    }

    private var sampleRate = 48000
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT
    private var appliedVersion = -1L

    private var dspActive = false
    private var limiterEnabled = true
    private var preampGain = 1.0
    private var stereoWidth = 1.0
    private var balanceL = 1.0
    private var balanceR = 1.0
    private var ditherEnabled = true
    private var rngState: Long = 0x2545F4914F6CDD1DL xor System.nanoTime()
    private var stereoBank = buildStereoBank(EqConfig(), 48000)

    // Compressor parameters & state
    private var compEnabled = false
    private var compAtt = 0.01
    private var compRel = 0.001
    private var compRatio = 2.0
    private var compThreshDb = -15.0
    private var compMakeupDb = 4.0
    private var compScAlpha = 1.0
    private var compScL = 0.0
    private var compScR = 0.0
    private var compEnvDb = 0.0

    // 64-bit DF2T filter states
    private var z1: Array<DoubleArray> = Array(2) { DoubleArray(MAX_FILTERS) }
    private var z2: Array<DoubleArray> = Array(2) { DoubleArray(MAX_FILTERS) }

    // 5ms Transparent Lookahead Limiter state (O(1) monotonic deque sliding max)
    private var limGain = 1.0
    private var limAttack = 0.02
    private var limRelease = 0.00025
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

        // Allocate exact 5ms lookahead delay line & power-of-2 monotonic deque
        limDelayLen = (0.005 * sampleRate).roundToInt().coerceIn(40, 1024)
        limDelayL = DoubleArray(limDelayLen)
        limDelayR = DoubleArray(limDelayLen)
        var cap = 64
        while (cap <= limDelayLen + 4) cap = cap shl 1
        mqMask = cap - 1
        mqIdx = LongArray(cap)
        mqVal = DoubleArray(cap)
        resetLimiter()

        compEnvDb = 0.0; compScL = 0.0; compScR = 0.0
        limAttack = 1.0 - exp(-1.0 / (0.0011 * sampleRate))
        limRelease = 1.0 - exp(-1.0 / (0.085 * sampleRate))
        appliedVersion = -1L
        return input
    }

    private fun refreshConfig(cfg: EqConfig) {
        val wasActive = dspActive
        val wasLim = limiterEnabled
        val nextBank = buildStereoBank(cfg, sampleRate)
        val hasFilters = nextBank.left.count > 0 || nextBank.right.count > 0
        val eqOrTone = cfg.eqEnabled || cfg.toneEnabled
        val hasPre = eqOrTone && abs(cfg.preampDb) > 0.04f
        val hasStereo = eqOrTone && abs(cfg.stereoWidth - 1f) > 0.005f
        val hasComp = cfg.compEnabled
        val hasBal = abs(cfg.balance) > 0.01f

        dspActive = hasFilters || hasPre || hasStereo || hasComp || hasBal
        limiterEnabled = cfg.limiter
        preampGain = if (eqOrTone) 10.0.pow(cfg.preampDb.toDouble() / 20.0) else 1.0
        stereoWidth = if (eqOrTone) cfg.stereoWidth.toDouble().coerceIn(0.0, 1.5) else 1.0

        val bal = cfg.balance.toDouble().coerceIn(-1.0, 1.0)
        balanceL = if (bal > 0.0) 1.0 - bal else 1.0
        balanceR = if (bal < 0.0) 1.0 + bal else 1.0
        ditherEnabled = cfg.ditherEnabled

        compEnabled = cfg.compEnabled
        val attSec = (cfg.compAttackMs.toDouble().coerceIn(0.5, 200.0)) / 1000.0
        val relSec = (cfg.compReleaseMs.toDouble().coerceIn(5.0, 1000.0)) / 1000.0
        compAtt = 1.0 - exp(-1.0 / (attSec * sampleRate))
        compRel = 1.0 - exp(-1.0 / (relSec * sampleRate))
        compRatio = cfg.compRatio.toDouble().coerceIn(1.0, 20.0)
        compThreshDb = cfg.compThresholdDb.toDouble().coerceIn(-40.0, 0.0)
        compMakeupDb = cfg.compGainDb.toDouble().coerceIn(0.0, 24.0)
        val scFreq = cfg.compFreqHz.toDouble()
        compScAlpha = if (scFreq >= sampleRate * 0.42) 1.0 else (1.0 - exp(-2.0 * PI * scFreq.coerceAtLeast(20.0) / sampleRate))

        val countChanged = nextBank.left.count != stereoBank.left.count || nextBank.right.count != stereoBank.right.count
        stereoBank = nextBank
        if ((!wasActive && dspActive) || countChanged) {
            clearStates()
        } else if (!wasLim && limiterEnabled) {
            resetLimiter()
        }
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
        val bytesPerSample = if (is16) 2 else 4
        val frameBytes = bytesPerSample * channels
        val frames = rem / frameBytes

        val out = replaceOutputBuffer(rem)
        if (!dspActive) {
            if (isPrimaryDeck()) AudioSpectrumBus.compGrDb = 0f
            if (feedSpec && frames > 0) {
                AudioSpectrumBus.sampleRate = sampleRate
                val savedPos = inputBuffer.position()
                var sc = 0
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until channels) {
                        sum += if (is16) inputBuffer.short / 32768f else inputBuffer.float
                    }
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

        if (feedSpec) AudioSpectrumBus.sampleRate = sampleRate

        val lb = stereoBank.left
        val rb = stereoBank.right
        val pre = preampGain
        val width = stereoWidth
        val doStereo = channels == 2 && abs(width - 1.0) > 0.005
        val doComp = compEnabled
        val cAtt = compAtt; val cRel = compRel
        val cSlope = (1.0 / compRatio) - 1.0
        val cThresh = compThreshDb; val cMakeup = compMakeupDb
        val cScAlpha = compScAlpha
        val balL = balanceL; val balR = balanceR
        val doLim = limiterEnabled
        val doDither = is16 && ditherEnabled
        val att = limAttack; val rel = limRelease

        if (channels == 2) {
            val z1L = z1[0]; val z2L = z2[0]
            val z1R = z1[1]; val z2R = z2[1]
            val lCnt = lb.count; val rCnt = rb.count
            val lb0 = lb.b0; val lb1 = lb.b1; val lb2 = lb.b2; val la1 = lb.a1; val la2 = lb.a2
            val rb0 = rb.b0; val rb1 = rb.b1; val rb2 = rb.b2; val ra1 = rb.a1; val ra2 = rb.a2
            val dL = limDelayL; val dR = limDelayR; val dLen = limDelayLen
            val mIdx = mqIdx; val mVal = mqVal; val mask = mqMask
            var dPos = limDelayPos
            var sCnt = limSampleCounter
            var qH = mqHead
            var qT = mqTail
            var lg = limGain
            var cEnv = compEnvDb
            var scL = compScL
            var scR = compScR
            var scIdx = 0

            for (f in 0 until frames) {
                var l = (if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()) * pre
                var r = (if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()) * pre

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
                    val det = if (cScAlpha < 0.999) {
                        scL += cScAlpha * (l - scL)
                        scR += cScAlpha * (r - scR)
                        max(abs(scL), abs(scR))
                    } else {
                        max(abs(l), abs(r))
                    }
                    val detDb = 20.0 * log10(det.coerceAtLeast(1e-6))
                    val over = detDb - cThresh
                    val targetGr = when {
                        over <= -COMP_KNEE_DB * 0.5 -> 0.0
                        over >= COMP_KNEE_DB * 0.5 -> over * cSlope
                        else -> {
                            val x = over + COMP_KNEE_DB * 0.5
                            cSlope * (x * x) / (2.0 * COMP_KNEE_DB)
                        }
                    }
                    cEnv += (if (targetGr < cEnv) cAtt else cRel) * (targetGr - cEnv)
                    val cg = exp((cEnv + cMakeup) * DB_TO_LN)
                    l *= cg
                    r *= cg
                }

                if (doStereo) {
                    val mid = 0.5 * (l + r)
                    val side = 0.5 * (l - r) * width
                    l = mid + side
                    r = mid - side
                }

                l *= balL
                r *= balR

                if (doLim) {
                    // True 5ms Lookahead Limiter (O(1) sliding max, zero distortion below 0.985)
                    val inPeak = max(abs(l), abs(r))
                    val outL = dL[dPos]
                    val outR = dR[dPos]
                    dL[dPos] = l
                    dR[dPos] = r
                    dPos++; if (dPos >= dLen) dPos = 0

                    val idx = sCnt++
                    val expire = idx - dLen
                    while (qH != qT && mIdx[qH] <= expire) qH = (qH + 1) and mask
                    while (qH != qT && mVal[(qT - 1) and mask] <= inPeak) qT = (qT - 1) and mask
                    mIdx[qT] = idx
                    mVal[qT] = inPeak
                    qT = (qT + 1) and mask

                    val winPeak = mVal[qH]
                    val targetG = if (winPeak > LIM_CEILING) LIM_CEILING / winPeak else 1.0
                    lg += (if (targetG < lg) att else rel) * (targetG - lg)

                    val outPeak = max(abs(outL), abs(outR))
                    val safeG = if (outPeak * lg > LIM_HARD_GUARD) LIM_HARD_GUARD / outPeak else lg
                    l = outL * safeG
                    r = outR * safeG
                } else {
                    l = l.coerceIn(-1.0, 1.0)
                    r = r.coerceIn(-1.0, 1.0)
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
                    out.putFloat(l.toFloat())
                    out.putFloat(r.toFloat())
                }
            }
            if (feedSpec && scIdx > 0) AudioSpectrumBus.pushBlock(specChunk, scIdx)
            limDelayPos = dPos
            limSampleCounter = sCnt
            mqHead = qH
            mqTail = qT
            limGain = lg
            compEnvDb = cEnv
            compScL = scL
            compScR = scR
            if (isPrimaryDeck()) AudioSpectrumBus.compGrDb = if (doComp) (-cEnv).toFloat().coerceAtLeast(0f) else 0f
        } else {
            val ch = channels
            val lCnt = lb.count
            val lb0 = lb.b0; val lb1 = lb.b1; val lb2 = lb.b2; val la1 = lb.a1; val la2 = lb.a2
            var lg = limGain
            var cEnv = compEnvDb
            val tmp = DoubleArray(ch)
            var scIdx = 0
            for (f in 0 until frames) {
                var peak = 0.0
                for (c in 0 until ch) {
                    var x = (if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()) * pre
                    val z1c = z1[c]; val z2c = z2[c]
                    for (k in 0 until lCnt) {
                        val y = lb0[k] * x + z1c[k]
                        z1c[k] = lb1[k] * x - la1[k] * y + z2c[k]
                        z2c[k] = lb2[k] * x - la2[k] * y
                        x = y
                    }
                    tmp[c] = x
                    val ax = abs(x)
                    if (ax > peak) peak = ax
                }
                if (doComp) {
                    val detDb = 20.0 * log10(peak.coerceAtLeast(1e-6))
                    val over = detDb - cThresh
                    val targetGr = if (over <= 0.0) 0.0 else over * cSlope
                    cEnv += (if (targetGr < cEnv) cAtt else cRel) * (targetGr - cEnv)
                    val cg = exp((cEnv + cMakeup) * DB_TO_LN)
                    peak = 0.0
                    for (c in 0 until ch) {
                        tmp[c] *= cg
                        val ax = abs(tmp[c])
                        if (ax > peak) peak = ax
                    }
                }
                if (doLim) {
                    val targetG = if (peak > LIM_CEILING) LIM_CEILING / peak else 1.0
                    lg += (if (targetG < lg) att else rel) * (targetG - lg)
                }
                val safeG = if (doLim && peak * lg > LIM_HARD_GUARD) LIM_HARD_GUARD / peak else lg
                var monoSum = 0.0
                for (c in 0 until ch) {
                    val v = if (doLim) (tmp[c] * safeG) else tmp[c].coerceIn(-1.0, 1.0)
                    monoSum += v
                    if (is16) {
                        val dd = if (doDither) nextTpdfLsb() else 0.0
                        out.putShort((v * 32767.0 + dd).roundToInt().coerceIn(-32768, 32767).toShort())
                    } else {
                        out.putFloat(v.toFloat())
                    }
                }
                if (feedSpec) {
                    specChunk[scIdx++] = (monoSum / ch).toFloat()
                    if (scIdx == specChunk.size) { AudioSpectrumBus.pushBlock(specChunk, scIdx); scIdx = 0 }
                }
            }
            if (feedSpec && scIdx > 0) AudioSpectrumBus.pushBlock(specChunk, scIdx)
            limGain = lg
            compEnvDb = cEnv
            if (isPrimaryDeck()) AudioSpectrumBus.compGrDb = if (doComp) (-cEnv).toFloat().coerceAtLeast(0f) else 0f
        }

        if (inputBuffer.hasRemaining()) out.put(inputBuffer)
        sanitizeDenormals()
        out.flip()
    }

    private fun nextUniformHalf(): Double {
        var x = rngState
        if (x == 0L) x = 0x2545F4914F6CDD1DL
        x = x xor (x ushr 12)
        x = x xor (x shl 25)
        x = x xor (x ushr 27)
        rngState = x
        val prod = x * 2685821657736338717L
        return ((prod ushr 32).toDouble() / 4294967296.0) - 0.5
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
    }

    private fun resetLimiter() {
        limGain = 1.0
        limDelayL.fill(0.0)
        limDelayR.fill(0.0)
        limDelayPos = 0
        limSampleCounter = 0L
        mqHead = 0
        mqTail = 0
    }

    private fun clearStates() {
        for (c in z1.indices) {
            z1[c].fill(0.0)
            z2[c].fill(0.0)
        }
        resetLimiter()
        compEnvDb = 0.0; compScL = 0.0; compScR = 0.0
    }

    override fun onFlush() {
        clearStates()
        if (isPrimaryDeck()) AudioSpectrumBus.clear()
    }
    override fun onReset() {
        z1 = Array(2) { DoubleArray(MAX_FILTERS) }
        z2 = Array(2) { DoubleArray(MAX_FILTERS) }
        resetLimiter()
        compEnvDb = 0.0; compScL = 0.0; compScR = 0.0
        appliedVersion = -1L
    }
}
