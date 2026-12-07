package com.aidj.app

/**
 * Pure, stateless helpers for sleep-timer classification.
 *
 * The countdown / at-time / end-of-* state machine, the 10-second fade-out
 * and the per-tick countdown updates stay inside [DjEngine] because they are
 * driven by the playback ticker and shared with the deck-volume logic. Only
 * the side-effect-free predicates live here.
 */
internal object DjSleepTimerController {

    /**
     * True when the current track is the final one before the sleep timer fires.
     *
     * @param sleepTracksAfterCurrent how many tracks remain after the current one
     *        (only meaningful for END_OF_PLAYLIST / END_OF_QUEUE modes).
     */
    fun isFinalSleepTrack(mode: SleepTimerMode, sleepTracksAfterCurrent: Int): Boolean =
        mode == SleepTimerMode.END_OF_TRACK ||
            ((mode == SleepTimerMode.END_OF_PLAYLIST || mode == SleepTimerMode.END_OF_QUEUE) && sleepTracksAfterCurrent <= 0)
}
