package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeColorMode { COVER, MATERIAL_YOU, AMOLED }
enum class BgStyle { BLUR_COVER, GRADIENT, SOLID }
enum class WaveformStyle { TAPE, STATIC }

@Immutable
data class ThemeConfig(
    val appLanguage: AppLanguage = AppLanguage.RU,
    val colorMode: ThemeColorMode = ThemeColorMode.COVER,
    val bgStyle: BgStyle = BgStyle.BLUR_COVER,
    val blurDp: Float = 38f,
    val gradientTint: Float = 0.42f,
    val scrimDarkness: Float = 0.46f,
    val gradientAngled: Boolean = false,
    val coverCornerDp: Float = 22f,
    val waveformStyle: WaveformStyle = WaveformStyle.TAPE,
    val showRemaining: Boolean = false,
    val bottomGradStrength: Int = 3,
    val bottomGradColor: Int = 0,
    val bottomGradForLists: Boolean = true,
)

object ThemeStore {
    private val _config = MutableStateFlow(ThemeConfig())
    val config = _config.asStateFlow()
    private var prefs: SharedPreferences? = null

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("ai_dj_theme", Context.MODE_PRIVATE)
        prefs = p
        _config.value = ThemeConfig(
            appLanguage = runCatching { AppLanguage.valueOf(p.getString("appLanguage", "RU")!!) }.getOrDefault(AppLanguage.RU),
            colorMode = runCatching { ThemeColorMode.valueOf(p.getString("colorMode", "COVER")!!) }.getOrDefault(ThemeColorMode.COVER),
            bgStyle = runCatching { BgStyle.valueOf(p.getString("bgStyle", "BLUR_COVER")!!) }.getOrDefault(BgStyle.BLUR_COVER),
            blurDp = p.getFloat("blurDp", 38f).coerceIn(8f, 64f),
            gradientTint = p.getFloat("gradientTint", 0.42f).coerceIn(0f, 1f),
            scrimDarkness = p.getFloat("scrimDarkness", 0.46f).coerceIn(0.15f, 0.85f),
            gradientAngled = p.getBoolean("gradientAngled", false),
            coverCornerDp = p.getFloat("coverCornerDp", 22f).coerceIn(8f, 34f),
            waveformStyle = runCatching { WaveformStyle.valueOf(p.getString("waveformStyle", "TAPE")!!) }.getOrDefault(WaveformStyle.TAPE),
            showRemaining = p.getBoolean("showRemaining", false),
            bottomGradStrength = p.getInt("bottomGradStrength", 3).coerceIn(0, 10),
            bottomGradColor = p.getInt("bottomGradColor", 0),
            bottomGradForLists = p.getBoolean("bottomGradForLists", true),
        )
    }

    fun update(block: (ThemeConfig) -> ThemeConfig) {
        val next = block(_config.value)
        _config.value = next
        prefs?.edit()
            ?.putString("appLanguage", next.appLanguage.name)
            ?.putString("colorMode", next.colorMode.name)
            ?.putString("bgStyle", next.bgStyle.name)
            ?.putFloat("blurDp", next.blurDp)
            ?.putFloat("gradientTint", next.gradientTint)
            ?.putFloat("scrimDarkness", next.scrimDarkness)
            ?.putBoolean("gradientAngled", next.gradientAngled)
            ?.putFloat("coverCornerDp", next.coverCornerDp)
            ?.putString("waveformStyle", next.waveformStyle.name)
            ?.putBoolean("showRemaining", next.showRemaining)
            ?.putInt("bottomGradStrength", next.bottomGradStrength)
            ?.putInt("bottomGradColor", next.bottomGradColor)
            ?.putBoolean("bottomGradForLists", next.bottomGradForLists)
            ?.apply()
    }

    fun reset() = update { ThemeConfig(appLanguage = it.appLanguage) }
}
