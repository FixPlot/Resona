#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>

namespace resona {

constexpr double kPi = 3.14159265358979323846;
constexpr double kDbToLn = 0.11512925464970229;
constexpr int32_t kMaxEqBands = 32;
constexpr int32_t kMaxFilters = 34; // 32 EQ + Bass shelf + Treble shelf

enum FilterType : int32_t {
    kFilterPeaking = 0,
    kFilterLowShelf = 1,
    kFilterHighShelf = 2,
    kFilterLowPass = 3,
    kFilterHighPass = 4,
    kFilterBandPass = 5
};

enum ChannelMask : int32_t {
    kChanStereo = 0,
    kChanLeft = 1,
    kChanRight = 2
};

enum FilterCurveMode : int32_t {
    kCurveClassicRbj = 0,
    kCurveMatchedVicanek = 1
};

enum AutoPreampMode : int32_t {
    kAutoPreampOff = 0,
    kAutoPreampHalf = 1,
    kAutoPreampFull = 2
};

struct BiquadCoeffs {
    double b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0;
};

struct BiquadBank {
    int32_t count = 0;
    BiquadCoeffs c[kMaxFilters];

    bool equals(const BiquadBank& o) const {
        if (count != o.count) return false;
        for (int32_t i = 0; i < count; ++i) {
            if (std::abs(c[i].b0 - o.c[i].b0) > 1e-11 ||
                std::abs(c[i].b1 - o.c[i].b1) > 1e-11 ||
                std::abs(c[i].b2 - o.c[i].b2) > 1e-11 ||
                std::abs(c[i].a1 - o.c[i].a1) > 1e-11 ||
                std::abs(c[i].a2 - o.c[i].a2) > 1e-11) {
                return false;
            }
        }
        return true;
    }
};

struct EqBandParam {
    float freqHz = 1000.0f;
    float gainDb = 0.0f;
    float q = 1.41f;
    int32_t type = kFilterPeaking;
    int32_t channel = kChanStereo;
};

struct MasterDspParams {
    bool eqEnabled = false;
    bool toneEnabled = false;
    bool limiterEnabled = true;
    bool compEnabled = false;
    bool ditherEnabled = true;
    int32_t filterMode = kCurveClassicRbj;
    int32_t autoPreampMode = kAutoPreampHalf;
    double limiterCeiling = 0.94406;
    double preampDb = 0.0;
    double bassDb = 0.0;
    double bassFreqHz = 95.0;
    double bassQ = 0.85;
    double trebleDb = 0.0;
    double trebleFreqHz = 8500.0;
    double trebleQ = 0.85;
    double stereoWidth = 1.0;
    double balance = 0.0;
    double outputBoostDb = 0.0;
    double compAttackMs = 25.0;
    double compReleaseMs = 60.0;
    double compRatio = 2.0;
    double compFreqHz = 24000.0;
    double compThreshDb = -15.0;
    double compMakeupDb = 0.0;
    int32_t bandCount = 0;
    EqBandParam bands[kMaxEqBands];
};

inline double flushDenormal(double v) {
    return (std::abs(v) < 1e-24) ? 0.0 : v;
}

inline bool calcMatchedPeaking(double fc, double gainDb, double q, double fs, BiquadCoeffs& out) {
    const double w0 = 2.0 * kPi * std::clamp(fc, 20.0, fs * 0.485) / fs;
    const double g = std::pow(10.0, gainDb / 20.0);
    const double rtG = std::sqrt(g);
    const double qd = 1.0 / (2.0 * q * rtG);
    const double a2 = std::exp(-2.0 * qd * w0);
    const double a1 = (qd <= 1.0)
        ? (-2.0 * std::exp(-qd * w0) * std::cos(w0 * std::sqrt(1.0 - qd * qd)))
        : (-2.0 * std::exp(-qd * w0) * std::cosh(w0 * std::sqrt(qd * qd - 1.0)));

    const double a0Sq = (1.0 + a1 + a2) * (1.0 + a1 + a2);
    const double a1Sq = (1.0 - a1 + a2) * (1.0 - a1 + a2);
    const double a2Term = -4.0 * a2;
    const double sHalf = std::sin(w0 * 0.5);
    const double phi1 = sHalf * sHalf;
    const double phi0 = 1.0 - phi1;
    const double phi2 = 4.0 * phi0 * phi1;
    if (phi2 < 1e-8) return false;

    const double omNyq = kPi / w0;
    const double u = 1.0 - omNyq * omNyq;
    const double v = omNyq / q;
    const double nyqMagSq = (u * u + g * v * v) / (u * u + (v * v) / g);
    const double b0Sq = a0Sq;
    const double b1Sq = a1Sq * nyqMagSq;
    const double numW0 = g * g * (a0Sq * phi0 + a1Sq * phi1 + a2Term * phi2);
    const double b2Term = (numW0 - b0Sq * phi0 - b1Sq * phi1) / phi2;

    const double rtB0 = std::sqrt(std::max(0.0, b0Sq));
    const double rtB1 = std::sqrt(std::max(0.0, b1Sq));
    const double wSum = 0.5 * (rtB0 + rtB1);
    const double disc = wSum * wSum + b2Term;
    if (disc < 0.0) return false;

    const double sd = std::sqrt(disc);
    const double b0 = 0.5 * (wSum + sd);
    const double b2 = 0.5 * (wSum - sd);
    const double b1 = 0.5 * (rtB0 - rtB1);
    if (!std::isfinite(b0) || !std::isfinite(b1) || !std::isfinite(b2) || !std::isfinite(a1) || !std::isfinite(a2)) {
        return false;
    }
    out = {b0, b1, b2, a1, a2};
    return true;
}

inline bool calcMatchedHighShelf(double fc, double gainDb, double q, double fs, BiquadCoeffs& out) {
    const double w0 = 2.0 * kPi * std::clamp(fc, 20.0, fs * 0.485) / fs;
    const double a = std::pow(10.0, gainDb / 40.0);
    const double wp = std::min(w0 * std::sqrt(a), kPi * 0.96);
    const double zeta = 1.0 / (2.0 * std::clamp(q, 0.35, 4.0));
    const double a2 = std::exp(-2.0 * zeta * wp);
    const double a1 = (zeta <= 1.0)
        ? (-2.0 * std::exp(-zeta * wp) * std::cos(wp * std::sqrt(1.0 - zeta * zeta)))
        : (-2.0 * std::exp(-zeta * wp) * std::cosh(wp * std::sqrt(zeta * zeta - 1.0)));

    const double a0Sq = (1.0 + a1 + a2) * (1.0 + a1 + a2);
    const double a1Sq = (1.0 - a1 + a2) * (1.0 - a1 + a2);
    const double a2Term = -4.0 * a2;
    const double sHalf = std::sin(w0 * 0.5);
    const double phi1 = sHalf * sHalf;
    const double phi0 = 1.0 - phi1;
    const double phi2 = 4.0 * phi0 * phi1;
    if (phi2 < 1e-8) return false;

    const double om = kPi / w0;
    const double om2 = om * om;
    const double qTerm = a * om2 / (q * q);
    const double nyqNum = (1.0 - a * om2) * (1.0 - a * om2) + qTerm;
    const double nyqDen = (a - om2) * (a - om2) + qTerm;
    const double nyqMagSq = (a * a) * (nyqNum / std::max(1e-12, nyqDen));

    const double b0Sq = a0Sq;
    const double b1Sq = a1Sq * nyqMagSq;
    const double numW0 = (a * a) * (a0Sq * phi0 + a1Sq * phi1 + a2Term * phi2);
    const double b2Term = (numW0 - b0Sq * phi0 - b1Sq * phi1) / phi2;

    const double rtB0 = std::sqrt(std::max(0.0, b0Sq));
    const double rtB1 = std::sqrt(std::max(0.0, b1Sq));
    const double wSum = 0.5 * (rtB0 + rtB1);
    const double disc = wSum * wSum + b2Term;
    if (disc < 0.0) return false;

    const double sd = std::sqrt(disc);
    const double b0 = 0.5 * (wSum + sd);
    const double b2 = 0.5 * (wSum - sd);
    const double b1 = 0.5 * (rtB0 - rtB1);
    if (!std::isfinite(b0) || !std::isfinite(b1) || !std::isfinite(b2) || !std::isfinite(a1) || !std::isfinite(a2)) {
        return false;
    }
    out = {b0, b1, b2, a1, a2};
    return true;
}

inline bool calcBiquad(int32_t type, double freqHz, double gainDb, double q, double fs, int32_t filterMode, BiquadCoeffs& out) {
    const double fc = std::clamp(freqHz, 20.0, fs * 0.485);
    const double qSafe = std::clamp(q, 0.1, 12.0);
    const double w0 = 2.0 * kPi * std::min(fc, fs * 0.45) / fs;
    const double cs = std::cos(w0);
    const double sn = std::sin(w0);
    const bool useMatched = (filterMode == kCurveMatchedVicanek);

    switch (type) {
        case kFilterPeaking: {
            if (std::abs(gainDb) < 0.04) return false;
            if (useMatched && calcMatchedPeaking(fc, gainDb, qSafe, fs, out)) return true;
            const double a = std::pow(10.0, gainDb / 40.0);
            const double alpha = sn / (2.0 * qSafe);
            const double a0 = 1.0 + alpha / a;
            out = {(1.0 + alpha * a) / a0, (-2.0 * cs) / a0, (1.0 - alpha * a) / a0, (-2.0 * cs) / a0, (1.0 - alpha / a) / a0};
            return true;
        }
        case kFilterLowShelf: {
            if (std::abs(gainDb) < 0.04) return false;
            const double a = std::pow(10.0, gainDb / 40.0);
            const double alpha = sn / (2.0 * qSafe);
            const double t = 2.0 * std::sqrt(a) * alpha;
            const double a0 = (a + 1.0) + (a - 1.0) * cs + t;
            out = {
                (a * ((a + 1.0) - (a - 1.0) * cs + t)) / a0,
                (2.0 * a * ((a - 1.0) - (a + 1.0) * cs)) / a0,
                (a * ((a + 1.0) - (a - 1.0) * cs - t)) / a0,
                (-2.0 * ((a - 1.0) + (a + 1.0) * cs)) / a0,
                ((a + 1.0) + (a - 1.0) * cs - t) / a0
            };
            return true;
        }
        case kFilterHighShelf: {
            if (std::abs(gainDb) < 0.04) return false;
            if (useMatched && calcMatchedHighShelf(fc, gainDb, qSafe, fs, out)) return true;
            const double a = std::pow(10.0, gainDb / 40.0);
            const double alpha = sn / (2.0 * qSafe);
            const double t = 2.0 * std::sqrt(a) * alpha;
            const double a0 = (a + 1.0) - (a - 1.0) * cs + t;
            out = {
                (a * ((a + 1.0) + (a - 1.0) * cs + t)) / a0,
                (-2.0 * a * ((a - 1.0) + (a + 1.0) * cs)) / a0,
                (a * ((a + 1.0) + (a - 1.0) * cs - t)) / a0,
                (2.0 * ((a - 1.0) - (a + 1.0) * cs)) / a0,
                ((a + 1.0) - (a - 1.0) * cs - t) / a0
            };
            return true;
        }
        case kFilterLowPass: {
            const double alpha = sn / (2.0 * qSafe);
            const double a0 = 1.0 + alpha;
            out = {((1.0 - cs) * 0.5) / a0, (1.0 - cs) / a0, ((1.0 - cs) * 0.5) / a0, (-2.0 * cs) / a0, (1.0 - alpha) / a0};
            return true;
        }
        case kFilterHighPass: {
            const double alpha = sn / (2.0 * qSafe);
            const double a0 = 1.0 + alpha;
            out = {((1.0 + cs) * 0.5) / a0, (-(1.0 + cs)) / a0, ((1.0 + cs) * 0.5) / a0, (-2.0 * cs) / a0, (1.0 - alpha) / a0};
            return true;
        }
        case kFilterBandPass: {
            const double alpha = sn / (2.0 * qSafe);
            const double a0 = 1.0 + alpha;
            out = {alpha / a0, 0.0, -alpha / a0, (-2.0 * cs) / a0, (1.0 - alpha) / a0};
            return true;
        }
        default:
            return false;
    }
}

inline bool calcToneShelf(bool isBass, double gainDb, double freqHz, double slopeQ, double fs, int32_t filterMode, BiquadCoeffs& out) {
    if (std::abs(gainDb) < 0.04) return false;
    const double fc = std::clamp(freqHz, 25.0, fs * 0.47);
    const double a = std::pow(10.0, gainDb / 40.0);
    const double s = std::clamp(slopeQ, 0.4, 1.5);
    const double qEff = 1.0 / std::sqrt(std::max(0.05, (a + 1.0 / a) * (1.0 / s - 1.0) + 2.0));
    if (!isBass && filterMode == kCurveMatchedVicanek && calcMatchedHighShelf(fc, gainDb, qEff, fs, out)) {
        return true;
    }
    const double w0 = 2.0 * kPi * std::min(fc, fs * 0.44) / fs;
    const double cs = std::cos(w0);
    const double sn = std::sin(w0);
    const double alpha = (sn * 0.5) * std::sqrt(std::max(0.01, (a + 1.0 / a) * (1.0 / s - 1.0) + 2.0));
    const double t = 2.0 * std::sqrt(a) * alpha;
    if (isBass) {
        const double a0 = (a + 1.0) + (a - 1.0) * cs + t;
        out = {
            (a * ((a + 1.0) - (a - 1.0) * cs + t)) / a0,
            (2.0 * a * ((a - 1.0) - (a + 1.0) * cs)) / a0,
            (a * ((a + 1.0) - (a - 1.0) * cs - t)) / a0,
            (-2.0 * ((a - 1.0) + (a + 1.0) * cs)) / a0,
            ((a + 1.0) + (a - 1.0) * cs - t) / a0
        };
    } else {
        const double a0 = (a + 1.0) - (a - 1.0) * cs + t;
        out = {
            (a * ((a + 1.0) + (a - 1.0) * cs + t)) / a0,
            (-2.0 * a * ((a - 1.0) + (a + 1.0) * cs)) / a0,
            (a * ((a + 1.0) + (a - 1.0) * cs - t)) / a0,
            (2.0 * ((a - 1.0) - (a + 1.0) * cs)) / a0,
            ((a + 1.0) - (a - 1.0) * cs - t) / a0
        };
    }
    return true;
}

inline void buildStereoBanks(const MasterDspParams& p, double fs, BiquadBank& bankL, BiquadBank& bankR) {
    bankL.count = 0;
    bankR.count = 0;
    if (p.eqEnabled) {
        const int32_t n = std::clamp(p.bandCount, 0, kMaxEqBands);
        for (int32_t i = 0; i < n; ++i) {
            BiquadCoeffs c;
            if (!calcBiquad(p.bands[i].type, p.bands[i].freqHz, p.bands[i].gainDb, p.bands[i].q, fs, p.filterMode, c)) {
                continue;
            }
            if ((p.bands[i].channel == kChanStereo || p.bands[i].channel == kChanLeft) && bankL.count < kMaxFilters) {
                bankL.c[bankL.count++] = c;
            }
            if ((p.bands[i].channel == kChanStereo || p.bands[i].channel == kChanRight) && bankR.count < kMaxFilters) {
                bankR.c[bankR.count++] = c;
            }
        }
    }
    if (p.toneEnabled) {
        BiquadCoeffs bs, ts;
        if (calcToneShelf(true, p.bassDb, p.bassFreqHz, p.bassQ, fs, p.filterMode, bs)) {
            if (bankL.count < kMaxFilters) bankL.c[bankL.count++] = bs;
            if (bankR.count < kMaxFilters) bankR.c[bankR.count++] = bs;
        }
        if (calcToneShelf(false, p.trebleDb, p.trebleFreqHz, p.trebleQ, fs, p.filterMode, ts)) {
            if (bankL.count < kMaxFilters) bankL.c[bankL.count++] = ts;
            if (bankR.count < kMaxFilters) bankR.c[bankR.count++] = ts;
        }
    }
}

inline double biquadMagDb(const BiquadCoeffs& c, double c1, double s1, double c2, double s2) {
    const double nRe = c.b0 + c.b1 * c1 + c.b2 * c2;
    const double nIm = -c.b1 * s1 - c.b2 * s2;
    const double dRe = 1.0 + c.a1 * c1 + c.a2 * c2;
    const double dIm = -c.a1 * s1 - c.a2 * s2;
    const double magSq = (nRe * nRe + nIm * nIm) / std::max(1e-18, dRe * dRe + dIm * dIm);
    return 10.0 * std::log10(std::max(1e-12, magSq));
}

inline double computePeakBoostDb(const BiquadBank& bankL, const BiquadBank& bankR, double fs) {
    if (bankL.count == 0 && bankR.count == 0) return 0.0;
    const double maxF = std::min(19500.0, fs * 0.46);
    const double ratio = maxF / 24.0;
    double peak = 0.0;
    for (int p = 0; p < 96; ++p) {
        const double freq = 24.0 * std::pow(ratio, static_cast<double>(p) / 95.0);
        const double w = 2.0 * kPi * freq / fs;
        const double c1 = std::cos(w), s1 = std::sin(w);
        const double c2 = std::cos(2.0 * w), s2 = std::sin(2.0 * w);
        double dbL = 0.0, dbR = 0.0;
        for (int32_t k = 0; k < bankL.count; ++k) dbL += biquadMagDb(bankL.c[k], c1, s1, c2, s2);
        for (int32_t k = 0; k < bankR.count; ++k) dbR += biquadMagDb(bankR.c[k], c1, s1, c2, s2);
        peak = std::max(peak, std::max(dbL, dbR));
    }
    return peak;
}

} // namespace resona
