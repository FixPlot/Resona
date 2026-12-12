#include <jni.h>
#include <aaudio/AAudio.h>
#include <dlfcn.h>
#include <sched.h>
#include <time.h>
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <vector>
#if defined(__ARM_NEON) || defined(__aarch64__)
#include <arm_neon.h>
#endif

#include "dsp_types.h"
#include "dj_fx.h"
#include "master_dsp.h"

namespace {

using namespace resona;

using SetUsageFn = void (*)(AAudioStreamBuilder*, int32_t);
using SetContentTypeFn = void (*)(AAudioStreamBuilder*, int32_t);
using SetSessionIdFn = void (*)(AAudioStreamBuilder*, int32_t);
using SetSpatialFn = void (*)(AAudioStreamBuilder*, int32_t);
using GetSessionIdFn = int32_t (*)(AAudioStream*);

constexpr int32_t kUsageMedia = 1;
constexpr int32_t kUsageGame = 14;
constexpr int32_t kContentTypeMusic = 2;
constexpr int32_t kContentTypeSonification = 4;
constexpr int32_t kSessionIdNone = -1;
constexpr int32_t kSessionIdAllocate = 0;
constexpr int32_t kSpatialNever = 2;

constexpr uint64_t kRingFrames = 65536;
constexpr uint64_t kRingMask = kRingFrames - 1;
constexpr int32_t kMaxTaps = 64;
constexpr int32_t kHistMask = kMaxTaps - 1;
constexpr int32_t kMaxPhases = 256;
constexpr int32_t kChunkFrames = 256;

constexpr uint32_t kSpecCap = 16384;
constexpr uint32_t kSpecMask = kSpecCap - 1;

enum PcmEnc : int32_t {
    kEnc16 = 0,
    kEnc24Le = 1,
    kEnc24Be = 2,
    kEnc32Le = 3,
    kEnc32Be = 4,
    kEncFloat = 5
};

static double besselI0(double x) {
    double sum = 1.0, term = 1.0;
    const double x2 = x * x * 0.25;
    for (int k = 1; k <= 28; ++k) {
        term *= x2 / (static_cast<double>(k) * static_cast<double>(k));
        sum += term;
        if (term < 1e-15 * sum) break;
    }
    return sum;
}

static void buildKaiserSinc(std::vector<float>& dst, int32_t taps, int32_t phases, double beta, double baseFc, double step) {
    const double fc = (step > 1.0) ? (baseFc / step) : baseFc;
    const int32_t half = taps / 2;
    const double invI0 = 1.0 / besselI0(beta);
    for (int32_t p = 0; p <= phases; ++p) {
        const double frac = static_cast<double>(p) / static_cast<double>(phases);
        float* row = dst.data() + static_cast<size_t>(p) * static_cast<size_t>(taps);
        double sum = 0.0;
        for (int32_t m = 0; m < taps; ++m) {
            const double d = static_cast<double>(m - half) + frac;
            const double u = d / static_cast<double>(half);
            double w = 0.0;
            if (std::abs(u) < 1.0) {
                const double arg = 2.0 * kPi * fc * d;
                const double s = (std::abs(arg) < 1e-12) ? (2.0 * fc) : (std::sin(arg) / (kPi * d));
                w = s * besselI0(beta * std::sqrt(std::max(0.0, 1.0 - u * u))) * invI0;
            }
            row[taps - 1 - m] = static_cast<float>(w);
            sum += w;
        }
        const float invSum = (std::abs(sum) > 1e-9) ? static_cast<float>(1.0 / sum) : 1.0f;
        for (int32_t m = 0; m < taps; ++m) row[m] *= invSum;
    }
}

static inline void sincDotStereo(
    const float* __restrict__ hL,
    const float* __restrict__ hR,
    const float* __restrict__ w0,
    const float* __restrict__ w1,
    int32_t taps,
    float a,
    float& outL,
    float& outR
) {
    float accL = 0.0f;
    float accR = 0.0f;
    int32_t k = 0;
#if defined(__ARM_NEON) || defined(__aarch64__)
    const float32x4_t va = vdupq_n_f32(a);
    float32x4_t vL0 = vdupq_n_f32(0.0f);
    float32x4_t vR0 = vdupq_n_f32(0.0f);
    float32x4_t vL1 = vdupq_n_f32(0.0f);
    float32x4_t vR1 = vdupq_n_f32(0.0f);
    for (; k + 8 <= taps; k += 8) {
        const float32x4_t c0a = vld1q_f32(w0 + k);
        const float32x4_t c1a = vld1q_f32(w1 + k);
        const float32x4_t ca = vmlaq_f32(c0a, va, vsubq_f32(c1a, c0a));
        vL0 = vmlaq_f32(vL0, vld1q_f32(hL + k), ca);
        vR0 = vmlaq_f32(vR0, vld1q_f32(hR + k), ca);

        const float32x4_t c0b = vld1q_f32(w0 + k + 4);
        const float32x4_t c1b = vld1q_f32(w1 + k + 4);
        const float32x4_t cb = vmlaq_f32(c0b, va, vsubq_f32(c1b, c0b));
        vL1 = vmlaq_f32(vL1, vld1q_f32(hL + k + 4), cb);
        vR1 = vmlaq_f32(vR1, vld1q_f32(hR + k + 4), cb);
    }
    vL0 = vaddq_f32(vL0, vL1);
    vR0 = vaddq_f32(vR0, vR1);
    float32x2_t sL = vadd_f32(vget_low_f32(vL0), vget_high_f32(vL0));
    sL = vpadd_f32(sL, sL);
    accL = vget_lane_f32(sL, 0);
    float32x2_t sR = vadd_f32(vget_low_f32(vR0), vget_high_f32(vR0));
    sR = vpadd_f32(sR, sR);
    accR = vget_lane_f32(sR, 0);
#endif
    for (; k < taps; ++k) {
        const float coef = w0[k] + a * (w1[k] - w0[k]);
        accL += hL[k] * coef;
        accR += hR[k] * coef;
    }
    outL = accL;
    outR = accR;
}

struct DeckLane {
    // Wait-free RT gating: RT never blocks; control waits briefly only on open/close
    std::atomic<bool> rtEnabled{false};
    std::atomic<bool> rtBusy{false};
    std::atomic<bool> configured{false};
    std::atomic<bool> playing{false};

    int32_t inputSampleRate = 48000;
    int32_t inputChannels = 2;
    int32_t bufferMs = 240;
    int32_t sincTaps = 64;
    int32_t sincPhases = 256;
    double sincBeta = 10.5;
    double sincBaseFc = 0.478;

    std::vector<float> ringL;
    std::vector<float> ringR;
    std::vector<float> sincNom;
    std::vector<float> sincPitch;

    std::atomic<uint64_t> writeFrame{0};
    std::atomic<uint64_t> readFrame{0};
    std::atomic<uint32_t> flushReqEpoch{0};
    std::atomic<uint32_t> flushAckEpoch{0};
    std::atomic<uint64_t> flushTargetFrame{0};

    std::atomic<float> targetVolume{1.0f};
    std::atomic<float> targetLufsGain{1.0f};
    std::atomic<bool> snapGainOnStart{false};
    std::atomic<float> speed{1.0f};
    std::atomic<int32_t> brakeDurationMs{0};
    std::atomic<uint32_t> brakeTriggerEpoch{0};
    DeckFxTargets fxTargets;

    // RT-only state
    double curVolume = 1.0;
    double curLufsGain = 1.0;
    double fracPos = 0.0;
    float histL[kMaxTaps * 2] = {};
    float histR[kMaxTaps * 2] = {};
    int32_t histPos = 0;
    double lastOutL = 0.0, lastOutR = 0.0;
    int32_t fadeInPos = 0;
    int32_t fadeInLen = 144;
    uint32_t seenBrakeEpoch = 0;
    bool braking = false;
    double brakePhase = 0.0;
    double brakeInc = 0.0;
    int32_t brakeStartFrames = 0;
    double brakeStartL = 0.0, brakeStartR = 0.0;
    DeckDjFx djFx;

    void suspendForReconfig() {
        rtEnabled.store(false, std::memory_order_seq_cst);
        while (rtBusy.load(std::memory_order_seq_cst)) {
            sched_yield();
        }
    }

    void resetRtStateLocked(int32_t masterRate) {
        const uint64_t w = writeFrame.load(std::memory_order_relaxed);
        readFrame.store(w, std::memory_order_release);
        flushTargetFrame.store(w, std::memory_order_release);
        const uint32_t ep = flushReqEpoch.load(std::memory_order_relaxed);
        flushAckEpoch.store(ep, std::memory_order_release);
        fracPos = 0.0;
        histPos = 0;
        std::memset(histL, 0, sizeof(histL));
        std::memset(histR, 0, sizeof(histR));
        lastOutL = lastOutR = 0.0;
        fadeInLen = std::clamp(masterRate / 320, 48, 384);
        fadeInPos = 0;
        curVolume = static_cast<double>(targetVolume.load(std::memory_order_relaxed));
        curLufsGain = static_cast<double>(targetLufsGain.load(std::memory_order_relaxed));
        snapGainOnStart.store(false, std::memory_order_relaxed);
        seenBrakeEpoch = brakeTriggerEpoch.load(std::memory_order_relaxed);
        braking = false;
        brakePhase = 0.0;
        brakeStartFrames = 0;
        djFx.prepare(masterRate);
    }

    void requestFlushLockFree() {
        const uint64_t w = writeFrame.load(std::memory_order_relaxed);
        flushTargetFrame.store(w, std::memory_order_release);
        flushReqEpoch.fetch_add(1, std::memory_order_acq_rel);
        brakeDurationMs.store(0, std::memory_order_relaxed);
        brakeTriggerEpoch.fetch_add(1, std::memory_order_release);
        fxTargets.resetNeutral();
    }

    uint64_t effectiveReadFrame() const {
        const uint32_t req = flushReqEpoch.load(std::memory_order_acquire);
        const uint32_t ack = flushAckEpoch.load(std::memory_order_acquire);
        if (req != ack) return flushTargetFrame.load(std::memory_order_acquire);
        return readFrame.load(std::memory_order_acquire);
    }

    void buildTablesLocked(int32_t outRate) {
        const size_t need = static_cast<size_t>(kMaxPhases + 1) * static_cast<size_t>(kMaxTaps);
        if (sincNom.size() < need) {
            sincNom.assign(need, 0.0f);
            sincPitch.assign(need, 0.0f);
        }
        const double nomStep = static_cast<double>(inputSampleRate) / static_cast<double>(std::max(8000, outRate));
        buildKaiserSinc(sincNom, sincTaps, sincPhases, sincBeta, sincBaseFc, nomStep);
        buildKaiserSinc(sincPitch, sincTaps, sincPhases, sincBeta, sincBaseFc, nomStep * 1.07);
    }
};

struct MasterAudioEngine {
    std::mutex ctrlMtx;
    std::mutex dspMtx;

    AAudioStream* stream = nullptr;
    std::atomic<int32_t> driverMode{0}; // 0=AAudio, 1=AudioTrack pull
    std::atomic<int32_t> preferredDeviceId{0};
    std::atomic<int32_t> activeDeviceId{0};
    std::atomic<int32_t> actualSampleRate{48000};
    std::atomic<int32_t> sessionId{0};
    std::atomic<bool> isFloat{true};
    std::atomic<bool> isExclusive{false};
    std::atomic<bool> fxBypass{false};
    std::atomic<bool> disconnected{false};
    std::atomic<int32_t> extHwLatencyMs{45};
    std::atomic<float> lastHwLatencyMs{0.0f};
    std::atomic<bool> ditherEnabled{true};
    std::atomic<float> dvcHeadroomDb{0.0f};

    bool wantExclusive = true;
    int32_t reqOutRate = 0;
    int32_t burstMult = 8;

    DeckLane lanes[2];

    // Triple-buffered DSP snapshot (control writes -> atomic swap -> RT reads)
    DspSnapshot snapSlots[3];
    int32_t writerSlot = 0;
    std::atomic<int32_t> sharedSlot{1};
    int32_t rtSlot = 2;
    std::atomic<bool> snapDirty{false};
    MasterDspParams lastParams;
    bool hasLastParams = false;

    MasterDsp masterDsp;
    DspTelemetry telemetry;
    int32_t rtPreparedRate = 0;

    // Post-DSP lock-free spectrum ring
    std::atomic<bool> specEnabled{false};
    float specRing[kSpecCap] = {};
    std::atomic<uint32_t> specWrite{0};
    std::atomic<uint32_t> specRead{0};

    // Fast xorshift64* for TPDF dithering (RT-only)
    uint64_t rngState = 0x2545F4914F6CDD1DULL;

    inline double nextTpdfLsb() {
        auto nextU = [&]() -> double {
            uint64_t x = rngState;
            x ^= x >> 12; x ^= x << 25; x ^= x >> 27;
            rngState = x;
            return static_cast<double>((x * 2685821657736338717ULL) >> 32) / 4294967296.0 - 0.5;
        };
        return nextU() - nextU();
    }

    static aaudio_data_callback_result_t dataCallback(AAudioStream*, void* userData, void* audioData, int32_t numFrames) {
        auto* self = static_cast<MasterAudioEngine*>(userData);
        self->renderInterleaved(audioData, numFrames, self->isFloat.load(std::memory_order_relaxed));
        return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }

    static void errorCallback(AAudioStream*, void* userData, aaudio_result_t error) {
        if (error != AAUDIO_OK) {
            static_cast<MasterAudioEngine*>(userData)->disconnected.store(true, std::memory_order_release);
        }
    }

    void publishDspLocked(int32_t sr) {
        snapSlots[writerSlot].buildFrom(lastParams, static_cast<double>(std::max(8000, sr)));
        ditherEnabled.store(lastParams.ditherEnabled, std::memory_order_relaxed);
        writerSlot = sharedSlot.exchange(writerSlot, std::memory_order_acq_rel);
        snapDirty.store(true, std::memory_order_release);
    }

    void updateMasterDsp(const MasterDspParams& p) {
        std::lock_guard<std::mutex> g(dspMtx);
        lastParams = p;
        hasLastParams = true;
        publishDspLocked(actualSampleRate.load(std::memory_order_acquire));
    }

    bool renderLane(DeckLane& ln, double* outL, double* outR, int32_t nFrames, int32_t outSr, double& outLufsGain) {
        if (!ln.rtEnabled.load(std::memory_order_acquire) || !ln.playing.load(std::memory_order_acquire)) {
            return false;
        }
        ln.rtBusy.store(true, std::memory_order_seq_cst);
        if (!ln.rtEnabled.load(std::memory_order_seq_cst) || !ln.playing.load(std::memory_order_acquire)) {
            ln.rtBusy.store(false, std::memory_order_release);
            return false;
        }

        const uint32_t req = ln.flushReqEpoch.load(std::memory_order_acquire);
        if (req != ln.flushAckEpoch.load(std::memory_order_relaxed)) {
            const uint64_t target = ln.flushTargetFrame.load(std::memory_order_acquire);
            if (ln.flushReqEpoch.load(std::memory_order_acquire) != req) {
                ln.rtBusy.store(false, std::memory_order_release);
                return false;
            }
            ln.readFrame.store(target, std::memory_order_release);
            ln.fracPos = 0.0;
            ln.histPos = 0;
            std::memset(ln.histL, 0, sizeof(ln.histL));
            std::memset(ln.histR, 0, sizeof(ln.histR));
            ln.lastOutL = ln.lastOutR = 0.0;
            ln.fadeInPos = 0;
            ln.braking = false;
            ln.brakePhase = 0.0;
            ln.djFx.resetRuntime();
            ln.flushAckEpoch.store(req, std::memory_order_release);
        }

        const uint32_t bEp = ln.brakeTriggerEpoch.load(std::memory_order_acquire);
        if (bEp != ln.seenBrakeEpoch) {
            ln.seenBrakeEpoch = bEp;
            const int32_t bMs = ln.brakeDurationMs.load(std::memory_order_relaxed);
            if (bMs > 40) {
                ln.braking = true;
                ln.brakePhase = 0.0;
                ln.brakeInc = 1.0 / std::max(256.0, (static_cast<double>(bMs) / 1000.0) * static_cast<double>(outSr));
                ln.brakeStartFrames = 0;
                ln.brakeStartL = ln.lastOutL;
                ln.brakeStartR = ln.lastOutR;
            } else {
                ln.braking = false;
                ln.brakePhase = 0.0;
            }
        }

        const double tgtVol = std::clamp<double>(ln.targetVolume.load(std::memory_order_relaxed), 0.0, 1.0);
        const double tgtLufs = std::clamp<double>(ln.targetLufsGain.load(std::memory_order_relaxed), 0.1, 2.0);
        const float sp = std::clamp(ln.speed.load(std::memory_order_relaxed), 0.5f, 2.0f);
        const double step = (static_cast<double>(ln.inputSampleRate) / static_cast<double>(std::max(8000, outSr))) * static_cast<double>(sp);
        const bool directCopy = !ln.braking && std::abs(step - 1.0) < 1e-5 && std::abs(ln.fracPos) < 1e-5;

        uint64_t r = ln.readFrame.load(std::memory_order_relaxed);
        const uint64_t w = ln.writeFrame.load(std::memory_order_acquire);
        if (ln.snapGainOnStart.exchange(false, std::memory_order_acq_rel)) {
            ln.curVolume = tgtVol;
            ln.curLufsGain = tgtLufs;
        }
        double vol = ln.curVolume;
        double lufs = ln.curLufsGain;
        const double volStep = 1.0 / std::max(64.0, 0.012 * static_cast<double>(outSr));
        const double lufsSmooth = 1.0 - std::exp(-1.0 / (0.015 * static_cast<double>(outSr)));
        bool contributed = false;

        if (directCopy) {
            for (int32_t f = 0; f < nFrames; ++f) {
                if (std::abs(tgtVol - vol) <= volStep) vol = tgtVol;
                else vol += (tgtVol > vol ? volStep : -volStep);
                lufs += lufsSmooth * (tgtLufs - lufs);

                double sL, sR;
                if (r < w) {
                    const size_t idx = static_cast<size_t>(r & kRingMask);
                    const float fL = ln.ringL[idx];
                    const float fR = ln.ringR[idx];
                    ln.histL[ln.histPos] = fL;
                    ln.histL[ln.histPos + kMaxTaps] = fL;
                    ln.histR[ln.histPos] = fR;
                    ln.histR[ln.histPos + kMaxTaps] = fR;
                    ln.histPos = (ln.histPos + 1) & kHistMask;
                    sL = static_cast<double>(fL);
                    sR = static_cast<double>(fR);
                    ln.lastOutL = sL; ln.lastOutR = sR;
                    ++r;
                    contributed = true;
                } else {
                    ln.lastOutL *= 0.96; ln.lastOutR *= 0.96;
                    sL = ln.lastOutL; sR = ln.lastOutR;
                }
                double fade = 1.0;
                if (ln.fadeInPos < ln.fadeInLen) {
                    fade = static_cast<double>(ln.fadeInPos++) / static_cast<double>(ln.fadeInLen);
                }
                const double g = vol * lufs * fade;
                outL[f] = sL * g;
                outR[f] = sR * g;
            }
        } else {
            const int32_t taps = ln.sincTaps;
            const int32_t phases = ln.sincPhases;
            const float* tbl = (sp > 1.001f) ? ln.sincPitch.data() : ln.sincNom.data();
            double pos = ln.fracPos;

            for (int32_t f = 0; f < nFrames; ++f) {
                if (std::abs(tgtVol - vol) <= volStep) vol = tgtVol;
                else vol += (tgtVol > vol ? volStep : -volStep);
                lufs += lufsSmooth * (tgtLufs - lufs);

                while (pos >= 1.0 && r < w) {
                    const size_t idx = static_cast<size_t>(r & kRingMask);
                    const float fL = ln.ringL[idx];
                    const float fR = ln.ringR[idx];
                    ln.histL[ln.histPos] = fL;
                    ln.histL[ln.histPos + kMaxTaps] = fL;
                    ln.histR[ln.histPos] = fR;
                    ln.histR[ln.histPos + kMaxTaps] = fR;
                    ln.histPos = (ln.histPos + 1) & kHistMask;
                    ++r;
                    pos -= 1.0;
                }

                double brkSpeed = 1.0;
                double brkGain = 1.0;
                if (ln.braking) {
                    const double u = std::min(1.0, ln.brakePhase);
                    brkSpeed = (u < 1.0) ? std::pow(1.0 - u, 1.65) : 0.0;
                    if (u > 0.80) brkGain = std::max(0.0, 1.0 - (u - 0.80) / 0.20);
                    ln.brakePhase = std::min(1.0, ln.brakePhase + ln.brakeInc);
                }
                double sL, sR;
                if (r < w && brkGain > 0.0) {
                    const double phF = std::clamp(pos, 0.0, 1.0) * static_cast<double>(phases);
                    const int32_t p0 = std::min(static_cast<int32_t>(phF), phases - 1);
                    const float a = static_cast<float>(phF - static_cast<double>(p0));
                    const float* w0 = tbl + static_cast<size_t>(p0) * static_cast<size_t>(taps);
                    const float* w1 = w0 + taps;
                    const int32_t base = (ln.histPos - taps) & kHistMask;
                    const float* hL = ln.histL + base;
                    const float* hR = ln.histR + base;

                    float accL = 0.0f, accR = 0.0f;
                    sincDotStereo(hL, hR, w0, w1, taps, a, accL, accR);
                    sL = static_cast<double>(accL); sR = static_cast<double>(accR);
                    if (ln.braking && ln.brakeStartFrames < 32) {
                        const double bf = static_cast<double>(ln.brakeStartFrames++) / 32.0;
                        sL = ln.brakeStartL * (1.0 - bf) + sL * bf;
                        sR = ln.brakeStartR * (1.0 - bf) + sR * bf;
                    }
                    ln.lastOutL = sL; ln.lastOutR = sR;
                    pos += step * brkSpeed;
                    contributed = true;
                } else {
                    ln.lastOutL *= 0.96; ln.lastOutR *= 0.96;
                    sL = brkGain > 0.0 ? ln.lastOutL : 0.0;
                    sR = brkGain > 0.0 ? ln.lastOutR : 0.0;
                }
                double fade = 1.0;
                if (ln.fadeInPos < ln.fadeInLen) {
                    fade = static_cast<double>(ln.fadeInPos++) / static_cast<double>(ln.fadeInLen);
                }
                const double g = vol * lufs * fade * brkGain;
                outL[f] = sL * g;
                outR[f] = sR * g;
            }
            ln.fracPos = pos;
        }

        ln.curVolume = vol;
        ln.curLufsGain = lufs;
        ln.readFrame.store(r, std::memory_order_release);

        if (contributed) {
            ln.djFx.processBlock(outL, outR, nFrames, ln.fxTargets);
            outLufsGain = lufs;
        } else if (ln.djFx.hasActiveTail()) {
            std::memset(outL, 0, static_cast<size_t>(nFrames) * sizeof(double));
            std::memset(outR, 0, static_cast<size_t>(nFrames) * sizeof(double));
            ln.djFx.processBlock(outL, outR, nFrames, ln.fxTargets);
            outLufsGain = lufs;
            contributed = true;
        }
        ln.rtBusy.store(false, std::memory_order_release);
        return contributed;
    }

    void renderInterleaved(void* audioData, int32_t numFrames, bool outFloat) {
        const int32_t outSr = actualSampleRate.load(std::memory_order_acquire);
        if (rtPreparedRate != outSr) {
            rtPreparedRate = outSr;
            masterDsp.prepare(outSr);
            if (snapDirty.exchange(false, std::memory_order_acq_rel)) {
                rtSlot = sharedSlot.exchange(rtSlot, std::memory_order_acq_rel);
            }
            masterDsp.applySnapshot(snapSlots[rtSlot]);
        } else if (snapDirty.exchange(false, std::memory_order_acq_rel)) {
            rtSlot = sharedSlot.exchange(rtSlot, std::memory_order_acq_rel);
            masterDsp.applySnapshot(snapSlots[rtSlot]);
        }

        double lane0L[kChunkFrames], lane0R[kChunkFrames];
        double lane1L[kChunkFrames], lane1R[kChunkFrames];
        double mixL[kChunkFrames], mixR[kChunkFrames];
        float specTmp[kChunkFrames];
        const bool doSpec = specEnabled.load(std::memory_order_relaxed);
        const bool doDither = !outFloat && ditherEnabled.load(std::memory_order_relaxed);
        const bool allowFloatHeadroom = outFloat && fxBypass.load(std::memory_order_relaxed) && !isExclusive.load(std::memory_order_relaxed);
        const double activeDvcHeadroomDb = allowFloatHeadroom
            ? std::clamp(static_cast<double>(dvcHeadroomDb.load(std::memory_order_relaxed)), 0.0, 18.0)
            : 0.0;

        int32_t offset = 0;
        while (offset < numFrames) {
            const int32_t n = std::min(kChunkFrames, numFrames - offset);
            double lufs0 = 1.0, lufs1 = 1.0;
            const bool c0 = renderLane(lanes[0], lane0L, lane0R, n, outSr, lufs0);
            const bool c1 = renderLane(lanes[1], lane1L, lane1R, n, outSr, lufs1);
            const int32_t activeCount = (c0 ? 1 : 0) + (c1 ? 1 : 0);

            if (c0 && c1) {
                for (int32_t f = 0; f < n; ++f) {
                    mixL[f] = lane0L[f] + lane1L[f];
                    mixR[f] = lane0R[f] + lane1R[f];
                }
            } else if (c0) {
                std::memcpy(mixL, lane0L, static_cast<size_t>(n) * sizeof(double));
                std::memcpy(mixR, lane0R, static_cast<size_t>(n) * sizeof(double));
            } else if (c1) {
                std::memcpy(mixL, lane1L, static_cast<size_t>(n) * sizeof(double));
                std::memcpy(mixR, lane1R, static_cast<size_t>(n) * sizeof(double));
            } else {
                std::memset(mixL, 0, static_cast<size_t>(n) * sizeof(double));
                std::memset(mixR, 0, static_cast<size_t>(n) * sizeof(double));
            }

            double inHeadroomDb = 0.0;
            if (activeCount == 1) {
                const double g = c0 ? lufs0 : lufs1;
                if (g < 0.995) inHeadroomDb = -20.0 * std::log10(std::max(0.1, g));
            }

            const bool inputBoosted = (c0 && lufs0 > 1.005) || (c1 && lufs1 > 1.005);
            masterDsp.processBlock(mixL, mixR, n, activeCount, inHeadroomDb, activeDvcHeadroomDb, doSpec ? specTmp : nullptr, telemetry, inputBoosted);

            if (doSpec) {
                uint32_t sw = specWrite.load(std::memory_order_relaxed);
                for (int32_t f = 0; f < n; ++f) {
                    specRing[(sw++) & kSpecMask] = specTmp[f];
                }
                specWrite.store(sw, std::memory_order_release);
            }

            if (outFloat) {
                const double outClamp = allowFloatHeadroom ? std::clamp(masterDsp.currentDvcScale(), 1.0, 8.0) : 1.0;
                auto* dst = static_cast<float*>(audioData) + static_cast<size_t>(offset) * 2U;
                for (int32_t f = 0; f < n; ++f) {
                    const double vl = std::isfinite(mixL[f]) ? mixL[f] : 0.0;
                    const double vr = std::isfinite(mixR[f]) ? mixR[f] : 0.0;
                    dst[f * 2]     = static_cast<float>(std::clamp(vl, -outClamp, outClamp));
                    dst[f * 2 + 1] = static_cast<float>(std::clamp(vr, -outClamp, outClamp));
                }
            } else {
                auto* dst = static_cast<int16_t*>(audioData) + static_cast<size_t>(offset) * 2U;
                for (int32_t f = 0; f < n; ++f) {
                    const double vl = std::clamp(std::isfinite(mixL[f]) ? mixL[f] : 0.0, -1.0, 1.0);
                    const double vr = std::clamp(std::isfinite(mixR[f]) ? mixR[f] : 0.0, -1.0, 1.0);
                    const double dl = doDither ? nextTpdfLsb() : 0.0;
                    const double dr = doDither ? nextTpdfLsb() : 0.0;
                    dst[f * 2]     = static_cast<int16_t>(std::clamp<long>(std::lround(vl * 32767.0 + dl), -32768L, 32767L));
                    dst[f * 2 + 1] = static_cast<int16_t>(std::clamp<long>(std::lround(vr * 32767.0 + dr), -32768L, 32767L));
                }
            }
            offset += n;
        }
    }
    void closeStreamLocked() {
        if (stream) {
            AAudioStream_requestStop(stream);
            AAudioStream_close(stream);
            stream = nullptr;
        }
        activeDeviceId.store(0, std::memory_order_release);
        sessionId.store(0, std::memory_order_release);
        isExclusive.store(false, std::memory_order_release);
        disconnected.store(false, std::memory_order_release);
    }

    bool openAAudioStreamLocked(int32_t hintInRate, bool nextFxBypass, bool nextWantExcl, int32_t nextOutRate, int32_t nextBurstMult) {
        closeStreamLocked();
        fxBypass.store(nextFxBypass, std::memory_order_release);
        wantExclusive = nextWantExcl;
        reqOutRate = nextOutRate;
        burstMult = nextBurstMult;

        auto tryOpen = [&](int32_t sr, aaudio_format_t fmt, bool useExcl, int32_t devId, bool allowGameBypass) -> bool {
            AAudioStreamBuilder* builder = nullptr;
            if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK || !builder) return false;
            AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
            if (devId > 0) AAudioStreamBuilder_setDeviceId(builder, devId);
            AAudioStreamBuilder_setSharingMode(builder, useExcl ? AAUDIO_SHARING_MODE_EXCLUSIVE : AAUDIO_SHARING_MODE_SHARED);
            AAudioStreamBuilder_setPerformanceMode(builder, useExcl ? AAUDIO_PERFORMANCE_MODE_LOW_LATENCY : AAUDIO_PERFORMANCE_MODE_NONE);
            AAudioStreamBuilder_setChannelCount(builder, 2);
            AAudioStreamBuilder_setFormat(builder, fmt);
            if (sr > 0) AAudioStreamBuilder_setSampleRate(builder, sr);

            const bool bypass = fxBypass.load(std::memory_order_relaxed);
            const bool gameBypass = bypass && !useExcl && allowGameBypass;
            if (auto fn = reinterpret_cast<SetUsageFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setUsage"))) {
                fn(builder, gameBypass ? kUsageGame : kUsageMedia);
            }
            if (auto fn = reinterpret_cast<SetContentTypeFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setContentType"))) {
                fn(builder, gameBypass ? kContentTypeSonification : kContentTypeMusic);
            }
            if (auto fn = reinterpret_cast<SetSessionIdFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setSessionId"))) {
                fn(builder, (bypass && allowGameBypass) ? kSessionIdNone : kSessionIdAllocate);
            }
            if (auto fn = reinterpret_cast<SetSpatialFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setSpatializationBehavior"))) fn(builder, kSpatialNever);

            AAudioStreamBuilder_setDataCallback(builder, &MasterAudioEngine::dataCallback, this);
            AAudioStreamBuilder_setErrorCallback(builder, &MasterAudioEngine::errorCallback, this);

            AAudioStream* s = nullptr;
            const aaudio_result_t res = AAudioStreamBuilder_openStream(builder, &s);
            AAudioStreamBuilder_delete(builder);
            if (res != AAUDIO_OK || !s) return false;

            const bool gotExcl = (AAudioStream_getSharingMode(s) == AAUDIO_SHARING_MODE_EXCLUSIVE);
            if (useExcl && !gotExcl) {
                AAudioStream_close(s);
                return false;
            }

            stream = s;
            activeDeviceId.store(AAudioStream_getDeviceId(s), std::memory_order_release);
            const int32_t openedSr = AAudioStream_getSampleRate(s);
            actualSampleRate.store(openedSr, std::memory_order_release);
            if (rtPreparedRate != openedSr) {
                rtPreparedRate = openedSr;
                masterDsp.prepare(openedSr);
            }
            isFloat.store(AAudioStream_getFormat(s) == AAUDIO_FORMAT_PCM_FLOAT, std::memory_order_release);
            isExclusive.store(gotExcl, std::memory_order_release);
            if (auto fn = reinterpret_cast<GetSessionIdFn>(dlsym(RTLD_DEFAULT, "AAudioStream_getSessionId"))) {
                sessionId.store(fn(s), std::memory_order_release);
            }

            const int32_t burst = AAudioStream_getFramesPerBurst(s);
            if (burst > 0) {
                const int32_t cap = AAudioStream_getBufferCapacityInFrames(s);
                const int32_t mult = gotExcl ? std::min(burstMult, 4) : burstMult;
                const int32_t targetBuf = std::min(cap, burst * mult);
                if (targetBuf > 0) AAudioStream_setBufferSizeInFrames(s, targetBuf);
            }
            disconnected.store(false, std::memory_order_release);
            return true;
        };

        auto tryOpenSequence = [&](int32_t devId, bool allowExcl, bool allowGameBypass) -> bool {
            bool ok = false;
            if (reqOutRate > 0) {
                if (allowExcl) {
                    ok = tryOpen(reqOutRate, AAUDIO_FORMAT_PCM_FLOAT, true, devId, allowGameBypass)
                      || tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_FLOAT, true, devId, allowGameBypass);
                }
                if (!ok) {
                    ok = tryOpen(reqOutRate, AAUDIO_FORMAT_PCM_FLOAT, false, devId, allowGameBypass)
                      || tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_FLOAT, false, devId, allowGameBypass)
                      || tryOpen(reqOutRate, AAUDIO_FORMAT_PCM_I16, false, devId, allowGameBypass)
                      || tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_I16, false, devId, allowGameBypass);
                }
            } else {
                if (allowExcl) {
                    ok = tryOpen(hintInRate, AAUDIO_FORMAT_PCM_FLOAT, true, devId, allowGameBypass)
                      || tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_FLOAT, true, devId, allowGameBypass);
                }
                if (!ok) {
                    ok = tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_FLOAT, false, devId, allowGameBypass)
                      || tryOpen(hintInRate, AAUDIO_FORMAT_PCM_FLOAT, false, devId, allowGameBypass)
                      || tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_I16, false, devId, allowGameBypass)
                      || tryOpen(hintInRate, AAUDIO_FORMAT_PCM_I16, false, devId, allowGameBypass);
                }
            }
            return ok;
        };

        const int32_t targetDev = preferredDeviceId.load(std::memory_order_acquire);
        bool ok = tryOpenSequence(targetDev, wantExclusive, true);
        if (!ok && fxBypass.load(std::memory_order_relaxed)) {
            ok = tryOpenSequence(targetDev, false, false);
        }
        if (!ok && targetDev > 0) {
            ok = tryOpenSequence(AAUDIO_UNSPECIFIED, wantExclusive, true);
            if (!ok && fxBypass.load(std::memory_order_relaxed)) {
                ok = tryOpenSequence(AAUDIO_UNSPECIFIED, false, false);
            }
        }
        if (!ok) {
            disconnected.store(true, std::memory_order_release);
        }
        return ok;
    }

    bool setPreferredDevice(int32_t devId, bool allowExclusive, bool forceReopen) {
        std::lock_guard<std::mutex> g(ctrlMtx);
        const int32_t cleanId = (devId > 0) ? devId : 0;
        const int32_t prevPref = preferredDeviceId.exchange(cleanId, std::memory_order_acq_rel);
        const bool prevExcl = wantExclusive;
        wantExclusive = allowExclusive;
        if (driverMode.load(std::memory_order_acquire) != 0 || stream == nullptr) {
            return false;
        }
        const int32_t curAct = activeDeviceId.load(std::memory_order_acquire);
        const bool needSwitch = forceReopen ||
            (cleanId > 0 && curAct != cleanId) ||
            (cleanId == 0 && prevPref != 0) ||
            (prevExcl != allowExclusive && isExclusive.load(std::memory_order_acquire) != allowExclusive) ||
            disconnected.load(std::memory_order_acquire);
        if (!needSwitch) return false;

        const bool anyPlaying = lanes[0].playing.load(std::memory_order_acquire) || lanes[1].playing.load(std::memory_order_acquire);
        const int32_t hintRate = lanes[0].configured.load(std::memory_order_acquire)
            ? lanes[0].inputSampleRate
            : (lanes[1].configured.load(std::memory_order_acquire) ? lanes[1].inputSampleRate : 48000);
        if (!openAAudioStreamLocked(hintRate, fxBypass.load(std::memory_order_relaxed), allowExclusive, reqOutRate, burstMult)) {
            return false;
        }
        const int32_t srNow = actualSampleRate.load(std::memory_order_acquire);
        syncRateDependentLocked(srNow);
        if (anyPlaying && stream) {
            AAudioStream_requestStart(stream);
        }
        return true;
    }

    void syncRateDependentLocked(int32_t srNow) {
        for (int l = 0; l < 2; ++l) {
            if (lanes[l].configured.load(std::memory_order_acquire)) {
                const bool wasOn = lanes[l].rtEnabled.load(std::memory_order_relaxed);
                lanes[l].suspendForReconfig();
                lanes[l].buildTablesLocked(srNow);
                lanes[l].djFx.prepare(srNow);
                lanes[l].rtEnabled.store(wasOn, std::memory_order_release);
            }
        }
        std::lock_guard<std::mutex> dg(dspMtx);
        if (hasLastParams) publishDspLocked(srNow);
    }

    jlong openLane(
        int32_t laneIdx, int32_t drvMode, int32_t inRate, int32_t outRate, int32_t inCh,
        bool nextFxBypass, bool nextWantExcl, bool highSinc, int32_t bufMs, int32_t bMult
    ) {
        std::lock_guard<std::mutex> g(ctrlMtx);
        const int32_t idx = (laneIdx == 1) ? 1 : 0;
        const int32_t other = 1 - idx;
        DeckLane& ln = lanes[idx];

        ln.playing.store(false, std::memory_order_release);
        ln.suspendForReconfig();

        ln.inputSampleRate = std::max(8000, inRate);
        ln.inputChannels = std::clamp(inCh, 1, 8);
        ln.bufferMs = std::clamp(bufMs, 80, 600);
        ln.sincTaps = highSinc ? 64 : 32;
        ln.sincPhases = highSinc ? 256 : 128;
        ln.sincBeta = highSinc ? 10.5 : 8.5;
        ln.sincBaseFc = highSinc ? 0.478 : 0.468;
        if (ln.ringL.size() != kRingFrames) {
            ln.ringL.assign(kRingFrames, 0.0f);
            ln.ringR.assign(kRingFrames, 0.0f);
        }
        ln.writeFrame.store(0, std::memory_order_relaxed);
        ln.readFrame.store(0, std::memory_order_relaxed);

        const int32_t prevDrv = driverMode.load(std::memory_order_relaxed);
        const bool otherPlaying = lanes[other].playing.load(std::memory_order_acquire);
        const int32_t clampedMult = std::clamp(bMult, 4, 16);

        if (drvMode == 1) {
            // AudioTrack pull mode: close any AAudio stream, let Kotlin AudioTrackRunner pull
            if (stream) closeStreamLocked();
            driverMode.store(1, std::memory_order_release);
            fxBypass.store(nextFxBypass, std::memory_order_release);
            reqOutRate = outRate;
            const int32_t srNow = (outRate > 0) ? outRate : actualSampleRate.load(std::memory_order_acquire);
            actualSampleRate.store(std::max(8000, srNow), std::memory_order_release);
            ln.resetRtStateLocked(srNow);
            ln.buildTablesLocked(srNow);
            ln.configured.store(true, std::memory_order_release);
            ln.rtEnabled.store(true, std::memory_order_release);
            syncRateDependentLocked(srNow);
            return static_cast<jlong>(idx + 1);
        }

        // AAudio mode
        driverMode.store(0, std::memory_order_release);
        const bool cfgChanged = (prevDrv != 0) ||
            (fxBypass.load(std::memory_order_relaxed) != nextFxBypass) ||
            (wantExclusive != nextWantExcl) ||
            (reqOutRate != outRate) ||
            (burstMult != clampedMult);
        const bool rateSwitch = (outRate == 0 && !otherPlaying && stream != nullptr &&
            isExclusive.load(std::memory_order_relaxed) &&
            actualSampleRate.load(std::memory_order_relaxed) != ln.inputSampleRate);
        const bool needOpen = (stream == nullptr) || disconnected.load(std::memory_order_acquire) ||
            (!otherPlaying && (cfgChanged || rateSwitch));

        if (needOpen) {
            if (!openAAudioStreamLocked(ln.inputSampleRate, nextFxBypass, nextWantExcl, outRate, clampedMult)) {
                ln.configured.store(false, std::memory_order_release);
                return 0L;
            }
            const int32_t srNow = actualSampleRate.load(std::memory_order_acquire);
            ln.resetRtStateLocked(srNow);
            ln.configured.store(true, std::memory_order_release);
            ln.rtEnabled.store(true, std::memory_order_release);
            syncRateDependentLocked(srNow);
            if (otherPlaying && stream) AAudioStream_requestStart(stream);
        } else {
            const int32_t srNow = actualSampleRate.load(std::memory_order_acquire);
            ln.resetRtStateLocked(srNow);
            ln.buildTablesLocked(srNow);
            ln.configured.store(true, std::memory_order_release);
            ln.rtEnabled.store(true, std::memory_order_release);
        }
        return static_cast<jlong>(idx + 1);
    }

    void configureExternalOutput(int32_t sr, bool flt) {
        std::lock_guard<std::mutex> g(ctrlMtx);
        const int32_t safeSr = std::max(8000, sr);
        const bool changed = (actualSampleRate.load(std::memory_order_acquire) != safeSr);
        isFloat.store(flt, std::memory_order_release);
        isExclusive.store(false, std::memory_order_release);
        if (changed) {
            syncRateDependentLocked(safeSr);
            actualSampleRate.store(safeSr, std::memory_order_release);
        }
    }

    bool reopenIfDisconnected(int32_t idx) {
        if (driverMode.load(std::memory_order_acquire) != 0) return false;
        if (!disconnected.load(std::memory_order_acquire)) return false;
        std::lock_guard<std::mutex> g(ctrlMtx);
        if (!disconnected.load(std::memory_order_acquire)) return true;
        const int32_t hintRate = lanes[idx].inputSampleRate;
        if (!openAAudioStreamLocked(hintRate, fxBypass.load(std::memory_order_relaxed), wantExclusive, reqOutRate, burstMult)) {
            return false;
        }
        const int32_t srNow = actualSampleRate.load(std::memory_order_acquire);
        syncRateDependentLocked(srNow);
        if ((lanes[0].playing.load(std::memory_order_acquire) || lanes[1].playing.load(std::memory_order_acquire)) && stream) {
            AAudioStream_requestStart(stream);
        }
        return true;
    }

    bool startLane(int32_t idx) {
        std::lock_guard<std::mutex> g(ctrlMtx);
        lanes[idx].playing.store(true, std::memory_order_release);
        if (driverMode.load(std::memory_order_acquire) != 0) return true;
        if (!stream || disconnected.load(std::memory_order_acquire)) {
            if (!openAAudioStreamLocked(lanes[idx].inputSampleRate, fxBypass.load(std::memory_order_relaxed), wantExclusive, reqOutRate, burstMult)) {
                return false;
            }
            syncRateDependentLocked(actualSampleRate.load(std::memory_order_acquire));
        }
        if (!stream) return false;
        const aaudio_stream_state_t st = AAudioStream_getState(stream);
        if (st == AAUDIO_STREAM_STATE_STARTED || st == AAUDIO_STREAM_STATE_STARTING) return true;
        if (st == AAUDIO_STREAM_STATE_PAUSING || st == AAUDIO_STREAM_STATE_STOPPING) {
            aaudio_stream_state_t nextSt = st;
            AAudioStream_waitForStateChange(stream, st, &nextSt, 120000000LL);
        }
        if (AAudioStream_requestStart(stream) == AAUDIO_OK) return true;
        disconnected.store(true, std::memory_order_release);
        if (!openAAudioStreamLocked(lanes[idx].inputSampleRate, fxBypass.load(std::memory_order_relaxed), wantExclusive, reqOutRate, burstMult)) {
            return false;
        }
        syncRateDependentLocked(actualSampleRate.load(std::memory_order_acquire));
        return stream && AAudioStream_requestStart(stream) == AAUDIO_OK;
    }

    void pauseLane(int32_t idx) {
        std::lock_guard<std::mutex> g(ctrlMtx);
        lanes[idx].playing.store(false, std::memory_order_release);
        if (driverMode.load(std::memory_order_acquire) == 0 && stream &&
            !lanes[0].playing.load(std::memory_order_acquire) &&
            !lanes[1].playing.load(std::memory_order_acquire)) {
            AAudioStream_requestPause(stream);
        }
    }

    void closeLane(int32_t idx) {
        std::lock_guard<std::mutex> g(ctrlMtx);
        DeckLane& ln = lanes[idx];
        ln.playing.store(false, std::memory_order_release);
        ln.suspendForReconfig();
        ln.configured.store(false, std::memory_order_release);
        ln.resetRtStateLocked(actualSampleRate.load(std::memory_order_acquire));
        if (!lanes[0].configured.load(std::memory_order_acquire) &&
            !lanes[1].configured.load(std::memory_order_acquire)) {
            closeStreamLocked();
        } else if (driverMode.load(std::memory_order_acquire) == 0 && stream &&
            !lanes[0].playing.load(std::memory_order_acquire) &&
            !lanes[1].playing.load(std::memory_order_acquire)) {
            AAudioStream_requestPause(stream);
        }
    }

    int32_t writePcmRaw(int32_t idx, const uint8_t* raw, int32_t frames, int32_t enc, size_t maxBytes) {
        if (!raw || frames <= 0 || maxBytes == 0 || enc < kEnc16 || enc > kEncFloat) return 0;
        DeckLane& ln = lanes[idx];
        if (!ln.configured.load(std::memory_order_acquire)) return 0;
        if (ln.ringL.size() < kRingFrames || ln.ringR.size() < kRingFrames) return 0;

        const int32_t ch = ln.inputChannels;
        const int32_t bps = (enc == kEnc16) ? 2 : ((enc == kEnc24Le || enc == kEnc24Be) ? 3 : 4);
        const int32_t fStride = ch * bps;
        if (fStride <= 0) return 0;
        const uint64_t availFrames = static_cast<uint64_t>(maxBytes / static_cast<size_t>(fStride));
        if (availFrames == 0) return 0;

        const uint64_t w = ln.writeFrame.load(std::memory_order_relaxed);
        const uint64_t r = ln.effectiveReadFrame();
        const uint64_t used = (w >= r) ? (w - r) : 0;
        const uint64_t freeFrames = (used < kRingFrames - 64) ? (kRingFrames - 64 - used) : 0;
        const uint64_t reqFrames = std::min<uint64_t>(static_cast<uint64_t>(frames), availFrames);
        const int32_t toWrite = static_cast<int32_t>(std::min<uint64_t>(freeFrames, reqFrames));
        if (toWrite <= 0) return 0;
        auto decodeOne = [&](const uint8_t* p) -> float {
            switch (enc) {
                case kEnc16: {
                    int16_t v; std::memcpy(&v, p, 2);
                    return static_cast<float>(v) * (1.0f / 32768.0f);
                }
                case kEnc24Le: {
                    const uint32_t u = static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) | (static_cast<uint32_t>(p[2]) << 16);
                    const int32_t v = (u & 0x800000U) ? (static_cast<int32_t>(u) - 0x1000000) : static_cast<int32_t>(u);
                    return static_cast<float>(v) * (1.0f / 8388608.0f);
                }
                case kEnc24Be: {
                    const uint32_t u = (static_cast<uint32_t>(p[0]) << 16) | (static_cast<uint32_t>(p[1]) << 8) | static_cast<uint32_t>(p[2]);
                    const int32_t v = (u & 0x800000U) ? (static_cast<int32_t>(u) - 0x1000000) : static_cast<int32_t>(u);
                    return static_cast<float>(v) * (1.0f / 8388608.0f);
                }
                case kEnc32Le: {
                    int32_t v; std::memcpy(&v, p, 4);
                    return static_cast<float>(static_cast<double>(v) / 2147483648.0);
                }
                case kEnc32Be: {
                    const uint32_t u = (static_cast<uint32_t>(p[0]) << 24) | (static_cast<uint32_t>(p[1]) << 16) | (static_cast<uint32_t>(p[2]) << 8) | static_cast<uint32_t>(p[3]);
                    int32_t v; std::memcpy(&v, &u, 4);
                    return static_cast<float>(static_cast<double>(v) / 2147483648.0);
                }
                default: {
                    float v; std::memcpy(&v, p, 4);
                    return std::isfinite(v) ? v : 0.0f;
                }
            }
        };

        for (int32_t f = 0; f < toWrite; ++f) {
            const uint8_t* fp = raw + static_cast<size_t>(f) * static_cast<size_t>(fStride);
            const size_t dst = static_cast<size_t>((w + static_cast<uint64_t>(f)) & kRingMask);
            float sL, sR;
            if (ch == 2) {
                sL = decodeOne(fp);
                sR = decodeOne(fp + bps);
            } else if (ch == 1) {
                sL = decodeOne(fp);
                sR = sL;
            } else if (ch == 6) {
                const float fl = decodeOne(fp);
                const float fr = decodeOne(fp + bps);
                const float fc = decodeOne(fp + bps * 2);
                const float lfe = decodeOne(fp + bps * 3);
                const float bl = decodeOne(fp + bps * 4);
                const float br = decodeOne(fp + bps * 5);
                sL = (fl + 0.70710678f * fc + 0.35f * lfe + 0.70710678f * bl) * 0.52f;
                sR = (fr + 0.70710678f * fc + 0.35f * lfe + 0.70710678f * br) * 0.52f;
            } else if (ch == 8) {
                const float fl = decodeOne(fp);
                const float fr = decodeOne(fp + bps);
                const float fc = decodeOne(fp + bps * 2);
                const float lfe = decodeOne(fp + bps * 3);
                const float bl = decodeOne(fp + bps * 4);
                const float br = decodeOne(fp + bps * 5);
                const float sl = decodeOne(fp + bps * 6);
                const float sr = decodeOne(fp + bps * 7);
                sL = (fl + 0.70710678f * fc + 0.35f * lfe + 0.60f * bl + 0.60f * sl) * 0.45f;
                sR = (fr + 0.70710678f * fc + 0.35f * lfe + 0.60f * br + 0.60f * sr) * 0.45f;
            } else if (ch == 4) {
                sL = (decodeOne(fp) + 0.70710678f * decodeOne(fp + bps * 2)) * 0.70710678f;
                sR = (decodeOne(fp + bps) + 0.70710678f * decodeOne(fp + bps * 3)) * 0.70710678f;
            } else if (ch == 3) {
                const float fc = decodeOne(fp + bps * 2);
                sL = (decodeOne(fp) + 0.70710678f * fc) * 0.70710678f;
                sR = (decodeOne(fp + bps) + 0.70710678f * fc) * 0.70710678f;
            } else {
                const float fl = decodeOne(fp);
                const float fr = decodeOne(fp + bps);
                const float fc = decodeOne(fp + bps * 2);
                float accL = fl + 0.70710678f * fc;
                float accR = fr + 0.70710678f * fc;
                for (int32_t c = 3; c < ch; ++c) {
                    const float sc = decodeOne(fp + static_cast<size_t>(bps) * static_cast<size_t>(c));
                    if ((c & 1) == 1) accL += 0.60f * sc; else accR += 0.60f * sc;
                }
                const float norm = 1.0f / (1.0f + 0.35f * static_cast<float>(ch - 2));
                sL = accL * norm;
                sR = accR * norm;
            }
            ln.ringL[dst] = sL;
            ln.ringR[dst] = sR;
        }
        ln.writeFrame.store(w + static_cast<uint64_t>(toWrite), std::memory_order_release);
        return toWrite;
    }

    double estimateHwLatencyMsLocked() {
        const int32_t outSr = std::max(8000, actualSampleRate.load(std::memory_order_acquire));
        if (driverMode.load(std::memory_order_acquire) != 0) {
            return static_cast<double>(std::clamp(extHwLatencyMs.load(std::memory_order_relaxed), 5, 400));
        }
        if (!stream) return 0.0;
        const int64_t hwWritten = AAudioStream_getFramesWritten(stream);
        int64_t tsFrame = 0, tsTimeNs = 0;
        if (AAudioStream_getTimestamp(stream, CLOCK_MONOTONIC, &tsFrame, &tsTimeNs) == AAUDIO_OK && tsTimeNs > 0) {
            struct timespec nowTs{};
            clock_gettime(CLOCK_MONOTONIC, &nowTs);
            const int64_t nowNs = static_cast<int64_t>(nowTs.tv_sec) * 1000000000LL + static_cast<int64_t>(nowTs.tv_nsec);
            const double est = (static_cast<double>(hwWritten - tsFrame) * 1000.0) / static_cast<double>(outSr)
                - static_cast<double>(nowNs - tsTimeNs) / 1000000.0;
            if (std::isfinite(est) && est >= 0.0 && est <= 800.0) return est;
        }
        const int64_t hwRead = AAudioStream_getFramesRead(stream);
        const int64_t hwPending = std::clamp<int64_t>(hwWritten - hwRead, 0, AAudioStream_getBufferSizeInFrames(stream));
        return (static_cast<double>(hwPending) * 1000.0) / static_cast<double>(outSr);
    }
};

MasterAudioEngine& engine() {
    static MasterAudioEngine inst;
    return inst;
}

inline int32_t laneFromHandle(jlong h) {
    return (h == 1L) ? 0 : ((h == 2L) ? 1 : -1);
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_com_aidj_app_NativeAudioEngine_openLane(
    JNIEnv*, jclass, jint lane, jint driverMode, jint inRate, jint outRate, jint inCh,
    jboolean fxBypass, jboolean exclusive, jboolean highSinc, jint bufMs, jint burstMult
) {
    return engine().openLane(lane, driverMode, inRate, outRate, inCh, fxBypass == JNI_TRUE, exclusive == JNI_TRUE, highSinc == JNI_TRUE, bufMs, burstMult);
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAudioEngine_startLane(JNIEnv*, jclass, jlong handle) {
    const int32_t idx = laneFromHandle(handle);
    return (idx >= 0 && engine().startLane(idx)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_pauseLane(JNIEnv*, jclass, jlong handle) {
    const int32_t idx = laneFromHandle(handle);
    if (idx >= 0) engine().pauseLane(idx);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_flushLane(JNIEnv*, jclass, jlong handle) {
    const int32_t idx = laneFromHandle(handle);
    if (idx >= 0) engine().lanes[idx].requestFlushLockFree();
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_closeLane(JNIEnv*, jclass, jlong handle) {
    const int32_t idx = laneFromHandle(handle);
    if (idx >= 0) engine().closeLane(idx);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_setLaneVolume(JNIEnv*, jclass, jlong handle, jfloat vol) {
    const int32_t idx = laneFromHandle(handle);
    if (idx < 0) return;
    auto& ln = engine().lanes[idx];
    const float v = std::clamp(vol, 0.0f, 1.0f);
    ln.targetVolume.store(v, std::memory_order_relaxed);
    if (!ln.playing.load(std::memory_order_acquire)) ln.snapGainOnStart.store(true, std::memory_order_release);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_setLaneLufsGain(JNIEnv*, jclass, jlong handle, jfloat gain) {
    const int32_t idx = laneFromHandle(handle);
    if (idx < 0) return;
    auto& ln = engine().lanes[idx];
    const float g = std::clamp(gain, 0.1f, 2.0f);
    ln.targetLufsGain.store(g, std::memory_order_relaxed);
    if (!ln.playing.load(std::memory_order_acquire)) ln.snapGainOnStart.store(true, std::memory_order_release);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_setLaneSpeed(JNIEnv*, jclass, jlong handle, jfloat sp) {
    const int32_t idx = laneFromHandle(handle);
    if (idx >= 0) engine().lanes[idx].speed.store(std::clamp(sp, 0.5f, 2.0f), std::memory_order_relaxed);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_setLaneFx(
    JNIEnv*, jclass, jint lane, jfloat bass, jfloat mid, jfloat high, jfloat hpfHz, jfloat lpfHz,
    jfloat dry, jfloat echoSend, jfloat echoWet, jfloat echoDelayMs, jfloat echoFb, jfloat filterQ,
    jfloat vocalDuck
) {
    const int32_t idx = (lane == 1) ? 1 : 0;
    auto& t = engine().lanes[idx].fxTargets;
    t.bassGain.store(bass, std::memory_order_relaxed);
    t.midGain.store(mid, std::memory_order_relaxed);
    t.highGain.store(high, std::memory_order_relaxed);
    t.hpfFreqHz.store(hpfHz, std::memory_order_relaxed);
    t.lpfFreqHz.store(lpfHz, std::memory_order_relaxed);
    t.dryGain.store(dry, std::memory_order_relaxed);
    t.echoSend.store(echoSend, std::memory_order_relaxed);
    t.echoWet.store(echoWet, std::memory_order_relaxed);
    t.echoDelayMs.store(echoDelayMs, std::memory_order_relaxed);
    t.echoFeedback.store(echoFb, std::memory_order_relaxed);
    t.filterQ.store(filterQ, std::memory_order_relaxed);
    t.vocalDuck.store(vocalDuck, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_resetLaneFx(JNIEnv*, jclass, jint lane) {
    auto& ln = engine().lanes[(lane == 1) ? 1 : 0];
    ln.brakeDurationMs.store(0, std::memory_order_relaxed);
    ln.brakeTriggerEpoch.fetch_add(1, std::memory_order_release);
    const bool hard = !ln.playing.load(std::memory_order_acquire);
    ln.fxTargets.resetNeutral(hard);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_triggerLaneBrake(JNIEnv*, jclass, jint lane, jint durationMs) {
    auto& ln = engine().lanes[(lane == 1) ? 1 : 0];
    ln.brakeDurationMs.store(std::clamp(durationMs, 0, 2500), std::memory_order_relaxed);
    ln.brakeTriggerEpoch.fetch_add(1, std::memory_order_release);
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAudioEngine_getFreeInputFrames(JNIEnv*, jclass, jlong handle) {
    const int32_t idx = laneFromHandle(handle);
    if (idx < 0) return 0;
    const auto& ln = engine().lanes[idx];
    const uint64_t w = ln.writeFrame.load(std::memory_order_relaxed);
    const uint64_t r = ln.effectiveReadFrame();
    const uint64_t used = (w >= r) ? (w - r) : 0;
    const uint64_t maxFill = std::clamp<uint64_t>(
        static_cast<uint64_t>(ln.inputSampleRate) * static_cast<uint64_t>(ln.bufferMs) / 1000ULL,
        4096ULL, kRingFrames - 4096ULL
    );
    if (used >= maxFill) return 0;
    return static_cast<jint>(maxFill - used);
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAudioEngine_writePcmBuffer(
    JNIEnv* env, jclass, jlong handle, jobject directBuf, jint byteOffset, jint frames, jint encId
) {
    const int32_t idx = laneFromHandle(handle);
    if (idx < 0 || !directBuf || byteOffset < 0 || frames <= 0) return 0;
    const jlong cap = env->GetDirectBufferCapacity(directBuf);
    if (cap <= 0 || static_cast<jlong>(byteOffset) >= cap) return 0;
    const auto* raw = static_cast<const uint8_t*>(env->GetDirectBufferAddress(directBuf));
    if (!raw) return 0;
    const size_t maxBytes = static_cast<size_t>(cap - static_cast<jlong>(byteOffset));
    return engine().writePcmRaw(idx, raw + byteOffset, frames, encId, maxBytes);
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAudioEngine_writePcmBytes(
    JNIEnv* env, jclass, jlong handle, jbyteArray data, jint byteOffset, jint frames, jint encId
) {
    const int32_t idx = laneFromHandle(handle);
    if (idx < 0 || !data || byteOffset < 0 || frames <= 0) return 0;
    const jsize arrLen = env->GetArrayLength(data);
    if (byteOffset >= arrLen) return 0;
    jbyte* ptr = env->GetByteArrayElements(data, nullptr);
    if (!ptr) return 0;
    const size_t maxBytes = static_cast<size_t>(arrLen - byteOffset);
    const int32_t written = engine().writePcmRaw(idx, reinterpret_cast<const uint8_t*>(ptr) + byteOffset, frames, encId, maxBytes);
    env->ReleaseByteArrayElements(data, ptr, JNI_ABORT);
    return written;
}

JNIEXPORT jlong JNICALL Java_com_aidj_app_NativeAudioEngine_getBufferedInputFrames(JNIEnv*, jclass, jlong handle) {
    const int32_t idx = laneFromHandle(handle);
    if (idx < 0) return 0L;
    auto& e = engine();
    const auto& ln = e.lanes[idx];
    const uint64_t w = ln.writeFrame.load(std::memory_order_relaxed);
    const uint64_t r = ln.effectiveReadFrame();
    const int64_t queued = (w >= r) ? static_cast<int64_t>(w - r) : 0;
    int64_t tailInput = 0;
    if (ln.playing.load(std::memory_order_acquire)) {
        double hwRaw;
        {
            std::unique_lock<std::mutex> g(e.ctrlMtx, std::try_to_lock);
            if (g.owns_lock()) { hwRaw = e.estimateHwLatencyMsLocked(); e.lastHwLatencyMs.store(static_cast<float>(hwRaw), std::memory_order_relaxed); }
            else hwRaw = static_cast<double>(e.lastHwLatencyMs.load(std::memory_order_relaxed));
        }
        const double hwMs = hwRaw + e.masterDsp.limiterLatencyMs();
        const double sp = static_cast<double>(std::clamp(ln.speed.load(std::memory_order_relaxed), 0.5f, 2.0f));
        tailInput = static_cast<int64_t>((hwMs * static_cast<double>(ln.inputSampleRate) * sp) / 1000.0);
    }
    return queued + tailInput;
}

JNIEXPORT jlong JNICALL Java_com_aidj_app_NativeAudioEngine_getQueuedInputFrames(JNIEnv*, jclass, jlong handle) {
    const int32_t idx = laneFromHandle(handle);
    if (idx < 0) return 0L;
    const auto& ln = engine().lanes[idx];
    const uint64_t w = ln.writeFrame.load(std::memory_order_relaxed);
    const uint64_t r = ln.effectiveReadFrame();
    return (w >= r) ? static_cast<jlong>(w - r) : 0L;
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAudioEngine_getHwLatencyMs(JNIEnv*, jclass) {
    auto& e = engine();
    double hwRaw;
    {
        std::unique_lock<std::mutex> g(e.ctrlMtx, std::try_to_lock);
        if (g.owns_lock()) { hwRaw = e.estimateHwLatencyMsLocked(); e.lastHwLatencyMs.store(static_cast<float>(hwRaw), std::memory_order_relaxed); }
        else hwRaw = static_cast<double>(e.lastHwLatencyMs.load(std::memory_order_relaxed));
    }
    return static_cast<jint>(std::clamp(hwRaw, 0.0, 800.0));
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAudioEngine_getActualSampleRate(JNIEnv*, jclass) {
    return engine().actualSampleRate.load(std::memory_order_acquire);
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAudioEngine_getSessionId(JNIEnv*, jclass) {
    return engine().sessionId.load(std::memory_order_acquire);
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAudioEngine_isFloatOutput(JNIEnv*, jclass) {
    return engine().isFloat.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAudioEngine_isExclusive(JNIEnv*, jclass) {
    return engine().isExclusive.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAudioEngine_isResampling(JNIEnv*, jclass, jlong handle) {
    const int32_t idx = laneFromHandle(handle);
    if (idx < 0) return JNI_FALSE;
    return (engine().lanes[idx].inputSampleRate != engine().actualSampleRate.load(std::memory_order_acquire)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAudioEngine_reopenIfDisconnected(JNIEnv*, jclass, jlong handle) {
    const int32_t idx = laneFromHandle(handle);
    return (idx >= 0 && engine().reopenIfDisconnected(idx)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAudioEngine_setPreferredDevice(
    JNIEnv*, jclass, jint deviceId, jboolean allowExclusive, jboolean forceReopen
) {
    return engine().setPreferredDevice(deviceId, allowExclusive == JNI_TRUE, forceReopen == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAudioEngine_getActiveDeviceId(JNIEnv*, jclass) {
    return engine().activeDeviceId.load(std::memory_order_acquire);
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAudioEngine_hasActivePlayingLane(JNIEnv*, jclass) {
    auto& e = engine();
    return (e.lanes[0].playing.load(std::memory_order_acquire) || e.lanes[1].playing.load(std::memory_order_acquire)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_configureExternalOutput(JNIEnv*, jclass, jint sr, jboolean isFlt) {
    engine().configureExternalOutput(sr, isFlt == JNI_TRUE);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_setExternalHwLatencyMs(JNIEnv*, jclass, jint ms) {
    engine().extHwLatencyMs.store(std::clamp(ms, 5, 400), std::memory_order_relaxed);
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAudioEngine_renderOutputFloats(JNIEnv* env, jclass, jfloatArray dst, jint frames) {
    if (!dst || frames <= 0) return 0;
    const int32_t safeFrames = std::min<int32_t>(frames, static_cast<int32_t>(env->GetArrayLength(dst) / 2));
    if (safeFrames <= 0) return 0;
    jfloat* ptr = env->GetFloatArrayElements(dst, nullptr);
    if (!ptr) return 0;
    engine().renderInterleaved(ptr, safeFrames, true);
    env->ReleaseFloatArrayElements(dst, ptr, 0);
    return safeFrames;
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAudioEngine_renderOutputShorts(JNIEnv* env, jclass, jshortArray dst, jint frames) {
    if (!dst || frames <= 0) return 0;
    const int32_t safeFrames = std::min<int32_t>(frames, static_cast<int32_t>(env->GetArrayLength(dst) / 2));
    if (safeFrames <= 0) return 0;
    jshort* ptr = env->GetShortArrayElements(dst, nullptr);
    if (!ptr) return 0;
    engine().renderInterleaved(ptr, safeFrames, false);
    env->ReleaseShortArrayElements(dst, ptr, 0);
    return safeFrames;
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_updateMasterDsp(
    JNIEnv* env, jclass,
    jboolean eqOn, jboolean toneOn, jboolean limOn, jboolean compOn, jboolean ditherOn,
    jint filterMode, jint autoPreampMode, jfloat limCeil, jfloat preampDb,
    jfloat bassDb, jfloat bassFreq, jfloat bassQ, jfloat trebleDb, jfloat trebleFreq, jfloat trebleQ,
    jfloat stereoWidth, jfloat balance, jfloat outBoostDb,
    jfloat compAtt, jfloat compRel, jfloat compRatio, jfloat compFreq, jfloat compThresh, jfloat compMakeup,
    jfloatArray bFreqs, jfloatArray bGains, jfloatArray bQs, jintArray bTypes, jintArray bChans
) {
    MasterDspParams p;
    p.eqEnabled = (eqOn == JNI_TRUE);
    p.toneEnabled = (toneOn == JNI_TRUE);
    p.limiterEnabled = (limOn == JNI_TRUE);
    p.compEnabled = (compOn == JNI_TRUE);
    p.ditherEnabled = (ditherOn == JNI_TRUE);
    p.filterMode = filterMode;
    p.autoPreampMode = autoPreampMode;
    p.limiterCeiling = static_cast<double>(limCeil);
    p.preampDb = static_cast<double>(preampDb);
    p.bassDb = static_cast<double>(bassDb);
    p.bassFreqHz = static_cast<double>(bassFreq);
    p.bassQ = static_cast<double>(bassQ);
    p.trebleDb = static_cast<double>(trebleDb);
    p.trebleFreqHz = static_cast<double>(trebleFreq);
    p.trebleQ = static_cast<double>(trebleQ);
    p.stereoWidth = static_cast<double>(stereoWidth);
    p.balance = static_cast<double>(balance);
    p.outputBoostDb = static_cast<double>(outBoostDb);
    p.compAttackMs = static_cast<double>(compAtt);
    p.compReleaseMs = static_cast<double>(compRel);
    p.compRatio = static_cast<double>(compRatio);
    p.compFreqHz = static_cast<double>(compFreq);
    p.compThreshDb = static_cast<double>(compThresh);
    p.compMakeupDb = static_cast<double>(compMakeup);

    int32_t n = 0;
    if (bFreqs && bGains && bQs && bTypes && bChans) {
        n = std::min<int32_t>(kMaxEqBands, std::min<int32_t>(
            std::min<int32_t>(env->GetArrayLength(bFreqs), env->GetArrayLength(bGains)),
            std::min<int32_t>(env->GetArrayLength(bQs), std::min<int32_t>(env->GetArrayLength(bTypes), env->GetArrayLength(bChans)))
        ));
    }
    p.bandCount = 0;
    if (n > 0) {
        jfloat* f = env->GetFloatArrayElements(bFreqs, nullptr);
        jfloat* g = env->GetFloatArrayElements(bGains, nullptr);
        jfloat* q = env->GetFloatArrayElements(bQs, nullptr);
        jint* t = env->GetIntArrayElements(bTypes, nullptr);
        jint* c = env->GetIntArrayElements(bChans, nullptr);
        if (f && g && q && t && c) {
            p.bandCount = n;
            for (int32_t i = 0; i < n; ++i) {
                p.bands[i] = {f[i], g[i], q[i], t[i], c[i]};
            }
        }
        if (f) env->ReleaseFloatArrayElements(bFreqs, f, JNI_ABORT);
        if (g) env->ReleaseFloatArrayElements(bGains, g, JNI_ABORT);
        if (q) env->ReleaseFloatArrayElements(bQs, q, JNI_ABORT);
        if (t) env->ReleaseIntArrayElements(bTypes, t, JNI_ABORT);
        if (c) env->ReleaseIntArrayElements(bChans, c, JNI_ABORT);
    }
    engine().updateMasterDsp(p);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_setSpectrumEnabled(JNIEnv*, jclass, jboolean enabled) {
    auto& e = engine();
    const bool on = (enabled == JNI_TRUE);
    if (!on) e.specRead.store(e.specWrite.load(std::memory_order_relaxed), std::memory_order_release);
    e.specEnabled.store(on, std::memory_order_release);
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAudioEngine_readSpectrumSamples(JNIEnv* env, jclass, jfloatArray dst, jint maxCount) {
    if (!dst || maxCount <= 0) return 0;
    const int32_t cap = std::min<int32_t>(maxCount, static_cast<int32_t>(env->GetArrayLength(dst)));
    if (cap <= 0) return 0;
    auto& e = engine();
    const uint32_t w = e.specWrite.load(std::memory_order_acquire);
    uint32_t r = e.specRead.load(std::memory_order_relaxed);
    uint32_t avail = w - r;
    if (avail == 0) return 0;
    if (avail > kSpecCap - 128U) { r = w - 2048U; avail = 2048U; }
    const int32_t toRead = static_cast<int32_t>(std::min<uint32_t>(avail, static_cast<uint32_t>(cap)));
    jfloat* out = env->GetFloatArrayElements(dst, nullptr);
    if (!out) return 0;
    for (int32_t i = 0; i < toRead; ++i) out[i] = e.specRing[(r + static_cast<uint32_t>(i)) & kSpecMask];
    env->ReleaseFloatArrayElements(dst, out, 0);
    e.specRead.store(r + static_cast<uint32_t>(toRead), std::memory_order_release);
    return toRead;
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_setDvcHeadroomDb(JNIEnv*, jclass, jfloat headroomDb) {
    engine().dvcHeadroomDb.store(std::clamp(headroomDb, 0.0f, 18.0f), std::memory_order_relaxed);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAudioEngine_getTelemetry(JNIEnv* env, jclass, jfloatArray out4) {
    if (!out4 || env->GetArrayLength(out4) < 4) return;
    auto& t = engine().telemetry;
    jfloat vals[4] = {
        t.compGrDb.load(std::memory_order_relaxed),
        t.limGrDb.load(std::memory_order_relaxed),
        t.autoPreampCutDb.load(std::memory_order_relaxed),
        t.clipPeakDb.load(std::memory_order_relaxed)
    };
    env->SetFloatArrayRegion(out4, 0, 4, vals);
}

} // extern "C"
