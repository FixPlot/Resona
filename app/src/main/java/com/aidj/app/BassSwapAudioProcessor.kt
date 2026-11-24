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
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT
    private var alpha = 0.02f
    private var lp1 = FloatArray(0)
    private var lp2 = FloatArray(0)
    private var wasActive = false

    override fun onConfigure(input: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (input.encoding != C.ENCODING_PCM_16BIT && input.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(input)
        }
        channels = input.channelCount.coerceAtLeast(1)
        encoding = input.encoding
        alpha = 1f - exp((-2.0 * PI * 150.0) / input.sampleRate.coerceAtLeast(8000)).toFloat()
        lp1 = FloatArray(channels)
        lp2 = FloatArray(channels)
        wasActive = false
        return input
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val rem = inputBuffer.remaining()
        if (rem == 0) return
        val out = replaceOutputBuffer(rem)
        val g = bassGain.coerceIn(0f, 1.2f)

        // Zero-overhead passthrough when Bass Swap is idle
        if (abs(g - 1.0f) < 0.001f) {
            wasActive = false
            out.put(inputBuffer)
            out.flip()
            return
        }

        val ch = channels
        val a = alpha
        if (!wasActive) {
            val startPos = inputBuffer.position()
            if (encoding == C.ENCODING_PCM_16BIT) {
                for (i in 0 until ch) {
                    val s = if (inputBuffer.remaining() >= 2) inputBuffer.short / 32768f else 0f
                    lp1[i] = s; lp2[i] = s
                }
            } else {
                for (i in 0 until ch) {
                    val s = if (inputBuffer.remaining() >= 4) inputBuffer.float else 0f
                    lp1[i] = s; lp2[i] = s
                }
            }
            inputBuffer.position(startPos)
            wasActive = true
        }

        var c = 0
        if (encoding == C.ENCODING_PCM_16BIT) {
            while (inputBuffer.hasRemaining()) {
                val x = inputBuffer.short / 32768f
                val l1 = lp1[c] + a * (x - lp1[c]); lp1[c] = l1
                val l2 = lp2[c] + a * (l1 - lp2[c]); lp2[c] = l2
                val y = softLimit((x - l2) + l2 * g)
                out.putShort((y * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
                c++; if (c == ch) c = 0
            }
        } else {
            while (inputBuffer.hasRemaining()) {
                val x = inputBuffer.float
                val l1 = lp1[c] + a * (x - lp1[c]); lp1[c] = l1
                val l2 = lp2[c] + a * (l1 - lp2[c]); lp2[c] = l2
                out.putFloat(softLimit((x - l2) + l2 * g))
                c++; if (c == ch) c = 0
            }
        }
        out.flip()
    }

    private fun softLimit(x: Float): Float {
        val ax = abs(x)
        if (ax <= 0.92f) return x
        return sign(x) * (0.92f + 0.08f * tanh(((ax - 0.92f) / 0.08f).toDouble()).toFloat())
    }

    override fun onFlush() { lp1.fill(0f); lp2.fill(0f); wasActive = false }
    override fun onReset() { lp1 = FloatArray(0); lp2 = FloatArray(0); wasActive = false }
}
