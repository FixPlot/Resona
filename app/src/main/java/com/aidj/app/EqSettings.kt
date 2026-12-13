package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

enum class EqMode { GRAPHIC, PARAMETRIC }
enum class EqFilterMode { CLASSIC_RBJ, MATCHED_VICANEK }
enum class AudioDriver { AAUDIO, AUDIOTRACK }
enum class AutoPreampMode { OFF, HALF, FULL }
enum class ResamplerQuality { STANDARD, SOX_HIGH }
enum class OutputSampleRate(val hz: Int) { AUTO(0), SR_48K(48000), SR_96K(96000) }
enum class AAudioBufferPreset(val ms: Int, val burstMult: Int) { FAST_120(120, 5), STANDARD_240(240, 8), SAFE_400(400, 12) }
enum class LimiterCeiling(val linear: Double, val dbLabel: String) { CLEAN(0.94406, "-0.5 dB"), LOUD(0.98288, "-0.15 dB") }

enum class EqFilterType(val shortLabel: String) {
    PEAKING("PK"),
    LOW_SHELF("LS"),
    HIGH_SHELF("HS"),
    LOW_PASS("LP"),
    HIGH_PASS("HP"),
    BAND_PASS("BP")
}

enum class EqChannel(val label: String) {
    STEREO("L+R"),
    LEFT("L"),
    RIGHT("R")
}

@Immutable
data class EqBand(
    val id: Long,
    val freqHz: Float,
    val gainDb: Float = 0f,
    val q: Float = 1.41f,
    val type: EqFilterType = EqFilterType.PEAKING,
    val channel: EqChannel = EqChannel.STEREO,
    val colorIndex: Int = 0,
    val locked: Boolean = false
)

@Immutable
data class CustomEqPreset(
    val name: String,
    val mode: EqMode,
    val preampDb: Float,
    val bassDb: Float,
    val trebleDb: Float,
    val stereoWidth: Float,
    val graphicBands: List<Float>,
    val parametricBands: List<EqBand>
)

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
    val eqEnabled: Boolean = false,
    val toneEnabled: Boolean = false,
    val limiter: Boolean = true,
    val autoPreampMode: AutoPreampMode = AutoPreampMode.HALF,
    val limiterCeiling: LimiterCeiling = LimiterCeiling.CLEAN,
    val mode: EqMode = EqMode.GRAPHIC,
    val eqFilterMode: EqFilterMode = EqFilterMode.CLASSIC_RBJ,
    val preset: EqPreset = EqPreset.FLAT,
    val activeCustomPreset: String? = null,
    val preampDb: Float = 0f,
    val bassDb: Float = 0f,
    val trebleDb: Float = 0f,
    val bassFreqHz: Float = 95f,
    val bassQ: Float = 0.85f,
    val trebleFreqHz: Float = 8500f,
    val trebleQ: Float = 0.85f,
    val stereoWidth: Float = 1.0f,
    val bands: List<Float> = List(10) { 0f },
    val parametricBands: List<EqBand> = EqStore.defaultParametricBands(),
    // Compressor
    val compEnabled: Boolean = false,
    val compAttackMs: Float = 25.0f,
    val compReleaseMs: Float = 60.0f,
    val compRatio: Float = 2.0f,
    val compFreqHz: Float = 24000f,
    val compThresholdDb: Float = -15.0f,
    val compGainDb: Float = 0.0f,
    // Output & DVC
    val balance: Float = 0.0f,
    val dvcEnabled: Boolean = false,
    val dvcFloatHeadroom: Boolean = true,
    val allowExternalEq: Boolean = false,
    val ditherEnabled: Boolean = true,
    val outputBoostDb: Float = 0f,
    val resamplerQuality: ResamplerQuality = ResamplerQuality.SOX_HIGH,
    val outputSampleRate: OutputSampleRate = OutputSampleRate.AUTO,
    val aaudioBuffer: AAudioBufferPreset = AAudioBufferPreset.STANDARD_240,
    val spectrumDelayMs: Int = 0,
    val aaudioExclusive: Boolean = true,
    val driver: AudioDriver = AudioDriver.AAUDIO
) {
    val enabled: Boolean get() = eqEnabled || toneEnabled || compEnabled
    val anyDspActive: Boolean get() = eqEnabled || toneEnabled || compEnabled || dvcEnabled || abs(balance) > 0.01f || abs(outputBoostDb) > 0.05f
}

object EqStore {
    const val MAX_PARAMETRIC_BANDS = 32
    val BAND_FREQS = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
    val BAND_LABELS = listOf("31", "62", "125", "250", "500", "1K", "2K", "4K", "8K", "16K")

    private val idGen = AtomicLong(100L)
    private val _config = MutableStateFlow(EqConfig())
    val config = _config.asStateFlow()

    private val _customPresets = MutableStateFlow<List<CustomEqPreset>>(emptyList())
    val customPresets = _customPresets.asStateFlow()

    private val _deviceProfilesEnabled = MutableStateFlow(true)
    val deviceProfilesEnabled = _deviceProfilesEnabled.asStateFlow()
    private val _activeRoute = MutableStateFlow(AudioOutputRoute.SPEAKER)
    val activeRoute = _activeRoute.asStateFlow()
    private val _activeDeviceName = MutableStateFlow("")
    val activeDeviceName = _activeDeviceName.asStateFlow()
    private var appliedRoute: AudioOutputRoute? = null

    @Volatile var version: Long = 1L
        private set

    private var prefs: SharedPreferences? = null
    private var appCtx: Context? = null
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var persistJob: Job? = null
    private val presetsLock = Any()
    private val presetsFileLock = Any()
    private var presetsSaveSeq = 0L
    private var presetsSavedSeq = 0L
    @Volatile private var presetsLoaded = false

    private fun ensureCustomPresetsLoaded(ctx: Context) {
        if (presetsLoaded) return
        synchronized(presetsLock) {
            if (presetsLoaded) return
            val disk = loadCustomPresets(ctx)
            if (disk.isNotEmpty()) {
                val cur = _customPresets.value
                if (cur.isEmpty()) {
                    _customPresets.value = disk
                } else {
                    val names = cur.mapTo(HashSet()) { it.name.lowercase() }
                    _customPresets.value = disk.filterNot { it.name.lowercase() in names } + cur
                }
            }
            presetsLoaded = true
        }
    }

    fun nextBandId(): Long = idGen.incrementAndGet()

    fun defaultParametricBands(): List<EqBand> = listOf(
        EqBand(1L, 60f, 0f, 0.71f, EqFilterType.LOW_SHELF, EqChannel.STEREO, 0),
        EqBand(2L, 160f, 0f, 1.20f, EqFilterType.PEAKING, EqChannel.STEREO, 1),
        EqBand(3L, 500f, 0f, 1.20f, EqFilterType.PEAKING, EqChannel.STEREO, 2),
        EqBand(4L, 1500f, 0f, 1.41f, EqFilterType.PEAKING, EqChannel.STEREO, 3),
        EqBand(5L, 4000f, 0f, 1.41f, EqFilterType.PEAKING, EqChannel.STEREO, 4),
        EqBand(6L, 10000f, 0f, 0.71f, EqFilterType.HIGH_SHELF, EqChannel.STEREO, 5)
    )

    fun init(ctx: Context) {
        if (prefs != null) return
        val app = ctx.applicationContext
        appCtx = app
        val p = app.getSharedPreferences("ai_dj_eq", Context.MODE_PRIVATE)
        prefs = p

        val rawBands = p.getString("bands", "") ?: ""
        val parsedBands = rawBands.split(',').mapNotNull { it.toFloatOrNull()?.coerceIn(-12f, 12f) }
        val graphicBands = if (parsedBands.size == 10) parsedBands else List(10) { 0f }

        val legacyEnabled = p.getBoolean("enabled", false)
        val eqOn = if (p.contains("eqEnabled")) p.getBoolean("eqEnabled", false) else legacyEnabled
        val bassVal = p.getFloat("bass", 0f).coerceIn(-10f, 10f)
        val trebleVal = p.getFloat("treble", 0f).coerceIn(-10f, 10f)
        val toneOn = if (p.contains("toneEnabled")) {
            p.getBoolean("toneEnabled", false)
        } else {
            legacyEnabled && (abs(bassVal) > 0.05f || abs(trebleVal) > 0.05f)
        }

        val pBands = loadParametricBands(p.getString("paramBands", null))
        val maxId = pBands.maxOfOrNull { it.id } ?: 100L
        if (maxId >= idGen.get()) idGen.set(maxId + 1L)

        _config.value = EqConfig(
            eqEnabled = eqOn,
            toneEnabled = toneOn,
            limiter = p.getBoolean("limiter", true),
            autoPreampMode = p.getString("autoPreampMode", null)?.let { runCatching { AutoPreampMode.valueOf(it) }.getOrNull() } ?: if (p.getBoolean("autoPreamp", true)) AutoPreampMode.HALF else AutoPreampMode.OFF,
            limiterCeiling = runCatching { LimiterCeiling.valueOf(p.getString("limiterCeiling", "CLEAN")!!) }.getOrDefault(LimiterCeiling.CLEAN),
            mode = runCatching { EqMode.valueOf(p.getString("mode", "GRAPHIC")!!) }.getOrDefault(EqMode.GRAPHIC),
            eqFilterMode = runCatching { EqFilterMode.valueOf(p.getString("eqFilterMode", "CLASSIC_RBJ")!!) }.getOrDefault(EqFilterMode.CLASSIC_RBJ),
            preset = runCatching { EqPreset.valueOf(p.getString("preset", "FLAT")!!) }.getOrDefault(EqPreset.FLAT),
            activeCustomPreset = p.getString("activeCustom", null)?.takeIf { it.isNotBlank() },
            preampDb = p.getFloat("preamp", 0f).coerceIn(-15f, 12f),
            bassDb = bassVal,
            trebleDb = trebleVal,
            bassFreqHz = p.getFloat("bassFreqHz", 95f).coerceIn(40f, 200f),
            bassQ = p.getFloat("bassQ", 0.85f).coerceIn(0.4f, 1.5f),
            trebleFreqHz = p.getFloat("trebleFreqHz", 8500f).coerceIn(4000f, 16000f),
            trebleQ = p.getFloat("trebleQ", 0.85f).coerceIn(0.4f, 1.5f),
            stereoWidth = p.getFloat("stereo", 1.0f).coerceIn(0f, 1.5f),
            bands = graphicBands,
            parametricBands = pBands,
            compEnabled = p.getBoolean("compEnabled", false),
            compAttackMs = p.getFloat("compAttack", 25.0f).coerceIn(0.5f, 200f),
            compReleaseMs = p.getFloat("compRelease", 60.0f).coerceIn(5f, 1000f),
            compRatio = p.getFloat("compRatio", 2.0f).coerceIn(1.0f, 20f),
            compFreqHz = p.getFloat("compFreq", 24000f).coerceIn(20f, 24000f),
            compThresholdDb = p.getFloat("compThresh", -15.0f).coerceIn(-40f, 0f),
            compGainDb = p.getFloat("compGain", 0.0f).coerceIn(0f, 24f),
            balance = p.getFloat("balance", 0f).coerceIn(-1f, 1f),
            dvcEnabled = p.getBoolean("dvcEnabled", false),
            dvcFloatHeadroom = p.getBoolean("dvcFloatHeadroom", true),
            allowExternalEq = p.getBoolean("allowExternalEq", false),
            ditherEnabled = p.getBoolean("ditherEnabled", true),
            outputBoostDb = p.getFloat("outputBoostDb", 0f).coerceIn(-6f, 6f),
            resamplerQuality = runCatching { ResamplerQuality.valueOf(p.getString("resamplerQuality", "SOX_HIGH")!!) }.getOrDefault(ResamplerQuality.SOX_HIGH),
            outputSampleRate = runCatching { OutputSampleRate.valueOf(p.getString("outputSampleRate", "AUTO")!!) }.getOrDefault(OutputSampleRate.AUTO),
            aaudioBuffer = runCatching { AAudioBufferPreset.valueOf(p.getString("aaudioBuffer", "STANDARD_240")!!) }.getOrDefault(AAudioBufferPreset.STANDARD_240),
            spectrumDelayMs = p.getInt("spectrumDelayMs", 0).coerceIn(-300, 500),
            aaudioExclusive = p.getBoolean("aaudioExclusive", true),
            driver = runCatching { AudioDriver.valueOf(p.getString("driver", "AAUDIO")!!) }.getOrDefault(AudioDriver.AAUDIO)
        )
        persistScope.launch { ensureCustomPresetsLoaded(app) }
        _deviceProfilesEnabled.value = p.getBoolean("deviceProfilesEnabled", true)
        AudioSpectrumBus.userDelayOffsetMs = _config.value.spectrumDelayMs.toLong()
        version++
        AudioProfileManager.init(app)
        ResonaAudioEngine.pushMasterDsp(_config.value)
        AudioProfileManager.refreshDvcHeadroom()
    }

    fun update(block: (EqConfig) -> EqConfig) {
        val prev = _config.value
        val next = block(prev)
        if (next == prev) return
        _config.value = next
        persistMainPrefs(next)
        AudioSpectrumBus.userDelayOffsetMs = next.spectrumDelayMs.toLong()
        version++
        ResonaAudioEngine.pushMasterDsp(next)
        if (prev.dvcEnabled != next.dvcEnabled ||
            prev.dvcFloatHeadroom != next.dvcFloatHeadroom ||
            prev.driver != next.driver ||
            prev.aaudioExclusive != next.aaudioExclusive
        ) {
            AudioProfileManager.refreshDvcHeadroom()
        }
        schedulePersist(next, _deviceProfilesEnabled.value, _activeRoute.value)
    }

    private fun schedulePersist(cfg: EqConfig, saveProfile: Boolean, route: AudioOutputRoute) {
        persistJob?.cancel()
        persistJob = persistScope.launch {
            delay(320L)
            persistMainPrefs(cfg)
            if (saveProfile) saveRouteProfile(route, cfg)
        }
    }

    fun flushNow() {
        persistJob?.cancel(); persistJob = null
        val cfg = _config.value
        persistMainPrefs(cfg)
        if (_deviceProfilesEnabled.value) saveRouteProfile(_activeRoute.value, cfg)
    }

    private fun persistMainPrefs(next: EqConfig) {
        prefs?.edit()
            ?.putBoolean("eqEnabled", next.eqEnabled)
            ?.putBoolean("toneEnabled", next.toneEnabled)
            ?.putBoolean("enabled", next.enabled)
            ?.putBoolean("limiter", next.limiter)
            ?.putString("autoPreampMode", next.autoPreampMode.name)
            ?.putString("limiterCeiling", next.limiterCeiling.name)
            ?.putString("mode", next.mode.name)
            ?.putString("eqFilterMode", next.eqFilterMode.name)
            ?.putString("preset", next.preset.name)
            ?.putString("activeCustom", next.activeCustomPreset ?: "")
            ?.putFloat("preamp", next.preampDb)
            ?.putFloat("bass", next.bassDb)
            ?.putFloat("treble", next.trebleDb)
            ?.putFloat("bassFreqHz", next.bassFreqHz)
            ?.putFloat("bassQ", next.bassQ)
            ?.putFloat("trebleFreqHz", next.trebleFreqHz)
            ?.putFloat("trebleQ", next.trebleQ)
            ?.putFloat("stereo", next.stereoWidth)
            ?.putString("bands", next.bands.joinToString(","))
            ?.putString("paramBands", bandsToJson(next.parametricBands).toString())
            ?.putBoolean("compEnabled", next.compEnabled)
            ?.putFloat("compAttack", next.compAttackMs)
            ?.putFloat("compRelease", next.compReleaseMs)
            ?.putFloat("compRatio", next.compRatio)
            ?.putFloat("compFreq", next.compFreqHz)
            ?.putFloat("compThresh", next.compThresholdDb)
            ?.putFloat("compGain", next.compGainDb)
            ?.putFloat("balance", next.balance)
            ?.putBoolean("dvcEnabled", next.dvcEnabled)
            ?.putBoolean("dvcFloatHeadroom", next.dvcFloatHeadroom)
            ?.putBoolean("allowExternalEq", next.allowExternalEq)
            ?.putBoolean("ditherEnabled", next.ditherEnabled)
            ?.putFloat("outputBoostDb", next.outputBoostDb)
            ?.putString("resamplerQuality", next.resamplerQuality.name)
            ?.putString("outputSampleRate", next.outputSampleRate.name)
            ?.putString("aaudioBuffer", next.aaudioBuffer.name)
            ?.putInt("spectrumDelayMs", next.spectrumDelayMs)
            ?.putBoolean("aaudioExclusive", next.aaudioExclusive)
            ?.putString("driver", next.driver.name)
            ?.apply()
    }

    fun applyPreset(preset: EqPreset) {
        if (preset == EqPreset.CUSTOM) {
            update { it.copy(preset = EqPreset.CUSTOM, activeCustomPreset = null, eqEnabled = true) }
            return
        }
        val hasTone = abs(preset.bass) > 0.05f || abs(preset.treble) > 0.05f
        update {
            it.copy(
                eqEnabled = if (preset == EqPreset.FLAT) it.eqEnabled else true,
                toneEnabled = if (preset == EqPreset.FLAT) it.toneEnabled else (it.toneEnabled || hasTone),
                mode = EqMode.GRAPHIC,
                preset = preset,
                activeCustomPreset = null,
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
            cur.copy(eqEnabled = true, preset = EqPreset.CUSTOM, activeCustomPreset = null, bands = nextBands)
        }
    }

    fun addParametricBand(): EqBand? {
        val cur = _config.value.parametricBands
        if (cur.size >= MAX_PARAMETRIC_BANDS) return null
        val defaultFreqs = floatArrayOf(80f, 250f, 1000f, 3000f, 6000f, 12000f, 45f, 400f, 2000f, 8000f)
        val freq = defaultFreqs[cur.size % defaultFreqs.size]
        val band = EqBand(
            id = nextBandId(),
            freqHz = freq,
            gainDb = 0f,
            q = 1.41f,
            type = EqFilterType.PEAKING,
            channel = EqChannel.STEREO,
            colorIndex = cur.size % 8
        )
        update {
            it.copy(
                eqEnabled = true,
                mode = EqMode.PARAMETRIC,
                preset = EqPreset.CUSTOM,
                activeCustomPreset = null,
                parametricBands = it.parametricBands + band
            )
        }
        return band
    }

    fun updateParametricBand(id: Long, block: (EqBand) -> EqBand) {
        update { cur ->
            val updated = cur.parametricBands.map { b ->
                if (b.id == id && !b.locked) {
                    val nb = block(b)
                    nb.copy(
                        freqHz = nb.freqHz.coerceIn(20f, 20000f),
                        gainDb = nb.gainDb.coerceIn(-15f, 15f),
                        q = nb.q.coerceIn(0.1f, 12f)
                    )
                } else b
            }
            cur.copy(eqEnabled = true, preset = EqPreset.CUSTOM, activeCustomPreset = null, parametricBands = updated)
        }
    }

    fun toggleBandLock(id: Long) {
        update { cur ->
            cur.copy(parametricBands = cur.parametricBands.map { if (it.id == id) it.copy(locked = !it.locked) else it })
        }
    }

    fun removeParametricBands(ids: Set<Long>) {
        if (ids.isEmpty()) return
        update { cur ->
            val kept = cur.parametricBands.filter { it.id !in ids || it.locked }
            cur.copy(preset = EqPreset.CUSTOM, activeCustomPreset = null, parametricBands = kept)
        }
    }

    private fun flushCustomPresets(ctx: Context) {
        synchronized(presetsFileLock) {
            val (seq, latest) = synchronized(presetsLock) {
                if (presetsSaveSeq <= presetsSavedSeq) return
                presetsSaveSeq to _customPresets.value
            }
            saveCustomPresets(ctx, latest)
            synchronized(presetsLock) { if (seq > presetsSavedSeq) presetsSavedSeq = seq }
        }
    }

    fun saveCustomPreset(rawName: String) {
        val name = rawName.trim().take(32)
        if (name.isEmpty()) return
        val cur = _config.value
        val preset = CustomEqPreset(
            name = name,
            mode = cur.mode,
            preampDb = cur.preampDb,
            bassDb = cur.bassDb,
            trebleDb = cur.trebleDb,
            stereoWidth = cur.stereoWidth,
            graphicBands = cur.bands.toList(),
            parametricBands = cur.parametricBands.toList()
        )
        appCtx?.let { ensureCustomPresetsLoaded(it) }
        synchronized(presetsLock) {
            _customPresets.value = _customPresets.value.filterNot { it.name.equals(name, ignoreCase = true) } + preset
            presetsSaveSeq++
        }
        appCtx?.let { ctx -> persistScope.launch { flushCustomPresets(ctx) } }
        update { it.copy(preset = EqPreset.CUSTOM, activeCustomPreset = name) }
    }

    fun deleteCustomPreset(name: String) {
        appCtx?.let { ensureCustomPresetsLoaded(it) }
        synchronized(presetsLock) {
            _customPresets.value = _customPresets.value.filterNot { it.name.equals(name, ignoreCase = true) }
            presetsSaveSeq++
        }
        appCtx?.let { ctx -> persistScope.launch { flushCustomPresets(ctx) } }
        if (_config.value.activeCustomPreset.equals(name, ignoreCase = true)) {
            update { it.copy(activeCustomPreset = null) }
        }
    }

    fun applyCustomPreset(p: CustomEqPreset) {
        val hasTone = abs(p.bassDb) > 0.05f || abs(p.trebleDb) > 0.05f
        update {
            it.copy(
                eqEnabled = true,
                toneEnabled = hasTone,
                mode = p.mode,
                preset = EqPreset.CUSTOM,
                activeCustomPreset = p.name,
                preampDb = p.preampDb.coerceIn(-15f, 12f),
                bassDb = p.bassDb.coerceIn(-10f, 10f),
                trebleDb = p.trebleDb.coerceIn(-10f, 10f),
                stereoWidth = p.stereoWidth.coerceIn(0f, 1.5f),
                bands = if (p.graphicBands.size == 10) p.graphicBands else it.bands,
                parametricBands = if (p.parametricBands.isNotEmpty()) p.parametricBands else it.parametricBands
            )
        }
    }

    fun importPresetFromUri(ctx: Context, uri: Uri, fallbackName: String = "Imported"): CustomEqPreset? {
        val raw = runCatching {
            ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()?.trim() ?: return null
        if (raw.isEmpty()) return null

        val imported = parsePowerampJson(raw, fallbackName) ?: parseAutoEqText(raw, fallbackName) ?: return null
        ensureCustomPresetsLoaded(ctx.applicationContext)
        synchronized(presetsLock) {
            _customPresets.value = _customPresets.value.filterNot { it.name.equals(imported.name, ignoreCase = true) } + imported
            presetsSaveSeq++
        }
        flushCustomPresets(ctx.applicationContext)
        applyCustomPreset(imported)
        return imported
    }

    private fun parsePowerampJson(raw: String, fallbackName: String): CustomEqPreset? = runCatching {
        val obj = when {
            raw.startsWith("[") -> JSONArray(raw).optJSONObject(0)
            raw.startsWith("{") -> JSONObject(raw)
            else -> null
        } ?: return null

        val bandsArr = obj.optJSONArray("bands") ?: return null
        val name = obj.optString("name", fallbackName).trim().ifEmpty { fallbackName }.take(32)
        val preamp = obj.optDouble("preamp", 0.0).toFloat().coerceIn(-15f, 12f)

        val out = ArrayList<EqBand>()

        for (i in 0 until bandsArr.length()) {
            val b = bandsArr.optJSONObject(i) ?: continue
            val typeInt = b.optInt("type", 3)
            val freq = b.optDouble("frequency", 1000.0).toFloat().coerceIn(20f, 20000f)
            val q = b.optDouble("q", 1.41).toFloat().coerceIn(0.1f, 12f)
            val gain = b.optDouble("gain", 0.0).toFloat().coerceIn(-15f, 15f)
            val chInt = b.optInt("channels", 0)
            val ch = when (chInt) {
                1 -> EqChannel.LEFT
                2 -> EqChannel.RIGHT
                else -> EqChannel.STEREO
            }
            if ((typeInt == 0 || typeInt == 1) && abs(gain) < 0.04f) continue
            val fType = when (typeInt) {
                0 -> EqFilterType.LOW_SHELF
                1 -> EqFilterType.HIGH_SHELF
                2 -> EqFilterType.BAND_PASS
                4 -> EqFilterType.LOW_SHELF
                5 -> EqFilterType.HIGH_SHELF
                6 -> EqFilterType.LOW_PASS
                7 -> EqFilterType.HIGH_PASS
                else -> EqFilterType.PEAKING
            }
            if (out.size < MAX_PARAMETRIC_BANDS) {
                out.add(EqBand(nextBandId(), freq, gain, q, fType, ch, out.size % 8))
            }
        }
        if (out.isEmpty()) return null
        CustomEqPreset(
            name = name,
            mode = EqMode.PARAMETRIC,
            preampDb = preamp,
            bassDb = 0f,
            trebleDb = 0f,
            stereoWidth = _config.value.stereoWidth,
            graphicBands = _config.value.bands,
            parametricBands = out
        )
    }.getOrNull()

    private fun parseAutoEqText(raw: String, fallbackName: String): CustomEqPreset? {
        var preamp = 0f
        val out = ArrayList<EqBand>()
        val preampRx = Regex("""Preamp:\s*([-+]?\d+(?:\.\d+)?)\s*dB""", RegexOption.IGNORE_CASE)
        val filterRx = Regex(
            """Filter\s+\d+:\s*ON\s+(PK|LSC|HSC|LS|HS|LP|HP|BP)\s+Fc\s+(\d+(?:\.\d+)?)\s*Hz\s+Gain\s+([-+]?\d+(?:\.\d+)?)\s*dB(?:\s+Q\s+(\d+(?:\.\d+)?))?""",
            RegexOption.IGNORE_CASE
        )
        raw.lines().forEach { line ->
            preampRx.find(line)?.let { m ->
                preamp = (m.groupValues[1].toFloatOrNull() ?: 0f).coerceIn(-15f, 12f)
            }
            filterRx.find(line)?.let { m ->
                val fType = when (m.groupValues[1].uppercase()) {
                    "LS", "LSC" -> EqFilterType.LOW_SHELF
                    "HS", "HSC" -> EqFilterType.HIGH_SHELF
                    "LP" -> EqFilterType.LOW_PASS
                    "HP" -> EqFilterType.HIGH_PASS
                    "BP" -> EqFilterType.BAND_PASS
                    else -> EqFilterType.PEAKING
                }
                val freq = (m.groupValues[2].toFloatOrNull() ?: 1000f).coerceIn(20f, 20000f)
                val gain = (m.groupValues[3].toFloatOrNull() ?: 0f).coerceIn(-15f, 15f)
                val q = (m.groupValues[4].toFloatOrNull() ?: 1.41f).coerceIn(0.1f, 12f)
                if (out.size < MAX_PARAMETRIC_BANDS) {
                    out.add(EqBand(nextBandId(), freq, gain, q, fType, EqChannel.STEREO, out.size % 8))
                }
            }
        }
        if (out.isEmpty()) return null
        return CustomEqPreset(
            name = fallbackName.substringBeforeLast('.').take(32).ifBlank { "AutoEQ" },
            mode = EqMode.PARAMETRIC,
            preampDb = preamp,
            bassDb = 0f,
            trebleDb = 0f,
            stereoWidth = 1.0f,
            graphicBands = _config.value.bands,
            parametricBands = out
        )
    }

    fun reset() {
        update {
            it.copy(
                preset = EqPreset.FLAT,
                activeCustomPreset = null,
                preampDb = 0f,
                bassDb = 0f,
                trebleDb = 0f,
                stereoWidth = 1.0f,
                bands = List(10) { 0f },
                parametricBands = defaultParametricBands()
            )
        }
    }

    fun resetCompressorAndOutput() {
        update {
            it.copy(
                compAttackMs = 25.0f,
                compReleaseMs = 60.0f,
                compRatio = 2.0f,
                compFreqHz = 24000f,
                compThresholdDb = -15.0f,
                compGainDb = 0.0f,
                balance = 0.0f,
                outputBoostDb = 0.0f
            )
        }
    }

    private fun bandsToJson(list: List<EqBand>): JSONArray = JSONArray().apply {
        list.forEach { b ->
            put(
                JSONObject()
                    .put("id", b.id)
                    .put("f", b.freqHz.toDouble())
                    .put("g", b.gainDb.toDouble())
                    .put("q", b.q.toDouble())
                    .put("t", b.type.name)
                    .put("c", b.channel.name)
                    .put("ci", b.colorIndex)
                    .put("lk", b.locked)
            )
        }
    }

    private fun loadParametricBands(raw: String?): List<EqBand> {
        if (raw.isNullOrBlank()) return defaultParametricBands()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length().coerceAtMost(MAX_PARAMETRIC_BANDS)) { i ->
                val o = arr.getJSONObject(i)
                EqBand(
                    id = o.optLong("id", nextBandId()),
                    freqHz = o.optDouble("f", 1000.0).toFloat().coerceIn(20f, 20000f),
                    gainDb = o.optDouble("g", 0.0).toFloat().coerceIn(-15f, 15f),
                    q = o.optDouble("q", 1.41).toFloat().coerceIn(0.1f, 12f),
                    type = runCatching { EqFilterType.valueOf(o.optString("t", "PEAKING")) }.getOrDefault(EqFilterType.PEAKING),
                    channel = runCatching { EqChannel.valueOf(o.optString("c", "STEREO")) }.getOrDefault(EqChannel.STEREO),
                    colorIndex = o.optInt("ci", i % 8),
                    locked = o.optBoolean("lk", false)
                )
            }
        }.getOrNull()?.let { healLegacyPowerampBands(it) }?.takeIf { it.isNotEmpty() } ?: defaultParametricBands()
    }

    private fun healLegacyPowerampBands(list: List<EqBand>): List<EqBand> {
        if (list.size < 2) return list
        val b0 = list[0]; val b1 = list[1]
        if (b0.type == EqFilterType.LOW_PASS && b0.freqHz <= 150f &&
            b1.type == EqFilterType.HIGH_PASS && b1.freqHz >= 6000f
        ) {
            val fixed = ArrayList<EqBand>(list.size)
            if (abs(b0.gainDb) >= 0.04f) fixed.add(b0.copy(type = EqFilterType.LOW_SHELF))
            if (abs(b1.gainDb) >= 0.04f) fixed.add(b1.copy(type = EqFilterType.HIGH_SHELF))
            fixed.addAll(list.drop(2))
            return fixed
        }
        return list
    }

    private fun saveCustomPresets(ctx: Context, list: List<CustomEqPreset>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { p ->
                arr.put(
                    JSONObject()
                        .put("name", p.name)
                        .put("mode", p.mode.name)
                        .put("preamp", p.preampDb.toDouble())
                        .put("bass", p.bassDb.toDouble())
                        .put("treble", p.trebleDb.toDouble())
                        .put("stereo", p.stereoWidth.toDouble())
                        .put("gb", p.graphicBands.joinToString(","))
                        .put("pb", bandsToJson(p.parametricBands))
                )
            }
            val f = File(ctx.filesDir, "eq_presets.json")
            val tmp = File(ctx.filesDir, "eq_presets.json.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        }
    }

    private fun loadCustomPresets(ctx: Context): List<CustomEqPreset> = runCatching {
        val f = File(ctx.filesDir, "eq_presets.json")
        if (!f.exists()) return emptyList()
        val arr = JSONArray(f.readText())
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val gb = o.optString("gb").split(',').mapNotNull { it.toFloatOrNull() }
            CustomEqPreset(
                name = o.optString("name", "Custom"),
                mode = runCatching { EqMode.valueOf(o.optString("mode", "PARAMETRIC")) }.getOrDefault(EqMode.PARAMETRIC),
                preampDb = o.optDouble("preamp", 0.0).toFloat(),
                bassDb = o.optDouble("bass", 0.0).toFloat(),
                trebleDb = o.optDouble("treble", 0.0).toFloat(),
                stereoWidth = o.optDouble("stereo", 1.0).toFloat(),
                graphicBands = if (gb.size == 10) gb else List(10) { 0f },
                parametricBands = loadParametricBands(o.optJSONArray("pb")?.toString())
            )
        }
    }.getOrDefault(emptyList())

    fun setDeviceProfilesEnabled(enabled: Boolean) {
        _deviceProfilesEnabled.value = enabled
        prefs?.edit()?.putBoolean("deviceProfilesEnabled", enabled)?.apply()
        if (enabled) saveRouteProfile(_activeRoute.value, _config.value)
    }

    fun onAudioRouteChanged(route: AudioOutputRoute, deviceName: String): Boolean {
        _activeDeviceName.value = deviceName
        val prev = appliedRoute
        _activeRoute.value = route
        appliedRoute = route
        if (!_deviceProfilesEnabled.value) return false
        if (prev == null) {
            val existing = prefs?.getString("profile_${route.name}", null)
            if (existing != null) {
                jsonToConfig(existing, _config.value)?.let { loaded ->
                    _config.value = loaded
                    persistMainPrefs(loaded)
                    AudioSpectrumBus.userDelayOffsetMs = loaded.spectrumDelayMs.toLong()
                    version++
                    ResonaAudioEngine.pushMasterDsp(loaded)
                }
            } else {
                saveRouteProfile(route, _config.value)
            }
            return false
        }
        if (prev == route) return false
        persistJob?.cancel()
        val old = _config.value
        saveRouteProfile(prev, old)
        val raw = prefs?.getString("profile_${route.name}", null)
        val next = raw?.let { jsonToConfig(it, old) } ?: defaultProfileFor(route, old)
        if (raw == null) saveRouteProfile(route, next)
        val needReopen = old.driver != next.driver || old.dvcEnabled != next.dvcEnabled ||
            old.allowExternalEq != next.allowExternalEq || old.resamplerQuality != next.resamplerQuality ||
            old.outputSampleRate != next.outputSampleRate || old.aaudioBuffer != next.aaudioBuffer || old.aaudioExclusive != next.aaudioExclusive
        _config.value = next
        AudioSpectrumBus.userDelayOffsetMs = next.spectrumDelayMs.toLong()
        version++
        ResonaAudioEngine.pushMasterDsp(next)
        AudioProfileManager.refreshDvcHeadroom()
        if (needReopen) DjEngine.recreateDecksForAudioConfig()
        return needReopen
    }

    private fun defaultProfileFor(route: AudioOutputRoute, base: EqConfig): EqConfig =
        if (route == AudioOutputRoute.SPEAKER) base.copy(
            eqEnabled = false, toneEnabled = false, compEnabled = false,
            dvcEnabled = false, outputBoostDb = 0f, balance = 0f, spectrumDelayMs = 0
        ) else base.copy(spectrumDelayMs = if (route == AudioOutputRoute.WIRED) 0 else base.spectrumDelayMs)

    private fun configToJson(c: EqConfig): JSONObject = JSONObject()
        .put("eq", c.eqEnabled).put("tn", c.toneEnabled).put("lim", c.limiter)
        .put("ap", c.autoPreampMode.name).put("lc", c.limiterCeiling.name)
        .put("m", c.mode.name).put("efm", c.eqFilterMode.name).put("pr", c.preset.name).put("ac", c.activeCustomPreset ?: "")
        .put("pre", c.preampDb.toDouble()).put("b", c.bassDb.toDouble()).put("tr", c.trebleDb.toDouble())
        .put("bf", c.bassFreqHz.toDouble()).put("bq", c.bassQ.toDouble())
        .put("tf", c.trebleFreqHz.toDouble()).put("tq", c.trebleQ.toDouble())
        .put("st", c.stereoWidth.toDouble()).put("gb", c.bands.joinToString(","))
        .put("pb", bandsToJson(c.parametricBands))
        .put("ce", c.compEnabled).put("ca", c.compAttackMs.toDouble()).put("cr", c.compReleaseMs.toDouble())
        .put("crt", c.compRatio.toDouble()).put("cf", c.compFreqHz.toDouble())
        .put("ct", c.compThresholdDb.toDouble()).put("cg", c.compGainDb.toDouble())
        .put("bal", c.balance.toDouble()).put("dvc", c.dvcEnabled).put("dfh", c.dvcFloatHeadroom).put("ext", c.allowExternalEq)
        .put("dith", c.ditherEnabled).put("ob", c.outputBoostDb.toDouble())
        .put("rq", c.resamplerQuality.name).put("sr", c.outputSampleRate.name)
        .put("buf", c.aaudioBuffer.name).put("sd", c.spectrumDelayMs).put("excl", c.aaudioExclusive).put("drv", c.driver.name)

    private fun saveRouteProfile(route: AudioOutputRoute, c: EqConfig) {
        prefs?.edit()?.putString("profile_${route.name}", configToJson(c).toString())?.apply()
    }

    fun exportBackupJson(): JSONObject {
        appCtx?.let { ensureCustomPresetsLoaded(it) }
        val profObj = JSONObject()
        AudioOutputRoute.entries.forEach { r ->
            prefs?.getString("profile_${r.name}", null)?.let { raw ->
                runCatching { JSONObject(raw) }.getOrNull()?.let { profObj.put(r.name, it) }
            }
        }
        val presArr = JSONArray().apply {
            _customPresets.value.forEach { p ->
                put(
                    JSONObject()
                        .put("name", p.name).put("mode", p.mode.name)
                        .put("preamp", p.preampDb.toDouble()).put("bass", p.bassDb.toDouble())
                        .put("treble", p.trebleDb.toDouble()).put("stereo", p.stereoWidth.toDouble())
                        .put("gb", p.graphicBands.joinToString(",")).put("pb", bandsToJson(p.parametricBands))
                )
            }
        }
        return JSONObject()
            .put("current", configToJson(_config.value))
            .put("deviceProfilesEnabled", _deviceProfilesEnabled.value)
            .put("profiles", profObj)
            .put("customPresets", presArr)
    }

    fun importBackupJson(ctx: Context, obj: JSONObject, replacePresets: Boolean): Boolean {
        init(ctx)
        val app = ctx.applicationContext
        ensureCustomPresetsLoaded(app)
        val old = _config.value
        if (obj.has("deviceProfilesEnabled")) {
            val enProf = obj.optBoolean("deviceProfilesEnabled", true)
            _deviceProfilesEnabled.value = enProf
            prefs?.edit()?.putBoolean("deviceProfilesEnabled", enProf)?.apply()
        }
        obj.optJSONObject("profiles")?.let { pObj ->
            val ed = prefs?.edit()
            AudioOutputRoute.entries.forEach { r ->
                pObj.optJSONObject(r.name)?.let { ro -> ed?.putString("profile_${r.name}", ro.toString()) }
            }
            ed?.apply()
        }
        obj.optJSONArray("customPresets")?.let { arr ->
            val parsed = ArrayList<CustomEqPreset>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name", "").trim().take(32)
                if (name.isEmpty()) continue
                val gb = o.optString("gb").split(',').mapNotNull { it.toFloatOrNull()?.coerceIn(-12f, 12f) }
                parsed.add(
                    CustomEqPreset(
                        name = name,
                        mode = runCatching { EqMode.valueOf(o.optString("mode", "PARAMETRIC")) }.getOrDefault(EqMode.PARAMETRIC),
                        preampDb = o.optDouble("preamp", 0.0).toFloat().coerceIn(-15f, 12f),
                        bassDb = o.optDouble("bass", 0.0).toFloat().coerceIn(-10f, 10f),
                        trebleDb = o.optDouble("treble", 0.0).toFloat().coerceIn(-10f, 10f),
                        stereoWidth = o.optDouble("stereo", 1.0).toFloat().coerceIn(0f, 1.5f),
                        graphicBands = if (gb.size == 10) gb else List(10) { 0f },
                        parametricBands = loadParametricBands(o.optJSONArray("pb")?.toString())
                    )
                )
            }
            val nextList = if (replacePresets) parsed else {
                val map = LinkedHashMap<String, CustomEqPreset>()
                _customPresets.value.forEach { map[it.name.lowercase()] = it }
                parsed.forEach { map[it.name.lowercase()] = it }
                map.values.toList()
            }
            _customPresets.value = nextList
            saveCustomPresets(app, nextList)
        }

        val routeRaw = if (_deviceProfilesEnabled.value) prefs?.getString("profile_${_activeRoute.value.name}", null) else null
        val nextCfg = (routeRaw?.let { jsonToConfig(it, old) }
            ?: obj.optJSONObject("current")?.let { jsonToConfig(it.toString(), old) }
            ?: old)
        persistJob?.cancel()
        _config.value = nextCfg
        persistMainPrefs(nextCfg)
        AudioSpectrumBus.userDelayOffsetMs = nextCfg.spectrumDelayMs.toLong()
        version++
        ResonaAudioEngine.pushMasterDsp(nextCfg)
        AudioProfileManager.refreshDvcHeadroom()
        return old.driver != nextCfg.driver || old.dvcEnabled != nextCfg.dvcEnabled ||
            old.allowExternalEq != nextCfg.allowExternalEq || old.resamplerQuality != nextCfg.resamplerQuality ||
            old.outputSampleRate != nextCfg.outputSampleRate || old.aaudioBuffer != nextCfg.aaudioBuffer ||
            old.aaudioExclusive != nextCfg.aaudioExclusive
    }

    private fun jsonToConfig(raw: String, base: EqConfig): EqConfig? = runCatching {
        val o = JSONObject(raw)
        val gb = o.optString("gb").split(',').mapNotNull { it.toFloatOrNull()?.coerceIn(-12f, 12f) }
        base.copy(
            eqEnabled = o.optBoolean("eq", base.eqEnabled),
            toneEnabled = o.optBoolean("tn", base.toneEnabled),
            limiter = o.optBoolean("lim", base.limiter),
            autoPreampMode = runCatching { AutoPreampMode.valueOf(o.optString("ap", base.autoPreampMode.name)) }.getOrDefault(base.autoPreampMode),
            limiterCeiling = runCatching { LimiterCeiling.valueOf(o.optString("lc", base.limiterCeiling.name)) }.getOrDefault(base.limiterCeiling),
            mode = runCatching { EqMode.valueOf(o.optString("m", base.mode.name)) }.getOrDefault(base.mode),
            eqFilterMode = runCatching { EqFilterMode.valueOf(o.optString("efm", base.eqFilterMode.name)) }.getOrDefault(base.eqFilterMode),
            preset = runCatching { EqPreset.valueOf(o.optString("pr", base.preset.name)) }.getOrDefault(base.preset),
            activeCustomPreset = o.optString("ac", "").takeIf { it.isNotBlank() },
            preampDb = o.optDouble("pre", base.preampDb.toDouble()).toFloat().coerceIn(-15f, 12f),
            bassDb = o.optDouble("b", base.bassDb.toDouble()).toFloat().coerceIn(-10f, 10f),
            trebleDb = o.optDouble("tr", base.trebleDb.toDouble()).toFloat().coerceIn(-10f, 10f),
            bassFreqHz = o.optDouble("bf", base.bassFreqHz.toDouble()).toFloat().coerceIn(40f, 200f),
            bassQ = o.optDouble("bq", base.bassQ.toDouble()).toFloat().coerceIn(0.4f, 1.5f),
            trebleFreqHz = o.optDouble("tf", base.trebleFreqHz.toDouble()).toFloat().coerceIn(4000f, 16000f),
            trebleQ = o.optDouble("tq", base.trebleQ.toDouble()).toFloat().coerceIn(0.4f, 1.5f),
            stereoWidth = o.optDouble("st", base.stereoWidth.toDouble()).toFloat().coerceIn(0f, 1.5f),
            bands = if (gb.size == 10) gb else base.bands,
            parametricBands = loadParametricBands(o.optJSONArray("pb")?.toString()),
            compEnabled = o.optBoolean("ce", base.compEnabled),
            compAttackMs = o.optDouble("ca", base.compAttackMs.toDouble()).toFloat().coerceIn(0.5f, 200f),
            compReleaseMs = o.optDouble("cr", base.compReleaseMs.toDouble()).toFloat().coerceIn(5f, 1000f),
            compRatio = o.optDouble("crt", base.compRatio.toDouble()).toFloat().coerceIn(1f, 20f),
            compFreqHz = o.optDouble("cf", base.compFreqHz.toDouble()).toFloat().coerceIn(20f, 24000f),
            compThresholdDb = o.optDouble("ct", base.compThresholdDb.toDouble()).toFloat().coerceIn(-40f, 0f),
            compGainDb = o.optDouble("cg", base.compGainDb.toDouble()).toFloat().coerceIn(0f, 24f),
            balance = o.optDouble("bal", base.balance.toDouble()).toFloat().coerceIn(-1f, 1f),
            dvcEnabled = o.optBoolean("dvc", base.dvcEnabled),
            dvcFloatHeadroom = o.optBoolean("dfh", base.dvcFloatHeadroom),
            allowExternalEq = o.optBoolean("ext", base.allowExternalEq),
            ditherEnabled = o.optBoolean("dith", base.ditherEnabled),
            outputBoostDb = o.optDouble("ob", base.outputBoostDb.toDouble()).toFloat().coerceIn(-6f, 6f),
            resamplerQuality = runCatching { ResamplerQuality.valueOf(o.optString("rq", base.resamplerQuality.name)) }.getOrDefault(base.resamplerQuality),
            outputSampleRate = runCatching { OutputSampleRate.valueOf(o.optString("sr", base.outputSampleRate.name)) }.getOrDefault(base.outputSampleRate),
            aaudioBuffer = runCatching { AAudioBufferPreset.valueOf(o.optString("buf", base.aaudioBuffer.name)) }.getOrDefault(base.aaudioBuffer),
            spectrumDelayMs = o.optInt("sd", base.spectrumDelayMs).coerceIn(-300, 500),
            aaudioExclusive = o.optBoolean("excl", base.aaudioExclusive),
            driver = runCatching { AudioDriver.valueOf(o.optString("drv", base.driver.name)) }.getOrDefault(base.driver)
        )
    }.getOrNull()

}
