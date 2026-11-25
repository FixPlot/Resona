package com.aidj.app

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.*

@OptIn(UnstableApi::class)
class BassSwapAudioProcessor : BaseAudioProcessor() {
    @Volatile var bassGain: Float = 1.0f
    @Volatile var midGain: Float = 1.0f
    @Volatile var highGain: Float = 1.0f
    @Volatile var hpfFreqHz: Float = 20.0f
    @Volatile var lpfFreqHz: Float = 20000.0f
    @Volatile var dryGain: Float = 1.0f
    @Volatile var echoSend: Float = 0.0f
    @Volatile var echoWet: Float = 0.0f
    @Volatile var echoDelayMs: Float = 250.0f
    @Volatile var echoFeedback: Float = 0.46f

    private var sampleRate = 48000
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT

    private var alphaLow = 0.025
    private var alphaHigh = 0.34
    private var paramSmooth = 0.0014
    private var echoLpAlpha = 0.36
    private var echoHpAlpha = 0.03

    private var lpL1 = DoubleArray(0); private var lpL2 = DoubleArray(0)
    private var lpH1 = DoubleArray(0); private var lpH2 = DoubleArray(0)
    private var hpfIc1 = DoubleArray(0); private var hpfIc2 = DoubleArray(0)
    private var lpfIc1 = DoubleArray(0); private var lpfIc2 = DoubleArray(0)

    private var echoCap = 52800
    private var echoBufL = FloatArray(0)
    private var echoBufR = FloatArray(0)
    private var echoWrite = 0
    private var echoLpL = 0.0; private var echoLpR = 0.0
    private var echoHpL = 0.0; private var echoHpR = 0.0
    @Volatile private var echoTailFrames = 0
    private var smpBuf = DoubleArray(2)

    private var curLow = 1.0; private var curMid = 1.0; private var curHigh = 1.0
    private var curHpfLog = ln(20.0); private var curLpfLog = ln(20000.0)
    private var curDry = 1.0; private var curSend = 0.0; private var curWet = 0.0
    private var wasActive = false

    fun resetTransition() {
        bassGain = 1.0f
        midGain = 1.0f
        highGain = 1.0f
        hpfFreqHz = 20.0f
        lpfFreqHz = 20000.0f
        dryGain = 1.0f
        echoSend = 0.0f
        echoWet = 0.0f
        echoFeedback = 0.46f
        echoTailFrames = 0
    }

    private fun isTargetNeutral(): Boolean =
        abs(bassGain - 1f) < 0.002f &&
            abs(midGain - 1f) < 0.002f &&
            abs(highGain - 1f) < 0.002f &&
            hpfFreqHz <= 22f &&
            lpfFreqHz >= 19500f &&
            abs(dryGain - 1f) < 0.002f &&
            echoSend <= 0.002f &&
            echoWet <= 0.002f

    private fun isSettledNeutral(): Boolean =
        isTargetNeutral() &&
            echoTailFrames <= 0 &&
            abs(curLow - 1.0) < 0.004 &&
            abs(curMid - 1.0) < 0.004 &&
            abs(curHigh - 1.0) < 0.004 &&
            curHpfLog <= ln(23.0) &&
            curLpfLog >= ln(min(19000.0, sampleRate * 0.435)) &&
            abs(curDry - 1.0) < 0.004 &&
            curWet < 0.003

    override fun onConfigure(input: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (input.encoding != C.ENCODING_PCM_16BIT && input.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(input)
        }
        sampleRate = input.sampleRate.coerceAtLeast(8000)
        channels = input.channelCount.coerceIn(1, 8)
        encoding = input.encoding
        val fs = sampleRate.toDouble()
        alphaLow = 1.0 - exp(-2.0 * PI * 210.0 / fs)
        alphaHigh = 1.0 - exp(-2.0 * PI * 3200.0 / fs)
        paramSmooth = 1.0 - exp(-1.0 / (0.015 * fs))
        echoLpAlpha = 1.0 - exp(-2.0 * PI * 3600.0 / fs)
        echoHpAlpha = 1.0 - exp(-2.0 * PI * 240.0 / fs)

        lpL1 = DoubleArray(channels); lpL2 = DoubleArray(channels)
        lpH1 = DoubleArray(channels); lpH2 = DoubleArray(channels)
        hpfIc1 = DoubleArray(channels); hpfIc2 = DoubleArray(channels)
        lpfIc1 = DoubleArray(channels); lpfIc2 = DoubleArray(channels)
        smpBuf = DoubleArray(channels)

        echoCap = (sampleRate * 1.08).roundToInt().coerceIn(8800, 110000)
        echoBufL = FloatArray(echoCap)
        echoBufR = FloatArray(echoCap)
        echoWrite = 0
        echoLpL = 0.0; echoLpR = 0.0; echoHpL = 0.0; echoHpR = 0.0
        echoTailFrames = 0
        snapParamsToTargets()
        wasActive = false
        return input
    }

    private fun snapParamsToTargets() {
        curLow = bassGain.toDouble().coerceIn(0.0, 1.3)
        curMid = midGain.toDouble().coerceIn(0.0, 1.3)
        curHigh = highGain.toDouble().coerceIn(0.0, 1.3)
        curHpfLog = ln(hpfFreqHz.toDouble().coerceIn(20.0, 6500.0))
        curLpfLog = ln(lpfFreqHz.toDouble().coerceIn(350.0, 20000.0))
        curDry = dryGain.toDouble().coerceIn(0.0, 1.2)
        curSend = echoSend.toDouble().coerceIn(0.0, 1.0)
        curWet = echoWet.toDouble().coerceIn(0.0, 1.0)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val rem = inputBuffer.remaining()
        if (rem == 0) return
        val out = replaceOutputBuffer(rem)

        if (!wasActive && isTargetNeutral()) {
            out.put(inputBuffer)
            out.flip()
            return
        }
        if (wasActive && isSettledNeutral()) {
            wasActive = false
            clearStates()
            out.put(inputBuffer)
            out.flip()
            return
        }

        val ch = channels
        val is16 = encoding == C.ENCODING_PCM_16BIT
        val frameBytes = (if (is16) 2 else 4) * ch
        val frames = rem / frameBytes

        if (!wasActive) {
            clearStates()
            snapParamsToTargets()
            val startPos = inputBuffer.position()
            for (c in 0 until ch) {
                val s = if (is16) {
                    if (inputBuffer.remaining() >= 2) inputBuffer.short / 32768.0 else 0.0
                } else {
                    if (inputBuffer.remaining() >= 4) inputBuffer.float.toDouble() else 0.0
                }
                lpL1[c] = s; lpL2[c] = s; lpH1[c] = s; lpH2[c] = s
            }
            inputBuffer.position(startPos)
            wasActive = true
        }

        val fs = sampleRate.toDouble()
        val maxHpf = min(6500.0, fs * 0.35)
        val maxLpf = min(20000.0, fs * 0.455)
        val tgtLow = bassGain.toDouble().coerceIn(0.0, 1.3)
        val tgtMid = midGain.toDouble().coerceIn(0.0, 1.3)
        val tgtHigh = highGain.toDouble().coerceIn(0.0, 1.3)
        val tgtHpfLog = ln(hpfFreqHz.toDouble().coerceIn(20.0, maxHpf))
        val tgtLpfLog = ln(lpfFreqHz.toDouble().coerceIn(350.0, maxLpf))
        val tgtDry = dryGain.toDouble().coerceIn(0.0, 1.2)
        val tgtSend = echoSend.toDouble().coerceIn(0.0, 1.0)
        val tgtWet = echoWet.toDouble().coerceIn(0.0, 1.0)
        val fb = echoFeedback.toDouble().coerceIn(0.0, 0.72)

        if (tgtSend > 0.002 || tgtWet > 0.002) {
            echoTailFrames = (sampleRate * 1.4).toInt()
        } else if (echoTailFrames > 0) {
            echoTailFrames = (echoTailFrames - frames).coerceAtLeast(0)
        }
        val runEcho = echoTailFrames > 0 && echoBufL.isNotEmpty()

        val delayL = (echoDelayMs.toDouble().coerceIn(70.0, 980.0) * fs / 1000.0).roundToInt().coerceIn(64, echoCap - 2)
        val delayR = (delayL * 0.965).roundToInt().coerceIn(64, echoCap - 2)

        val pSm = paramSmooth
        val aL = alphaLow; val aH = alphaHigh
        val eLpA = echoLpAlpha; val eHpA = echoHpAlpha
        val svfK = 1.15 // Clean musical Q ~ 0.87

        var cLow = curLow; var cMid = curMid; var cHigh = curHigh
        var cHpfL = curHpfLog; var cLpfL = curLpfLog
        var cDry = curDry; var cSend = curSend; var cWet = curWet

        var hA1 = 1.0; var hA2 = 0.0; var hA3 = 0.0; var hBlend = 0.0
        var lA1 = 1.0; var lA2 = 0.0; var lA3 = 0.0; var lBlend = 0.0

        val smp = if (smpBuf.size >= ch) smpBuf else DoubleArray(ch).also { smpBuf = it }
        var eW = echoWrite
        var eLpL = echoLpL; var eLpR = echoLpR
        var eHpL = echoHpL; var eHpR = echoHpR

        for (f in 0 until frames) {
            cLow += pSm * (tgtLow - cLow)
            cMid += pSm * (tgtMid - cMid)
            cHigh += pSm * (tgtHigh - cHigh)
            cHpfL += pSm * (tgtHpfLog - cHpfL)
            cLpfL += pSm * (tgtLpfLog - cLpfL)
            cDry += pSm * (tgtDry - cDry)
            cSend += pSm * (tgtSend - cSend)
            cWet += pSm * (tgtWet - cWet)

            if ((f and 15) == 0) {
                val hFc = exp(cHpfL).coerceIn(20.0, maxHpf)
                hBlend = ((hFc - 20.0) / 14.0).coerceIn(0.0, 1.0)
                if (hBlend > 0.001) {
                    val g = tan(PI * hFc / fs)
                    hA1 = 1.0 / (1.0 + g * (g + svfK)); hA2 = g * hA1; hA3 = g * hA2
                }
                val lFc = exp(cLpfL).coerceIn(350.0, maxLpf)
                lBlend = (((maxLpf - 180.0) - lFc) / 1400.0).coerceIn(0.0, 1.0)
                if (lBlend > 0.001) {
                    val g = tan(PI * lFc / fs)
                    lA1 = 1.0 / (1.0 + g * (g + svfK)); lA2 = g * lA1; lA3 = g * lA2
                }
            }

            val doEq = abs(cLow - 1.0) > 0.002 || abs(cMid - 1.0) > 0.002 || abs(cHigh - 1.0) > 0.002

            for (c in 0 until ch) {
                var x = if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()

                // 1. Exact-reconstruction 3-band EQ isolator
                val l1 = lpL1[c] + aL * (x - lpL1[c]); lpL1[c] = l1
                val l2 = lpL2[c] + aL * (l1 - lpL2[c]); lpL2[c] = l2
                val h1 = lpH1[c] + aH * (x - lpH1[c]); lpH1[c] = h1
                val h2 = lpH2[c] + aH * (h1 - lpH2[c]); lpH2[c] = h2
                if (doEq) {
                    x = l2 * cLow + (h2 - l2) * cMid + (x - h2) * cHigh
                }

                // 2. Cytomic TPT SVF HPF sweep
                if (hBlend > 0.001) {
                    val v3 = x - hpfIc2[c]
                    val v1 = hA1 * hpfIc1[c] + hA2 * v3
                    val v2 = hpfIc2[c] + hA2 * hpfIc1[c] + hA3 * v3
                    hpfIc1[c] = 2.0 * v1 - hpfIc1[c]
                    hpfIc2[c] = 2.0 * v2 - hpfIc2[c]
                    val hp = x - svfK * v1 - v2
                    x += hBlend * (hp - x)
                }

                // 3. Cytomic TPT SVF LPF sweep
                if (lBlend > 0.001) {
                    val v3 = x - lpfIc2[c]
                    val v1 = lA1 * lpfIc1[c] + lA2 * v3
                    val v2 = lpfIc2[c] + lA2 * lpfIc1[c] + lA3 * v3
                    lpfIc1[c] = 2.0 * v1 - lpfIc1[c]
                    lpfIc2[c] = 2.0 * v2 - lpfIc2[c]
                    x += lBlend * (v2 - x)
                }

                smp[c] = x
            }

            // 4. BPM-synced diffused bandpass Echo-Wash
            if (runEcho) {
                val xL = smp[0]
                val xR = if (ch > 1) smp[1] else xL
                var rL = eW - delayL; if (rL < 0) rL += echoCap
                var rR = eW - delayR; if (rR < 0) rR += echoCap
                val tapL = echoBufL[rL].toDouble()
                val tapR = echoBufR[rR].toDouble()
                val mixL = tapL * 0.82 + tapR * 0.18
                val mixR = tapR * 0.82 + tapL * 0.18
                eLpL += eLpA * (mixL - eLpL); eHpL += eHpA * (eLpL - eHpL)
                val fL = eLpL - eHpL
                eLpR += eLpA * (mixR - eLpR); eHpR += eHpA * (eLpR - eHpR)
                val fR = eLpR - eHpR

                echoBufL[eW] = (xL * cSend + fL * fb).coerceIn(-1.5, 1.5).toFloat()
                echoBufR[eW] = (xR * cSend + fR * fb).coerceIn(-1.5, 1.5).toFloat()
                if (++eW >= echoCap) eW = 0

                smp[0] = xL * cDry + fL * cWet
                if (ch > 1) smp[1] = xR * cDry + fR * cWet
                for (c in 2 until ch) smp[c] *= cDry
            } else {
                for (c in 0 until ch) smp[c] *= cDry
            }

            for (c in 0 until ch) {
                val y = if (is16) softLimit(smp[c]) else smp[c]
                if (is16) out.putShort((y * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort())
                else out.putFloat(y.toFloat())
            }
        }

        curLow = cLow; curMid = cMid; curHigh = cHigh
        curHpfLog = cHpfL; curLpfLog = cLpfL
        curDry = cDry; curSend = cSend; curWet = cWet
        echoWrite = eW
        echoLpL = if (abs(eLpL) < 1e-24) 0.0 else eLpL
        echoLpR = if (abs(eLpR) < 1e-24) 0.0 else eLpR
        echoHpL = if (abs(eHpL) < 1e-24) 0.0 else eHpL
        echoHpR = if (abs(eHpR) < 1e-24) 0.0 else eHpR
        sanitizeDenormals()
        if (inputBuffer.hasRemaining()) out.put(inputBuffer)
        out.flip()
    }

    private fun softLimit(x: Double): Double {
        val ax = abs(x)
        if (ax <= 0.92) return x
        return sign(x) * (0.92 + 0.08 * tanh((ax - 0.92) / 0.08))
    }

    private fun sanitizeDenormals() {
        for (c in 0 until channels) {
            if (abs(lpL1[c]) < 1e-24) lpL1[c] = 0.0; if (abs(lpL2[c]) < 1e-24) lpL2[c] = 0.0
            if (abs(lpH1[c]) < 1e-24) lpH1[c] = 0.0; if (abs(lpH2[c]) < 1e-24) lpH2[c] = 0.0
            if (abs(hpfIc1[c]) < 1e-24) hpfIc1[c] = 0.0; if (abs(hpfIc2[c]) < 1e-24) hpfIc2[c] = 0.0
            if (abs(lpfIc1[c]) < 1e-24) lpfIc1[c] = 0.0; if (abs(lpfIc2[c]) < 1e-24) lpfIc2[c] = 0.0
        }
    }

    private fun clearStates() {
        lpL1.fill(0.0); lpL2.fill(0.0); lpH1.fill(0.0); lpH2.fill(0.0)
        hpfIc1.fill(0.0); hpfIc2.fill(0.0); lpfIc1.fill(0.0); lpfIc2.fill(0.0)
        if (echoBufL.isNotEmpty()) { echoBufL.fill(0f); echoBufR.fill(0f) }
        echoWrite = 0; echoLpL = 0.0; echoLpR = 0.0; echoHpL = 0.0; echoHpR = 0.0
        echoTailFrames = 0
    }

    override fun onFlush() {
        clearStates()
        snapParamsToTargets()
        wasActive = false
    }

    override fun onReset() {
        lpL1 = DoubleArray(0); lpL2 = DoubleArray(0); lpH1 = DoubleArray(0); lpH2 = DoubleArray(0)
        hpfIc1 = DoubleArray(0); hpfIc2 = DoubleArray(0); lpfIc1 = DoubleArray(0); lpfIc2 = DoubleArray(0)
        echoBufL = FloatArray(0); echoBufR = FloatArray(0)
        resetTransition()
        wasActive = false
    }
}
