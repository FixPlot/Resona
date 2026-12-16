package com.aidj.app

import android.os.SystemClock
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive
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
    cornerDp: Float = 22f,
    coverScale: Float = 1f,
    visibilityProvider: () -> Float = { 1f },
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
                val presAlpha = 1f - exp(-dt / (if (isPlaying) 0.22f else 0.20f))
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
                            (rawBass * 0.48f + punch * 0.68f).coerceIn(0f, 1f)
                        } else {
                            pulseRef[0] * exp(-dt / 0.20f)
                        }
                    } else {
                        (0.24f + 0.16f * sin(phaseRef[0] * 1.7f)).coerceIn(0f, 1f)
                    }
                    val k = if (targetPulse > pulseRef[0]) (1f - exp(-dt / 0.028f)) else (1f - exp(-dt / 0.155f))
                    pulseRef[0] = (pulseRef[0] + (targetPulse - pulseRef[0]) * k).coerceIn(0f, 1f)
                    phaseRef[0] = (phaseRef[0] + dt * (0.52f + pulseRef[0] * 0.95f)) % 628.3185f
                } else {
                    val nextP = pulseRef[0] * exp(-dt / 0.13f)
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
    val cornerState = rememberUpdatedState(cornerDp)
    val scaleState = rememberUpdatedState(coverScale)
    val visState = rememberUpdatedState(visibilityProvider)

    Spacer(
        modifier = modifier.drawWithCache {
            val acc = accentState.value
            val glowMain = lerp(acc, Color.White, 0.08f)
            val glowSub = lerp(secondaryState.value, acc, 0.56f)
            val rimCol = lerp(acc, Color.White, 0.28f)
            val ctr = Offset(size.width / 2f, size.height / 2f)
            val cornerPx = cornerState.value.dp.toPx()
            val cornerRad = CornerRadius(cornerPx, cornerPx)
            val minSpreadPx = 4.5.dp.toPx()
            val maxExtraPx = 7.5.dp.toPx()
            val rimStrokePx = 2.4.dp.toPx()

            val contourBrush = Brush.linearGradient(
                colors = listOf(glowMain, glowSub, glowMain),
                start = Offset.Zero,
                end = Offset(size.width, size.height)
            )

            onDrawBehind {
                @Suppress("UNUSED_VARIABLE")
                val tick = frameTick.intValue
                val vis = visState.value().coerceIn(0f, 1f)
                if (vis <= 0.01f) return@onDrawBehind

                val pres = presenceRef[0]
                val p = pulseRef[0]
                if (pres <= 0.004f && p <= 0.004f) return@onDrawBehind

                val coverSc = scaleState.value
                val spreadPx = minSpreadPx + maxExtraPx * p
                val totalAlpha = ((pres * 0.13f + p * 0.30f).coerceIn(0f, 0.43f)) * vis
                val rimAlpha = ((pres * 0.10f + p * 0.28f).coerceIn(0f, 0.38f)) * vis

                withTransform({
                    scale(scaleX = coverSc, scaleY = coverSc, pivot = ctr)
                }) {
                    val layers = 7
                    val weightSum = 4.12f
                    for (k in layers - 1 downTo 0) {
                        val u = (k + 1).toFloat() / layers.toFloat()
                        val halfW = spreadPx * (u * u * 0.65f + u * 0.35f)
                        val wFactor = 1f - u * 0.72f
                        val layerAlpha = (totalAlpha * wFactor / weightSum).coerceIn(0f, 0.22f)
                        if (layerAlpha > 0.002f) {
                            drawRoundRect(
                                brush = contourBrush,
                                topLeft = Offset.Zero,
                                size = size,
                                cornerRadius = cornerRad,
                                alpha = layerAlpha,
                                style = Stroke(width = halfW * 2f)
                            )
                        }
                    }

                    if (rimAlpha > 0.003f) {
                        drawRoundRect(
                            color = rimCol,
                            topLeft = Offset.Zero,
                            size = size,
                            cornerRadius = cornerRad,
                            alpha = rimAlpha,
                            style = Stroke(width = rimStrokePx)
                        )
                    }
                }
            }
        }
    )
}
