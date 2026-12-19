package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeColorMode { COVER, MATERIAL_YOU, AMOLED }
enum class BgStyle { BLUR_COVER, GRADIENT, SOLID }
enum class CoverStyle { CARD, FULL_BLEED }
enum class WaveformStyle { TAPE, STATIC, SQUIGGLY, MINIMAL }

enum class PlayerActionSlot(val ru: String, val en: String) {
    VIBE("Vibe / AI", "Vibe / AI"),
    FAVORITE("Избранное", "Favorite"),
    QUEUE("Очередь", "Queue"),
    SLEEP("Таймер сна", "Sleep Timer"),
    SHUFFLE("Порядок", "Order / Mix"),
    LYRICS("Тексты", "Lyrics"),
    EQUALIZER("Эквалайзер", "Equalizer"),
    DESK_MODE("Desk Mode", "Desk Mode"),
    PC_CONNECT("Вывод / ПК", "Output / PC")
}

val DEFAULT_PLAYER_ACTIONS: List<PlayerActionSlot> = listOf(
    PlayerActionSlot.VIBE, PlayerActionSlot.FAVORITE,
    PlayerActionSlot.QUEUE, PlayerActionSlot.SLEEP, PlayerActionSlot.SHUFFLE
)

internal fun parsePlayerActions(raw: String?): List<PlayerActionSlot> {
    if (raw.isNullOrBlank()) return DEFAULT_PLAYER_ACTIONS
    val parsed = raw.split(',').mapNotNull { runCatching { PlayerActionSlot.valueOf(it.trim()) }.getOrNull() }.distinct().take(5)
    return if (parsed.size >= 3) parsed else DEFAULT_PLAYER_ACTIONS
}

enum class LyricsFontSize(val mainSp: Float, val lineSp: Float, val bgSp: Float, val trSp: Float) {
    COMPACT(21f, 28f, 14f, 13.5f),
    STANDARD(26f, 34f, 16f, 15f),
    LARGE(30f, 39f, 18f, 16.5f)
}

enum class LyricsAlignMode { LEFT, CENTER }
enum class LyricsFocusPos(val fraction: Float) { TOP(0.27f), CENTER(0.45f) }
enum class LyricsHighlightStyle { WHITE, ACCENT, GRADIENT }
enum class LyricsGlowLevel(val alphaMult: Float, val blurRadius: Float) { OFF(0f, 0f), SOFT(0.30f, 14f), BRIGHT(0.56f, 22f) }
enum class LyricsBlurLevel(val mult: Float) { OFF(0f), SOFT(0.80f), CINEMATIC(1.45f) }
enum class LyricsFontFamily(val composeFamily: FontFamily, val weight: FontWeight, val letterSpacingSp: Float) {
    SYSTEM(FontFamily.Default, FontWeight.ExtraBold, 0f),
    AIRY(FontFamily.SansSerif, FontWeight.SemiBold, 0.35f),
    SERIF(FontFamily.Serif, FontWeight.Bold, 0.1f),
    MONO(FontFamily.Monospace, FontWeight.Bold, -0.35f),
    CUSTOM(FontFamily.Default, FontWeight.Bold, 0f)
}
enum class LyricsTranslateLang { AUTO, RU, EN }
enum class MiniPlayerStyle { FLOATING, PILL, DOCKED }
enum class MiniProgressPos { BOTTOM, TOP, OFF }
enum class LibraryDensity(val thumbDp: Float, val padV: Float, val titleSp: Float, val subSp: Float, val rowGap: Float, val cornerDp: Float) {
    COMPACT(36f, 5f, 13f, 10.5f, 2f, 9f),
    STANDARD(44f, 8f, 14f, 11f, 4f, 12f),
    LARGE(56f, 10f, 15f, 12f, 6f, 14f)
}
enum class StartupScreen { PLAYER, LIBRARY }
enum class DeskClockStyle { CLASSIC, STACKED, MINIMAL }

internal fun defaultAppLanguage(): AppLanguage =
    if (java.util.Locale.getDefault().language.equals("ru", ignoreCase = true)) AppLanguage.RU else AppLanguage.EN

@Immutable
data class ThemeConfig(
    val appLanguage: AppLanguage = defaultAppLanguage(),
    val colorMode: ThemeColorMode = ThemeColorMode.COVER,
    val bgStyle: BgStyle = BgStyle.BLUR_COVER,
    val coverStyle: CoverStyle = CoverStyle.CARD,
    val gradientTint: Float = 0.42f,
    val scrimDarkness: Float = 0.46f,
    val gradientAngled: Boolean = false,
    val coverCornerDp: Float = 22f,
    val waveformStyle: WaveformStyle = WaveformStyle.TAPE,
    val showRemaining: Boolean = false,
    val bottomGradStrength: Int = 3,
    val bottomGradColor: Int = 0,
    val bottomGradForLists: Boolean = true,
    val bgBlurLevel: Int = 7,
    val bgDetails: Int = 7,
    val bgIntensity: Float = 1.0f,
    val bgSaturation: Float = 1.50f,
    val lyricsOnlineRich: Boolean = true,
    val lyricsForcedAlign: Boolean = false,
    val lyricsBlurInactive: Boolean = true,
    val lyricsBlurLevel: LyricsBlurLevel = LyricsBlurLevel.SOFT,
    val lyricsAlignMode: LyricsAlignMode = LyricsAlignMode.LEFT,
    val lyricsDuetSplit: Boolean = true,
    val lyricsFocusPos: LyricsFocusPos = LyricsFocusPos.TOP,
    val lyricsHighlightStyle: LyricsHighlightStyle = LyricsHighlightStyle.WHITE,
    val lyricsGlowLevel: LyricsGlowLevel = LyricsGlowLevel.SOFT,
    val lyricsSyllableBounce: Boolean = true,
    val lyricsFontFamily: LyricsFontFamily = LyricsFontFamily.SYSTEM,
    val lyricsCascadeScroll: Boolean = true,
    val lyricsFluidBg: Boolean = true,
    val lyricsOffsetMs: Int = 0,
    val lyricsFontSize: LyricsFontSize = LyricsFontSize.STANDARD,
    val lyricsWordBreakdown: Boolean = true,
    val lyricsTranslateLang: LyricsTranslateLang = LyricsTranslateLang.AUTO,
    val spicyLyricsKey: String = "",
    val customVolumeHud: Boolean = true,
    val coverPulseHalo: Boolean = true,
    val playerActions: List<PlayerActionSlot> = DEFAULT_PLAYER_ACTIONS,
    val miniPlayerStyle: MiniPlayerStyle = MiniPlayerStyle.FLOATING,
    val miniProgressPos: MiniProgressPos = MiniProgressPos.BOTTOM,
    val libraryDensity: LibraryDensity = LibraryDensity.STANDARD,
    val startupScreen: StartupScreen = StartupScreen.PLAYER,
    val deskClockStyle: DeskClockStyle = DeskClockStyle.CLASSIC,
    val deskShowSeconds: Boolean = true,
    val deskShowDate: Boolean = true,
)

object ThemeStore {
    private val _config = MutableStateFlow(ThemeConfig())
    val config = _config.asStateFlow()
    private var prefs: SharedPreferences? = null

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("ai_dj_theme", Context.MODE_PRIVATE)
        prefs = p
        CustomLyricsFontStore.init(ctx)
        val blurBool = p.getBoolean("lyricsBlurInactive", true)
        val blurLvl = p.getString("lyricsBlurLevel", null)?.let { runCatching { LyricsBlurLevel.valueOf(it) }.getOrNull() }
            ?: if (blurBool) LyricsBlurLevel.SOFT else LyricsBlurLevel.OFF
        _config.value = ThemeConfig(
            appLanguage = runCatching { AppLanguage.valueOf(p.getString("appLanguage", defaultAppLanguage().name)!!) }.getOrDefault(defaultAppLanguage()),
            colorMode = runCatching { ThemeColorMode.valueOf(p.getString("colorMode", "COVER")!!) }.getOrDefault(ThemeColorMode.COVER),
            bgStyle = runCatching { BgStyle.valueOf(p.getString("bgStyle", "BLUR_COVER")!!) }.getOrDefault(BgStyle.BLUR_COVER),
            coverStyle = runCatching { CoverStyle.valueOf(p.getString("coverStyle", "CARD")!!) }.getOrDefault(CoverStyle.CARD),
            gradientTint = p.getFloat("gradientTint", 0.42f).coerceIn(0f, 1f),
            scrimDarkness = p.getFloat("scrimDarkness", 0.46f).coerceIn(0.15f, 0.85f),
            gradientAngled = p.getBoolean("gradientAngled", false),
            coverCornerDp = p.getFloat("coverCornerDp", 22f).coerceIn(8f, 34f),
            waveformStyle = runCatching { WaveformStyle.valueOf(p.getString("waveformStyle", "TAPE")!!) }.getOrDefault(WaveformStyle.TAPE),
            showRemaining = p.getBoolean("showRemaining", false),
            bottomGradStrength = p.getInt("bottomGradStrength", 3).coerceIn(0, 10),
            bottomGradColor = p.getInt("bottomGradColor", 0),
            bottomGradForLists = p.getBoolean("bottomGradForLists", true),
            bgBlurLevel = p.getInt("bgBlurLevel", 7).coerceIn(1, 10),
            bgDetails = p.getInt("bgDetails", 7).coerceIn(1, 10),
            bgIntensity = p.getFloat("bgIntensity", 1.0f).coerceIn(0.25f, 1.25f),
            bgSaturation = p.getFloat("bgSaturation", 1.50f).coerceIn(0f, 2.0f),
            lyricsOnlineRich = p.getBoolean("lyricsOnlineRich", true),
            lyricsForcedAlign = p.getBoolean("lyricsForcedAlign", false),
            lyricsBlurInactive = blurLvl != LyricsBlurLevel.OFF,
            lyricsBlurLevel = blurLvl,
            lyricsAlignMode = runCatching { LyricsAlignMode.valueOf(p.getString("lyricsAlignMode", "LEFT")!!) }.getOrDefault(LyricsAlignMode.LEFT),
            lyricsDuetSplit = p.getBoolean("lyricsDuetSplit", true),
            lyricsFocusPos = runCatching { LyricsFocusPos.valueOf(p.getString("lyricsFocusPos", "TOP")!!) }.getOrDefault(LyricsFocusPos.TOP),
            lyricsHighlightStyle = runCatching { LyricsHighlightStyle.valueOf(p.getString("lyricsHighlightStyle", "WHITE")!!) }.getOrDefault(LyricsHighlightStyle.WHITE),
            lyricsGlowLevel = runCatching { LyricsGlowLevel.valueOf(p.getString("lyricsGlowLevel", "SOFT")!!) }.getOrDefault(LyricsGlowLevel.SOFT),
            lyricsSyllableBounce = p.getBoolean("lyricsSyllableBounce", true),
            lyricsFontFamily = runCatching { LyricsFontFamily.valueOf(p.getString("lyricsFontFamily", "SYSTEM")!!) }.getOrDefault(LyricsFontFamily.SYSTEM),
            lyricsCascadeScroll = p.getBoolean("lyricsCascadeScroll", true),
            lyricsFluidBg = p.getBoolean("lyricsFluidBg", true),
            lyricsOffsetMs = p.getInt("lyricsOffsetMs", 0).coerceIn(-400, 400),
            lyricsFontSize = runCatching { LyricsFontSize.valueOf(p.getString("lyricsFontSize", "STANDARD")!!) }.getOrDefault(LyricsFontSize.STANDARD),
            lyricsWordBreakdown = p.getBoolean("lyricsWordBreakdown", true),
            lyricsTranslateLang = runCatching { LyricsTranslateLang.valueOf(p.getString("lyricsTranslateLang", "AUTO")!!) }.getOrDefault(LyricsTranslateLang.AUTO),
            spicyLyricsKey = p.getString("spicyLyricsKey", "") ?: "",
            customVolumeHud = p.getBoolean("customVolumeHud", true),
            coverPulseHalo = p.getBoolean("coverPulseHalo", true),
            playerActions = parsePlayerActions(p.getString("playerActions", null)),
            miniPlayerStyle = runCatching { MiniPlayerStyle.valueOf(p.getString("miniPlayerStyle", "FLOATING")!!) }.getOrDefault(MiniPlayerStyle.FLOATING),
            miniProgressPos = runCatching { MiniProgressPos.valueOf(p.getString("miniProgressPos", "BOTTOM")!!) }.getOrDefault(MiniProgressPos.BOTTOM),
            libraryDensity = runCatching { LibraryDensity.valueOf(p.getString("libraryDensity", "STANDARD")!!) }.getOrDefault(LibraryDensity.STANDARD),
            startupScreen = runCatching { StartupScreen.valueOf(p.getString("startupScreen", "PLAYER")!!) }.getOrDefault(StartupScreen.PLAYER),
            deskClockStyle = runCatching { DeskClockStyle.valueOf(p.getString("deskClockStyle", "CLASSIC")!!) }.getOrDefault(DeskClockStyle.CLASSIC),
            deskShowSeconds = p.getBoolean("deskShowSeconds", true),
            deskShowDate = p.getBoolean("deskShowDate", true),
        )
    }

    fun update(block: (ThemeConfig) -> ThemeConfig) {
        val prev = _config.value
        val raw = block(prev)
        val blur = when {
            raw.lyricsBlurLevel != prev.lyricsBlurLevel -> raw.lyricsBlurLevel
            raw.lyricsBlurInactive != prev.lyricsBlurInactive -> if (raw.lyricsBlurInactive) LyricsBlurLevel.SOFT else LyricsBlurLevel.OFF
            else -> raw.lyricsBlurLevel
        }
        val safeActions = raw.playerActions.distinct().take(5).let { if (it.size >= 3) it else DEFAULT_PLAYER_ACTIONS }
        val next = raw.copy(playerActions = safeActions, lyricsBlurLevel = blur, lyricsBlurInactive = blur != LyricsBlurLevel.OFF)
        _config.value = next
        prefs?.edit()
            ?.putString("appLanguage", next.appLanguage.name)
            ?.putString("colorMode", next.colorMode.name)
            ?.putString("bgStyle", next.bgStyle.name)
            ?.putString("coverStyle", next.coverStyle.name)
            ?.putFloat("gradientTint", next.gradientTint)
            ?.putFloat("scrimDarkness", next.scrimDarkness)
            ?.putBoolean("gradientAngled", next.gradientAngled)
            ?.putFloat("coverCornerDp", next.coverCornerDp)
            ?.putString("waveformStyle", next.waveformStyle.name)
            ?.putBoolean("showRemaining", next.showRemaining)
            ?.putInt("bottomGradStrength", next.bottomGradStrength)
            ?.putInt("bottomGradColor", next.bottomGradColor)
            ?.putBoolean("bottomGradForLists", next.bottomGradForLists)
            ?.putInt("bgBlurLevel", next.bgBlurLevel)
            ?.putInt("bgDetails", next.bgDetails)
            ?.putFloat("bgIntensity", next.bgIntensity)
            ?.putFloat("bgSaturation", next.bgSaturation)
            ?.putBoolean("lyricsOnlineRich", next.lyricsOnlineRich)
            ?.putBoolean("lyricsForcedAlign", next.lyricsForcedAlign)
            ?.putBoolean("lyricsBlurInactive", next.lyricsBlurInactive)
            ?.putString("lyricsBlurLevel", next.lyricsBlurLevel.name)
            ?.putString("lyricsAlignMode", next.lyricsAlignMode.name)
            ?.putBoolean("lyricsDuetSplit", next.lyricsDuetSplit)
            ?.putString("lyricsFocusPos", next.lyricsFocusPos.name)
            ?.putString("lyricsHighlightStyle", next.lyricsHighlightStyle.name)
            ?.putString("lyricsGlowLevel", next.lyricsGlowLevel.name)
            ?.putBoolean("lyricsSyllableBounce", next.lyricsSyllableBounce)
            ?.putString("lyricsFontFamily", next.lyricsFontFamily.name)
            ?.putBoolean("lyricsCascadeScroll", next.lyricsCascadeScroll)
            ?.putBoolean("lyricsFluidBg", next.lyricsFluidBg)
            ?.putInt("lyricsOffsetMs", next.lyricsOffsetMs.coerceIn(-400, 400))
            ?.putString("lyricsFontSize", next.lyricsFontSize.name)
            ?.putBoolean("lyricsWordBreakdown", next.lyricsWordBreakdown)
            ?.putString("lyricsTranslateLang", next.lyricsTranslateLang.name)
            ?.putString("spicyLyricsKey", next.spicyLyricsKey.trim())
            ?.putBoolean("customVolumeHud", next.customVolumeHud)
            ?.putBoolean("coverPulseHalo", next.coverPulseHalo)
            ?.putString("playerActions", next.playerActions.joinToString(",") { it.name })
            ?.putString("miniPlayerStyle", next.miniPlayerStyle.name)
            ?.putString("miniProgressPos", next.miniProgressPos.name)
            ?.putString("libraryDensity", next.libraryDensity.name)
            ?.putString("startupScreen", next.startupScreen.name)
            ?.putString("deskClockStyle", next.deskClockStyle.name)
            ?.putBoolean("deskShowSeconds", next.deskShowSeconds)
            ?.putBoolean("deskShowDate", next.deskShowDate)
            ?.apply()
    }

    fun reset() = update { ThemeConfig(appLanguage = it.appLanguage, spicyLyricsKey = it.spicyLyricsKey) }
}
