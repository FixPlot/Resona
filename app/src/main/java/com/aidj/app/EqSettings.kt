package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class EqPreset(
    val ru: String,
    val en: String,
    val bands: List<Float>,
    val bass: Float,
    val treble: Float,
    val preamp: Float,
    val stereo: Float = 1.0f
) {
    FLAT(
        "Ровный", "Flat",
        listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
        0f, 0f, 0f, 1.0f
    ),
    SOFT_EARS(
        "Мягкий", "Soft Ears",
        listOf(2.0f, 2.5f, 1.5f, 0.5f, 0f, -0.5f, -2.5f, -3.5f, -1.5f, 1.0f),
        1.5f, -1.0f, -1.5f, 1.08f
    ),
    BASS_TREBLE(
        "Бас и верх", "Bass & Treble",
        listOf(4.5f, 4.0f, 2.0f, 0f, -1.5f, -1.0f, 0.5f, 2.5f, 3.5f, 4.0f),
        2.0f, 1.5f, -3.0f, 1.12f
    ),
    DNB_SUB(
        "DnB / Саб", "DnB / Sub",
        listOf(5.5f, 4.5f, 1.5f, -0.5f, -1.0f, 0f, -1.5f, 1.0f, 3.0f, 3.5f),
        2.5f, 1.0f, -3.5f, 1.15f
    ),
    WARM_STUDIO(
        "Тёплый", "Warm Studio",
        listOf(2.5f, 3.0f, 2.0f, 1.0f, 0f, -1.0f, -1.5f, -1.0f, 0.5f, 1.5f),
        1.0f, 0f, -1.5f, 1.05f
    ),
    VOCAL(
        "Вокал", "Vocal",
        listOf(-1.0f, 0f, 0.5f, 1.0f, 2.0f, 3.0f, 2.0f, 1.0f, 0.5f, 0f),
        0f, 0.5f, -1.5f, 1.0f
    ),
    NIGHT(
        "Ночной", "Night",
        listOf(3.5f, 3.0f, 1.0f, -0.5f, -1.0f, -0.5f, -1.0f, 0.5f, 2.0f, 2.0f),
        1.5f, 0.5f, -2.0f, 1.06f
    ),
    CUSTOM(
        "Свой", "Custom",
        listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
        0f, 0f, 0f, 1.0f
    );

    fun label(isEn: Boolean): String = if (isEn) en else ru
}

@Immutable
data class EqConfig(
    val enabled: Boolean = false,
    val limiter: Boolean = true,
    val preset: EqPreset = EqPreset.FLAT,
    val preampDb: Float = 0f,
    val bassDb: Float = 0f,
    val trebleDb: Float = 0f,
    val stereoWidth: Float = 1.0f,
    val bands: List<Float> = List(10) { 0f }
)

object EqStore {
    val BAND_FREQS = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
    val BAND_LABELS = listOf("31", "62", "125", "250", "500", "1K", "2K", "4K", "8K", "16K")

    private val _config = MutableStateFlow(EqConfig())
    val config = _config.asStateFlow()

    @Volatile var version: Long = 1L
        private set

    private var prefs: SharedPreferences? = null

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("ai_dj_eq", Context.MODE_PRIVATE)
        prefs = p
        val rawBands = p.getString("bands", "") ?: ""
        val parsedBands = rawBands.split(',').mapNotNull { it.toFloatOrNull()?.coerceIn(-12f, 12f) }
        val bands = if (parsedBands.size == 10) parsedBands else List(10) { 0f }
        _config.value = EqConfig(
            enabled = p.getBoolean("enabled", false),
            limiter = p.getBoolean("limiter", true),
            preset = runCatching { EqPreset.valueOf(p.getString("preset", "FLAT")!!) }.getOrDefault(EqPreset.FLAT),
            preampDb = p.getFloat("preamp", 0f).coerceIn(-12f, 6f),
            bassDb = p.getFloat("bass", 0f).coerceIn(-10f, 10f),
            trebleDb = p.getFloat("treble", 0f).coerceIn(-10f, 10f),
            stereoWidth = p.getFloat("stereo", 1.0f).coerceIn(0f, 1.5f),
            bands = bands
        )
        version++
    }

    fun update(block: (EqConfig) -> EqConfig) {
        val next = block(_config.value)
        _config.value = next
        version++
        prefs?.edit()
            ?.putBoolean("enabled", next.enabled)
            ?.putBoolean("limiter", next.limiter)
            ?.putString("preset", next.preset.name)
            ?.putFloat("preamp", next.preampDb)
            ?.putFloat("bass", next.bassDb)
            ?.putFloat("treble", next.trebleDb)
            ?.putFloat("stereo", next.stereoWidth)
            ?.putString("bands", next.bands.joinToString(","))
            ?.apply()
    }

    fun applyPreset(preset: EqPreset) {
        if (preset == EqPreset.CUSTOM) {
            update { it.copy(preset = EqPreset.CUSTOM, enabled = true) }
            return
        }
        update {
            it.copy(
                enabled = if (preset == EqPreset.FLAT) it.enabled else true,
                preset = preset,
                bands = preset.bands.toList(),
                bassDb = preset.bass,
                trebleDb = preset.treble,
                preampDb = preset.preamp,
                stereoWidth = preset.stereo
            )
        }
    }

    fun setBand(index: Int, db: Float) {
        if (index !in 0..9) return
        val clamped = db.coerceIn(-12f, 12f)
        update { cur ->
            val nextBands = cur.bands.toMutableList()
            nextBands[index] = clamped
            cur.copy(enabled = true, preset = EqPreset.CUSTOM, bands = nextBands)
        }
    }

    fun reset() {
        update {
            it.copy(
                preset = EqPreset.FLAT,
                preampDb = 0f,
                bassDb = 0f,
                trebleDb = 0f,
                stereoWidth = 1.0f,
                bands = List(10) { 0f }
            )
        }
    }
}
