package com.aidj.app

import android.graphics.Color as AColor
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb

@Immutable
data class ResonaColors(
    val isLight: Boolean,
    val ink: Color,
    val bgBase: Color,
    val surface: Color,
    val dialogBg: Color,
    val sheetBg: Color,
    val menuBg: Color,
    val cardBg: Color,
    val cardBorder: Color,
    val chipBg: Color,
    val controlBg: Color,
    val divider: Color,
    val dockSolid: Color,
    val miniBg: Color,
    val playPillBg: Color,
    val playPillFg: Color,
    val primaryBtnBg: Color,
    val primaryBtnFg: Color,
    val danger: Color
) {
    fun inkAlpha(a: Float): Color = ink.copy(alpha = a.coerceIn(0f, 1f))
}

val DarkResonaColors = ResonaColors(
    isLight = false,
    ink = Color.White,
    bgBase = Color(0xFF0A0B0F),
    surface = Color(0xFF0A0D14),
    dialogBg = Color(0xFF141824),
    sheetBg = Color(0xFF11141D),
    menuBg = Color(0xFF151924),
    cardBg = Color.White.copy(alpha = 0.045f),
    cardBorder = Color.White.copy(alpha = 0.09f),
    chipBg = Color.White.copy(alpha = 0.08f),
    controlBg = Color.White.copy(alpha = 0.09f),
    divider = Color.White.copy(alpha = 0.08f),
    dockSolid = Color(0xFF0A0D14),
    miniBg = Color(0xFF121622),
    playPillBg = Color(0xFF06070B),
    playPillFg = Color.White,
    primaryBtnBg = Color.White,
    primaryBtnFg = Color(0xFF0A0B0F),
    danger = Color(0xFFF87171)
)

val LightResonaColors = ResonaColors(
    isLight = true,
    ink = Color(0xFF12151E),
    bgBase = Color(0xFFF3F5FA),
    surface = Color(0xFFF2F4F9),
    dialogBg = Color(0xFFFFFFFF),
    sheetBg = Color(0xFFF6F7FB),
    menuBg = Color(0xFFFFFFFF),
    cardBg = Color.White.copy(alpha = 0.84f),
    cardBorder = Color(0xFF12151E).copy(alpha = 0.09f),
    chipBg = Color(0xFF12151E).copy(alpha = 0.07f),
    controlBg = Color(0xFF12151E).copy(alpha = 0.08f),
    divider = Color(0xFF12151E).copy(alpha = 0.09f),
    dockSolid = Color(0xFFFCFDFF),
    miniBg = Color(0xFFFFFFFF),
    playPillBg = Color(0xFF161A24),
    playPillFg = Color.White,
    primaryBtnBg = Color(0xFF141824),
    primaryBtnFg = Color.White,
    danger = Color(0xFFDC2626)
)

val LocalResonaColors = staticCompositionLocalOf { DarkResonaColors }

@Composable
internal fun rememberIsLightTheme(mode: AppThemeMode): Boolean = when (mode) {
    AppThemeMode.DARK -> false
    AppThemeMode.LIGHT -> true
    AppThemeMode.SYSTEM -> !isSystemInDarkTheme()
}

internal fun adaptAccentForLight(raw: Color, preserveCustom: Boolean = false): Color {
    if (preserveCustom && raw.luminance() < 0.62f) return raw
    val hsv = FloatArray(3)
    AColor.colorToHSV(raw.toArgb(), hsv)
    if (hsv[1] < 0.08f) return Color(0xFF1C202B)
    hsv[1] = hsv[1].coerceIn(0.46f, 0.92f)
    hsv[2] = hsv[2].coerceIn(0.28f, 0.62f)
    return Color(AColor.HSVToColor(hsv))
}

internal fun onAccentColor(accent: Color): Color =
    if (accent.luminance() > 0.42f) Color(0xFF0A0B0F) else Color.White
