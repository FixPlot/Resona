package com.aidj.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class MoodIcon { MOON, BOLT, CODE, STAR, PULSE, DICE }

@Composable
fun IconMood(icon: MoodIcon, tint: Color, size: Dp = 15.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val sw = w * 0.11f
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (icon) {
            MoodIcon.MOON -> {
                val p = Path().apply {
                    moveTo(w * 0.58f, h * 0.14f)
                    cubicTo(w * 0.20f, h * 0.14f, w * 0.08f, h * 0.62f, w * 0.36f, h * 0.82f)
                    cubicTo(w * 0.54f, h * 0.94f, w * 0.76f, h * 0.86f, w * 0.86f, h * 0.66f)
                    cubicTo(w * 0.58f, h * 0.72f, w * 0.38f, h * 0.44f, w * 0.58f, h * 0.14f)
                    close()
                }
                drawPath(p, tint, style = st)
            }
            MoodIcon.BOLT -> {
                val p = Path().apply {
                    moveTo(w * 0.56f, h * 0.10f); lineTo(w * 0.22f, h * 0.54f)
                    lineTo(w * 0.48f, h * 0.54f); lineTo(w * 0.42f, h * 0.90f)
                    lineTo(w * 0.78f, h * 0.44f); lineTo(w * 0.52f, h * 0.44f)
                    close()
                }
                drawPath(p, tint, style = st)
            }
            MoodIcon.CODE -> {
                val p = Path().apply {
                    moveTo(w * 0.34f, h * 0.28f); lineTo(w * 0.14f, h * 0.50f); lineTo(w * 0.34f, h * 0.72f)
                    moveTo(w * 0.66f, h * 0.28f); lineTo(w * 0.86f, h * 0.50f); lineTo(w * 0.66f, h * 0.72f)
                }
                drawPath(p, tint, style = st)
                drawLine(tint, Offset(w * 0.56f, h * 0.22f), Offset(w * 0.44f, h * 0.78f), sw, StrokeCap.Round)
            }
            MoodIcon.STAR -> {
                val cx = w * 0.5f; val cy = h * 0.52f
                val rOut = w * 0.42f; val rIn = w * 0.19f
                val p = Path().apply {
                    for (i in 0 until 10) {
                        val r = if (i % 2 == 0) rOut else rIn
                        val a = -PI / 2.0 + i * (PI / 5.0)
                        val x = cx + (cos(a) * r).toFloat()
                        val y = cy + (sin(a) * r).toFloat()
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                    close()
                }
                drawPath(p, tint, style = st)
            }
            MoodIcon.PULSE -> {
                val p = Path().apply {
                    moveTo(w * 0.10f, h * 0.54f); lineTo(w * 0.26f, h * 0.54f)
                    lineTo(w * 0.38f, h * 0.20f); lineTo(w * 0.52f, h * 0.82f)
                    lineTo(w * 0.66f, h * 0.32f); lineTo(w * 0.76f, h * 0.54f)
                    lineTo(w * 0.90f, h * 0.54f)
                }
                drawPath(p, tint, style = st)
            }
            MoodIcon.DICE -> {
                drawRoundRect(
                    tint, Offset(w * 0.14f, h * 0.14f), Size(w * 0.72f, h * 0.72f),
                    CornerRadius(w * 0.18f), style = st
                )
                val dr = w * 0.068f
                drawCircle(tint, dr, Offset(w * 0.34f, h * 0.34f))
                drawCircle(tint, dr, Offset(w * 0.50f, h * 0.50f))
                drawCircle(tint, dr, Offset(w * 0.66f, h * 0.66f))
            }
        }
    }
}
