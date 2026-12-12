#pragma once

#include "dsp_types.h"
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>

namespace resona {

struct DspSnapshot {
    MasterDspParams params;
    BiquadBank bankL;
    BiquadBank bankR;
    double peakBoostDb = 0.0;
    bool anyDspActive = false;

    void buildFrom(const MasterDspParams& p, double fs) {
        params = p;
        buildStereoBanks(p, fs, bankL, bankR);
        const bool eqOrTone = p.eqEnabled || p.toneEnabled;
        peakBoostDb = eqOrTone ? computePeakBoostDb(bankL, bankR, fs) : 0.0;
        anyDspActive = (bankL.count > 0 || bankR.count > 0) ||
            (eqOrTone && (std::abs(p.preampDb) > 0.04 || std::abs(p.stereoWidth - 1.0) > 0.005)) ||
            p.compEnabled || std::abs(p.balance) > 0.01 || std::abs(p.outputBoostDb) > 0.04;
    }
};

struct DspTelemetry {
    std::atomic<float> compGrDb{0.0f};
    std::atomic<float> limGrDb{0.0f};
    std::atomic<float> autoPreampCutDb{0.0f};
    std::atomic<float> clipPeakDb{0.0f};
};

class MasterDsp {
public:
    void prepare(int32_t sampleRate) {
        fs_ = static_cast<double>(std::max(8000, sampleRate));
        dcR_ = std::exp(-2.0 * kPi * 5.0 / fs_);
        paramSmooth_ = 1.0 - std::exp(-1.0 / (0.012 * fs_));
        compRmsAlpha_ = 1.0 - std::exp(-1.0 / (0.010 * fs_));
        swAlpha_ = 1.0 - std::exp(-2.0 * kPi * 150.0 / fs_);
        eqXfadeTotal_ = std::max(64, static_cast<int32_t>(std::lround(0.010 * fs_)));
        limWetStep_ = 1.0 / std::max(48.0, 0.005 * fs_);
        compWetStep_ = 1.0 / std::max(64.0, 0.010 * fs_);

        limM_ = std::clamp(static_cast<int32_t>(std::lround(0.00125 * fs_)), 16, kMaxLimM);
        limInvM_ = 1.0 / static_cast<double>(limM_);
        limWinLen_ = 2 * limM_;
        limDelayLen_ = 2 * limM_ - 2;

        int32_t cap = 64;
        while (cap <= limWinLen_ + 16 && cap < kMaxMqCap) cap <<= 1;
        mqMask_ = cap - 1;
        std::fill_n(mqIdx_, cap, uint64_t{0});
        std::fill_n(mqVal_, cap, 1.0);

        limRelFast_ = 1.0 - std::exp(-1.0 / (0.028 * fs_));
        limRelSlow_ = 1.0 - std::exp(-1.0 / (0.115 * fs_));
        limSusAlpha_ = 1.0 - std::exp(-1.0 / (0.065 * fs_));
        clipHoldMax_ = static_cast<int32_t>(std::lround(0.85 * fs_));

        resetStates(); updatePublishedLimLatency();
    }

    double limiterLatencyMs() const {
        return static_cast<double>(publishedLimLatencyMs_.load(std::memory_order_relaxed));
    }

    double currentDvcScale() const { return curDvcScale_; }

    void clearFilterStates() {
        for (int s = 0; s < 2; ++s) {
            std::memset(eqSlots_[s].z1L, 0, sizeof(eqSlots_[s].z1L));
            std::memset(eqSlots_[s].z2L, 0, sizeof(eqSlots_[s].z2L));
            std::memset(eqSlots_[s].z1R, 0, sizeof(eqSlots_[s].z1R));
            std::memset(eqSlots_[s].z2R, 0, sizeof(eqSlots_[s].z2R));
        }
        dcXL_ = dcYL_ = dcXR_ = dcYR_ = 0.0;
        compRmsSq_ = 0.0; compEnvDb_ = 0.0; compScL_ = 0.0; compScR_ = 0.0;
        swSideLp_ = 0.0;
        resetLimiter();
    }

    void resetStates() {
        clearFilterStates();
        eqXfadeRem_ = 0;
        pendingEqValid_ = false;
        bypassed_ = true;
        clipPeakDb_ = 0.0;
        clipHoldLeft_ = 0;
    }

    void applySnapshot(const DspSnapshot& snap) {
        cfg_ = snap.params;
        peakBoostDb_ = snap.peakBoostDb;
        anyDspActive_ = snap.anyDspActive;

        const double bal = std::clamp(cfg_.balance, -1.0, 1.0);
        tgtBalL_ = (bal > 0.0) ? (1.0 - bal) : 1.0;
        tgtBalR_ = (bal < 0.0) ? (1.0 + bal) : 1.0;
        const bool eqOrTone = cfg_.eqEnabled || cfg_.toneEnabled;
        tgtStereoWidth_ = eqOrTone ? std::clamp(cfg_.stereoWidth, 0.0, 1.5) : 1.0;
        tgtOutBoost_ = std::pow(10.0, std::clamp(cfg_.outputBoostDb, -6.0, 6.0) / 20.0);

        compAtt_ = 1.0 - std::exp(-1.0 / (std::clamp(cfg_.compAttackMs, 0.5, 200.0) / 1000.0 * fs_));
        compRel_ = 1.0 - std::exp(-1.0 / (std::clamp(cfg_.compReleaseMs, 5.0, 1000.0) / 1000.0 * fs_));
        compSlope_ = (1.0 / std::clamp(cfg_.compRatio, 1.0, 20.0)) - 1.0;
        compThresh_ = std::clamp(cfg_.compThreshDb, -40.0, 0.0);
        compMakeup_ = std::clamp(cfg_.compMakeupDb, 0.0, 24.0);
        compScAlpha_ = (cfg_.compFreqHz >= fs_ * 0.42)
            ? 1.0
            : (1.0 - std::exp(-2.0 * kPi * std::max(20.0, cfg_.compFreqHz) / fs_));

        if (!initialized_) {
            initialized_ = true;
            eqSlots_[0].bankL = snap.bankL;
            eqSlots_[0].bankR = snap.bankR;
            activeSlot_ = 0;
            eqXfadeRem_ = 0;
            pendingEqValid_ = false;
            curBalL_ = tgtBalL_; curBalR_ = tgtBalR_;
            curStereoWidth_ = tgtStereoWidth_;
            curOutBoost_ = tgtOutBoost_;
            limWet_ = (cfg_.limiterEnabled && anyDspActive_) ? 1.0 : 0.0;
            compWet_ = cfg_.compEnabled ? 1.0 : 0.0;
            lastHeadroomDb_ = 0.0;
            preampDirty_ = false;
            recalcPreamp(0.0);
            curPreampGain_ = tgtPreampGain_;
            updatePublishedLimLatency();
        } else {
            pendingBankL_ = snap.bankL;
            pendingBankR_ = snap.bankR;
            pendingEqValid_ = true;
            preampDirty_ = true;
        }
    }
    void processBlock(
        double* bufL, double* bufR, int32_t nFrames, int32_t activeDecks,
        double inputHeadroomDb, double dvcHeadroomDb, float* specMonoOut, DspTelemetry& tel,
        bool inputBoosted = false
    ) {
        const double safeDvcDb = std::clamp(dvcHeadroomDb, 0.0, 18.0);
        if (std::abs(safeDvcDb - lastDvcDb_) > 1e-4) {
            lastDvcDb_ = safeDvcDb;
            cachedDvcScale_ = (safeDvcDb > 0.01) ? std::exp(safeDvcDb * kDbToLn) : 1.0;
        }
        const double tgtDvcScale = cachedDvcScale_;
        const double totalHeadroomDb = std::max(0.0, inputHeadroomDb) + safeDvcDb;
        if (preampDirty_ || std::abs(totalHeadroomDb - lastHeadroomDb_) > 1e-4) {
            lastHeadroomDb_ = totalHeadroomDb;
            preampDirty_ = false;
            recalcPreamp(totalHeadroomDb);
        }
        tel.autoPreampCutDb.store(static_cast<float>(lastAutoCutDb_), std::memory_order_relaxed);

        if (pendingEqValid_ && eqXfadeRem_ == 0) {
            if (!eqSlots_[activeSlot_].bankL.equals(pendingBankL_) ||
                !eqSlots_[activeSlot_].bankR.equals(pendingBankR_)) {
                const int32_t nextSlot = 1 - activeSlot_;
                eqSlots_[nextSlot].bankL = pendingBankL_;
                eqSlots_[nextSlot].bankR = pendingBankR_;
                std::memset(eqSlots_[nextSlot].z1L, 0, sizeof(eqSlots_[nextSlot].z1L));
                std::memset(eqSlots_[nextSlot].z2L, 0, sizeof(eqSlots_[nextSlot].z2L));
                std::memset(eqSlots_[nextSlot].z1R, 0, sizeof(eqSlots_[nextSlot].z1R));
                std::memset(eqSlots_[nextSlot].z2R, 0, sizeof(eqSlots_[nextSlot].z2R));
                prevSlot_ = activeSlot_;
                activeSlot_ = nextSlot;
                eqXfadeRem_ = eqXfadeTotal_;
            }
            pendingEqValid_ = false;
        }

        const bool wantLim = cfg_.limiterEnabled && (anyDspActive_ || activeDecks > 1 || inputBoosted);
        const bool needProcess = anyDspActive_ || activeDecks > 1 || inputBoosted || limPriming_ || eqXfadeRem_ > 0 ||
            limWet_ > 1e-4 || compWet_ > 1e-4 ||
            std::abs(curPreampGain_ - 1.0) > 1e-3 || std::abs(curOutBoost_ - 1.0) > 1e-3;

        if (!needProcess) {
            if (!bypassed_) {
                clearFilterStates();
                bypassed_ = true;
            }
            curDvcScale_ = tgtDvcScale;
            updatePublishedLimLatency();
            decayClip(nFrames);
            tel.compGrDb.store(0.0f, std::memory_order_relaxed);
            tel.limGrDb.store(0.0f, std::memory_order_relaxed);
            tel.clipPeakDb.store(static_cast<float>(clipPeakDb_), std::memory_order_relaxed);
            if (specMonoOut) {
                for (int32_t f = 0; f < nFrames; ++f) {
                    specMonoOut[f] = static_cast<float>((bufL[f] + bufR[f]) * 0.5);
                }
            }
            return;
        }
        bypassed_ = false;

        const double ceil = std::clamp(cfg_.limiterCeiling, 0.5, 0.995);
        const double invXfade = 1.0 / static_cast<double>(eqXfadeTotal_);
        constexpr double compKneeDb = 4.0;
        double minLimGain = 1.0;

        for (int32_t f = 0; f < nFrames; ++f) {
            curPreampGain_ += paramSmooth_ * (tgtPreampGain_ - curPreampGain_);
            curOutBoost_ += paramSmooth_ * (tgtOutBoost_ - curOutBoost_);
            curStereoWidth_ += paramSmooth_ * (tgtStereoWidth_ - curStereoWidth_);
            curBalL_ += paramSmooth_ * (tgtBalL_ - curBalL_);
            curBalR_ += paramSmooth_ * (tgtBalR_ - curBalR_);
            curDvcScale_ += paramSmooth_ * (tgtDvcScale - curDvcScale_);

            const double rawL = bufL[f], rawR = bufR[f];
            const double dcL = rawL - dcXL_ + dcR_ * dcYL_; dcXL_ = rawL; dcYL_ = dcL;
            const double dcR = rawR - dcXR_ + dcR_ * dcYR_; dcXR_ = rawR; dcYR_ = dcR;

            double l = dcL * curPreampGain_;
            double r = dcR * curPreampGain_;

            if (eqXfadeRem_ > 0) {
                double nL = l, nR = r, oL = l, oR = r;
                runBank(eqSlots_[activeSlot_], nL, nR);
                runBank(eqSlots_[prevSlot_], oL, oR);
                const double t = 1.0 - static_cast<double>(eqXfadeRem_) * invXfade;
                l = oL + (nL - oL) * t;
                r = oR + (nR - oR) * t;
                --eqXfadeRem_;
            } else {
                runBank(eqSlots_[activeSlot_], l, r);
            }

            if (cfg_.compEnabled) {
                if (compWet_ < 1.0) compWet_ = std::min(1.0, compWet_ + compWetStep_);
            } else if (compWet_ > 0.0) {
                compWet_ = std::max(0.0, compWet_ - compWetStep_);
            }
            if (compWet_ > 0.0) {
                double dl, dr;
                if (compScAlpha_ < 0.999) {
                    compScL_ += compScAlpha_ * (l - compScL_);
                    compScR_ += compScAlpha_ * (r - compScR_);
                    dl = compScL_; dr = compScR_;
                } else { dl = l; dr = r; }
                compRmsSq_ += compRmsAlpha_ * (std::max(dl * dl, dr * dr) - compRmsSq_);
                const double over = 10.0 * std::log10(std::max(1e-12, compRmsSq_)) - compThresh_;
                double tgtGr = 0.0;
                if (over >= compKneeDb * 0.5) tgtGr = over * compSlope_;
                else if (over > -compKneeDb * 0.5) {
                    const double x = over + compKneeDb * 0.5;
                    tgtGr = compSlope_ * (x * x) / (2.0 * compKneeDb);
                }
                compEnvDb_ += ((tgtGr < compEnvDb_) ? compAtt_ : compRel_) * (tgtGr - compEnvDb_);
                const double cg = std::exp((compEnvDb_ + compMakeup_) * kDbToLn);
                const double effG = 1.0 + (cg - 1.0) * compWet_;
                l *= effG; r *= effG;
            } else { compEnvDb_ = 0.0; compRmsSq_ = 0.0; }

            if (std::abs(curStereoWidth_ - 1.0) > 0.003) {
                const double mid = 0.5 * (l + r), side = 0.5 * (l - r);
                swSideLp_ += swAlpha_ * (side - swSideLp_);
                const double sideOut = (curStereoWidth_ > 1.0)
                    ? (swSideLp_ + (side - swSideLp_) * curStereoWidth_)
                    : (side * curStereoWidth_);
                l = mid + sideOut; r = mid - sideOut;
            }
            l *= (curBalL_ * curOutBoost_);
            r *= (curBalR_ * curOutBoost_);

            if (wantLim) {
                if (limWet_ == 0.0 && !limPriming_) {
                    resetLimiter();
                    limPriming_ = true;
                }
            } else {
                limPriming_ = false;
                if (limWet_ > 0.0) limWet_ = std::max(0.0, limWet_ - limWetStep_);
            }

            if (limPriming_ || limWet_ > 0.0) {
                double limL, limR;
                const double gLim = processLimiterSample(l, r, ceil * curDvcScale_, limL, limR);
                if (limPriming_) {
                    if (limCounter_ >= static_cast<uint64_t>(limDelayLen_ + 2)) {
                        limPriming_ = false;
                        limWet_ = std::min(1.0, limWet_ + limWetStep_);
                    }
                } else if (wantLim && limWet_ < 1.0) {
                    limWet_ = std::min(1.0, limWet_ + limWetStep_);
                }
                if (limWet_ > 0.0) {
                    if (gLim < minLimGain) minLimGain = gLim;
                    if (limWet_ >= 0.9999) { l = limL; r = limR; }
                    else { l = l + (limL - l) * limWet_; r = r + (limR - r) * limWet_; }
                }
                if (clipHoldLeft_ > 0) --clipHoldLeft_;
                else clipPeakDb_ *= 0.999;
            } else {
                const double clipRef = std::max(1.0, curDvcScale_);
                const double pk = std::max(std::abs(l), std::abs(r));
                if (pk > clipRef * 1.0005) {
                    const double overDb = 20.0 * std::log10(pk / clipRef);
                    if (overDb > clipPeakDb_) clipPeakDb_ = overDb;
                    clipHoldLeft_ = clipHoldMax_;
                } else if (clipHoldLeft_ > 0) {
                    --clipHoldLeft_;
                } else {
                    clipPeakDb_ *= 0.9995;
                    if (clipPeakDb_ < 0.05) clipPeakDb_ = 0.0;
                }
            }

            bufL[f] = l; bufR[f] = r;
            if (specMonoOut) specMonoOut[f] = static_cast<float>(std::clamp((l + r) * 0.5, -8.0, 8.0));
        }

        sanitizeDenormals();
        updatePublishedLimLatency();
        tel.compGrDb.store(
            (cfg_.compEnabled && compWet_ > 0.1) ? static_cast<float>(std::max(0.0, -compEnvDb_)) : 0.0f,
            std::memory_order_relaxed
        );
        tel.limGrDb.store(
            (wantLim && minLimGain < 0.999) ? static_cast<float>(-20.0 * std::log10(std::max(0.05, minLimGain))) : 0.0f,
            std::memory_order_relaxed
        );
        tel.clipPeakDb.store(static_cast<float>(clipPeakDb_), std::memory_order_relaxed);
    }
private:
    struct EqSlot {
        BiquadBank bankL;
        BiquadBank bankR;
        double z1L[kMaxFilters] = {}, z2L[kMaxFilters] = {};
        double z1R[kMaxFilters] = {}, z2R[kMaxFilters] = {};
    };

    inline void runBank(EqSlot& slot, double& l, double& r) {
        const int32_t lc = slot.bankL.count;
        for (int32_t k = 0; k < lc; ++k) {
            const BiquadCoeffs& c = slot.bankL.c[k];
            const double yl = c.b0 * l + slot.z1L[k];
            slot.z1L[k] = c.b1 * l - c.a1 * yl + slot.z2L[k];
            slot.z2L[k] = c.b2 * l - c.a2 * yl;
            l = yl;
        }
        const int32_t rc = slot.bankR.count;
        for (int32_t k = 0; k < rc; ++k) {
            const BiquadCoeffs& c = slot.bankR.c[k];
            const double yr = c.b0 * r + slot.z1R[k];
            slot.z1R[k] = c.b1 * r - c.a1 * yr + slot.z2R[k];
            slot.z2R[k] = c.b2 * r - c.a2 * yr;
            r = yr;
        }
    }

    inline double processLimiterSample(double x0L, double x0R, double ceil, double& outL, double& outR) {
        const double l25 = -0.0703125 * tpL3_ + 0.8671875 * tpL2_ + 0.2265625 * tpL1_ - 0.0234375 * x0L;
        const double l50 = -0.0625    * tpL3_ + 0.5625    * tpL2_ + 0.5625    * tpL1_ - 0.0625    * x0L;
        const double l75 = -0.0234375 * tpL3_ + 0.2265625 * tpL2_ + 0.8671875 * tpL1_ - 0.0703125 * x0L;

        const double r25 = -0.0703125 * tpR3_ + 0.8671875 * tpR2_ + 0.2265625 * tpR1_ - 0.0234375 * x0R;
        const double r50 = -0.0625    * tpR3_ + 0.5625    * tpR2_ + 0.5625    * tpR1_ - 0.0625    * x0R;
        const double r75 = -0.0234375 * tpR3_ + 0.2265625 * tpR2_ + 0.8671875 * tpR1_ - 0.0703125 * x0R;

        const double pkL = std::max(std::max(std::abs(tpL2_), std::abs(tpL1_)), std::max(std::abs(l50), std::max(std::abs(l25), std::abs(l75))));
        const double pkR = std::max(std::max(std::abs(tpR2_), std::abs(tpR1_)), std::max(std::abs(r50), std::max(std::abs(r25), std::abs(r75))));
        double pk = std::max(pkL, pkR);
        if (!std::isfinite(pk)) pk = 1e6;

        const double delL = limDelayL_[limDelayPos_];
        const double delR = limDelayR_[limDelayPos_];
        limDelayL_[limDelayPos_] = tpL2_;
        limDelayR_[limDelayPos_] = tpR2_;
        if (++limDelayPos_ >= limDelayLen_) limDelayPos_ = 0;

        tpL3_ = tpL2_; tpL2_ = tpL1_; tpL1_ = x0L;
        tpR3_ = tpR2_; tpR2_ = tpR1_; tpR1_ = x0R;

        const double gReq = (pk > ceil) ? std::max(0.01, ceil / pk) : 1.0;
        const uint64_t idx = limCounter_++;
        while (mqHead_ != mqTail_ && mqIdx_[mqHead_] + static_cast<uint64_t>(limWinLen_) <= idx) {
            mqHead_ = (mqHead_ + 1) & mqMask_;
        }
        while (mqHead_ != mqTail_ && mqVal_[(mqTail_ - 1) & mqMask_] >= gReq) {
            mqTail_ = (mqTail_ - 1) & mqMask_;
        }
        mqIdx_[mqTail_] = idx; mqVal_[mqTail_] = gReq;
        mqTail_ = (mqTail_ + 1) & mqMask_;
        const double gMin = mqVal_[mqHead_];

        limSustainGr_ += limSusAlpha_ * ((1.0 - gMin) - limSustainGr_);
        if (gMin < limEnv_) {
            limEnv_ = gMin;
        } else {
            const double tRel = std::clamp(limSustainGr_ / 0.18, 0.0, 1.0);
            limEnv_ += (limRelFast_ + tRel * (limRelSlow_ - limRelFast_)) * (gMin - limEnv_);
        }
        limEnv_ = std::clamp(limEnv_, 0.01, 1.0);

        box1Sum_ += limEnv_ - box1_[boxPos_];
        box1_[boxPos_] = limEnv_;
        const double b1 = std::clamp(box1Sum_ * limInvM_, 0.01, 1.0);

        box2Sum_ += b1 - box2_[boxPos_];
        box2_[boxPos_] = b1;
        const double gFinal = std::clamp(box2Sum_ * limInvM_, 0.01, 1.0);

        if (++boxPos_ >= limM_) boxPos_ = 0;
        if ((idx & 4095ULL) == 4095ULL) {
            double s1 = 0.0, s2 = 0.0;
            for (int32_t i = 0; i < limM_; ++i) { s1 += box1_[i]; s2 += box2_[i]; }
            box1Sum_ = s1; box2Sum_ = s2;
        }

        outL = delL * gFinal;
        outR = delR * gFinal;
        return gFinal;
    }

    void recalcPreamp(double inputHeadroomDb) {
        const bool eqOrTone = cfg_.eqEnabled || cfg_.toneEnabled;
        const double rawPre = eqOrTone ? cfg_.preampDb : 0.0;
        const double mult = (cfg_.autoPreampMode == kAutoPreampFull) ? 1.0
            : ((cfg_.autoPreampMode == kAutoPreampHalf) ? 0.5 : 0.0);
        const double overDb = rawPre + peakBoostDb_ + std::max(0.0, cfg_.outputBoostDb) - std::max(0.0, inputHeadroomDb);
        const double autoCut = (eqOrTone && mult > 0.0 && overDb > 0.0) ? -(overDb * mult) : 0.0;
        const double effPreDb = std::clamp(rawPre + autoCut, -24.0, 12.0);
        lastAutoCutDb_ = std::max(0.0, -autoCut);
        tgtPreampGain_ = eqOrTone ? std::exp(effPreDb * kDbToLn) : 1.0;
    }

    void resetLimiter() {
        std::fill_n(limDelayL_, limDelayLen_, 0.0);
        std::fill_n(limDelayR_, limDelayLen_, 0.0);
        std::fill_n(box1_, limM_, 1.0);
        std::fill_n(box2_, limM_, 1.0);
        box1Sum_ = static_cast<double>(limM_);
        box2Sum_ = static_cast<double>(limM_);
        boxPos_ = 0; limDelayPos_ = 0; limCounter_ = 0;
        mqHead_ = mqTail_ = 0;
        limEnv_ = 1.0; limSustainGr_ = 0.0;
        tpL1_ = tpL2_ = tpL3_ = 0.0; tpR1_ = tpR2_ = tpR3_ = 0.0;
        limPriming_ = false;
    }

    void decayClip(int32_t nFrames) {
        if (clipHoldLeft_ > 0) clipHoldLeft_ = std::max(0, clipHoldLeft_ - nFrames);
        else if (clipPeakDb_ > 0.0) {
            clipPeakDb_ *= std::pow(0.9995, static_cast<double>(nFrames));
            if (clipPeakDb_ < 0.05) clipPeakDb_ = 0.0;
        }
    }

    void sanitizeDenormals() {
        for (int s = 0; s < 2; ++s) {
            for (int32_t k = 0; k < kMaxFilters; ++k) {
                eqSlots_[s].z1L[k] = flushDenormal(eqSlots_[s].z1L[k]);
                eqSlots_[s].z2L[k] = flushDenormal(eqSlots_[s].z2L[k]);
                eqSlots_[s].z1R[k] = flushDenormal(eqSlots_[s].z1R[k]);
                eqSlots_[s].z2R[k] = flushDenormal(eqSlots_[s].z2R[k]);
            }
        }
        dcYL_ = flushDenormal(dcYL_); dcYR_ = flushDenormal(dcYR_);
        compScL_ = flushDenormal(compScL_); compScR_ = flushDenormal(compScR_);
        if (compRmsSq_ < 1e-24) compRmsSq_ = 0.0;
        swSideLp_ = flushDenormal(swSideLp_);
    }

    double fs_ = 48000.0;
    bool initialized_ = false;
    bool bypassed_ = true;
    MasterDspParams cfg_;
    double peakBoostDb_ = 0.0;
    bool anyDspActive_ = false;
    double lastAutoCutDb_ = 0.0;

    double dcR_ = 0.9993, dcXL_ = 0.0, dcYL_ = 0.0, dcXR_ = 0.0, dcYR_ = 0.0;
    double paramSmooth_ = 0.002;
    double tgtPreampGain_ = 1.0, curPreampGain_ = 1.0;
    double tgtOutBoost_ = 1.0, curOutBoost_ = 1.0;
    double tgtStereoWidth_ = 1.0, curStereoWidth_ = 1.0;
    double tgtBalL_ = 1.0, tgtBalR_ = 1.0, curBalL_ = 1.0, curBalR_ = 1.0;
    double curDvcScale_ = 1.0;
    double lastDvcDb_ = -1.0, cachedDvcScale_ = 1.0;
    double lastHeadroomDb_ = -1.0;
    bool preampDirty_ = true;

    EqSlot eqSlots_[2];
    int32_t activeSlot_ = 0, prevSlot_ = 0;
    int32_t eqXfadeRem_ = 0, eqXfadeTotal_ = 480;
    BiquadBank pendingBankL_, pendingBankR_;
    bool pendingEqValid_ = false;

    double compAtt_ = 0.01, compRel_ = 0.001, compRmsAlpha_ = 0.002;
    double compSlope_ = -0.5, compThresh_ = -15.0, compMakeup_ = 0.0, compScAlpha_ = 1.0;
    double compRmsSq_ = 0.0, compEnvDb_ = 0.0, compScL_ = 0.0, compScR_ = 0.0;
    double compWet_ = 0.0, compWetStep_ = 0.002;

    double swAlpha_ = 0.02, swSideLp_ = 0.0;

    static constexpr int32_t kMaxLimM = 256;
    static constexpr int32_t kMaxLimDelay = kMaxLimM * 2;
    static constexpr int32_t kMaxMqCap = 1024;

    int32_t limM_ = 60, limWinLen_ = 120, limDelayLen_ = 118;
    double limInvM_ = 1.0 / 60.0;
    double limDelayL_[kMaxLimDelay] = {};
    double limDelayR_[kMaxLimDelay] = {};
    double box1_[kMaxLimM] = {};
    double box2_[kMaxLimM] = {};
    double box1Sum_ = 60.0, box2Sum_ = 60.0;
    int32_t limDelayPos_ = 0, boxPos_ = 0;
    uint64_t limCounter_ = 0;

    int32_t mqMask_ = 255, mqHead_ = 0, mqTail_ = 0;
    uint64_t mqIdx_[kMaxMqCap] = {};
    double mqVal_[kMaxMqCap] = {};

    double limRelFast_ = 0.0007, limRelSlow_ = 0.0002, limSusAlpha_ = 0.0003;
    double limEnv_ = 1.0, limSustainGr_ = 0.0;
    double tpL1_ = 0.0, tpL2_ = 0.0, tpL3_ = 0.0;
    double tpR1_ = 0.0, tpR2_ = 0.0, tpR3_ = 0.0;
    inline void updatePublishedLimLatency() {
        publishedLimLatencyMs_.store((limWet_ > 0.5) ? static_cast<float>((static_cast<double>(limDelayLen_ + 2) * 1000.0) / fs_) : 0.0f, std::memory_order_relaxed);
    }
    double limWet_ = 1.0, limWetStep_ = 0.004;
    bool limPriming_ = false;
    std::atomic<float> publishedLimLatencyMs_{0.0f};

    double clipPeakDb_ = 0.0;
    int32_t clipHoldLeft_ = 0, clipHoldMax_ = 40800;
};

} // namespace resona
