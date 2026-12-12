#pragma once

#include "dsp_types.h"
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

namespace resona {

struct DeckFxTargets {
    std::atomic<float> bassGain{1.0f};
    std::atomic<float> midGain{1.0f};
    std::atomic<float> highGain{1.0f};
    std::atomic<float> hpfFreqHz{20.0f};
    std::atomic<float> lpfFreqHz{20000.0f};
    std::atomic<float> dryGain{1.0f};
    std::atomic<float> echoSend{0.0f};
    std::atomic<float> echoWet{0.0f};
    std::atomic<float> echoDelayMs{250.0f};
    std::atomic<float> echoFeedback{0.40f};
    std::atomic<float> filterQ{0.7071f};
    std::atomic<float> vocalDuck{0.0f};
    std::atomic<uint32_t> resetEpoch{0};

    void resetNeutral(bool hardReset = true) {
        bassGain.store(1.0f, std::memory_order_relaxed);
        midGain.store(1.0f, std::memory_order_relaxed);
        highGain.store(1.0f, std::memory_order_relaxed);
        hpfFreqHz.store(20.0f, std::memory_order_relaxed);
        lpfFreqHz.store(20000.0f, std::memory_order_relaxed);
        dryGain.store(1.0f, std::memory_order_relaxed);
        echoSend.store(0.0f, std::memory_order_relaxed);
        echoWet.store(0.0f, std::memory_order_relaxed);
        echoFeedback.store(0.40f, std::memory_order_relaxed);
        filterQ.store(0.7071f, std::memory_order_relaxed);
        vocalDuck.store(0.0f, std::memory_order_relaxed);
        if (hardReset) resetEpoch.fetch_add(1, std::memory_order_release);
    }
};

class DeckDjFx {
public:
    void prepare(int32_t sampleRate) {
        fs_ = static_cast<double>(std::max(8000, sampleRate));
        paramSmooth_ = 1.0 - std::exp(-1.0 / (0.016 * fs_));
        echoLpAlpha_ = 1.0 - std::exp(-2.0 * kPi * 3200.0 / fs_);
        echoHpAlpha_ = 1.0 - std::exp(-2.0 * kPi * 260.0 / fs_);
        tanLow_ = std::tan(kPi * 185.0 / fs_);
        tanMid_ = std::tan(kPi * 950.0 / fs_);
        tanHigh_ = std::tan(kPi * 3400.0 / fs_);

        // Wide vocal presence band (fc=1250 Hz, Q=0.46 -> ~450 Hz..3.5 kHz)
        constexpr double vocK = 2.1739130434782608;
        const double gVoc = std::tan(kPi * std::min(1250.0, fs_ * 0.42) / fs_);
        vocA1_ = 1.0 / (1.0 + gVoc * (gVoc + vocK));
        vocA2_ = gVoc * vocA1_;
        vocA3_ = gVoc * vocA2_;

        echoCap_ = std::clamp(static_cast<int32_t>(std::lround(fs_ * 1.08)), 8800, 110000);
        echoBufL_.assign(static_cast<size_t>(echoCap_), 0.0f);
        echoBufR_.assign(static_cast<size_t>(echoCap_), 0.0f);
        clearStates();
        snapToNeutral();
    }

    void resetRuntime() {
        clearStates();
        snapToNeutral();
    }

    bool hasActiveTail() const {
        return wasActive_ && echoTailFrames_ > 0;
    }

    void processBlock(double* bufL, double* bufR, int32_t nFrames, const DeckFxTargets& tgt) {
        const uint32_t ep = tgt.resetEpoch.load(std::memory_order_acquire);
        if (ep != seenResetEpoch_) {
            seenResetEpoch_ = ep;
            clearStates();
            snapToTargets(tgt);
            wasActive_ = false;
        }

        const double tLow = std::clamp<double>(tgt.bassGain.load(std::memory_order_relaxed), 0.0, 1.3);
        const double tMid = std::clamp<double>(tgt.midGain.load(std::memory_order_relaxed), 0.0, 1.3);
        const double tHigh = std::clamp<double>(tgt.highGain.load(std::memory_order_relaxed), 0.0, 1.3);
        const double maxHpf = std::min(7500.0, fs_ * 0.30);
        const double maxLpf = std::min(20000.0, fs_ * 0.455);
        const double tHpfHz = std::clamp<double>(tgt.hpfFreqHz.load(std::memory_order_relaxed), 20.0, maxHpf);
        const double tLpfHz = std::clamp<double>(tgt.lpfFreqHz.load(std::memory_order_relaxed), 160.0, maxLpf);
        const double tDry = std::clamp<double>(tgt.dryGain.load(std::memory_order_relaxed), 0.0, 1.2);
        const double tSend = std::clamp<double>(tgt.echoSend.load(std::memory_order_relaxed), 0.0, 1.25);
        const double tWet = std::clamp<double>(tgt.echoWet.load(std::memory_order_relaxed), 0.0, 1.35);
        const double fb = std::clamp<double>(tgt.echoFeedback.load(std::memory_order_relaxed), 0.0, 0.85);
        const double tFilterQ = std::clamp<double>(tgt.filterQ.load(std::memory_order_relaxed), 0.7071, 2.35);
        const double tVoc = std::clamp<double>(tgt.vocalDuck.load(std::memory_order_relaxed), 0.0, 1.0);

        const bool targetNeutral =
            std::abs(tLow - 1.0) < 0.002 && std::abs(tMid - 1.0) < 0.002 && std::abs(tHigh - 1.0) < 0.002 &&
            tHpfHz <= 22.0 && tLpfHz >= std::min(19500.0, maxLpf - 100.0) &&
            std::abs(tDry - 1.0) < 0.002 && tSend <= 0.002 && tWet <= 0.002 && tVoc <= 0.002;

        if (!wasActive_ && targetNeutral) return;

        const bool settledNeutral =
            targetNeutral && echoTailFrames_ <= 0 &&
            std::abs(curLow_ - 1.0) < 0.004 && std::abs(curMid_ - 1.0) < 0.004 && std::abs(curHigh_ - 1.0) < 0.004 &&
            curHpfLog_ <= std::log(23.0) && curLpfLog_ >= std::log(std::min(19000.0, fs_ * 0.435)) &&
            std::abs(curDry_ - 1.0) < 0.004 && curWet_ < 0.003 && curVocalDuck_ < 0.003;

        if (wasActive_ && settledNeutral) {
            wasActive_ = false;
            clearStates();
            snapToNeutral();
            return;
        }

        if (!wasActive_) {
            clearStates();
            snapToNeutral();
            wasActive_ = true;
        }

        if (tSend > 0.002 || tWet > 0.002) {
            echoTailFrames_ = static_cast<int32_t>(fs_ * 2.40);
        } else if (echoTailFrames_ > 0) {
            echoTailFrames_ = std::max(0, echoTailFrames_ - nFrames);
        }
        const bool runEcho = (echoTailFrames_ > 0 && echoCap_ > 64);

        const double dMs = std::clamp<double>(tgt.echoDelayMs.load(std::memory_order_relaxed), 80.0, 950.0);
        const int32_t delayL = std::clamp<int32_t>(static_cast<int32_t>(std::lround(dMs * fs_ / 1000.0)), 64, echoCap_ - 2);
        const int32_t delayR = std::clamp<int32_t>(static_cast<int32_t>(std::lround(delayL * 0.968)), 64, echoCap_ - 2);

        const double tHpfLog = std::log(tHpfHz);
        const double tLpfLog = std::log(tLpfHz);
        constexpr double svfK = 1.4142135623730951;
        constexpr double vocK = 2.1739130434782608;

        double lsA1 = 1.0, lsA2 = 0.0, lsA3 = 0.0, lsM1 = 0.0, lsM2 = 0.0;
        double mdA1 = 1.0, mdA2 = 0.0, mdA3 = 0.0, mdM1 = 0.0;
        double hsA1 = 1.0, hsA2 = 0.0, hsA3 = 0.0, hsM0 = 1.0, hsM1 = 0.0, hsM2 = 0.0;
        double hA1 = 1.0, hA2 = 0.0, hA3 = 0.0, hBlend = 0.0;
        double lA1 = 1.0, lA2 = 0.0, lA3 = 0.0, lBlend = 0.0;
        double filtK = svfK;
        bool lsOn = false, mdOn = false, hsOn = false, vocOn = false;

        for (int32_t f = 0; f < nFrames; ++f) {
            curLow_ += paramSmooth_ * (tLow - curLow_);
            curMid_ += paramSmooth_ * (tMid - curMid_);
            curHigh_ += paramSmooth_ * (tHigh - curHigh_);
            curHpfLog_ += paramSmooth_ * (tHpfLog - curHpfLog_);
            curLpfLog_ += paramSmooth_ * (tLpfLog - curLpfLog_);
            curDry_ += paramSmooth_ * (tDry - curDry_);
            curSend_ += paramSmooth_ * (tSend - curSend_);
            curWet_ += paramSmooth_ * (tWet - curWet_);
            curFilterQ_ += paramSmooth_ * (tFilterQ - curFilterQ_);
            curVocalDuck_ += paramSmooth_ * (tVoc - curVocalDuck_);

            if ((f & 15) == 0) {
                lsOn = std::abs(curLow_ - 1.0) > 0.002;
                if (lsOn) {
                    const double gLin = std::clamp(curLow_, 0.02, 1.3);
                    const double a = std::sqrt(gLin);
                    const double g = tanLow_ / std::sqrt(a);
                    lsA1 = 1.0 / (1.0 + g * (g + svfK));
                    lsA2 = g * lsA1;
                    lsA3 = g * lsA2;
                    lsM1 = svfK * (a - 1.0);
                    lsM2 = gLin - 1.0;
                }
                mdOn = std::abs(curMid_ - 1.0) > 0.002;
                if (mdOn) {
                    const double gLin = std::clamp(curMid_, 0.16, 1.3);
                    const double a = std::sqrt(gLin);
                    const double k = 1.0 / (0.65 * a);
                    mdA1 = 1.0 / (1.0 + tanMid_ * (tanMid_ + k));
                    mdA2 = tanMid_ * mdA1;
                    mdA3 = tanMid_ * mdA2;
                    mdM1 = k * (gLin - 1.0);
                }
                hsOn = std::abs(curHigh_ - 1.0) > 0.002;
                if (hsOn) {
                    const double gLin = std::clamp(curHigh_, 0.08, 1.3);
                    const double a = std::sqrt(gLin);
                    const double g = tanHigh_ * std::sqrt(a);
                    hsA1 = 1.0 / (1.0 + g * (g + svfK));
                    hsA2 = g * hsA1;
                    hsA3 = g * hsA2;
                    hsM0 = gLin;
                    hsM1 = svfK * (1.0 - a) * a;
                    hsM2 = 1.0 - gLin;
                }
                filtK = 1.0 / std::clamp(curFilterQ_, 0.7071, 2.35);
                const double hFc = std::clamp(std::exp(curHpfLog_), 20.0, maxHpf);
                hBlend = std::clamp((hFc - 20.0) / 18.0, 0.0, 1.0);
                if (hBlend > 0.001) {
                    const double g = std::tan(kPi * hFc / fs_);
                    hA1 = 1.0 / (1.0 + g * (g + filtK));
                    hA2 = g * hA1;
                    hA3 = g * hA2;
                }
                const double lFc = std::clamp(std::exp(curLpfLog_), 160.0, maxLpf);
                lBlend = std::clamp(((maxLpf - 220.0) - lFc) / 1800.0, 0.0, 1.0);
                if (lBlend > 0.001) {
                    const double g = std::tan(kPi * lFc / fs_);
                    lA1 = 1.0 / (1.0 + g * (g + filtK));
                    lA2 = g * lA1;
                    lA3 = g * lA2;
                }
                vocOn = curVocalDuck_ > 0.002;
            }

            double ch[2] = {bufL[f], bufR[f]};
            for (int c = 0; c < 2; ++c) {
                double x = ch[c];
                if (lsOn) {
                    const double v3 = x - lsIc2_[c];
                    const double v1 = lsA1 * lsIc1_[c] + lsA2 * v3;
                    const double v2 = lsIc2_[c] + lsA2 * lsIc1_[c] + lsA3 * v3;
                    lsIc1_[c] = 2.0 * v1 - lsIc1_[c];
                    lsIc2_[c] = 2.0 * v2 - lsIc2_[c];
                    x += lsM1 * v1 + lsM2 * v2;
                }
                if (mdOn) {
                    const double v3 = x - mdIc2_[c];
                    const double v1 = mdA1 * mdIc1_[c] + mdA2 * v3;
                    const double v2 = mdIc2_[c] + mdA2 * mdIc1_[c] + mdA3 * v3;
                    mdIc1_[c] = 2.0 * v1 - mdIc1_[c];
                    mdIc2_[c] = 2.0 * v2 - mdIc2_[c];
                    x += mdM1 * v1;
                }
                if (hsOn) {
                    const double v3 = x - hsIc2_[c];
                    const double v1 = hsA1 * hsIc1_[c] + hsA2 * v3;
                    const double v2 = hsIc2_[c] + hsA2 * hsIc1_[c] + hsA3 * v3;
                    hsIc1_[c] = 2.0 * v1 - hsIc1_[c];
                    hsIc2_[c] = 2.0 * v2 - hsIc2_[c];
                    x = hsM0 * x + hsM1 * v1 + hsM2 * v2;
                }
                if (hBlend > 0.001) {
                    const double v3 = x - hpfIc2_[c];
                    const double v1 = hA1 * hpfIc1_[c] + hA2 * v3;
                    const double v2 = hpfIc2_[c] + hA2 * hpfIc1_[c] + hA3 * v3;
                    hpfIc1_[c] = 2.0 * v1 - hpfIc1_[c];
                    hpfIc2_[c] = 2.0 * v2 - hpfIc2_[c];
                    x += hBlend * ((x - filtK * v1 - v2) - x);
                }
                if (lBlend > 0.001) {
                    const double v3 = x - lpfIc2_[c];
                    const double v1 = lA1 * lpfIc1_[c] + lA2 * v3;
                    const double v2 = lpfIc2_[c] + lA2 * lpfIc1_[c] + lA3 * v3;
                    lpfIc1_[c] = 2.0 * v1 - lpfIc1_[c];
                    lpfIc2_[c] = 2.0 * v2 - lpfIc2_[c];
                    x += lBlend * (v2 - x);
                }
                ch[c] = std::clamp(x, -2.5, 2.5);
            }

            if (vocOn) {
                double m = 0.5 * (ch[0] + ch[1]);
                double s = 0.5 * (ch[0] - ch[1]);
                const double mv3 = m - vocIc2_[0];
                const double mv1 = vocA1_ * vocIc1_[0] + vocA2_ * mv3;
                const double mv2 = vocIc2_[0] + vocA2_ * vocIc1_[0] + vocA3_ * mv3;
                vocIc1_[0] = 2.0 * mv1 - vocIc1_[0];
                vocIc2_[0] = 2.0 * mv2 - vocIc2_[0];
                const double mBp = vocK * mv1;

                const double sv3 = s - vocIc2_[1];
                const double sv1 = vocA1_ * vocIc1_[1] + vocA2_ * sv3;
                const double sv2 = vocIc2_[1] + vocA2_ * vocIc1_[1] + vocA3_ * sv3;
                vocIc1_[1] = 2.0 * sv1 - vocIc1_[1];
                vocIc2_[1] = 2.0 * sv2 - vocIc2_[1];
                const double sBp = vocK * sv1;

                const double mCut = std::clamp(curVocalDuck_ * 0.88, 0.0, 0.88);
                const double sCut = std::clamp(curVocalDuck_ * 0.22, 0.0, 0.22);
                m -= mCut * mBp;
                s -= sCut * sBp;
                ch[0] = std::clamp(m + s, -2.5, 2.5);
                ch[1] = std::clamp(m - s, -2.5, 2.5);
            }

            if (runEcho) {
                int32_t rL = echoWrite_ - delayL;
                if (rL < 0) rL += echoCap_;
                int32_t rR = echoWrite_ - delayR;
                if (rR < 0) rR += echoCap_;
                const double tL = static_cast<double>(echoBufL_[rL]);
                const double tR = static_cast<double>(echoBufR_[rR]);

                echoLpL_ += echoLpAlpha_ * (tL * 0.84 + tR * 0.16 - echoLpL_);
                echoHpL_ += echoHpAlpha_ * (echoLpL_ - echoHpL_);
                const double fL = echoLpL_ - echoHpL_;

                echoLpR_ += echoLpAlpha_ * (tR * 0.84 + tL * 0.16 - echoLpR_);
                echoHpR_ += echoHpAlpha_ * (echoLpR_ - echoHpR_);
                const double fR = echoLpR_ - echoHpR_;

                echoBufL_[echoWrite_] = static_cast<float>(std::tanh((ch[0] * curSend_ + fL * fb) * 0.82) * 1.22);
                echoBufR_[echoWrite_] = static_cast<float>(std::tanh((ch[1] * curSend_ + fR * fb) * 0.82) * 1.22);
                if (++echoWrite_ >= echoCap_) echoWrite_ = 0;

                bufL[f] = ch[0] * curDry_ + fL * curWet_;
                bufR[f] = ch[1] * curDry_ + fR * curWet_;
            } else {
                bufL[f] = ch[0] * curDry_;
                bufR[f] = ch[1] * curDry_;
            }
        }

        for (int c = 0; c < 2; ++c) {
            lsIc1_[c] = flushDenormal(lsIc1_[c]); lsIc2_[c] = flushDenormal(lsIc2_[c]);
            mdIc1_[c] = flushDenormal(mdIc1_[c]); mdIc2_[c] = flushDenormal(mdIc2_[c]);
            hsIc1_[c] = flushDenormal(hsIc1_[c]); hsIc2_[c] = flushDenormal(hsIc2_[c]);
            hpfIc1_[c] = flushDenormal(hpfIc1_[c]); hpfIc2_[c] = flushDenormal(hpfIc2_[c]);
            lpfIc1_[c] = flushDenormal(lpfIc1_[c]); lpfIc2_[c] = flushDenormal(lpfIc2_[c]);
            vocIc1_[c] = flushDenormal(vocIc1_[c]); vocIc2_[c] = flushDenormal(vocIc2_[c]);
        }
        echoLpL_ = flushDenormal(echoLpL_); echoLpR_ = flushDenormal(echoLpR_);
        echoHpL_ = flushDenormal(echoHpL_); echoHpR_ = flushDenormal(echoHpR_);
    }

private:
    void snapToNeutral() {
        curLow_ = 1.0; curMid_ = 1.0; curHigh_ = 1.0;
        curHpfLog_ = std::log(20.0); curLpfLog_ = std::log(std::min(20000.0, fs_ * 0.455));
        curDry_ = 1.0; curSend_ = 0.0; curWet_ = 0.0;
        curFilterQ_ = 0.70710678;
        curVocalDuck_ = 0.0;
        wasActive_ = false;
    }

    void snapToTargets(const DeckFxTargets& tgt) {
        curLow_ = std::clamp<double>(tgt.bassGain.load(std::memory_order_relaxed), 0.0, 1.3);
        curMid_ = std::clamp<double>(tgt.midGain.load(std::memory_order_relaxed), 0.0, 1.3);
        curHigh_ = std::clamp<double>(tgt.highGain.load(std::memory_order_relaxed), 0.0, 1.3);
        curHpfLog_ = std::log(std::clamp<double>(tgt.hpfFreqHz.load(std::memory_order_relaxed), 20.0, 7500.0));
        curLpfLog_ = std::log(std::clamp<double>(tgt.lpfFreqHz.load(std::memory_order_relaxed), 160.0, 20000.0));
        curDry_ = std::clamp<double>(tgt.dryGain.load(std::memory_order_relaxed), 0.0, 1.2);
        curSend_ = std::clamp<double>(tgt.echoSend.load(std::memory_order_relaxed), 0.0, 1.25);
        curWet_ = std::clamp<double>(tgt.echoWet.load(std::memory_order_relaxed), 0.0, 1.35);
        curFilterQ_ = std::clamp<double>(tgt.filterQ.load(std::memory_order_relaxed), 0.7071, 2.35);
        curVocalDuck_ = std::clamp<double>(tgt.vocalDuck.load(std::memory_order_relaxed), 0.0, 1.0);
    }

    void clearStates() {
        std::memset(lsIc1_, 0, sizeof(lsIc1_)); std::memset(lsIc2_, 0, sizeof(lsIc2_));
        std::memset(mdIc1_, 0, sizeof(mdIc1_)); std::memset(mdIc2_, 0, sizeof(mdIc2_));
        std::memset(hsIc1_, 0, sizeof(hsIc1_)); std::memset(hsIc2_, 0, sizeof(hsIc2_));
        std::memset(hpfIc1_, 0, sizeof(hpfIc1_)); std::memset(hpfIc2_, 0, sizeof(hpfIc2_));
        std::memset(lpfIc1_, 0, sizeof(lpfIc1_)); std::memset(lpfIc2_, 0, sizeof(lpfIc2_));
        std::memset(vocIc1_, 0, sizeof(vocIc1_)); std::memset(vocIc2_, 0, sizeof(vocIc2_));
        std::fill(echoBufL_.begin(), echoBufL_.end(), 0.0f);
        std::fill(echoBufR_.begin(), echoBufR_.end(), 0.0f);
        echoWrite_ = 0; echoTailFrames_ = 0;
        echoLpL_ = 0.0; echoLpR_ = 0.0; echoHpL_ = 0.0; echoHpR_ = 0.0;
    }

    double fs_ = 48000.0;
    double paramSmooth_ = 0.0014;
    double echoLpAlpha_ = 0.36, echoHpAlpha_ = 0.03;
    double tanLow_ = 0.012, tanMid_ = 0.062, tanHigh_ = 0.226;
    double vocA1_ = 0.8, vocA2_ = 0.06, vocA3_ = 0.005;

    double lsIc1_[2] = {}, lsIc2_[2] = {};
    double mdIc1_[2] = {}, mdIc2_[2] = {};
    double hsIc1_[2] = {}, hsIc2_[2] = {};
    double hpfIc1_[2] = {}, hpfIc2_[2] = {};
    double lpfIc1_[2] = {}, lpfIc2_[2] = {};
    double vocIc1_[2] = {}, vocIc2_[2] = {};

    int32_t echoCap_ = 0;
    std::vector<float> echoBufL_, echoBufR_;
    int32_t echoWrite_ = 0;
    int32_t echoTailFrames_ = 0;
    double echoLpL_ = 0.0, echoLpR_ = 0.0, echoHpL_ = 0.0, echoHpR_ = 0.0;

    double curLow_ = 1.0, curMid_ = 1.0, curHigh_ = 1.0;
    double curHpfLog_ = 2.99573227, curLpfLog_ = 9.90348755;
    double curDry_ = 1.0, curSend_ = 0.0, curWet_ = 0.0;
    double curFilterQ_ = 0.70710678;
    double curVocalDuck_ = 0.0;
    bool wasActive_ = false;
    uint32_t seenResetEpoch_ = 0;
};

} // namespace resona
