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

@Composable
fun IconGrid(tint: Color, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val s = this.size.width * 0.34f; val r = CornerRadius(s * 0.25f)
        val p1 = this.size.width * 0.12f; val p2 = this.size.width * 0.54f
        drawRoundRect(tint, Offset(p1, p1), Size(s, s), r)
        drawRoundRect(tint, Offset(p2, p1), Size(s, s), r)
        drawRoundRect(tint, Offset(p1, p2), Size(s, s), r)
        drawRoundRect(tint, Offset(p2, p2), Size(s, s), r)
    }
}

@Composable
fun IconSearch(tint: Color, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val sw = w * 0.10f
        drawCircle(tint, radius = w * 0.28f, center = Offset(w * 0.44f, w * 0.44f), style = Stroke(sw))
        drawLine(tint, Offset(w * 0.65f, w * 0.65f), Offset(w * 0.87f, w * 0.87f), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

@Composable
fun IconMenu(tint: Color, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val sw = w * 0.10f
        listOf(0.24f, 0.50f, 0.76f).forEach { y ->
            drawLine(tint, Offset(w * 0.14f, w * y), Offset(w * 0.86f, w * y), strokeWidth = sw, cap = StrokeCap.Round)
        }
    }
}

@Composable
fun IconRepeat(tint: Color, one: Boolean = false, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val sw = w * 0.09f
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p1 = Path().apply {
            moveTo(w * 0.18f, w * 0.46f); lineTo(w * 0.18f, w * 0.30f); lineTo(w * 0.78f, w * 0.30f)
            moveTo(w * 0.65f, w * 0.17f); lineTo(w * 0.79f, w * 0.30f); lineTo(w * 0.65f, w * 0.43f)
        }
        val p2 = Path().apply {
            moveTo(w * 0.82f, w * 0.54f); lineTo(w * 0.82f, w * 0.70f); lineTo(w * 0.22f, w * 0.70f)
            moveTo(w * 0.35f, w * 0.57f); lineTo(w * 0.21f, w * 0.70f); lineTo(w * 0.35f, w * 0.83f)
        }
        drawPath(p1, tint, style = st); drawPath(p2, tint, style = st)
        if (one) drawCircle(tint, radius = w * 0.09f, center = Offset(w * 0.50f, w * 0.50f))
    }
}

@Composable
fun IconShuffle(tint: Color, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val sw = w * 0.09f
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p1 = Path().apply {
            moveTo(w * 0.16f, w * 0.30f); lineTo(w * 0.36f, w * 0.30f)
            lineTo(w * 0.64f, w * 0.70f); lineTo(w * 0.82f, w * 0.70f)
            moveTo(w * 0.71f, w * 0.59f); lineTo(w * 0.83f, w * 0.70f); lineTo(w * 0.71f, w * 0.81f)
        }
        val p2 = Path().apply {
            moveTo(w * 0.16f, w * 0.70f); lineTo(w * 0.36f, w * 0.70f)
            lineTo(w * 0.64f, w * 0.30f); lineTo(w * 0.82f, w * 0.30f)
            moveTo(w * 0.71f, w * 0.19f); lineTo(w * 0.83f, w * 0.30f); lineTo(w * 0.71f, w * 0.41f)
        }
        drawPath(p1, tint, style = st); drawPath(p2, tint, style = st)
    }
}

@Composable
fun IconCrossfade(tint: Color, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val sw = w * 0.09f
        val st = Stroke(sw, cap = StrokeCap.Round)
        val p1 = Path().apply { moveTo(w * 0.12f, w * 0.28f); cubicTo(w * 0.48f, w * 0.28f, w * 0.52f, w * 0.72f, w * 0.88f, w * 0.72f) }
        val p2 = Path().apply { moveTo(w * 0.12f, w * 0.72f); cubicTo(w * 0.48f, w * 0.72f, w * 0.52f, w * 0.28f, w * 0.88f, w * 0.28f) }
        drawPath(p1, tint, style = st); drawPath(p2, tint.copy(alpha = 0.65f), style = st)
    }
}

@Composable
fun IconMoreVert(tint: Color, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val cx = this.size.width * 0.5f; val r = this.size.width * 0.085f
        listOf(0.24f, 0.50f, 0.76f).forEach { y -> drawCircle(tint, r, Offset(cx, this.size.height * y)) }
    }
}

@Composable
fun IconPlus(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val sw = w * 0.12f
        drawLine(tint, Offset(w * 0.50f, w * 0.18f), Offset(w * 0.50f, w * 0.82f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.18f, w * 0.50f), Offset(w * 0.82f, w * 0.50f), sw, StrokeCap.Round)
    }
}

@Composable
fun IconClose(tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val sw = w * 0.12f
        drawLine(tint, Offset(w * 0.22f, w * 0.22f), Offset(w * 0.78f, w * 0.78f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.78f, w * 0.22f), Offset(w * 0.22f, w * 0.78f), sw, StrokeCap.Round)
    }
}

@Composable
fun IconLyrics(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val sw = w * 0.11f
        drawLine(tint, Offset(w * 0.16f, w * 0.25f), Offset(w * 0.84f, w * 0.25f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.16f, w * 0.50f), Offset(w * 0.84f, w * 0.50f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.16f, w * 0.75f), Offset(w * 0.58f, w * 0.75f), sw, StrokeCap.Round)
    }
}

@Composable
fun IconPlayOutline(tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.25f, h * 0.16f)
            lineTo(w * 0.84f, h * 0.50f)
            lineTo(w * 0.25f, h * 0.84f)
            close()
        }
        drawPath(p, tint, style = Stroke(w * 0.11f, join = StrokeJoin.Round))
    }
}

@Composable
fun IconMic(tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val sw = w * 0.10f
        drawRoundRect(tint, Offset(w * 0.35f, w * 0.14f), Size(w * 0.30f, w * 0.44f), CornerRadius(w * 0.15f), style = Stroke(sw))
        val arc = Path().apply {
            moveTo(w * 0.22f, w * 0.48f)
            cubicTo(w * 0.22f, w * 0.76f, w * 0.78f, w * 0.76f, w * 0.78f, w * 0.48f)
        }
        drawPath(arc, tint, style = Stroke(sw, cap = StrokeCap.Round))
        drawLine(tint, Offset(w * 0.50f, w * 0.72f), Offset(w * 0.50f, w * 0.88f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.34f, w * 0.88f), Offset(w * 0.66f, w * 0.88f), sw, StrokeCap.Round)
    }
}

@Composable
fun IconAlbum(tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val c = Offset(w * 0.5f, w * 0.5f)
        drawCircle(tint, w * 0.38f, c, style = Stroke(w * 0.10f))
        drawCircle(tint, w * 0.11f, c)
    }
}

@Composable
fun IconMusicNote(tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val sw = w * 0.11f
        drawCircle(tint, w * 0.16f, Offset(w * 0.36f, w * 0.74f))
        drawLine(tint, Offset(w * 0.48f, w * 0.72f), Offset(w * 0.48f, w * 0.20f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.48f, w * 0.20f), Offset(w * 0.78f, w * 0.28f), sw, StrokeCap.Round)
    }
}

@Composable
fun IconChevronDown(tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val p = Path().apply {
            moveTo(w * 0.24f, w * 0.38f)
            lineTo(w * 0.50f, w * 0.64f)
            lineTo(w * 0.76f, w * 0.38f)
        }
        drawPath(p, tint, style = Stroke(w * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun IconRadio(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val cx = w * 0.5f; val cy = h * 0.54f
        val st = Stroke(w * 0.095f, cap = StrokeCap.Round)
        drawCircle(tint, w * 0.11f, Offset(cx, cy))
        drawPath(Path().apply { moveTo(w * 0.30f, h * 0.34f); quadraticTo(w * 0.18f, cy, w * 0.30f, h * 0.74f) }, tint, style = st)
        drawPath(Path().apply { moveTo(w * 0.70f, h * 0.34f); quadraticTo(w * 0.82f, cy, w * 0.70f, h * 0.74f) }, tint, style = st)
        drawPath(Path().apply { moveTo(w * 0.18f, h * 0.22f); quadraticTo(w * 0.02f, cy, w * 0.18f, h * 0.86f) }, tint.copy(alpha = 0.65f), style = st)
        drawPath(Path().apply { moveTo(w * 0.82f, h * 0.22f); quadraticTo(w * 0.98f, cy, w * 0.82f, h * 0.86f) }, tint.copy(alpha = 0.65f), style = st)
    }
}

@Composable
fun IconHeart(tint: Color, filled: Boolean = false, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.50f, h * 0.84f)
            cubicTo(w * 0.14f, h * 0.60f, w * 0.10f, h * 0.34f, w * 0.26f, h * 0.22f)
            cubicTo(w * 0.36f, h * 0.14f, w * 0.46f, h * 0.20f, w * 0.50f, h * 0.30f)
            cubicTo(w * 0.54f, h * 0.20f, w * 0.64f, h * 0.14f, w * 0.74f, h * 0.22f)
            cubicTo(w * 0.90f, h * 0.34f, w * 0.86f, h * 0.60f, w * 0.50f, h * 0.84f); close()
        }
        if (filled) drawPath(p, tint) else drawPath(p, tint, style = Stroke(w * 0.10f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun IconThumbDown(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.22f, h * 0.18f); lineTo(w * 0.66f, h * 0.18f); lineTo(w * 0.72f, h * 0.52f)
            lineTo(w * 0.52f, h * 0.56f); lineTo(w * 0.56f, h * 0.80f); quadraticTo(w * 0.42f, h * 0.84f, w * 0.38f, h * 0.68f)
            lineTo(w * 0.32f, h * 0.54f); lineTo(w * 0.18f, h * 0.54f); close()
        }
        drawPath(p, tint, style = Stroke(w * 0.095f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawRoundRect(tint, Offset(w * 0.76f, h * 0.18f), Size(w * 0.12f, h * 0.36f), CornerRadius(w * 0.04f))
    }
}

@Composable
fun IconStar(tint: Color, filled: Boolean = true, size: Dp = 14.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.50f, h * 0.10f); lineTo(w * 0.62f, h * 0.36f); lineTo(w * 0.90f, h * 0.40f)
            lineTo(w * 0.70f, h * 0.60f); lineTo(w * 0.75f, h * 0.88f); lineTo(w * 0.50f, h * 0.74f)
            lineTo(w * 0.25f, h * 0.88f); lineTo(w * 0.30f, h * 0.60f); lineTo(w * 0.10f, h * 0.40f)
            lineTo(w * 0.38f, h * 0.36f); close()
        }
        if (filled) drawPath(p, tint) else drawPath(p, tint, style = Stroke(w * 0.10f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun IconCheck(tint: Color, size: Dp = 14.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val p = Path().apply { moveTo(w * 0.18f, h * 0.52f); lineTo(w * 0.41f, h * 0.75f); lineTo(w * 0.84f, h * 0.26f) }
        drawPath(p, tint, style = Stroke(w * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun IconRefresh(tint: Color, size: Dp = 17.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val sw = w * 0.095f
        drawArc(
            color = tint,
            startAngle = 22f,
            sweepAngle = 293f,
            useCenter = false,
            topLeft = Offset(w * 0.19f, h * 0.19f),
            size = Size(w * 0.62f, h * 0.62f),
            style = Stroke(sw, cap = StrokeCap.Round)
        )
        val head = Path().apply {
            moveTo(w * 0.85f, h * 0.14f)
            lineTo(w * 0.85f, h * 0.43f)
            lineTo(w * 0.56f, h * 0.43f)
            close()
        }
        drawPath(head, tint)
    }
}

@Composable
fun IconClock(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.095f
        drawCircle(tint, w * 0.36f, Offset(w * 0.5f, h * 0.5f), style = Stroke(sw))
        drawLine(tint, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.5f, h * 0.28f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.68f, h * 0.58f), sw, StrokeCap.Round)
    }
}

@Composable
fun IconEdit(tint: Color, size: Dp = 17.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.095f
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(w * 0.70f, h * 0.14f)
            lineTo(w * 0.86f, h * 0.30f)
            lineTo(w * 0.36f, h * 0.80f)
            lineTo(w * 0.15f, h * 0.85f)
            lineTo(w * 0.20f, h * 0.64f)
            close()
        }
        drawPath(p, tint, style = st)
        drawLine(tint, Offset(w * 0.56f, h * 0.28f), Offset(w * 0.72f, h * 0.44f), sw, StrokeCap.Round)
    }
}

@Composable
fun IconGenreTag(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.095f
        val p = Path().apply {
            moveTo(w * 0.16f, h * 0.16f); lineTo(w * 0.50f, h * 0.16f)
            lineTo(w * 0.86f, h * 0.52f); lineTo(w * 0.52f, h * 0.86f)
            lineTo(w * 0.16f, h * 0.50f); close()
        }
        drawPath(p, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(tint, w * 0.06f, Offset(w * 0.34f, h * 0.34f))
    }
}

@Composable
fun IconTranslate(tint: Color, size: Dp = 17.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val sw = w * 0.10f
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // Left glyph (文-inspired)
        drawLine(tint, Offset(w * 0.12f, h * 0.28f), Offset(w * 0.54f, h * 0.28f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.33f, h * 0.15f), Offset(w * 0.33f, h * 0.28f), sw, StrokeCap.Round)
        val g1 = Path().apply {
            moveTo(w * 0.44f, h * 0.28f)
            quadraticTo(w * 0.38f, h * 0.56f, w * 0.16f, h * 0.72f)
        }
        val g2 = Path().apply {
            moveTo(w * 0.22f, h * 0.40f)
            quadraticTo(w * 0.34f, h * 0.55f, w * 0.50f, h * 0.66f)
        }
        drawPath(g1, tint, style = st)
        drawPath(g2, tint, style = st)
        // Right glyph (A)
        val aPath = Path().apply {
            moveTo(w * 0.52f, h * 0.85f)
            lineTo(w * 0.70f, h * 0.38f)
            lineTo(w * 0.88f, h * 0.85f)
        }
        drawPath(aPath, tint, style = st)
        drawLine(tint, Offset(w * 0.58f, h * 0.70f), Offset(w * 0.82f, h * 0.70f), sw, StrokeCap.Round)
    }
}

@Composable
fun IconBack(tint: Color, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.11f
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(tint, Offset(w * 0.78f, h * 0.50f), Offset(w * 0.24f, h * 0.50f), sw, StrokeCap.Round)
        val p = Path().apply { moveTo(w * 0.48f, h * 0.24f); lineTo(w * 0.22f, h * 0.50f); lineTo(w * 0.48f, h * 0.76f) }
        drawPath(p, tint, style = st)
    }
}

@Composable
fun IconChevronRight(tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val p = Path().apply { moveTo(w * 0.36f, h * 0.22f); lineTo(w * 0.66f, h * 0.50f); lineTo(w * 0.36f, h * 0.78f) }
        drawPath(p, tint, style = Stroke(w * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun IconSpeaker(tint: Color, size: Dp = 19.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val st = Stroke(w * 0.10f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(w * 0.14f, h * 0.38f); lineTo(w * 0.34f, h * 0.38f); lineTo(w * 0.56f, h * 0.18f)
            lineTo(w * 0.56f, h * 0.82f); lineTo(w * 0.34f, h * 0.62f); lineTo(w * 0.14f, h * 0.62f); close()
        }
        drawPath(p, tint, style = st)
        drawPath(Path().apply { moveTo(w * 0.70f, h * 0.35f); quadraticTo(w * 0.82f, h * 0.50f, w * 0.70f, h * 0.65f) }, tint, style = st)
        drawPath(Path().apply { moveTo(w * 0.80f, h * 0.24f); quadraticTo(w * 0.96f, h * 0.50f, w * 0.80f, h * 0.76f) }, tint.copy(alpha = 0.65f), style = st)
    }
}

@Composable
fun IconFolder(tint: Color, size: Dp = 19.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val st = Stroke(w * 0.10f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(w * 0.12f, h * 0.26f); lineTo(w * 0.42f, h * 0.26f); lineTo(w * 0.52f, h * 0.36f)
            lineTo(w * 0.88f, h * 0.36f); lineTo(w * 0.88f, h * 0.78f); lineTo(w * 0.12f, h * 0.78f); close()
        }
        drawPath(p, tint, style = st)
    }
}

@Composable
fun IconPalette(tint: Color, size: Dp = 19.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val st = Stroke(w * 0.10f, cap = StrokeCap.Round)
        drawCircle(tint, w * 0.38f, Offset(w * 0.50f, h * 0.50f), style = st)
        drawCircle(tint, w * 0.08f, Offset(w * 0.36f, h * 0.42f))
        drawCircle(tint, w * 0.08f, Offset(w * 0.52f, h * 0.32f))
        drawCircle(tint, w * 0.08f, Offset(w * 0.66f, h * 0.44f))
        drawCircle(tint, w * 0.10f, Offset(w * 0.56f, h * 0.64f))
    }
}

@Composable
fun IconLaptop(tint: Color, size: Dp = 19.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.10f
        drawRoundRect(tint, Offset(w * 0.18f, h * 0.20f), Size(w * 0.64f, h * 0.46f), CornerRadius(w * 0.08f), style = Stroke(sw))
        drawLine(tint, Offset(w * 0.08f, h * 0.76f), Offset(w * 0.92f, h * 0.76f), sw, StrokeCap.Round)
    }
}

@Composable
fun IconArrowUp(tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.11f
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(tint, Offset(w * 0.50f, h * 0.80f), Offset(w * 0.50f, h * 0.22f), sw, StrokeCap.Round)
        val p = Path().apply { moveTo(w * 0.24f, h * 0.46f); lineTo(w * 0.50f, h * 0.20f); lineTo(w * 0.76f, h * 0.46f) }
        drawPath(p, tint, style = st)
    }
}

@Composable
fun IconArrowDown(tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.11f
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(tint, Offset(w * 0.50f, h * 0.20f), Offset(w * 0.50f, h * 0.78f), sw, StrokeCap.Round)
        val p = Path().apply { moveTo(w * 0.24f, h * 0.54f); lineTo(w * 0.50f, h * 0.80f); lineTo(w * 0.76f, h * 0.54f) }
        drawPath(p, tint, style = st)
    }
}

@Composable
fun IconSmartShuffle(tint: Color, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.088f
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p1 = Path().apply {
            moveTo(w * 0.10f, h * 0.38f); lineTo(w * 0.30f, h * 0.38f)
            lineTo(w * 0.56f, h * 0.78f); lineTo(w * 0.76f, h * 0.78f)
            moveTo(w * 0.66f, h * 0.68f); lineTo(w * 0.77f, h * 0.78f); lineTo(w * 0.66f, h * 0.88f)
        }
        val p2 = Path().apply {
            moveTo(w * 0.10f, h * 0.78f); lineTo(w * 0.30f, h * 0.78f)
            lineTo(w * 0.56f, h * 0.38f); lineTo(w * 0.76f, h * 0.38f)
            moveTo(w * 0.66f, h * 0.28f); lineTo(w * 0.77f, h * 0.38f); lineTo(w * 0.66f, h * 0.48f)
        }
        drawPath(p1, tint, style = st); drawPath(p2, tint, style = st)
        val cx = w * 0.80f; val cy = h * 0.18f; val r = w * 0.16f
        val star = Path().apply {
            moveTo(cx, cy - r); quadraticTo(cx + r * 0.14f, cy - r * 0.14f, cx + r, cy)
            quadraticTo(cx + r * 0.14f, cy + r * 0.14f, cx, cy + r)
            quadraticTo(cx - r * 0.14f, cy + r * 0.14f, cx - r, cy)
            quadraticTo(cx - r * 0.14f, cy - r * 0.14f, cx, cy - r); close()
        }
        drawPath(star, tint)
    }
}

@Composable
fun IconOrderList(tint: Color, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.095f
        listOf(0.28f, 0.50f, 0.72f).forEach { y ->
            drawLine(tint, Offset(w * 0.30f, h * y), Offset(w * 0.86f, h * y), sw, StrokeCap.Round)
            drawCircle(tint, w * 0.055f, Offset(w * 0.16f, h * y))
        }
    }
}

@Composable
fun IconHeadphones(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.095f
        drawArc(
            color = tint, startAngle = 180f, sweepAngle = 180f, useCenter = false,
            topLeft = Offset(w * 0.16f, h * 0.16f), size = Size(w * 0.68f, h * 0.68f),
            style = Stroke(sw, cap = StrokeCap.Round)
        )
        drawRoundRect(tint, Offset(w * 0.12f, h * 0.50f), Size(w * 0.20f, h * 0.34f), CornerRadius(w * 0.09f), style = Stroke(sw))
        drawRoundRect(tint, Offset(w * 0.68f, h * 0.50f), Size(w * 0.20f, h * 0.34f), CornerRadius(w * 0.09f), style = Stroke(sw))
    }
}

@Composable
fun IconUsbAudio(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.095f
        drawRoundRect(tint, Offset(w * 0.28f, h * 0.14f), Size(w * 0.44f, h * 0.24f), CornerRadius(w * 0.05f), style = Stroke(sw))
        drawRoundRect(tint, Offset(w * 0.22f, h * 0.38f), Size(w * 0.56f, h * 0.32f), CornerRadius(w * 0.09f), style = Stroke(sw))
        drawLine(tint, Offset(w * 0.50f, h * 0.70f), Offset(w * 0.50f, h * 0.90f), sw, StrokeCap.Round)
    }
}

@Composable
fun IconPhoneDevice(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.095f
        drawRoundRect(tint, Offset(w * 0.25f, h * 0.12f), Size(w * 0.50f, h * 0.76f), CornerRadius(w * 0.11f), style = Stroke(sw))
        drawLine(tint, Offset(w * 0.42f, h * 0.76f), Offset(w * 0.58f, h * 0.76f), sw, StrokeCap.Round)
    }
}

@Composable
fun IconBluetooth(tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.10f
        val p = Path().apply {
            moveTo(w * 0.28f, h * 0.32f); lineTo(w * 0.74f, h * 0.68f)
            lineTo(w * 0.50f, h * 0.88f); lineTo(w * 0.50f, h * 0.12f)
            lineTo(w * 0.74f, h * 0.32f); lineTo(w * 0.28f, h * 0.68f)
        }
        drawPath(p, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun IconDeskMode(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.095f
        drawRoundRect(
            tint,
            Offset(w * 0.12f, h * 0.20f),
            Size(w * 0.76f, h * 0.50f),
            CornerRadius(w * 0.10f),
            style = Stroke(sw)
        )
        drawLine(tint, Offset(w * 0.34f, h * 0.82f), Offset(w * 0.66f, h * 0.82f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.50f, h * 0.70f), Offset(w * 0.50f, h * 0.82f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.30f, h * 0.45f), Offset(w * 0.30f, h * 0.56f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.50f, h * 0.34f), Offset(w * 0.50f, h * 0.56f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.70f, h * 0.40f), Offset(w * 0.70f, h * 0.56f), sw, StrokeCap.Round)
    }
}

@Composable
fun IconMoonDim(tint: Color, size: Dp = 17.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * 0.10f
        val p = Path().apply {
            moveTo(w * 0.58f, h * 0.14f)
            cubicTo(w * 0.20f, h * 0.14f, w * 0.08f, h * 0.62f, w * 0.36f, h * 0.82f)
            cubicTo(w * 0.54f, h * 0.94f, w * 0.76f, h * 0.86f, w * 0.86f, h * 0.66f)
            cubicTo(w * 0.58f, h * 0.72f, w * 0.38f, h * 0.44f, w * 0.58f, h * 0.14f)
            close()
        }
        drawPath(p, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}


@Composable
fun IconVisualizer(tint: Color, size: Dp = 19.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val sw = w * 0.095f
        drawCircle(tint.copy(alpha = 0.55f), w * 0.40f, Offset(w * 0.5f, h * 0.5f), style = Stroke(sw * 0.85f))
        val wave = Path().apply {
            moveTo(w * 0.14f, h * 0.52f)
            lineTo(w * 0.28f, h * 0.52f)
            lineTo(w * 0.39f, h * 0.25f)
            lineTo(w * 0.52f, h * 0.75f)
            lineTo(w * 0.64f, h * 0.36f)
            lineTo(w * 0.74f, h * 0.52f)
            lineTo(w * 0.86f, h * 0.52f)
        }
        drawPath(wave, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
