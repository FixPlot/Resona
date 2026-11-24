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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun IconPlay(tint: Color, size: Dp = 28.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.28f, h * 0.16f)
            lineTo(w * 0.84f, h * 0.50f)
            lineTo(w * 0.28f, h * 0.84f)
            close()
        }
        drawPath(p, tint)
    }
}

@Composable
fun IconPause(tint: Color, size: Dp = 28.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val r = CornerRadius(w * 0.08f, w * 0.08f)
        drawRoundRect(tint, Offset(w * 0.22f, h * 0.18f), Size(w * 0.20f, h * 0.64f), r)
        drawRoundRect(tint, Offset(w * 0.58f, h * 0.18f), Size(w * 0.20f, h * 0.64f), r)
    }
}

@Composable
fun IconNext(tint: Color, size: Dp = 28.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.18f, h * 0.20f)
            lineTo(w * 0.66f, h * 0.50f)
            lineTo(w * 0.18f, h * 0.80f)
            close()
        }
        drawPath(p, tint)
        drawRoundRect(tint, Offset(w * 0.72f, h * 0.20f), Size(w * 0.12f, h * 0.60f), CornerRadius(w * 0.06f))
    }
}

@Composable
fun IconPrev(tint: Color, size: Dp = 28.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        drawRoundRect(tint, Offset(w * 0.16f, h * 0.20f), Size(w * 0.12f, h * 0.60f), CornerRadius(w * 0.06f))
        val p = Path().apply {
            moveTo(w * 0.82f, h * 0.20f)
            lineTo(w * 0.34f, h * 0.50f)
            lineTo(w * 0.82f, h * 0.80f)
            close()
        }
        drawPath(p, tint)
    }
}

@Composable
fun IconSparkle(tint: Color, size: Dp = 24.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.50f, h * 0.08f)
            quadraticTo(w * 0.54f, h * 0.46f, w * 0.92f, h * 0.50f)
            quadraticTo(w * 0.54f, h * 0.54f, w * 0.50f, h * 0.92f)
            quadraticTo(w * 0.46f, h * 0.54f, w * 0.08f, h * 0.50f)
            quadraticTo(w * 0.46f, h * 0.46f, w * 0.50f, h * 0.08f)
            close()
        }
        drawPath(p, tint)
    }
}

@Composable
fun IconSliders(tint: Color, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val sw = w * 0.09f
        val rows = listOf(0.24f to 0.35f, 0.50f to 0.70f, 0.76f to 0.42f)
        rows.forEach { (y, knob) ->
            drawLine(tint, Offset(w * 0.12f, h * y), Offset(w * 0.88f, h * y), strokeWidth = sw, cap = StrokeCap.Round)
            drawCircle(tint, radius = w * 0.11f, center = Offset(w * knob, h * y))
        }
    }
}

@Composable
fun IconEqBars(tint: Color, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val bw = w * 0.16f
        val r = CornerRadius(bw / 2f, bw / 2f)
        drawRoundRect(tint, Offset(w * 0.14f, h * 0.46f), Size(bw, h * 0.40f), r)
        drawRoundRect(tint, Offset(w * 0.42f, h * 0.16f), Size(bw, h * 0.70f), r)
        drawRoundRect(tint, Offset(w * 0.70f, h * 0.32f), Size(bw, h * 0.54f), r)
    }
}
