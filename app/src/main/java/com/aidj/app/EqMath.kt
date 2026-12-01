package com.aidj.app

import kotlin.math.*

object EqMath {
    const val GRAPHIC_PEAK_Q = 1.65

    private data class Coeffs(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double)

    private fun calcMatchedPeaking(fc: Double, gainDb: Double, q: Double, fs: Double): Coeffs? {
        val w0 = 2.0 * PI * fc.coerceIn(20.0, fs * 0.485) / fs
        val g = 10.0.pow(gainDb / 20.0)
        val qd = 1.0 / (2.0 * q * sqrt(g))
        val a2 = exp(-2.0 * qd * w0)
        val a1 = if (qd <= 1.0) -2.0 * exp(-qd * w0) * cos(w0 * sqrt(1.0 - qd * qd))
        else -2.0 * exp(-qd * w0) * cosh(w0 * sqrt(qd * qd - 1.0))

        val a0Sq = (1.0 + a1 + a2).let { it * it }
        val a1Sq = (1.0 - a1 + a2).let { it * it }
        val a2Term = -4.0 * a2
        val sHalf = sin(w0 * 0.5)
        val phi1 = sHalf * sHalf
        val phi0 = 1.0 - phi1
        val phi2 = 4.0 * phi0 * phi1
        if (phi2 < 1e-8) return null

        val omNyq = PI / w0
        val u = 1.0 - omNyq * omNyq
        val v = omNyq / q
        val nyqMagSq = (u * u + g * v * v) / (u * u + (v * v) / g)
        val b0Sq = a0Sq
        val b1Sq = a1Sq * nyqMagSq
        val numW0 = g * g * (a0Sq * phi0 + a1Sq * phi1 + a2Term * phi2)
        val b2Term = (numW0 - b0Sq * phi0 - b1Sq * phi1) / phi2

        val rtB0 = sqrt(b0Sq.coerceAtLeast(0.0))
        val rtB1 = sqrt(b1Sq.coerceAtLeast(0.0))
        val wSum = 0.5 * (rtB0 + rtB1)
        val disc = wSum * wSum + b2Term
        if (disc < 0.0) return null
        val sd = sqrt(disc)
        val b0 = 0.5 * (wSum + sd); val b2 = 0.5 * (wSum - sd); val b1 = 0.5 * (rtB0 - rtB1)
        if (!b0.isFinite() || !b1.isFinite() || !b2.isFinite() || !a1.isFinite() || !a2.isFinite()) return null
        return Coeffs(b0, b1, b2, a1, a2)
    }

    private fun calcMatchedHighShelf(fc: Double, gainDb: Double, q: Double, fs: Double): Coeffs? {
        val w0 = 2.0 * PI * fc.coerceIn(20.0, fs * 0.485) / fs
        val a = 10.0.pow(gainDb / 40.0)
        val wp = min(w0 * sqrt(a), PI * 0.96)
        val zeta = 1.0 / (2.0 * q.coerceIn(0.35, 4.0))
        val a2 = exp(-2.0 * zeta * wp)
        val a1 = if (zeta <= 1.0) -2.0 * exp(-zeta * wp) * cos(wp * sqrt(1.0 - zeta * zeta))
        else -2.0 * exp(-zeta * wp) * cosh(wp * sqrt(zeta * zeta - 1.0))

        val a0Sq = (1.0 + a1 + a2).let { it * it }
        val a1Sq = (1.0 - a1 + a2).let { it * it }
        val a2Term = -4.0 * a2
        val sHalf = sin(w0 * 0.5)
        val phi1 = sHalf * sHalf
        val phi0 = 1.0 - phi1
        val phi2 = 4.0 * phi0 * phi1
        if (phi2 < 1e-8) return null

        val om = PI / w0; val om2 = om * om; val qTerm = a * om2 / (q * q)
        val nyqMagSq = (a * a) * (((1.0 - a * om2).let { it * it } + qTerm) / ((a - om2).let { it * it } + qTerm).coerceAtLeast(1e-12))
        val b0Sq = a0Sq; val b1Sq = a1Sq * nyqMagSq
        val numW0 = (a * a) * (a0Sq * phi0 + a1Sq * phi1 + a2Term * phi2)
        val b2Term = (numW0 - b0Sq * phi0 - b1Sq * phi1) / phi2

        val rtB0 = sqrt(b0Sq.coerceAtLeast(0.0)); val rtB1 = sqrt(b1Sq.coerceAtLeast(0.0))
        val wSum = 0.5 * (rtB0 + rtB1)
        val disc = wSum * wSum + b2Term
        if (disc < 0.0) return null
        val sd = sqrt(disc)
        val b0 = 0.5 * (wSum + sd); val b2 = 0.5 * (wSum - sd); val b1 = 0.5 * (rtB0 - rtB1)
        if (!b0.isFinite() || !b1.isFinite() || !b2.isFinite() || !a1.isFinite() || !a2.isFinite()) return null
        return Coeffs(b0, b1, b2, a1, a2)
    }

    private fun calcBiquad(type: EqFilterType, freqHz: Double, gainDb: Double, q: Double, fs: Double, fm: EqFilterMode): Coeffs? {
        val fc = freqHz.coerceIn(20.0, fs * 0.485)
        val qSafe = q.coerceIn(0.1, 12.0)
        val w0 = 2.0 * PI * fc.coerceAtMost(fs * 0.45) / fs
        val cs = cos(w0); val sn = sin(w0)
        val useMatched = fm == EqFilterMode.MATCHED_VICANEK
        return when (type) {
            EqFilterType.PEAKING -> {
                if (abs(gainDb) < 0.04) return null
                (if (useMatched) calcMatchedPeaking(fc, gainDb, qSafe, fs) else null) ?: run {
                    val a = 10.0.pow(gainDb / 40.0); val alpha = sn / (2.0 * qSafe); val a0 = 1.0 + alpha / a
                    Coeffs((1.0 + alpha * a) / a0, (-2.0 * cs) / a0, (1.0 - alpha * a) / a0, (-2.0 * cs) / a0, (1.0 - alpha / a) / a0)
                }
            }
            EqFilterType.LOW_SHELF -> {
                if (abs(gainDb) < 0.04) return null
                val a = 10.0.pow(gainDb / 40.0); val alpha = sn / (2.0 * qSafe); val t = 2.0 * sqrt(a) * alpha
                val a0 = (a + 1.0) + (a - 1.0) * cs + t
                Coeffs((a * ((a + 1.0) - (a - 1.0) * cs + t)) / a0, (2.0 * a * ((a - 1.0) - (a + 1.0) * cs)) / a0, (a * ((a + 1.0) - (a - 1.0) * cs - t)) / a0, (-2.0 * ((a - 1.0) + (a + 1.0) * cs)) / a0, ((a + 1.0) + (a - 1.0) * cs - t) / a0)
            }
            EqFilterType.HIGH_SHELF -> {
                if (abs(gainDb) < 0.04) return null
                (if (useMatched) calcMatchedHighShelf(fc, gainDb, qSafe, fs) else null) ?: run {
                    val a = 10.0.pow(gainDb / 40.0); val alpha = sn / (2.0 * qSafe); val t = 2.0 * sqrt(a) * alpha
                    val a0 = (a + 1.0) - (a - 1.0) * cs + t
                    Coeffs((a * ((a + 1.0) + (a - 1.0) * cs + t)) / a0, (-2.0 * a * ((a - 1.0) + (a + 1.0) * cs)) / a0, (a * ((a + 1.0) + (a - 1.0) * cs - t)) / a0, (2.0 * ((a - 1.0) - (a + 1.0) * cs)) / a0, ((a + 1.0) - (a - 1.0) * cs - t) / a0)
                }
            }
            EqFilterType.LOW_PASS -> {
                val alpha = sn / (2.0 * qSafe); val a0 = 1.0 + alpha
                Coeffs(((1.0 - cs) / 2.0) / a0, (1.0 - cs) / a0, ((1.0 - cs) / 2.0) / a0, (-2.0 * cs) / a0, (1.0 - alpha) / a0)
            }
            EqFilterType.HIGH_PASS -> {
                val alpha = sn / (2.0 * qSafe); val a0 = 1.0 + alpha
                Coeffs(((1.0 + cs) / 2.0) / a0, (-(1.0 + cs)) / a0, ((1.0 + cs) / 2.0) / a0, (-2.0 * cs) / a0, (1.0 - alpha) / a0)
            }
            EqFilterType.BAND_PASS -> {
                val alpha = sn / (2.0 * qSafe); val a0 = 1.0 + alpha
                Coeffs(alpha / a0, 0.0, -alpha / a0, (-2.0 * cs) / a0, (1.0 - alpha) / a0)
            }
        }
    }

    private fun buildToneShelf(isBass: Boolean, gainDb: Double, freqHz: Double, slopeQ: Double, fs: Double, fm: EqFilterMode): Coeffs? {
        if (abs(gainDb) < 0.04) return null
        val fc = freqHz.coerceIn(25.0, fs * 0.47)
        val a = 10.0.pow(gainDb / 40.0)
        val s = slopeQ.coerceIn(0.4, 1.5)
        val qEff = 1.0 / sqrt(((a + 1.0 / a) * (1.0 / s - 1.0) + 2.0).coerceAtLeast(0.05))
        if (!isBass && fm == EqFilterMode.MATCHED_VICANEK) calcMatchedHighShelf(fc, gainDb, qEff, fs)?.let { return it }
        val w0 = 2.0 * PI * fc.coerceAtMost(fs * 0.44) / fs
        val cs = cos(w0); val sn = sin(w0)
        val alpha = (sn / 2.0) * sqrt(((a + 1.0 / a) * (1.0 / s - 1.0) + 2.0).coerceAtLeast(0.01))
        val t = 2.0 * sqrt(a) * alpha
        return if (isBass) {
            val a0 = (a + 1.0) + (a - 1.0) * cs + t
            Coeffs((a * ((a + 1.0) - (a - 1.0) * cs + t)) / a0, (2.0 * a * ((a - 1.0) - (a + 1.0) * cs)) / a0, (a * ((a + 1.0) - (a - 1.0) * cs - t)) / a0, (-2.0 * ((a - 1.0) + (a + 1.0) * cs)) / a0, ((a + 1.0) + (a - 1.0) * cs - t) / a0)
        } else {
            val a0 = (a + 1.0) - (a - 1.0) * cs + t
            Coeffs((a * ((a + 1.0) + (a - 1.0) * cs + t)) / a0, (-2.0 * a * ((a - 1.0) + (a + 1.0) * cs)) / a0, (a * ((a + 1.0) + (a - 1.0) * cs - t)) / a0, (2.0 * ((a - 1.0) - (a + 1.0) * cs)) / a0, ((a + 1.0) - (a - 1.0) * cs - t) / a0)
        }
    }

    private fun magDb(c: Coeffs, c1: Double, s1: Double, c2: Double, s2: Double): Double {
        val nRe = c.b0 + c.b1 * c1 + c.b2 * c2; val nIm = -c.b1 * s1 - c.b2 * s2
        val dRe = 1.0 + c.a1 * c1 + c.a2 * c2; val dIm = -c.a1 * s1 - c.a2 * s2
        return 10.0 * log10(((nRe * nRe + nIm * nIm) / (dRe * dRe + dIm * dIm).coerceAtLeast(1e-18)).coerceAtLeast(1e-12))
    }

    private fun collectFilters(cfg: EqConfig, fs: Double): List<Coeffs> {
        val fm = cfg.eqFilterMode
        val list = ArrayList<Coeffs>(16)
        if (cfg.eqEnabled) {
            if (cfg.mode == EqMode.GRAPHIC) {
                for (i in 0 until 10) calcBiquad(EqFilterType.PEAKING, EqStore.BAND_FREQS[i], cfg.bands.getOrElse(i) { 0f }.toDouble(), GRAPHIC_PEAK_Q, fs, fm)?.let { list.add(it) }
            } else {
                for (b in cfg.parametricBands.take(EqStore.MAX_PARAMETRIC_BANDS)) calcBiquad(b.type, b.freqHz.toDouble(), b.gainDb.toDouble(), b.q.toDouble(), fs, fm)?.let { list.add(it) }
            }
        }
        if (cfg.toneEnabled) {
            buildToneShelf(true, cfg.bassDb.toDouble(), cfg.bassFreqHz.toDouble(), cfg.bassQ.toDouble(), fs, fm)?.let { list.add(it) }
            buildToneShelf(false, cfg.trebleDb.toDouble(), cfg.trebleFreqHz.toDouble(), cfg.trebleQ.toDouble(), fs, fm)?.let { list.add(it) }
        }
        return list
    }

    fun computeBandCurve(band: EqBand, points: Int = 72, filterMode: EqFilterMode = EqFilterMode.CLASSIC_RBJ, sampleRate: Int = 48000): FloatArray {
        val fs = sampleRate.coerceAtLeast(8000).toDouble()
        val c = calcBiquad(band.type, band.freqHz.toDouble(), band.gainDb.toDouble(), band.q.toDouble(), fs, filterMode) ?: return FloatArray(points)
        return FloatArray(points) { p ->
            val freq = 20.0 * 1000.0.pow(p.toDouble() / (points - 1).coerceAtLeast(1))
            val w = 2.0 * PI * freq / fs
            magDb(c, cos(w), sin(w), cos(2.0 * w), sin(2.0 * w)).toFloat()
        }
    }

    fun computeResponseCurve(cfg: EqConfig, points: Int = 72, sampleRate: Int = 48000): FloatArray {
        val fs = sampleRate.coerceAtLeast(8000).toDouble()
        val list = collectFilters(cfg, fs)
        val preamp = if (cfg.eqEnabled || cfg.toneEnabled) cfg.preampDb.toDouble() else 0.0
        return FloatArray(points) { p ->
            val freq = 20.0 * 1000.0.pow(p.toDouble() / (points - 1).coerceAtLeast(1))
            val w = 2.0 * PI * freq / fs
            val c1 = cos(w); val s1 = sin(w); val c2 = cos(2.0 * w); val s2 = sin(2.0 * w)
            var db = preamp
            for (c in list) db += magDb(c, c1, s1, c2, s2)
            db.toFloat()
        }
    }

    fun computeAutoPreampCutDb(cfg: EqConfig, sampleRate: Int = 48000, dvcHeadroomDb: Float = 0f): Float {
        if (!cfg.eqEnabled && !cfg.toneEnabled) return 0f
        val mult = when (cfg.autoPreampMode) { AutoPreampMode.OFF -> 0.0; AutoPreampMode.HALF -> 0.5; AutoPreampMode.FULL -> 1.0 }
        if (mult <= 0.0) return 0f
        val fs = sampleRate.coerceAtLeast(8000).toDouble()
        val list = collectFilters(cfg, fs)
        var peak = 0.0
        if (list.isNotEmpty()) {
            val maxF = min(19500.0, fs * 0.46)
            val ratio = maxF / 24.0
            for (p in 0 until 96) {
                val freq = 24.0 * ratio.pow(p / 95.0)
                val w = 2.0 * PI * freq / fs
                val c1 = cos(w); val s1 = sin(w); val c2 = cos(2.0 * w); val s2 = sin(2.0 * w)
                var db = 0.0
                for (c in list) db += magDb(c, c1, s1, c2, s2)
                if (db > peak) peak = db
            }
        }
        val over = cfg.preampDb.toDouble() + peak + cfg.outputBoostDb.toDouble().coerceAtLeast(0.0) - dvcHeadroomDb.toDouble().coerceAtLeast(0.0)
        return if (over > 0.0) (over * mult).toFloat() else 0f
    }
}
