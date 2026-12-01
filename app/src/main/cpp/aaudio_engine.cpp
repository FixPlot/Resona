#include <jni.h>
#include <aaudio/AAudio.h>
#include <dlfcn.h>
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <vector>
#include <time.h>

namespace {

using SetUsageFn = void (*)(AAudioStreamBuilder*, int32_t);
using SetContentTypeFn = void (*)(AAudioStreamBuilder*, int32_t);
using SetSessionIdFn = void (*)(AAudioStreamBuilder*, int32_t);
using SetSpatialFn = void (*)(AAudioStreamBuilder*, int32_t);
using GetSessionIdFn = int32_t (*)(AAudioStream*);

constexpr double kPi = 3.14159265358979323846;
constexpr int32_t kUsageMedia = 1;
constexpr int32_t kContentTypeMusic = 2;
constexpr int32_t kSessionIdNone = -1;
constexpr int32_t kSessionIdAllocate = 0;
constexpr int32_t kSpatialNever = 2;

constexpr uint64_t kRingFrames = 65536;
constexpr uint64_t kRingMask = kRingFrames - 1;
constexpr int32_t kMaxTaps = 64;
constexpr int32_t kHistMask = kMaxTaps - 1;
constexpr int32_t kMaxPhases = 256;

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
            row[m] = static_cast<float>(w);
            sum += w;
        }
        const float invSum = (std::abs(sum) > 1e-9) ? static_cast<float>(1.0 / sum) : 1.0f;
        for (int32_t m = 0; m < taps; ++m) row[m] *= invSum;
    }
}

struct LaneState {
    std::atomic<bool> configured{false};
    std::atomic<bool> playing{false};
    std::atomic_flag lock = ATOMIC_FLAG_INIT;

    int32_t inputSampleRate = 48000;
    int32_t inputChannels = 2;
    int32_t bufferMs = 240;
    int32_t sincTaps = 64;
    int32_t sincPhases = 256;
    double sincBeta = 10.5;
    double sincBaseFc = 0.478;

    std::vector<float> ring;      // stereo interleaved (kRingFrames * 2)
    std::vector<float> sincNom;   // exact nominal ratio (speed == 1.0)
    std::vector<float> sincPitch; // Tempo Match ratio (speed > 1.0)

    std::atomic<uint64_t> writeFrame{0};
    std::atomic<uint64_t> readFrame{0};
    std::atomic<float> targetVolume{1.0f};
    std::atomic<float> speed{1.0f};

    // Real-time callback state
    float curVolume = 1.0f;
    double fracPos = 0.0;
    float hist[kMaxTaps][2] = {};
    int32_t histPos = 0;
    float lastOut[2] = {};

    void acquireLock() { while (lock.test_and_set(std::memory_order_acquire)) {} }
    void releaseLock() { lock.clear(std::memory_order_release); }

    void resetRtState() {
        readFrame.store(writeFrame.load(std::memory_order_relaxed), std::memory_order_release);
        fracPos = 0.0;
        histPos = 0;
        std::memset(hist, 0, sizeof(hist));
        std::memset(lastOut, 0, sizeof(lastOut));
        curVolume = targetVolume.load(std::memory_order_relaxed);
    }

    void buildTables(int32_t outRate) {
        if (sincNom.size() < static_cast<size_t>(kMaxPhases + 1) * static_cast<size_t>(kMaxTaps)) {
            sincNom.assign(static_cast<size_t>(kMaxPhases + 1) * static_cast<size_t>(kMaxTaps), 0.0f);
            sincPitch.assign(static_cast<size_t>(kMaxPhases + 1) * static_cast<size_t>(kMaxTaps), 0.0f);
        }
        const double nomStep = static_cast<double>(inputSampleRate) / static_cast<double>(std::max(8000, outRate));
        buildKaiserSinc(sincNom, sincTaps, sincPhases, sincBeta, sincBaseFc, nomStep);
        buildKaiserSinc(sincPitch, sincTaps, sincPhases, sincBeta, sincBaseFc, nomStep * 1.07);
    }
};

struct MasterAAudio {
    std::mutex mtx;
    AAudioStream* stream = nullptr;
    std::atomic<int32_t> actualSampleRate{48000};
    std::atomic<int32_t> sessionId{0};
    int32_t reqOutRate = 0;
    int32_t burstMult = 8;
    std::atomic<bool> isFloat{true};
    std::atomic<bool> isExclusive{false};
    std::atomic<bool> dvcBypass{false};
    bool wantExclusive = true;
    std::atomic<float> dvcGainLinear{1.0f};
    std::atomic<float> dvcMaxLinear{1.0f};
    float curDvcGain = 1.0f;
    float curOutCeil = 1.0f;
    std::atomic<bool> disconnected{false};

    LaneState lanes[2];

    static aaudio_data_callback_result_t dataCallback(
        AAudioStream* /*s*/, void* userData, void* audioData, int32_t numFrames
    ) {
        return static_cast<MasterAAudio*>(userData)->render(audioData, numFrames);
    }

    static void errorCallback(
        AAudioStream* /*s*/, void* userData, aaudio_result_t error
    ) {
        if (error != AAUDIO_OK) {
            static_cast<MasterAAudio*>(userData)->disconnected.store(true, std::memory_order_release);
        }
    }

    inline void writeOutSample(void* audioData, int32_t idx, float v, float maxLin) const {
        if (!std::isfinite(v)) v = 0.0f;
        if (isFloat.load(std::memory_order_relaxed)) {
            static_cast<float*>(audioData)[idx] = std::clamp(v, -maxLin, maxLin);
        } else {
            v = std::clamp(v, -1.0f, 1.0f);
            int32_t iv = static_cast<int32_t>(std::lrintf(v * 32767.0f));
            static_cast<int16_t*>(audioData)[idx] = static_cast<int16_t>(std::clamp(iv, -32768, 32767));
        }
    }

    bool renderLane(LaneState& ln, float* mix, int32_t nFrames) {
        if (!ln.playing.load(std::memory_order_acquire) || !ln.configured.load(std::memory_order_acquire)) {
            return false;
        }
        if (ln.lock.test_and_set(std::memory_order_acquire)) return false;

        const float tgtVol = ln.targetVolume.load(std::memory_order_relaxed);
        const float sp = std::clamp(ln.speed.load(std::memory_order_relaxed), 0.5f, 2.0f);
        const double step = (static_cast<double>(ln.inputSampleRate) / static_cast<double>(std::max(8000, actualSampleRate.load(std::memory_order_relaxed)))) * static_cast<double>(sp);
        const bool directCopy = std::abs(step - 1.0) < 1e-5 && std::abs(ln.fracPos) < 1e-5;

        uint64_t r = ln.readFrame.load(std::memory_order_relaxed);
        const uint64_t w = ln.writeFrame.load(std::memory_order_acquire);
        float vol = ln.curVolume;
        const float volStep = 0.0022f;
        bool contributed = false;

        if (directCopy) {
            for (int32_t f = 0; f < nFrames; ++f) {
                if (std::abs(tgtVol - vol) <= volStep) vol = tgtVol;
                else vol += (tgtVol > vol ? volStep : -volStep);

                if (r < w) {
                    const size_t base = static_cast<size_t>(r & kRingMask) * 2U;
                    const float sL = ln.ring[base];
                    const float sR = ln.ring[base + 1];
                    ln.hist[ln.histPos][0] = sL; ln.hist[ln.histPos][1] = sR;
                    ln.lastOut[0] = sL; ln.lastOut[1] = sR;
                    mix[f * 2] += sL * vol;
                    mix[f * 2 + 1] += sR * vol;
                    ln.histPos = (ln.histPos + 1) & kHistMask;
                    ++r;
                    contributed = true;
                } else {
                    ln.lastOut[0] *= 0.95f; ln.lastOut[1] *= 0.95f;
                    mix[f * 2] += ln.lastOut[0] * vol;
                    mix[f * 2 + 1] += ln.lastOut[1] * vol;
                }
            }
        } else {
            const int32_t taps = ln.sincTaps;
            const int32_t phases = ln.sincPhases;
            const float* tbl = (sp > 1.001f) ? ln.sincPitch.data() : ln.sincNom.data();
            double pos = ln.fracPos;

            for (int32_t f = 0; f < nFrames; ++f) {
                if (std::abs(tgtVol - vol) <= volStep) vol = tgtVol;
                else vol += (tgtVol > vol ? volStep : -volStep);

                while (pos >= 1.0 && r < w) {
                    const size_t base = static_cast<size_t>(r & kRingMask) * 2U;
                    ln.hist[ln.histPos][0] = ln.ring[base];
                    ln.hist[ln.histPos][1] = ln.ring[base + 1];
                    ln.histPos = (ln.histPos + 1) & kHistMask;
                    ++r;
                    pos -= 1.0;
                }

                if (r < w) {
                    const double phF = std::clamp(pos, 0.0, 1.0) * static_cast<double>(phases);
                    const int32_t p0 = std::min(static_cast<int32_t>(phF), phases - 1);
                    const float a = static_cast<float>(phF - static_cast<double>(p0));
                    const float* w0 = tbl + static_cast<size_t>(p0) * static_cast<size_t>(taps);
                    const float* w1 = w0 + taps;
                    const int32_t newest = (ln.histPos - 1) & kHistMask;

                    float sL = 0.0f, sR = 0.0f;
                    for (int32_t m = 0; m < taps; ++m) {
                        const float coef = w0[m] + a * (w1[m] - w0[m]);
                        const int32_t hIdx = (newest - m) & kHistMask;
                        sL += ln.hist[hIdx][0] * coef;
                        sR += ln.hist[hIdx][1] * coef;
                    }
                    ln.lastOut[0] = sL; ln.lastOut[1] = sR;
                    mix[f * 2] += sL * vol;
                    mix[f * 2 + 1] += sR * vol;
                    pos += step;
                    contributed = true;
                } else {
                    ln.lastOut[0] *= 0.95f; ln.lastOut[1] *= 0.95f;
                    mix[f * 2] += ln.lastOut[0] * vol;
                    mix[f * 2 + 1] += ln.lastOut[1] * vol;
                }
            }
            ln.fracPos = pos;
        }

        ln.curVolume = vol;
        ln.readFrame.store(r, std::memory_order_release);
        ln.lock.clear(std::memory_order_release);
        return contributed;
    }

    aaudio_data_callback_result_t render(void* audioData, int32_t numFrames) {
        static constexpr int32_t kChunk = 256;
        float mix[kChunk * 2];
        int32_t offset = 0;
        while (offset < numFrames) {
            const int32_t n = std::min(kChunk, numFrames - offset);
            std::memset(mix, 0, static_cast<size_t>(n) * 2U * sizeof(float));
            int activeCount = 0;
            if (renderLane(lanes[0], mix, n)) activeCount++;
            if (renderLane(lanes[1], mix, n)) activeCount++;

            const bool dvcOn = (isFloat.load(std::memory_order_relaxed) && !isExclusive.load(std::memory_order_relaxed) && dvcBypass.load(std::memory_order_relaxed));
            const float tgtGain = dvcOn ? std::clamp(dvcGainLinear.load(std::memory_order_relaxed), 1.0f, 6.0f) : 1.0f;
            const float tgtCeil = dvcOn ? std::clamp(dvcMaxLinear.load(std::memory_order_relaxed), 1.0f, 16.0f) : 1.0f;
            const bool softMixGuard = (activeCount > 1);
            for (int32_t f = 0; f < n; ++f) {
                curDvcGain += 0.008f * (tgtGain - curDvcGain);
                const float kCeil = (tgtCeil < curOutCeil) ? 0.020f : 0.008f;
                curOutCeil += kCeil * (tgtCeil - curOutCeil);
                const float knee = curOutCeil * (softMixGuard ? 0.975f : 0.994f);
                const float span = std::max(0.004f, curOutCeil - knee);
                for (int ch = 0; ch < 2; ++ch) {
                    const int32_t i = f * 2 + ch;
                    float v = mix[i] * curDvcGain;
                    const float av = std::abs(v);
                    if (av > knee) {
                        v = std::copysign(knee + span * std::tanh((av - knee) / span), v);
                    }
                    writeOutSample(audioData, offset * 2 + i, v, curOutCeil);
                }
            }
            offset += n;
        }
        return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }

    void closeStreamLocked() {
        if (stream) {
            AAudioStream_requestStop(stream);
            AAudioStream_close(stream);
            stream = nullptr;
        }
        isExclusive.store(false, std::memory_order_release);
        disconnected.store(false, std::memory_order_release);
    }

    bool openStreamLocked(int32_t hintInRate, bool nextDvcBypass, bool nextWantExcl, int32_t nextOutRate, int32_t nextBurstMult) {
        closeStreamLocked();
        dvcBypass.store(nextDvcBypass, std::memory_order_release);
        wantExclusive = nextWantExcl; reqOutRate = nextOutRate; burstMult = nextBurstMult;

        auto tryOpen = [&](int32_t sr, aaudio_format_t fmt, bool useExcl) -> bool {
            AAudioStreamBuilder* builder = nullptr;
            if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK || !builder) return false;
            AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
            AAudioStreamBuilder_setSharingMode(builder, useExcl ? AAUDIO_SHARING_MODE_EXCLUSIVE : AAUDIO_SHARING_MODE_SHARED);
            AAudioStreamBuilder_setPerformanceMode(builder, useExcl ? AAUDIO_PERFORMANCE_MODE_LOW_LATENCY : AAUDIO_PERFORMANCE_MODE_NONE);
            AAudioStreamBuilder_setChannelCount(builder, 2);
            AAudioStreamBuilder_setFormat(builder, fmt);
            if (sr > 0) AAudioStreamBuilder_setSampleRate(builder, sr);

            if (auto fn = reinterpret_cast<SetUsageFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setUsage"))) fn(builder, kUsageMedia);
            if (auto fn = reinterpret_cast<SetContentTypeFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setContentType"))) fn(builder, kContentTypeMusic);
            if (auto fn = reinterpret_cast<SetSessionIdFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setSessionId"))) fn(builder, dvcBypass.load(std::memory_order_relaxed) ? kSessionIdNone : kSessionIdAllocate);
            if (auto fn = reinterpret_cast<SetSpatialFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setSpatializationBehavior"))) fn(builder, kSpatialNever);

            AAudioStreamBuilder_setDataCallback(builder, &MasterAAudio::dataCallback, this);
            AAudioStreamBuilder_setErrorCallback(builder, &MasterAAudio::errorCallback, this);

            AAudioStream* s = nullptr;
            aaudio_result_t res = AAudioStreamBuilder_openStream(builder, &s);
            AAudioStreamBuilder_delete(builder);
            if (res != AAUDIO_OK || !s) return false;

            const bool gotExcl = (AAudioStream_getSharingMode(s) == AAUDIO_SHARING_MODE_EXCLUSIVE);
            if (useExcl && !gotExcl) {
                AAudioStream_close(s);
                return false;
            }

            stream = s;
            actualSampleRate.store(AAudioStream_getSampleRate(s), std::memory_order_release);
            isFloat.store(AAudioStream_getFormat(s) == AAUDIO_FORMAT_PCM_FLOAT, std::memory_order_release);
            isExclusive.store(gotExcl, std::memory_order_release);
            if (auto fn = reinterpret_cast<GetSessionIdFn>(dlsym(RTLD_DEFAULT, "AAudioStream_getSessionId"))) sessionId.store(fn(s), std::memory_order_release);

            const int32_t burst = AAudioStream_getFramesPerBurst(s);
            if (burst > 0) {
                const int32_t cap = AAudioStream_getBufferCapacityInFrames(s);
                const int32_t mult = gotExcl ? std::min(burstMult, 4) : burstMult;
                const int32_t targetBuf = std::min(cap, burst * mult);
                if (targetBuf > 0) AAudioStream_setBufferSizeInFrames(s, targetBuf);
            }
            const bool dvcOn = (isFloat.load(std::memory_order_relaxed) && !gotExcl && dvcBypass.load(std::memory_order_relaxed));
            curDvcGain = dvcOn ? std::clamp(dvcGainLinear.load(std::memory_order_relaxed), 1.0f, 6.0f) : 1.0f;
            curOutCeil = dvcOn ? std::clamp(dvcMaxLinear.load(std::memory_order_relaxed), 1.0f, 16.0f) : 1.0f;
            disconnected.store(false, std::memory_order_release);
            return true;
        };

        const bool allowExcl = wantExclusive && !dvcBypass.load(std::memory_order_relaxed);
        bool ok = false;
        if (reqOutRate > 0) {
            if (allowExcl) {
                ok = tryOpen(reqOutRate, AAUDIO_FORMAT_PCM_FLOAT, true)
                  || tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_FLOAT, true);
            }
            if (!ok) {
                ok = tryOpen(reqOutRate, AAUDIO_FORMAT_PCM_FLOAT, false)
                  || tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_FLOAT, false)
                  || tryOpen(reqOutRate, AAUDIO_FORMAT_PCM_I16, false)
                  || tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_I16, false);
            }
        } else {
            // AUTO: in Exclusive try true native track rate first; in Shared try HAL native rate first to bypass AudioFlinger resampler
            if (allowExcl) {
                ok = tryOpen(hintInRate, AAUDIO_FORMAT_PCM_FLOAT, true)
                  || tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_FLOAT, true);
            }
            if (!ok) {
                ok = tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_FLOAT, false)
                  || tryOpen(hintInRate, AAUDIO_FORMAT_PCM_FLOAT, false)
                  || tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_I16, false)
                  || tryOpen(hintInRate, AAUDIO_FORMAT_PCM_I16, false);
            }
        }
        return ok;
    }

    jlong openLane(int32_t laneIdx, int32_t inRate, int32_t outRate, int32_t inCh, bool bypassDvc, bool wantExcl, bool highSinc, int32_t bufMs, int32_t bMult) {
        std::lock_guard<std::mutex> g(mtx);
        const int32_t idx = (laneIdx == 1) ? 1 : 0;
        const int32_t other = 1 - idx;
        LaneState& ln = lanes[idx];

        ln.playing.store(false, std::memory_order_release);
        ln.acquireLock();
        ln.inputSampleRate = std::max(8000, inRate);
        ln.inputChannels = std::clamp(inCh, 1, 8);
        ln.bufferMs = std::clamp(bufMs, 80, 600);
        ln.sincTaps = highSinc ? 64 : 32;
        ln.sincPhases = highSinc ? 256 : 128;
        ln.sincBeta = highSinc ? 10.5 : 8.5;
        ln.sincBaseFc = highSinc ? 0.478 : 0.468;
        if (ln.ring.size() != static_cast<size_t>(kRingFrames) * 2U) {
            ln.ring.assign(static_cast<size_t>(kRingFrames) * 2U, 0.0f);
        }
        ln.writeFrame.store(0, std::memory_order_relaxed);
        ln.readFrame.store(0, std::memory_order_relaxed);
        ln.resetRtState();
        ln.configured.store(true, std::memory_order_release);
        ln.releaseLock();

        const bool otherPlaying = lanes[other].playing.load(std::memory_order_acquire);
        const int32_t clampedMult = std::clamp(bMult, 4, 16);
        const bool cfgChanged = (dvcBypass.load(std::memory_order_relaxed) != bypassDvc) || (wantExclusive != wantExcl) || (reqOutRate != outRate) || (burstMult != clampedMult);
        const bool rateSwitch = (outRate == 0 && !otherPlaying && stream != nullptr && isExclusive.load(std::memory_order_relaxed) && actualSampleRate.load(std::memory_order_relaxed) != ln.inputSampleRate);
        const bool needOpen = (stream == nullptr) || disconnected.load(std::memory_order_acquire) || (!otherPlaying && (cfgChanged || rateSwitch));

        if (needOpen) {
            if (!openStreamLocked(ln.inputSampleRate, bypassDvc, wantExcl, outRate, clampedMult)) { ln.configured.store(false, std::memory_order_release); return 0L; }
            const int32_t srNow = actualSampleRate.load(std::memory_order_acquire);
            for (int l = 0; l < 2; ++l) if (lanes[l].configured.load(std::memory_order_acquire)) { lanes[l].acquireLock(); lanes[l].buildTables(srNow); lanes[l].releaseLock(); }
            if (otherPlaying && stream) AAudioStream_requestStart(stream);
        } else {
            ln.acquireLock(); ln.buildTables(actualSampleRate.load(std::memory_order_acquire)); ln.releaseLock();
        }
        return static_cast<jlong>(idx + 1);
    }

    bool reopenIfDisconnected(int32_t idx) {
        if (!disconnected.load(std::memory_order_acquire)) return false;
        std::lock_guard<std::mutex> g(mtx);
        if (!disconnected.load(std::memory_order_acquire)) return true;
        const int32_t hintRate = lanes[idx].inputSampleRate;
        if (!openStreamLocked(hintRate, dvcBypass.load(std::memory_order_relaxed), wantExclusive, reqOutRate, burstMult)) return false;
        const int32_t srNow = actualSampleRate.load(std::memory_order_acquire);
        for (int l = 0; l < 2; ++l) if (lanes[l].configured.load(std::memory_order_acquire)) { lanes[l].acquireLock(); lanes[l].buildTables(srNow); lanes[l].releaseLock(); }
        if ((lanes[0].playing.load(std::memory_order_acquire) || lanes[1].playing.load(std::memory_order_acquire)) && stream) {
            AAudioStream_requestStart(stream);
        }
        return true;
    }

    bool startLane(int32_t idx) {
        std::lock_guard<std::mutex> g(mtx);
        if (!stream) return false;
        lanes[idx].playing.store(true, std::memory_order_release);
        aaudio_stream_state_t st = AAudioStream_getState(stream);
        if (st == AAUDIO_STREAM_STATE_STARTED || st == AAUDIO_STREAM_STATE_STARTING) return true;
        if (st == AAUDIO_STREAM_STATE_PAUSING) {
            aaudio_stream_state_t nextSt = st;
            AAudioStream_waitForStateChange(stream, st, &nextSt, 40000000LL);
        }
        return AAudioStream_requestStart(stream) == AAUDIO_OK;
    }

    void pauseLane(int32_t idx) {
        std::lock_guard<std::mutex> g(mtx);
        lanes[idx].playing.store(false, std::memory_order_release);
        if (stream && !lanes[0].playing.load(std::memory_order_acquire) && !lanes[1].playing.load(std::memory_order_acquire)) {
            AAudioStream_requestPause(stream);
        }
    }

    void closeLane(int32_t idx) {
        std::lock_guard<std::mutex> g(mtx);
        LaneState& ln = lanes[idx];
        ln.playing.store(false, std::memory_order_release);
        ln.acquireLock();
        ln.configured.store(false, std::memory_order_release);
        ln.resetRtState();
        ln.releaseLock();
        if (!lanes[0].configured.load(std::memory_order_acquire) && !lanes[1].configured.load(std::memory_order_acquire)) {
            closeStreamLocked();
        } else if (stream && !lanes[0].playing.load(std::memory_order_acquire) && !lanes[1].playing.load(std::memory_order_acquire)) {
            AAudioStream_requestPause(stream);
        }
    }

    int32_t writeLaneFrames(int32_t idx, const float* inPtr, int32_t frames) {
        if (!inPtr || frames <= 0) return 0;
        LaneState& ln = lanes[idx];
        if (!ln.configured.load(std::memory_order_acquire)) return 0;
        const uint64_t w = ln.writeFrame.load(std::memory_order_relaxed);
        const uint64_t r = ln.readFrame.load(std::memory_order_acquire);
        const uint64_t used = (w >= r) ? (w - r) : 0;
        const uint64_t freeFrames = (used < kRingFrames - 64) ? (kRingFrames - 64 - used) : 0;
        const int32_t toWrite = static_cast<int32_t>(std::min<uint64_t>(freeFrames, static_cast<uint64_t>(frames)));
        if (toWrite <= 0) return 0;

        const int32_t inCh = ln.inputChannels;
        if (inCh == 2) {
            const uint64_t startIdx = w & kRingMask;
            const uint64_t firstChunk = std::min<uint64_t>(static_cast<uint64_t>(toWrite), kRingFrames - startIdx);
            std::memcpy(ln.ring.data() + startIdx * 2U, inPtr, static_cast<size_t>(firstChunk) * 2U * sizeof(float));
            if (firstChunk < static_cast<uint64_t>(toWrite)) {
                std::memcpy(ln.ring.data(), inPtr + firstChunk * 2U, static_cast<size_t>(static_cast<uint64_t>(toWrite) - firstChunk) * 2U * sizeof(float));
            }
        } else if (inCh == 1) {
            for (int32_t f = 0; f < toWrite; ++f) {
                const size_t dst = static_cast<size_t>((w + f) & kRingMask) * 2U;
                const float s = inPtr[f];
                ln.ring[dst] = s;
                ln.ring[dst + 1] = s;
            }
        } else {
            for (int32_t f = 0; f < toWrite; ++f) {
                const size_t dst = static_cast<size_t>((w + f) & kRingMask) * 2U;
                ln.ring[dst] = inPtr[f * inCh];
                ln.ring[dst + 1] = inPtr[f * inCh + 1];
            }
        }
        ln.writeFrame.store(w + static_cast<uint64_t>(toWrite), std::memory_order_release);
        return toWrite;
    }
};

MasterAAudio& master() {
    static MasterAAudio inst;
    return inst;
}

inline int32_t laneFromHandle(jlong h) {
    return (h == 1L) ? 0 : (h == 2L ? 1 : -1);
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_com_aidj_app_NativeAAudio_create(
    JNIEnv*, jclass, jint lane, jint inRate, jint outRate, jint channels,
    jboolean dvcBypass, jboolean exclusive, jboolean highSinc, jint bufMs, jint burstMult
) {
    return master().openLane(lane, inRate, outRate, channels, dvcBypass == JNI_TRUE, exclusive == JNI_TRUE, highSinc == JNI_TRUE, bufMs, burstMult);
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAAudio_start(JNIEnv*, jclass, jlong handle) {
    int32_t idx = laneFromHandle(handle);
    if (idx < 0) return JNI_FALSE;
    return master().startLane(idx) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAAudio_pause(JNIEnv*, jclass, jlong handle) {
    int32_t idx = laneFromHandle(handle);
    if (idx >= 0) master().pauseLane(idx);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAAudio_flush(JNIEnv*, jclass, jlong handle) {
    int32_t idx = laneFromHandle(handle);
    if (idx < 0) return;
    LaneState& ln = master().lanes[idx];
    ln.acquireLock();
    ln.resetRtState();
    ln.releaseLock();
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAAudio_setVolume(JNIEnv*, jclass, jlong handle, jfloat vol) {
    int32_t idx = laneFromHandle(handle);
    if (idx < 0) return;
    LaneState& ln = master().lanes[idx];
    float v = std::clamp(vol, 0.0f, 1.0f);
    ln.targetVolume.store(v, std::memory_order_relaxed);
    if (!ln.playing.load(std::memory_order_acquire)) { ln.acquireLock(); if (!ln.playing.load(std::memory_order_acquire)) ln.curVolume = v; ln.releaseLock(); }
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAAudio_setSpeed(JNIEnv*, jclass, jlong handle, jfloat sp) {
    int32_t idx = laneFromHandle(handle);
    if (idx >= 0) master().lanes[idx].speed.store(std::clamp(sp, 0.5f, 2.0f), std::memory_order_relaxed);
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAAudio_getFreeInputFrames(JNIEnv*, jclass, jlong handle) {
    int32_t idx = laneFromHandle(handle);
    if (idx < 0) return 0;
    LaneState& ln = master().lanes[idx];
    const uint64_t w = ln.writeFrame.load(std::memory_order_relaxed);
    const uint64_t r = ln.readFrame.load(std::memory_order_acquire);
    const uint64_t used = (w >= r) ? (w - r) : 0;
    const uint64_t maxFill = std::clamp<uint64_t>(static_cast<uint64_t>(ln.inputSampleRate) * static_cast<uint64_t>(ln.bufferMs) / 1000ULL, 4096ULL, kRingFrames - 4096ULL);
    if (used >= maxFill) return 0;
    const uint64_t freeFrames = (used < kRingFrames - 64) ? (kRingFrames - 64 - used) : 0;
    return static_cast<jint>(freeFrames);
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAAudio_writeFloats(
    JNIEnv* env, jclass, jlong handle, jfloatArray data, jint offsetFloats, jint frames
) {
    int32_t idx = laneFromHandle(handle);
    if (idx < 0 || !data || frames <= 0) return 0;
    jfloat* src = env->GetFloatArrayElements(data, nullptr);
    if (!src) return 0;
    int32_t written = master().writeLaneFrames(idx, src + offsetFloats, frames);
    env->ReleaseFloatArrayElements(data, src, JNI_ABORT);
    return written;
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAAudio_writeFloatBuffer(
    JNIEnv* env, jclass, jlong handle, jobject directBuf, jint byteOffset, jint frames
) {
    int32_t idx = laneFromHandle(handle);
    if (idx < 0 || !directBuf || frames <= 0) return 0;
    const auto* raw = static_cast<const uint8_t*>(env->GetDirectBufferAddress(directBuf));
    if (!raw) return 0;
    const auto* inPtr = reinterpret_cast<const float*>(raw + byteOffset);
    return master().writeLaneFrames(idx, inPtr, frames);
}

JNIEXPORT jlong JNICALL Java_com_aidj_app_NativeAAudio_getBufferedInputFrames(JNIEnv*, jclass, jlong handle) {
    int32_t idx = laneFromHandle(handle);
    if (idx < 0) return 0L;
    MasterAAudio& m = master();
    std::lock_guard<std::mutex> g(m.mtx);
    LaneState& ln = m.lanes[idx];
    const uint64_t w = ln.writeFrame.load(std::memory_order_relaxed);
    const uint64_t r = ln.readFrame.load(std::memory_order_acquire);
    const int64_t queued = (w >= r) ? static_cast<int64_t>(w - r) : 0;
    int64_t hwInput = 0;
    if (m.stream && ln.playing.load(std::memory_order_acquire)) {
        const int64_t hwW = AAudioStream_getFramesWritten(m.stream);
        const int64_t hwR = AAudioStream_getFramesRead(m.stream);
        const int64_t hwPending = std::clamp<int64_t>(hwW - hwR, 0, AAudioStream_getBufferSizeInFrames(m.stream));
        const double ratio = (static_cast<double>(ln.inputSampleRate) / static_cast<double>(std::max(8000, m.actualSampleRate.load(std::memory_order_acquire))))
                             * static_cast<double>(ln.speed.load(std::memory_order_relaxed));
        hwInput = static_cast<int64_t>(hwPending * ratio);
    }
    return queued + hwInput;
}

JNIEXPORT jlong JNICALL Java_com_aidj_app_NativeAAudio_getOutputLatencyMs(JNIEnv*, jclass, jlong handle) {
    int32_t idx = laneFromHandle(handle);
    if (idx < 0) return 0L;
    MasterAAudio& m = master();
    std::lock_guard<std::mutex> g(m.mtx);
    LaneState& ln = m.lanes[idx];
    const uint64_t w = ln.writeFrame.load(std::memory_order_relaxed);
    const uint64_t r = ln.readFrame.load(std::memory_order_acquire);
    const int64_t ringFrames = (w >= r) ? static_cast<int64_t>(w - r) : 0;
    const double sp = static_cast<double>(std::clamp(ln.speed.load(std::memory_order_relaxed), 0.5f, 2.0f));
    const double ringMs = (static_cast<double>(ringFrames) * 1000.0) / (static_cast<double>(std::max(8000, ln.inputSampleRate)) * sp);
    const int32_t outSr = std::max(8000, m.actualSampleRate.load(std::memory_order_acquire));
    const double sincMs = (outSr != ln.inputSampleRate) ? (static_cast<double>(ln.sincTaps) * 500.0 / static_cast<double>(std::max(8000, ln.inputSampleRate))) : 0.0;

    double hwMs = -1.0;
    if (m.stream && ln.playing.load(std::memory_order_acquire)) {
        const int64_t hwWritten = AAudioStream_getFramesWritten(m.stream);
        int64_t tsFrame = 0, tsTimeNs = 0;
        if (AAudioStream_getTimestamp(m.stream, CLOCK_MONOTONIC, &tsFrame, &tsTimeNs) == AAUDIO_OK && tsTimeNs > 0) {
            struct timespec nowTs{};
            clock_gettime(CLOCK_MONOTONIC, &nowTs);
            const int64_t nowNs = static_cast<int64_t>(nowTs.tv_sec) * 1000000000LL + static_cast<int64_t>(nowTs.tv_nsec);
            const double est = (static_cast<double>(hwWritten - tsFrame) * 1000.0) / static_cast<double>(outSr) - static_cast<double>(nowNs - tsTimeNs) / 1000000.0;
            if (std::isfinite(est) && est >= 0.0 && est <= 800.0) hwMs = est;
        }
        if (hwMs < 0.0) {
            const int64_t hwRead = AAudioStream_getFramesRead(m.stream);
            const int64_t hwPending = std::clamp<int64_t>(hwWritten - hwRead, 0, AAudioStream_getBufferSizeInFrames(m.stream));
            hwMs = (static_cast<double>(hwPending) * 1000.0) / static_cast<double>(outSr);
        }
    } else hwMs = 0.0;
    return static_cast<jlong>(std::clamp(ringMs + sincMs + hwMs, 0.0, 1500.0));
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAAudio_getActualSampleRate(JNIEnv*, jclass, jlong handle) {
    return (laneFromHandle(handle) >= 0) ? master().actualSampleRate.load(std::memory_order_acquire) : 0;
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAAudio_getSessionId(JNIEnv*, jclass, jlong handle) {
    return (laneFromHandle(handle) >= 0) ? master().sessionId.load(std::memory_order_acquire) : 0;
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAAudio_isFloatOutput(JNIEnv*, jclass, jlong handle) {
    return (laneFromHandle(handle) >= 0 && master().isFloat.load(std::memory_order_acquire)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAAudio_isExclusive(JNIEnv*, jclass, jlong handle) {
    return (laneFromHandle(handle) >= 0 && master().isExclusive.load(std::memory_order_acquire)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAAudio_isResampling(JNIEnv*, jclass, jlong handle) {
    int32_t idx = laneFromHandle(handle);
    if (idx < 0) return JNI_FALSE;
    return (master().lanes[idx].inputSampleRate != master().actualSampleRate.load(std::memory_order_acquire)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAAudio_reopenIfDisconnected(JNIEnv*, jclass, jlong handle) {
    int32_t idx = laneFromHandle(handle);
    if (idx < 0) return JNI_FALSE;
    return master().reopenIfDisconnected(idx) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAAudio_setDvcParams(JNIEnv*, jclass, jfloat gainLin, jfloat maxLin) {
    auto& m = master();
    m.dvcGainLinear.store(std::clamp(gainLin, 1.0f, 6.0f), std::memory_order_relaxed);
    m.dvcMaxLinear.store(std::clamp(maxLin, 1.0f, 16.0f), std::memory_order_relaxed);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAAudio_destroy(JNIEnv*, jclass, jlong handle) {
    int32_t idx = laneFromHandle(handle);
    if (idx >= 0) master().closeLane(idx);
}

} // extern "C"
