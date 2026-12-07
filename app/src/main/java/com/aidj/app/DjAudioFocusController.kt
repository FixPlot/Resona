package com.aidj.app

import android.media.AudioManager

/**
 * Pure, stateless helpers for audio-focus / call-mode classification.
 *
 * The stateful audio-focus machinery (AudioFocusRequest, focus listener,
 * focus ducking, deferred resume) stays inside [DjEngine] because it is
 * tightly coupled to the A/B deck state and the playback ticker. Only the
 * side-effect-free predicates live here so they can be reused and tested
 * without touching the engine's @Volatile state.
 */
internal object DjAudioFocusController {

    /** True when the given [AudioManager] mode represents an active phone/voip call. */
    fun isCallMode(mode: Int): Boolean =
        mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            (android.os.Build.VERSION.SDK_INT >= 33 && mode == AudioManager.MODE_CALL_SCREENING)

    /** True when the supplied (or default) audio manager is currently in call mode. */
    fun isCallActive(am: AudioManager?): Boolean = am != null && isCallMode(am.mode)
}
