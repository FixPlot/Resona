#include <jni.h>
#include <aaudio/AAudio.h>
#include <dlfcn.h>
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>
#include <time.h>

namespace {

using SetUsageFn = void (*)(AAudioStreamBuilder*, int32_t);
using SetContentTypeFn = void (*)(AAudioStreamBuilder*, int32_t);
using SetSessionIdFn = void (*)(AAudioStreamBuilder*, int32_t);
using GetSessionIdFn = int32_t (*)(AAudioStream*);

constexpr double kPi = 3.14159265358979323846;
constexpr int32_t kUsageMedia = 1;
constexpr int32_t kContentTypeMusic = 2;
constexpr int32_t kSessionIdNone = -1;
constexpr int32_t kSessionIdAllocate = 0;

constexpr uint64_t kRingFrames = 65536;
constexpr uint64_t kRingMask = kRingFrames - 1;
constexpr int32_t kMaxTaps = 64;
constexpr int32_t kHistMask = kMaxTaps - 1;
constexpr int32_t kMaxPhases = 128;

static double besselI0(double x) {
    double sum = 1.0, term = 1.0;
    const double x2 = x * x * 0.25;
    for (int k = 1; k <= 24; ++k) {
        term *= x2 / (static_cast<double>(k) * static_cast<double>(k));
        sum += term;
        if (term < 1e-15 * sum) break;
    }
    return sum;
}

struct AAudioEngine {
    AAudioStream* stream = nullptr;
    int32_t inputSampleRate = 48000;
    int32_t actualSampleRate = 48000;
    int32_t channels = 2;
    int32_t sessionId = 0;
    int32_t bufferMs = 240;
    int32_t burstMult = 8;
    int32_t sincTaps = 48;
    int32_t sincPhases = 128;
    bool isFloat = true;
    bool dvcBypass = false;

    std::vector<float> ring;
    std::vector<float> sincTable;
    std::atomic<uint64_t> writeFrame{0};
    std::atomic<uint64_t> readFrame{0};
    std::atomic<bool> playing{false};
    std::atomic<bool> disconnected{false};
    std::atomic<float> targetVolume{1.0f};
    std::atomic<float> speed{1.0f};
    std::atomic_flag flushLock = ATOMIC_FLAG_INIT;

    // Callback-only state (real-time thread, zero allocations)
    float curVolume = 1.0f;
    double fracPos = 0.0;
    double sincCachedStep = 0.0;
    float hist[kMaxTaps][8] = {};
    int32_t histPos = 0;
    float lastOut[8] = {};

    static aaudio_data_callback_result_t dataCallback(
        AAudioStream* /*s*/, void* userData, void* audioData, int32_t numFrames
    ) {
        return static_cast<AAudioEngine*>(userData)->render(audioData, numFrames);
    }

    static void errorCallback(
        AAudioStream* /*s*/, void* userData, aaudio_result_t error
    ) {
        if (error == AAUDIO_ERROR_DISCONNECTED) {
            static_cast<AAudioEngine*>(userData)->disconnected.store(true, std::memory_order_release);
        }
    }

    inline void writeOutSample(void* audioData, int32_t idx, float v) const {
        if (!std::isfinite(v)) v = 0.0f;
        v = std::clamp(v, -1.0f, 1.0f);
        if (isFloat) {
            static_cast<float*>(audioData)[idx] = v;
        } else {
            int32_t iv = static_cast<int32_t>(std::lrintf(v * 32767.0f));
            static_cast<int16_t*>(audioData)[idx] = static_cast<int16_t>(std::clamp(iv, -32768, 32767));
        }
    }

    inline void zeroOut(void* audioData, int32_t numFrames) const {
        size_t bytes = static_cast<size_t>(numFrames) * static_cast<size_t>(channels) * (isFloat ? sizeof(float) : sizeof(int16_t));
        std::memset(audioData, 0, bytes);
    }

    void buildSincTable(double step) {
        const double fc = (step > 1.0) ? (0.458 / step) : 0.458;
        if (std::abs(fc - sincCachedStep) < 0.008 && sincCachedStep > 0.0) return;
        sincCachedStep = fc;
        const int32_t taps = sincTaps;
        const int32_t half = taps / 2;
        const int32_t phases = sincPhases;
        const double beta = 9.0;
        const double invI0 = 1.0 / besselI0(beta);

        for (int32_t p = 0; p <= phases; ++p) {
            const double frac = static_cast<double>(p) / static_cast<double>(phases);
            float* row = sincTable.data() + static_cast<size_t>(p) * static_cast<size_t>(taps);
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

    aaudio_data_callback_result_t render(void* audioData, int32_t numFrames) {
        if (!playing.load(std::memory_order_acquire) || flushLock.test_and_set(std::memory_order_acquire)) {
            zeroOut(audioData, numFrames);
            return AAUDIO_CALLBACK_RESULT_CONTINUE;
        }

        const int32_t ch = channels;
        const int32_t maxCh = std::min(ch, 8);
        const float tgtVol = targetVolume.load(std::memory_order_relaxed);
        const double step = (static_cast<double>(inputSampleRate) / static_cast<double>(std::max(8000, actualSampleRate)))
                            * static_cast<double>(std::clamp(speed.load(std::memory_order_relaxed), 0.5f, 2.0f));
        const bool directCopy = std::abs(step - 1.0) < 1e-5 && std::abs(fracPos) < 1e-5;

        uint64_t r = readFrame.load(std::memory_order_relaxed);
        const uint64_t w = writeFrame.load(std::memory_order_acquire);
        float vol = curVolume;
        const float volStep = 0.0022f;

        if (directCopy) {
            for (int32_t f = 0; f < numFrames; ++f) {
                if (std::abs(tgtVol - vol) <= volStep) vol = tgtVol;
                else vol += (tgtVol > vol ? volStep : -volStep);

                if (r < w) {
                    const size_t base = static_cast<size_t>(r & kRingMask) * static_cast<size_t>(ch);
                    for (int32_t c = 0; c < ch; ++c) {
                        float s = ring[base + c];
                        if (c < 8) { hist[histPos][c] = s; lastOut[c] = s; }
                        writeOutSample(audioData, f * ch + c, s * vol);
                    }
                    histPos = (histPos + 1) & kHistMask;
                    ++r;
                } else {
                    for (int32_t c = 0; c < ch; ++c) {
                        float s = (c < 8) ? (lastOut[c] *= 0.95f) : 0.0f;
                        writeOutSample(audioData, f * ch + c, s * vol);
                    }
                }
            }
        } else {
            const int32_t taps = sincTaps;
            const int32_t phases = sincPhases;
            const float* tbl = sincTable.data();
            double pos = fracPos;

            for (int32_t f = 0; f < numFrames; ++f) {
                if (std::abs(tgtVol - vol) <= volStep) vol = tgtVol;
                else vol += (tgtVol > vol ? volStep : -volStep);

                while (pos >= 1.0 && r < w) {
                    const size_t base = static_cast<size_t>(r & kRingMask) * static_cast<size_t>(ch);
                    for (int32_t c = 0; c < maxCh; ++c) hist[histPos][c] = ring[base + c];
                    histPos = (histPos + 1) & kHistMask;
                    ++r;
                    pos -= 1.0;
                }

                if (r < w) {
                    const double phF = std::clamp(pos, 0.0, 1.0) * static_cast<double>(phases);
                    const int32_t p0 = std::min(static_cast<int32_t>(phF), phases - 1);
                    const float a = static_cast<float>(phF - static_cast<double>(p0));
                    const float* w0 = tbl + static_cast<size_t>(p0) * static_cast<size_t>(taps);
                    const float* w1 = w0 + taps;
                    const int32_t newest = (histPos - 1) & kHistMask;

                    for (int32_t c = 0; c < ch; ++c) {
                        float s = 0.0f;
                        if (c < 8) {
                            for (int32_t m = 0; m < taps; ++m) {
                                const float coef = w0[m] + a * (w1[m] - w0[m]);
                                s += hist[(newest - m) & kHistMask][c] * coef;
                            }
                            lastOut[c] = s;
                        }
                        writeOutSample(audioData, f * ch + c, s * vol);
                    }
                    pos += step;
                } else {
                    for (int32_t c = 0; c < ch; ++c) {
                        float s = (c < 8) ? (lastOut[c] *= 0.95f) : 0.0f;
                        writeOutSample(audioData, f * ch + c, s * vol);
                    }
                }
            }
            fracPos = pos;
        }

        curVolume = vol;
        readFrame.store(r, std::memory_order_release);
        flushLock.clear(std::memory_order_release);
        return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }

    bool openStream(int32_t reqInRate, int32_t reqOutRate, int32_t reqCh, bool bypassDvc, bool highSinc, int32_t bufMs, int32_t bMult) {
        inputSampleRate = std::max(8000, reqInRate);
        channels = std::clamp(reqCh, 1, 8);
        dvcBypass = bypassDvc;
        sincTaps = highSinc ? 48 : 24;
        sincPhases = highSinc ? 128 : 64;
        bufferMs = std::clamp(bufMs, 80, 600);
        burstMult = std::clamp(bMult, 4, 16);
        ring.assign(static_cast<size_t>(kRingFrames) * static_cast<size_t>(channels), 0.0f);
        sincTable.assign(static_cast<size_t>(kMaxPhases + 1) * static_cast<size_t>(kMaxTaps), 0.0f);
        sincCachedStep = 0.0;

        auto tryOpen = [&](int32_t sr, aaudio_format_t fmt) -> bool {
            AAudioStreamBuilder* builder = nullptr;
            if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK || !builder) return false;
            AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
            AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
            AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_NONE);
            AAudioStreamBuilder_setChannelCount(builder, channels);
            AAudioStreamBuilder_setFormat(builder, fmt);
            if (sr > 0) AAudioStreamBuilder_setSampleRate(builder, sr);

            if (auto fn = reinterpret_cast<SetUsageFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setUsage"))) fn(builder, kUsageMedia);
            if (auto fn = reinterpret_cast<SetContentTypeFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setContentType"))) fn(builder, kContentTypeMusic);
            if (auto fn = reinterpret_cast<SetSessionIdFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setSessionId"))) fn(builder, dvcBypass ? kSessionIdNone : kSessionIdAllocate);

            AAudioStreamBuilder_setDataCallback(builder, &AAudioEngine::dataCallback, this);
            AAudioStreamBuilder_setErrorCallback(builder, &AAudioEngine::errorCallback, this);

            AAudioStream* s = nullptr;
            aaudio_result_t res = AAudioStreamBuilder_openStream(builder, &s);
            AAudioStreamBuilder_delete(builder);
            if (res != AAUDIO_OK || !s) return false;

            stream = s;
            actualSampleRate = AAudioStream_getSampleRate(s);
            isFloat = (AAudioStream_getFormat(s) == AAUDIO_FORMAT_PCM_FLOAT);
            if (auto fn = reinterpret_cast<GetSessionIdFn>(dlsym(RTLD_DEFAULT, "AAudioStream_getSessionId"))) sessionId = fn(s);
            int32_t burst = AAudioStream_getFramesPerBurst(s);
            if (burst > 0) {
                int32_t cap = AAudioStream_getBufferCapacityInFrames(s);
                int32_t targetBuf = std::min(cap, burst * burstMult);
                if (targetBuf > 0) AAudioStream_setBufferSizeInFrames(s, targetBuf);
            }
            buildSincTable((static_cast<double>(inputSampleRate) / static_cast<double>(std::max(8000, actualSampleRate))) * 1.06);
            curVolume = targetVolume.load(std::memory_order_relaxed);
            return true;
        };

        if (reqOutRate > 0) {
            if (tryOpen(reqOutRate, AAUDIO_FORMAT_PCM_FLOAT)) return true;
            if (tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_FLOAT)) return true;
            if (tryOpen(reqOutRate, AAUDIO_FORMAT_PCM_I16)) return true;
            return tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_I16);
        }
        if (tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_FLOAT)) return true;
        if (tryOpen(inputSampleRate, AAUDIO_FORMAT_PCM_FLOAT)) return true;
        if (tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_I16)) return true;
        return tryOpen(inputSampleRate, AAUDIO_FORMAT_PCM_I16);
    }

    void closeStream() {
        playing.store(false, std::memory_order_release);
        if (stream) { AAudioStream_requestStop(stream); AAudioStream_close(stream); stream = nullptr; }
    }
};

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_com_aidj_app_NativeAAudio_create(
    JNIEnv*, jclass, jint inRate, jint outRate, jint channels, jboolean dvcBypass, jboolean highSinc, jint bufMs, jint burstMult
) {
    auto* e = new AAudioEngine();
    if (!e->openStream(inRate, outRate, channels, dvcBypass == JNI_TRUE, highSinc == JNI_TRUE, bufMs, burstMult)) {
        delete e;
        return 0L;
    }
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAAudio_start(JNIEnv*, jclass, jlong handle) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    if (!e || !e->stream) return JNI_FALSE;
    e->playing.store(true, std::memory_order_release);
    aaudio_stream_state_t st = AAudioStream_getState(e->stream);
    if (st == AAUDIO_STREAM_STATE_STARTED || st == AAUDIO_STREAM_STATE_STARTING) return JNI_TRUE;
    return AAudioStream_requestStart(e->stream) == AAUDIO_OK ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAAudio_pause(JNIEnv*, jclass, jlong handle) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    if (!e || !e->stream) return;
    e->playing.store(false, std::memory_order_release);
    AAudioStream_requestPause(e->stream);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAAudio_flush(JNIEnv*, jclass, jlong handle) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    if (!e) return;
    while (e->flushLock.test_and_set(std::memory_order_acquire)) {}
    e->readFrame.store(e->writeFrame.load(std::memory_order_relaxed), std::memory_order_release);
    e->fracPos = 0.0;
    e->histPos = 0;
    std::memset(e->hist, 0, sizeof(e->hist));
    std::memset(e->lastOut, 0, sizeof(e->lastOut));
    e->curVolume = e->targetVolume.load(std::memory_order_relaxed);
    e->flushLock.clear(std::memory_order_release);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAAudio_setVolume(JNIEnv*, jclass, jlong handle, jfloat vol) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    if (!e) return;
    float v = std::clamp(vol, 0.0f, 1.0f);
    e->targetVolume.store(v, std::memory_order_relaxed);
    if (!e->playing.load(std::memory_order_acquire)) e->curVolume = v;
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAAudio_setSpeed(JNIEnv*, jclass, jlong handle, jfloat sp) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    if (e) e->speed.store(std::clamp(sp, 0.5f, 2.0f), std::memory_order_relaxed);
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAAudio_getFreeInputFrames(JNIEnv*, jclass, jlong handle) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    if (!e) return 0;
    uint64_t w = e->writeFrame.load(std::memory_order_relaxed);
    uint64_t r = e->readFrame.load(std::memory_order_acquire);
    uint64_t used = (w >= r) ? (w - r) : 0;
    uint64_t maxFill = std::clamp<uint64_t>(static_cast<uint64_t>(e->inputSampleRate) * static_cast<uint64_t>(e->bufferMs) / 1000ULL, 4096ULL, kRingFrames - 4096ULL);
    if (used >= maxFill) return 0;
    uint64_t freeFrames = (used < kRingFrames - 64) ? (kRingFrames - 64 - used) : 0;
    return static_cast<jint>(freeFrames);
}

JNIEXPORT jlong JNICALL Java_com_aidj_app_NativeAAudio_getOutputLatencyMs(JNIEnv*, jclass, jlong handle) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    if (!e) return 0L;
    uint64_t w = e->writeFrame.load(std::memory_order_relaxed);
    uint64_t r = e->readFrame.load(std::memory_order_acquire);
    int64_t ringFrames = (w >= r) ? static_cast<int64_t>(w - r) : 0;
    double sp = static_cast<double>(std::clamp(e->speed.load(std::memory_order_relaxed), 0.5f, 2.0f));
    double ringMs = (static_cast<double>(ringFrames) * 1000.0) / (static_cast<double>(std::max(8000, e->inputSampleRate)) * sp);
    double sincMs = (e->actualSampleRate != e->inputSampleRate) ? (static_cast<double>(e->sincTaps) * 500.0 / static_cast<double>(std::max(8000, e->inputSampleRate))) : 0.0;

    double hwMs = -1.0;
    if (e->stream) {
        int64_t hwWritten = AAudioStream_getFramesWritten(e->stream);
        int64_t tsFrame = 0, tsTimeNs = 0;
        if (AAudioStream_getTimestamp(e->stream, CLOCK_MONOTONIC, &tsFrame, &tsTimeNs) == AAUDIO_OK && tsTimeNs > 0) {
            struct timespec nowTs{};
            clock_gettime(CLOCK_MONOTONIC, &nowTs);
            int64_t nowNs = static_cast<int64_t>(nowTs.tv_sec) * 1000000000LL + static_cast<int64_t>(nowTs.tv_nsec);
            double est = (static_cast<double>(hwWritten - tsFrame) * 1000.0) / static_cast<double>(std::max(8000, e->actualSampleRate)) - static_cast<double>(nowNs - tsTimeNs) / 1000000.0;
            if (std::isfinite(est) && est >= 0.0 && est <= 800.0) hwMs = est;
        }
        if (hwMs < 0.0) {
            int64_t hwRead = AAudioStream_getFramesRead(e->stream);
            int64_t hwPending = std::clamp<int64_t>(hwWritten - hwRead, 0, AAudioStream_getBufferSizeInFrames(e->stream));
            hwMs = (static_cast<double>(hwPending) * 1000.0) / static_cast<double>(std::max(8000, e->actualSampleRate));
        }
    } else hwMs = 0.0;
    return static_cast<jlong>(std::clamp(ringMs + sincMs + hwMs, 0.0, 1500.0));
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAAudio_writeFloats(
    JNIEnv* env, jclass, jlong handle, jfloatArray data, jint offsetFloats, jint frames
) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    if (!e || !data || frames <= 0) return 0;
    uint64_t w = e->writeFrame.load(std::memory_order_relaxed);
    uint64_t r = e->readFrame.load(std::memory_order_acquire);
    uint64_t used = (w >= r) ? (w - r) : 0;
    uint64_t freeFrames = (used < kRingFrames - 64) ? (kRingFrames - 64 - used) : 0;
    int32_t toWrite = static_cast<int32_t>(std::min<uint64_t>(freeFrames, static_cast<uint64_t>(frames)));
    if (toWrite <= 0) return 0;
    jfloat* src = env->GetFloatArrayElements(data, nullptr);
    if (!src) return 0;
    const int32_t ch = e->channels;
    const float* inPtr = src + offsetFloats;
    const uint64_t startIdx = w & kRingMask;
    const uint64_t firstChunk = std::min<uint64_t>(static_cast<uint64_t>(toWrite), kRingFrames - startIdx);
    std::memcpy(e->ring.data() + startIdx * ch, inPtr, static_cast<size_t>(firstChunk) * ch * sizeof(float));
    if (firstChunk < static_cast<uint64_t>(toWrite)) {
        std::memcpy(e->ring.data(), inPtr + firstChunk * ch, static_cast<size_t>(static_cast<uint64_t>(toWrite) - firstChunk) * ch * sizeof(float));
    }
    env->ReleaseFloatArrayElements(data, src, JNI_ABORT);
    e->writeFrame.store(w + static_cast<uint64_t>(toWrite), std::memory_order_release);
    return toWrite;
}

JNIEXPORT jlong JNICALL Java_com_aidj_app_NativeAAudio_getBufferedInputFrames(JNIEnv*, jclass, jlong handle) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    if (!e) return 0L;
    uint64_t w = e->writeFrame.load(std::memory_order_relaxed);
    uint64_t r = e->readFrame.load(std::memory_order_acquire);
    int64_t queued = (w >= r) ? static_cast<int64_t>(w - r) : 0;
    int64_t hwInput = 0;
    if (e->stream) {
        int64_t hwW = AAudioStream_getFramesWritten(e->stream);
        int64_t hwR = AAudioStream_getFramesRead(e->stream);
        int64_t hwPending = std::clamp<int64_t>(hwW - hwR, 0, AAudioStream_getBufferSizeInFrames(e->stream));
        double ratio = (static_cast<double>(e->inputSampleRate) / static_cast<double>(std::max(8000, e->actualSampleRate)))
                       * static_cast<double>(e->speed.load(std::memory_order_relaxed));
        hwInput = static_cast<int64_t>(hwPending * ratio);
    }
    return queued + hwInput;
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAAudio_getActualSampleRate(JNIEnv*, jclass, jlong handle) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    return e ? e->actualSampleRate : 0;
}

JNIEXPORT jint JNICALL Java_com_aidj_app_NativeAAudio_getSessionId(JNIEnv*, jclass, jlong handle) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    return e ? e->sessionId : 0;
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAAudio_isFloatOutput(JNIEnv*, jclass, jlong handle) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    return (e && e->isFloat) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_aidj_app_NativeAAudio_isDisconnected(JNIEnv*, jclass, jlong handle) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    return (e && e->disconnected.load(std::memory_order_acquire)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAAudio_destroy(JNIEnv*, jclass, jlong handle) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    if (!e) return;
    e->closeStream();
    delete e;
}

} // extern "C"
