package com.aidj.app

import android.content.Context
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun DjEngine.saveMixer() {
    val st = this._state.value
    this.appCtx?.getSharedPreferences("ai_dj_mixer", Context.MODE_PRIVATE)?.edit()
        ?.putFloat("cf", st.crossfadeSec)?.putInt("qf", st.quickFadeMs)?.putInt("ppf", st.playPauseFadeMs)
        ?.putBoolean("amix", st.autoMix)?.putBoolean("bs", st.bassSwap)?.putBoolean("vduck", st.vocalDuckMix)?.putBoolean("sdj", st.smartDj)?.putString("ord", st.orderMode.name)?.putString("disc_mode", st.discoveryMode.name)?.putString("mix_len", st.mixLengthMode.name)?.putString("mix_fx", st.mixFxProfile.name)?.putBoolean("tm", st.tempoMatch)
        ?.putBoolean("ln", st.lufsNorm)?.putFloat("lufs_t", st.lufsTarget)?.putBoolean("pr", st.prevRewinds)?.putBoolean("auto_ana", st.autoAnalyze)?.apply()
}

internal fun DjEngine.exportMixerJson(): org.json.JSONObject {
    val st = this._state.value
    return org.json.JSONObject()
        .put("cf", st.crossfadeSec.toDouble())
        .put("qf", st.quickFadeMs)
        .put("ppf", st.playPauseFadeMs)
        .put("amix", st.autoMix)
        .put("bs", st.bassSwap)
        .put("vduck", st.vocalDuckMix)
        .put("ord", st.orderMode.name)
        .put("disc_mode", st.discoveryMode.name)
        .put("mix_len", st.mixLengthMode.name)
        .put("mix_fx", st.mixFxProfile.name)
        .put("tm", st.tempoMatch)
        .put("ln", st.lufsNorm)
        .put("lufs_t", st.lufsTarget.toDouble())
        .put("pr", st.prevRewinds)
        .put("auto_ana", st.autoAnalyze)
}

internal fun DjEngine.importMixerJson(o: org.json.JSONObject) {
    val engine = this
    val cur = this._state.value
    val ord = runCatching { DjOrderMode.valueOf(o.optString("ord", cur.orderMode.name)) }.getOrDefault(cur.orderMode)
    val disc = runCatching { DjDiscoveryMode.valueOf(o.optString("disc_mode", cur.discoveryMode.name)) }.getOrDefault(cur.discoveryMode)
    val mLen = runCatching { MixLengthMode.valueOf(o.optString("mix_len", cur.mixLengthMode.name)) }.getOrDefault(cur.mixLengthMode)
    val mFx = runCatching { MixFxProfile.valueOf(o.optString("mix_fx", cur.mixFxProfile.name)) }.getOrDefault(cur.mixFxProfile)
    this._state.update {
        it.copy(
            crossfadeSec = o.optDouble("cf", cur.crossfadeSec.toDouble()).toFloat().coerceIn(4f, 14f),
            quickFadeMs = o.optInt("qf", cur.quickFadeMs).coerceIn(0, 500),
            playPauseFadeMs = o.optInt("ppf", cur.playPauseFadeMs).coerceIn(0, 800),
            autoMix = o.optBoolean("amix", cur.autoMix),
            bassSwap = o.optBoolean("bs", cur.bassSwap),
            vocalDuckMix = o.optBoolean("vduck", cur.vocalDuckMix),
            orderMode = ord,
            smartDj = ord == DjOrderMode.SMART_SHUFFLE,
            discoveryMode = disc,
            mixLengthMode = mLen,
            mixFxProfile = mFx,
            tempoMatch = o.optBoolean("tm", cur.tempoMatch),
            lufsNorm = o.optBoolean("ln", cur.lufsNorm),
            lufsTarget = o.optDouble("lufs_t", cur.lufsTarget.toDouble()).toFloat().coerceIn(-16f, -8f),
            prevRewinds = o.optBoolean("pr", cur.prevRewinds),
            autoAnalyze = o.optBoolean("auto_ana", cur.autoAnalyze)
        )
    }
    this.saveMixer()
    this.scope.launch { engine.queue.getOrNull(engine.queueIndex)?.let { engine.setActiveLufsGain(engine.lufsGain(it)) } }
}
