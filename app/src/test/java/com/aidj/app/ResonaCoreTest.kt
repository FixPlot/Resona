package com.aidj.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class ResonaCoreTest {

    @Test
    fun flatEqProducesZeroResponse() {
        val cfg = EqConfig(eqEnabled = true, toneEnabled = false, mode = EqMode.GRAPHIC)
        val curve = EqMath.computeResponseCurve(cfg, points = 48, sampleRate = 48000)
        assertEquals(48, curve.size)
        for (db in curve) assertTrue("Expected ~0 dB, got $db", abs(db) < 0.05f)
    }

    @Test
    fun parametricPeakingMatchesTargetGainRbjAndVicanek() {
        val band = EqBand(id = 1L, freqHz = 1000f, gainDb = 6f, q = 1.41f, type = EqFilterType.PEAKING)
        for (mode in listOf(EqFilterMode.CLASSIC_RBJ, EqFilterMode.MATCHED_VICANEK)) {
            val curve = EqMath.computeBandCurve(band, points = 72, filterMode = mode, sampleRate = 48000)
            val peak = curve.maxOrNull() ?: 0f
            assertTrue("Mode $mode peak $peak not near +6 dB", peak in 5.5f..6.4f)
        }
    }

    @Test
    fun autoPreampRespectsModesAndDvcHeadroom() {
        val band = EqBand(id = 1L, freqHz = 100f, gainDb = 8f, q = 1.0f, type = EqFilterType.PEAKING)
        val base = EqConfig(
            eqEnabled = true,
            mode = EqMode.PARAMETRIC,
            parametricBands = listOf(band),
            autoPreampMode = AutoPreampMode.FULL
        )
        val fullNoDvc = EqMath.computeAutoPreampCutDb(base, 48000, dvcHeadroomDb = 0f)
        val halfNoDvc = EqMath.computeAutoPreampCutDb(base.copy(autoPreampMode = AutoPreampMode.HALF), 48000, dvcHeadroomDb = 0f)
        val offNoDvc = EqMath.computeAutoPreampCutDb(base.copy(autoPreampMode = AutoPreampMode.OFF), 48000, dvcHeadroomDb = 0f)
        val fullWithDvc = EqMath.computeAutoPreampCutDb(base, 48000, dvcHeadroomDb = 6f)

        assertTrue("Full cut should be ~8 dB, got $fullNoDvc", fullNoDvc in 7.5f..8.5f)
        assertEquals(fullNoDvc * 0.5f, halfNoDvc, 0.1f)
        assertEquals(0f, offNoDvc, 0.001f)
        assertTrue("DVC headroom should reduce cut, got $fullWithDvc", fullWithDvc in 1.5f..2.5f)
    }

    @Test
    fun lyricsCodecShiftAndExportWork() {
        val draft = EditDraft(
            lines = listOf(
                EditLine(
                    id = 1L,
                    text = "Hello world",
                    startMs = 1000L,
                    endMs = 2500L,
                    syllables = listOf(
                        EditSyl("Hel", 1000L, 1400L, spaceAfter = false),
                        EditSyl("lo", 1400L, 1800L, spaceAfter = true),
                        EditSyl("world", 1800L, 2500L, spaceAfter = false)
                    )
                )
            ),
            songwriters = "Resona"
        )
        val shifted = LyricsEditorCodec.shiftAll(draft, 500L)
        assertEquals(1500L, shifted.lines[0].startMs)
        assertEquals(1500L, shifted.lines[0].syllables[0].startMs)

        val ttml = LyricsEditorCodec.toTtml(shifted, 10_000L)
        assertTrue(ttml.contains("itunes:timing=\"Syllable\""))
        assertTrue(ttml.contains("<songwriter>Resona</songwriter>"))

        val lrc = LyricsEditorCodec.toLrc(shifted)
        assertTrue(lrc.contains("[00:01.50]"))
        assertTrue(lrc.contains("<00:01.50>Hel"))
    }
}
