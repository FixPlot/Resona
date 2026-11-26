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
    @Volatile var echoFeedback: Float = 0.40f

    private var sampleRate = 48000
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT

    private var paramSmooth = 0.0014
    private var echoLpAlpha = 0.36; private var echoHpAlpha = 0.03

    private var lsIc1 = DoubleArray(0); private var lsIc2 = DoubleArray(0)
    private var mdIc1 = DoubleArray(0); private var mdIc2 = DoubleArray(0)
    private var hsIc1 = DoubleArray(0); private var hsIc2 = DoubleArray(0)
    private var hpfIc1 = DoubleArray(0); private var hpfIc2 = DoubleArray(0)
    private var lpfIc1 = DoubleArray(0); private var lpfIc2 = DoubleArray(0)

    private var echoCap = 52800
    private var echoBufL = FloatArray(0); private var echoBufR = FloatArray(0)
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
        bassGain = 1.0f; midGain = 1.0f; highGain = 1.0f
        hpfFreqHz = 20.0f; lpfFreqHz = 20000.0f
        dryGain = 1.0f; echoSend = 0.0f; echoWet = 0.0f
        echoFeedback = 0.40f; echoTailFrames = 0
    }

    private fun isTargetNeutral(): Boolean =
        abs(bassGain - 1f) < 0.002f && abs(midGain - 1f) < 0.002f && abs(highGain - 1f) < 0.002f &&
            hpfFreqHz <= 22f && lpfFreqHz >= 19500f && abs(dryGain - 1f) < 0.002f &&
            echoSend <= 0.002f && echoWet <= 0.002f

    private fun isSettledNeutral(): Boolean =
        isTargetNeutral() && echoTailFrames <= 0 &&
            abs(curLow - 1.0) < 0.004 && abs(curMid - 1.0) < 0.004 && abs(curHigh - 1.0) < 0.004 &&
            curHpfLog <= ln(23.0) && curLpfLog >= ln(min(19000.0, sampleRate * 0.435)) &&
            abs(curDry - 1.0) < 0.004 && curWet < 0.003

    override fun onConfigure(input: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (input.encoding != C.ENCODING_PCM_16BIT && input.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(input)
        }
        sampleRate = input.sampleRate.coerceAtLeast(8000)
        channels = input.channelCount.coerceIn(1, 8)
        encoding = input.encoding
        val fs = sampleRate.toDouble()
        paramSmooth = 1.0 - exp(-1.0 / (0.016 * fs))
        echoLpAlpha = 1.0 - exp(-2.0 * PI * 3200.0 / fs)
        echoHpAlpha = 1.0 - exp(-2.0 * PI * 260.0 / fs)

        lsIc1 = DoubleArray(channels); lsIc2 = DoubleArray(channels)
        mdIc1 = DoubleArray(channels); mdIc2 = DoubleArray(channels)
        hsIc1 = DoubleArray(channels); hsIc2 = DoubleArray(channels)
        hpfIc1 = DoubleArray(channels); hpfIc2 = DoubleArray(channels)
        lpfIc1 = DoubleArray(channels); lpfIc2 = DoubleArray(channels)
        smpBuf = DoubleArray(channels)

        echoCap = (sampleRate * 1.08).roundToInt().coerceIn(8800, 110000)
        echoBufL = FloatArray(echoCap); echoBufR = FloatArray(echoCap)
        clearStates(); snapParamsToTargets(); wasActive = false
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
        if (!wasActive && isTargetNeutral()) { out.put(inputBuffer); out.flip(); return }
        if (wasActive && isSettledNeutral()) { wasActive = false; clearStates(); out.put(inputBuffer); out.flip(); return }

        val ch = channels
        val is16 = encoding == C.ENCODING_PCM_16BIT
        val frames = rem / ((if (is16) 2 else 4) * ch)
        if (!wasActive) { clearStates(); snapParamsToTargets(); wasActive = true }

        val fs = sampleRate.toDouble()
        val maxHpf = min(4000.0, fs * 0.25)
        val maxLpf = min(20000.0, fs * 0.455)
        val tgtLow = bassGain.toDouble().coerceIn(0.0, 1.3)
        val tgtMid = midGain.toDouble().coerceIn(0.0, 1.3)
        val tgtHigh = highGain.toDouble().coerceIn(0.0, 1.3)
        val tgtHpfLog = ln(hpfFreqHz.toDouble().coerceIn(20.0, maxHpf))
        val tgtLpfLog = ln(lpfFreqHz.toDouble().coerceIn(350.0, maxLpf))
        val tgtDry = dryGain.toDouble().coerceIn(0.0, 1.2)
        val tgtSend = echoSend.toDouble().coerceIn(0.0, 1.0)
        val tgtWet = echoWet.toDouble().coerceIn(0.0, 1.0)
        val fb = echoFeedback.toDouble().coerceIn(0.0, 0.65)

        if (tgtSend > 0.002 || tgtWet > 0.002) echoTailFrames = (sampleRate * 1.25).toInt()
        else if (echoTailFrames > 0) echoTailFrames = (echoTailFrames - frames).coerceAtLeast(0)
        val runEcho = echoTailFrames > 0 && echoBufL.isNotEmpty()

        val delayL = (echoDelayMs.toDouble().coerceIn(80.0, 950.0) * fs / 1000.0).roundToInt().coerceIn(64, echoCap - 2)
        val delayR = (delayL * 0.968).roundToInt().coerceIn(64, echoCap - 2)
        val pSm = paramSmooth; val svfK = 1.4142
        val tanLow = tan(PI * 185.0 / fs); val tanMid = tan(PI * 950.0 / fs); val tanHigh = tan(PI * 3400.0 / fs)
        val eLpA = echoLpAlpha; val eHpA = echoHpAlpha

        var cLow = curLow; var cMid = curMid; var cHigh = curHigh
        var cHpfL = curHpfLog; var cLpfL = curLpfLog
        var cDry = curDry; var cSend = curSend; var cWet = curWet

        var lsA1 = 1.0; var lsA2 = 0.0; var lsA3 = 0.0; var lsM1 = 0.0; var lsM2 = 0.0; var lsOn = false
        var mdA1 = 1.0; var mdA2 = 0.0; var mdA3 = 0.0; var mdM1 = 0.0; var mdOn = false
        var hsA1 = 1.0; var hsA2 = 0.0; var hsA3 = 0.0; var hsM0 = 1.0; var hsM1 = 0.0; var hsM2 = 0.0; var hsOn = false
        var hA1 = 1.0; var hA2 = 0.0; var hA3 = 0.0; var hBlend = 0.0
        var lA1 = 1.0; var lA2 = 0.0; var lA3 = 0.0; var lBlend = 0.0

        val smp = if (smpBuf.size >= ch) smpBuf else DoubleArray(ch).also { smpBuf = it }
        var eW = echoWrite; var eLpL = echoLpL; var eLpR = echoLpR; var eHpL = echoHpL; var eHpR = echoHpR

        for (f in 0 until frames) {
            cLow += pSm * (tgtLow - cLow); cMid += pSm * (tgtMid - cMid); cHigh += pSm * (tgtHigh - cHigh)
            cHpfL += pSm * (tgtHpfLog - cHpfL); cLpfL += pSm * (tgtLpfLog - cLpfL)
            cDry += pSm * (tgtDry - cDry); cSend += pSm * (tgtSend - cSend); cWet += pSm * (tgtWet - cWet)

            if ((f and 15) == 0) {
                lsOn = abs(cLow - 1.0) > 0.002
                if (lsOn) {
                    val gLin = cLow.coerceIn(0.02, 1.3); val a = sqrt(gLin); val g = tanLow / sqrt(a)
                    lsA1 = 1.0 / (1.0 + g * (g + svfK)); lsA2 = g * lsA1; lsA3 = g * lsA2
                    lsM1 = svfK * (a - 1.0); lsM2 = gLin - 1.0
                }
                mdOn = abs(cMid - 1.0) > 0.002
                if (mdOn) {
                    val gLin = cMid.coerceIn(0.20, 1.3); val a = sqrt(gLin); val k = 1.0 / (0.65 * a)
                    mdA1 = 1.0 / (1.0 + tanMid * (tanMid + k)); mdA2 = tanMid * mdA1; mdA3 = tanMid * mdA2
                    mdM1 = k * (gLin - 1.0)
                }
                hsOn = abs(cHigh - 1.0) > 0.002
                if (hsOn) {
                    val gLin = cHigh.coerceIn(0.08, 1.3); val a = sqrt(gLin); val g = tanHigh * sqrt(a)
                    hsA1 = 1.0 / (1.0 + g * (g + svfK)); hsA2 = g * hsA1; hsA3 = g * hsA2
                    hsM0 = gLin; hsM1 = svfK * (1.0 - a) * a; hsM2 = 1.0 - gLin
                }
                val hFc = exp(cHpfL).coerceIn(20.0, maxHpf)
                hBlend = ((hFc - 20.0) / 18.0).coerceIn(0.0, 1.0)
                if (hBlend > 0.001) { val g = tan(PI * hFc / fs); hA1 = 1.0 / (1.0 + g * (g + svfK)); hA2 = g * hA1; hA3 = g * hA2 }
                val lFc = exp(cLpfL).coerceIn(350.0, maxLpf)
                lBlend = (((maxLpf - 220.0) - lFc) / 1800.0).coerceIn(0.0, 1.0)
                if (lBlend > 0.001) { val g = tan(PI * lFc / fs); lA1 = 1.0 / (1.0 + g * (g + svfK)); lA2 = g * lA1; lA3 = g * lA2 }
            }

            for (c in 0 until ch) {
                var x = if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()
                if (lsOn) {
                    val v3 = x - lsIc2[c]; val v1 = lsA1 * lsIc1[c] + lsA2 * v3; val v2 = lsIc2[c] + lsA2 * lsIc1[c] + lsA3 * v3
                    lsIc1[c] = 2.0 * v1 - lsIc1[c]; lsIc2[c] = 2.0 * v2 - lsIc2[c]
                    x += lsM1 * v1 + lsM2 * v2
                }
                if (mdOn) {
                    val v3 = x - mdIc2[c]; val v1 = mdA1 * mdIc1[c] + mdA2 * v3; val v2 = mdIc2[c] + mdA2 * mdIc1[c] + mdA3 * v3
                    mdIc1[c] = 2.0 * v1 - mdIc1[c]; mdIc2[c] = 2.0 * v2 - mdIc2[c]
                    x += mdM1 * v1
                }
                if (hsOn) {
                    val v3 = x - hsIc2[c]; val v1 = hsA1 * hsIc1[c] + hsA2 * v3; val v2 = hsIc2[c] + hsA2 * hsIc1[c] + hsA3 * v3
                    hsIc1[c] = 2.0 * v1 - hsIc1[c]; hsIc2[c] = 2.0 * v2 - hsIc2[c]
                    x = hsM0 * x + hsM1 * v1 + hsM2 * v2
                }
                if (hBlend > 0.001) {
                    val v3 = x - hpfIc2[c]; val v1 = hA1 * hpfIc1[c] + hA2 * v3; val v2 = hpfIc2[c] + hA2 * hpfIc1[c] + hA3 * v3
                    hpfIc1[c] = 2.0 * v1 - hpfIc1[c]; hpfIc2[c] = 2.0 * v2 - hpfIc2[c]
                    x += hBlend * ((x - svfK * v1 - v2) - x)
                }
                if (lBlend > 0.001) {
                    val v3 = x - lpfIc2[c]; val v1 = lA1 * lpfIc1[c] + lA2 * v3; val v2 = lpfIc2[c] + lA2 * lpfIc1[c] + lA3 * v3
                    lpfIc1[c] = 2.0 * v1 - lpfIc1[c]; lpfIc2[c] = 2.0 * v2 - lpfIc2[c]
                    x += lBlend * (v2 - x)
                }
                smp[c] = x
            }

            if (runEcho) {
                val xL = smp[0]; val xR = if (ch > 1) smp[1] else xL
                var rL = eW - delayL; if (rL < 0) rL += echoCap
                var rR = eW - delayR; if (rR < 0) rR += echoCap
                val tL = echoBufL[rL].toDouble(); val tR = echoBufR[rR].toDouble()
                eLpL += eLpA * (tL * 0.84 + tR * 0.16 - eLpL); eHpL += eHpA * (eLpL - eHpL)
                val fL = eLpL - eHpL
                eLpR += eLpA * (tR * 0.84 + tL * 0.16 - eLpR); eHpR += eHpA * (eLpR - eHpR)
                val fR = eLpR - eHpR
                echoBufL[eW] = (xL * cSend + fL * fb).coerceIn(-1.4, 1.4).toFloat()
                echoBufR[eW] = (xR * cSend + fR * fb).coerceIn(-1.4, 1.4).toFloat()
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

        curLow = cLow; curMid = cMid; curHigh = cHigh; curHpfLog = cHpfL; curLpfLog = cLpfL
        curDry = cDry; curSend = cSend; curWet = cWet; echoWrite = eW
        echoLpL = if (abs(eLpL) < 1e-24) 0.0 else eLpL; echoLpR = if (abs(eLpR) < 1e-24) 0.0 else eLpR
        echoHpL = if (abs(eHpL) < 1e-24) 0.0 else eHpL; echoHpR = if (abs(eHpR) < 1e-24) 0.0 else eHpR
        sanitizeDenormals()
        if (inputBuffer.hasRemaining()) out.put(inputBuffer)
        out.flip()
    }

    private fun softLimit(x: Double): Double {
        val ax = abs(x); if (ax <= 0.96) return x
        return sign(x) * (0.96 + 0.04 * tanh((ax - 0.96) / 0.04))
    }

    private fun sanitizeDenormals() {
        for (c in 0 until channels) {
            if (abs(lsIc1[c]) < 1e-24) lsIc1[c] = 0.0; if (abs(lsIc2[c]) < 1e-24) lsIc2[c] = 0.0
            if (abs(mdIc1[c]) < 1e-24) mdIc1[c] = 0.0; if (abs(mdIc2[c]) < 1e-24) mdIc2[c] = 0.0
            if (abs(hsIc1[c]) < 1e-24) hsIc1[c] = 0.0; if (abs(hsIc2[c]) < 1e-24) hsIc2[c] = 0.0
            if (abs(hpfIc1[c]) < 1e-24) hpfIc1[c] = 0.0; if (abs(hpfIc2[c]) < 1e-24) hpfIc2[c] = 0.0
            if (abs(lpfIc1[c]) < 1e-24) lpfIc1[c] = 0.0; if (abs(lpfIc2[c]) < 1e-24) lpfIc2[c] = 0.0
        }
    }

    private fun clearStates() {
        lsIc1.fill(0.0); lsIc2.fill(0.0); mdIc1.fill(0.0); mdIc2.fill(0.0); hsIc1.fill(0.0); hsIc2.fill(0.0)
        hpfIc1.fill(0.0); hpfIc2.fill(0.0); lpfIc1.fill(0.0); lpfIc2.fill(0.0)
        if (echoBufL.isNotEmpty()) { echoBufL.fill(0f); echoBufR.fill(0f) }
        echoWrite = 0; echoLpL = 0.0; echoLpR = 0.0; echoHpL = 0.0; echoHpR = 0.0; echoTailFrames = 0
    }

    override fun onFlush() { clearStates(); snapParamsToTargets(); wasActive = false }
    override fun onReset() {
        lsIc1 = DoubleArray(0); lsIc2 = DoubleArray(0); mdIc1 = DoubleArray(0); mdIc2 = DoubleArray(0)
        hsIc1 = DoubleArray(0); hsIc2 = DoubleArray(0); hpfIc1 = DoubleArray(0); hpfIc2 = DoubleArray(0)
        lpfIc1 = DoubleArray(0); lpfIc2 = DoubleArray(0); echoBufL = FloatArray(0); echoBufR = FloatArray(0)
        resetTransition(); wasActive = false
    }
}
