package com.aidj.app

import android.os.SystemClock
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import kotlinx.coroutines.isActive
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

@Composable
internal fun CoverPulseHalo(
    enabled: Boolean,
    isPlaying: Boolean,
    isUiActive: Boolean,
    isPcRemote: Boolean,
    accent: Color,
    secondary: Color,
    coverScale: Float = 1f,
    modifier: Modifier = Modifier
) {
    if (!enabled) return

    val needSpectrum = isPlaying && isUiActive && !isPcRemote
    DisposableEffect(needSpectrum) {
        if (needSpectrum) AudioSpectrumBus.registerObserver()
        onDispose {
            if (needSpectrum) AudioSpectrumBus.unregisterObserver()
        }
    }

    val bars = remember { FloatArray(AudioSpectrumBus.BARS) }
    val presenceRef = remember { floatArrayOf(0f) }
    val pulseRef = remember { floatArrayOf(0f) }
    val baseBassRef = remember { floatArrayOf(0.22f) }
    val phaseRef = remember { floatArrayOf(0f) }
    val frameTick = remember { mutableIntStateOf(0) }

    LaunchedEffect(isPlaying, isUiActive, isPcRemote) {
        if (!isUiActive) {
            if (!isPlaying) {
                presenceRef[0] = 0f
                pulseRef[0] = 0f
                frameTick.intValue = frameTick.intValue + 1
            }
            return@LaunchedEffect
        }
        var lastNs = 0L
        while (isActive) {
            var keepRunning = false
            withFrameNanos { now ->
                val dt = if (lastNs == 0L) 0.016f else ((now - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNs = now

                val tgtPresence = if (isPlaying) 1f else 0f
                val presAlpha = 1f - exp(-dt / (if (isPlaying) 0.22f else 0.24f))
                presenceRef[0] = presenceRef[0] + (tgtPresence - presenceRef[0]) * presAlpha
                if (!isPlaying && presenceRef[0] < 0.003f) presenceRef[0] = 0f

                if (isPlaying) {
                    val targetPulse = if (!isPcRemote) {
                        if (AudioSpectrumBus.sampleAt(SystemClock.elapsedRealtime(), bars)) {
                            var subSum = 0f
                            for (i in 0..5) subSum += bars[i]
                            var bodySum = 0f
                            for (i in 6..11) bodySum += bars[i]
                            val rawBass = ((subSum / 6f) * 0.65f + (bodySum / 6f) * 0.35f).coerceIn(0f, 1f)
                            val baseAlpha = 1f - exp(-dt / 0.65f)
                            baseBassRef[0] = baseBassRef[0] + (rawBass - baseBassRef[0]) * baseAlpha
                            val punch = ((rawBass - baseBassRef[0] * 0.84f) * 2.35f).coerceIn(0f, 1f)
                            (rawBass * 0.52f + punch * 0.68f).coerceIn(0f, 1f)
                        } else {
                            pulseRef[0] * exp(-dt / 0.20f)
                        }
                    } else {
                        (0.28f + 0.18f * sin(phaseRef[0] * 1.7f)).coerceIn(0f, 1f)
                    }
                    val k = if (targetPulse > pulseRef[0]) (1f - exp(-dt / 0.030f)) else (1f - exp(-dt / 0.160f))
                    pulseRef[0] = (pulseRef[0] + (targetPulse - pulseRef[0]) * k).coerceIn(0f, 1f)
                    phaseRef[0] = (phaseRef[0] + dt * (0.52f + pulseRef[0] * 1.10f)) % 628.3185f
                } else {
                    val nextP = pulseRef[0] * exp(-dt / 0.14f)
                    pulseRef[0] = if (nextP < 0.003f) 0f else nextP
                }

                frameTick.intValue = frameTick.intValue + 1
                keepRunning = isPlaying || presenceRef[0] > 0f || pulseRef[0] > 0f
            }
            if (!keepRunning) break
        }
    }

    val accentState = rememberUpdatedState(accent)
    val secondaryState = rememberUpdatedState(secondary)
    val scaleState = rememberUpdatedState(coverScale)

    Spacer(
        modifier = modifier.drawWithCache {
            val acc = accentState.value
            val sec = lerp(secondaryState.value, acc, 0.44f)
            val ctr = Offset(size.width / 2f, size.height / 2f)
            val minSide = minOf(size.width, size.height).coerceAtLeast(1f)
            val baseRad = minSide * 0.78f
            val lobeRad = minSide * 0.66f
            val primaryBrush = Brush.radialGradient(
                0.00f to acc,
                0.46f to acc.copy(alpha = 0.86f),
                0.74f to acc.copy(alpha = 0.28f),
                1.00f to Color.Transparent,
                center = ctr,
                radius = baseRad
            )
            val secondaryBrush = Brush.radialGradient(
                0.00f to sec,
                0.52f to sec.copy(alpha = 0.56f),
                1.00f to Color.Transparent,
                center = ctr,
                radius = lobeRad
            )

            onDrawBehind {
                @Suppress("UNUSED_VARIABLE")
                val tick = frameTick.intValue
                val pres = presenceRef[0]
                val p = pulseRef[0]
                if (pres <= 0.004f && p <= 0.004f) return@onDrawBehind

                val coverSc = scaleState.value
                val phase = phaseRef[0]
                val drift = minSide * (0.026f + 0.024f * p)
                val dx = cos(phase) * drift
                val dy = sin(phase * 0.83f) * drift

                val mainAlpha = (pres * 0.23f + p * 0.41f).coerceIn(0f, 0.66f)
                val mainSc = coverSc * (0.94f + 0.06f * pres + 0.17f * p)
                withTransform({
                    translate(left = dx * 0.5f, top = dy * 0.5f)
                    scale(scaleX = mainSc, scaleY = mainSc, pivot = ctr)
                }) {
                    drawCircle(brush = primaryBrush, radius = baseRad, center = ctr, alpha = mainAlpha)
                }

                val secAlpha = (pres * 0.15f + p * 0.24f).coerceIn(0f, 0.42f)
                val secSc = coverSc * (0.96f + 0.04f * pres + 0.13f * p)
                withTransform({
                    translate(left = -dx, top = -dy)
                    scale(scaleX = secSc, scaleY = secSc, pivot = ctr)
                }) {
                    drawCircle(brush = secondaryBrush, radius = lobeRad, center = ctr, alpha = secAlpha)
                }
            }
        }
    )
}
