package com.aidj.app

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lightweight JVM tests added after the file-split refactor to lock down
 * behaviour of the extracted pieces that are pure and easy to exercise
 * without an Android context: the LRC lyrics parser and the new
 * side-effect-free audio-focus / sleep-timer controllers.
 */
class RefactorStabilityTest {

    @Test
    fun lrcParserProducesLineSyncedLyrics() {
        val lrc = """
            [00:12.00]First line here
            [00:15.50]Second line here
            [00:18.00]Third line
        """.trimIndent()

        val lyrics = LyricsParsers.parseLrc(lrc, "test")

        assertEquals(LyricSyncType.LINE, lyrics.syncType)
        // real (non-interlude) lines are sorted by start time, timestamps parsed correctly
        val lines = lyrics.lines.filter { !it.isInterlude }
        assertEquals(3, lines.size)
        assertEquals(12_000L, lines[0].startMs)
        assertEquals(15_500L, lines[1].startMs)
        assertEquals(18_000L, lines[2].startMs)
        assertEquals("First line here", lines[0].text)
        // the parser may inject "..." interludes for long gaps; they must be flagged
        assertTrue(lyrics.lines.any { it.isInterlude })
        assertTrue(lyrics.hasLyrics)
        assertTrue(lyrics.isSynced)
        assertFalse(lyrics.isRichSynced)
    }

    @Test
    fun lrcParserKeepsPlainTextAsUnsynced() {
        val plain = """
            just a line of words
            and another plain line
        """.trimIndent()

        val lyrics = LyricsParsers.parseLrc(plain, "test")

        assertEquals(LyricSyncType.UNSYNCED, lyrics.syncType)
        assertEquals(2, lyrics.lines.size)
        assertFalse(lyrics.isSynced)
    }

    @Test
    fun audioFocusControllerClassifiesCallModes() {
        assertTrue(DjAudioFocusController.isCallMode(AudioManager.MODE_RINGTONE))
        assertTrue(DjAudioFocusController.isCallMode(AudioManager.MODE_IN_CALL))
        assertTrue(DjAudioFocusController.isCallMode(AudioManager.MODE_IN_COMMUNICATION))
        assertFalse(DjAudioFocusController.isCallMode(AudioManager.MODE_NORMAL))
        // null audio manager is never "in a call"
        assertFalse(DjAudioFocusController.isCallActive(null))
    }

    @Test
    fun sleepTimerFinalTrackDetection() {
        // END_OF_TRACK fires on the current track regardless of what follows
        assertTrue(DjSleepTimerController.isFinalSleepTrack(SleepTimerMode.END_OF_TRACK, 99))
        // END_OF_QUEUE / END_OF_PLAYLIST fire only when nothing remains after current
        assertTrue(DjSleepTimerController.isFinalSleepTrack(SleepTimerMode.END_OF_QUEUE, 0))
        assertFalse(DjSleepTimerController.isFinalSleepTrack(SleepTimerMode.END_OF_QUEUE, 1))
        assertTrue(DjSleepTimerController.isFinalSleepTrack(SleepTimerMode.END_OF_PLAYLIST, 0))
        assertFalse(DjSleepTimerController.isFinalSleepTrack(SleepTimerMode.END_OF_PLAYLIST, 3))
        // countdown / at-time modes are never "final track"
        assertFalse(DjSleepTimerController.isFinalSleepTrack(SleepTimerMode.COUNTDOWN, 0))
        assertFalse(DjSleepTimerController.isFinalSleepTrack(SleepTimerMode.AT_TIME, 0))
    }
}
