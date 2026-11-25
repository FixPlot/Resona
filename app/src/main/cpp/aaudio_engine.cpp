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

constexpr int32_t kUsageMedia = 1;
constexpr int32_t kContentTypeMusic = 2;
constexpr int32_t kSessionIdNone = -1;
constexpr int32_t kSessionIdAllocate = 0;

constexpr uint64_t kRingFrames = 32768;
constexpr uint64_t kRingMask = kRingFrames - 1;

struct AAudioEngine {
    AAudioStream* stream = nullptr;
    int32_t inputSampleRate = 48000;
    int32_t actualSampleRate = 48000;
    int32_t channels = 2;
    int32_t sessionId = 0;
    bool isFloat = true;
    bool dvcBypass = false;

    std::vector<float> ring;
    std::atomic<uint64_t> writeFrame{0};
    std::atomic<uint64_t> readFrame{0};
    std::atomic<bool> playing{false};
    std::atomic<bool> disconnected{false};
    std::atomic<float> targetVolume{1.0f};
    std::atomic<float> speed{1.0f};
    std::atomic_flag flushLock = ATOMIC_FLAG_INIT;

    // Callback-only state (real-time thread)
    float curVolume = 1.0f;
    double fracPos = 0.0;
    float hist[4][8] = {};
    float lastOut[8] = {};
    float aaZ1[8] = {};
    float aaZ2[8] = {};
    double aaCachedStep = 0.0;
    double aaB0 = 1.0, aaB1 = 0.0, aaB2 = 0.0, aaA1 = 0.0, aaA2 = 0.0;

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

    void updateAntiAlias(double step) {
        if (std::abs(step - aaCachedStep) < 1e-4) return;
        aaCachedStep = step;
        const double w0 = std::clamp(2.701769682087222 / step, 0.05, 2.89); // 0.43 * Nyquist_out
        const double cs = std::cos(w0);
        const double alpha = std::sin(w0) * 0.7071067811865475;
        const double a0 = 1.0 + alpha;
        aaB0 = ((1.0 - cs) * 0.5) / a0;
        aaB1 = (1.0 - cs) / a0;
        aaB2 = aaB0;
        aaA1 = (-2.0 * cs) / a0;
        aaA2 = (1.0 - alpha) / a0;
    }

    static inline float catmullRom(float y0, float y1, float y2, float y3, float t) {
        float t2 = t * t;
        float t3 = t2 * t;
        return 0.5f * (
            (2.0f * y1) +
            (-y0 + y2) * t +
            (2.0f * y0 - 5.0f * y1 + 4.0f * y2 - y3) * t2 +
            (-y0 + 3.0f * y1 - 3.0f * y2 + y3) * t3
        );
    }

    aaudio_data_callback_result_t render(void* audioData, int32_t numFrames) {
        if (!playing.load(std::memory_order_acquire) || flushLock.test_and_set(std::memory_order_acquire)) {
            zeroOut(audioData, numFrames);
            return AAUDIO_CALLBACK_RESULT_CONTINUE;
        }

        const int32_t ch = channels;
        const float tgtVol = targetVolume.load(std::memory_order_relaxed);
        const double step = (static_cast<double>(inputSampleRate) / static_cast<double>(std::max(8000, actualSampleRate)))
                            * static_cast<double>(std::clamp(speed.load(std::memory_order_relaxed), 0.5f, 2.0f));
        const bool directCopy = std::abs(step - 1.0) < 1e-5 && std::abs(fracPos) < 1e-5;
        const bool useAntiAlias = step > 1.02;
        if (useAntiAlias) updateAntiAlias(step);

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
                        if (c < 8) {
                            hist[0][c] = hist[1][c]; hist[1][c] = hist[2][c];
                            hist[2][c] = hist[3][c]; hist[3][c] = s;
                            lastOut[c] = s;
                        }
                        writeOutSample(audioData, f * ch + c, s * vol);
                    }
                    ++r;
                } else {
                    for (int32_t c = 0; c < ch; ++c) {
                        float s = (c < 8) ? (lastOut[c] *= 0.95f) : 0.0f;
                        writeOutSample(audioData, f * ch + c, s * vol);
                    }
                }
            }
        } else {
            double pos = fracPos;
            for (int32_t f = 0; f < numFrames; ++f) {
                if (std::abs(tgtVol - vol) <= volStep) vol = tgtVol;
                else vol += (tgtVol > vol ? volStep : -volStep);

                while (pos >= 1.0 && r < w) {
                    const size_t base = static_cast<size_t>(r & kRingMask) * static_cast<size_t>(ch);
                    for (int32_t c = 0; c < std::min(ch, 8); ++c) {
                        double x = static_cast<double>(ring[base + c]);
                        if (useAntiAlias) {
                            double y = aaB0 * x + aaZ1[c];
                            aaZ1[c] = static_cast<float>(aaB1 * x - aaA1 * y + aaZ2[c]);
                            aaZ2[c] = static_cast<float>(aaB2 * x - aaA2 * y);
                            x = y;
                        }
                        hist[0][c] = hist[1][c]; hist[1][c] = hist[2][c];
                        hist[2][c] = hist[3][c]; hist[3][c] = static_cast<float>(x);
                    }
                    ++r;
                    pos -= 1.0;
                }

                if (r < w) {
                    const float t = static_cast<float>(std::clamp(pos, 0.0, 1.0));
                    for (int32_t c = 0; c < ch; ++c) {
                        float s = (c < 8) ? catmullRom(hist[0][c], hist[1][c], hist[2][c], hist[3][c], t) : 0.0f;
                        if (c < 8) lastOut[c] = s;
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

    bool openStream(int32_t reqRate, int32_t reqCh, bool bypassDvc) {
        inputSampleRate = std::max(8000, reqRate);
        channels = std::clamp(reqCh, 1, 8);
        dvcBypass = bypassDvc;
        ring.assign(static_cast<size_t>(kRingFrames) * static_cast<size_t>(channels), 0.0f);

        auto tryOpen = [&](int32_t sr, aaudio_format_t fmt) -> bool {
            AAudioStreamBuilder* builder = nullptr;
            if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK || !builder) return false;

            AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
            AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
            AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_NONE);
            AAudioStreamBuilder_setChannelCount(builder, channels);
            AAudioStreamBuilder_setFormat(builder, fmt);
            if (sr > 0) AAudioStreamBuilder_setSampleRate(builder, sr);

            if (auto setUsage = reinterpret_cast<SetUsageFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setUsage"))) {
                setUsage(builder, kUsageMedia);
            }
            if (auto setContent = reinterpret_cast<SetContentTypeFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setContentType"))) {
                setContent(builder, kContentTypeMusic);
            }
            if (auto setSession = reinterpret_cast<SetSessionIdFn>(dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setSessionId"))) {
                setSession(builder, dvcBypass ? kSessionIdNone : kSessionIdAllocate);
            }

            AAudioStreamBuilder_setDataCallback(builder, &AAudioEngine::dataCallback, this);
            AAudioStreamBuilder_setErrorCallback(builder, &AAudioEngine::errorCallback, this);

            AAudioStream* s = nullptr;
            aaudio_result_t res = AAudioStreamBuilder_openStream(builder, &s);
            AAudioStreamBuilder_delete(builder);
            if (res != AAUDIO_OK || !s) return false;

            stream = s;
            actualSampleRate = AAudioStream_getSampleRate(s);
            isFloat = (AAudioStream_getFormat(s) == AAUDIO_FORMAT_PCM_FLOAT);
            if (auto getSession = reinterpret_cast<GetSessionIdFn>(dlsym(RTLD_DEFAULT, "AAudioStream_getSessionId"))) {
                sessionId = getSession(s);
            }
            int32_t burst = AAudioStream_getFramesPerBurst(s);
            if (burst > 0) {
                int32_t cap = AAudioStream_getBufferCapacityInFrames(s);
                int32_t targetBuf = std::min(cap, burst * 8);
                if (targetBuf > 0) AAudioStream_setBufferSizeInFrames(s, targetBuf);
            }
            return true;
        };

        if (tryOpen(inputSampleRate, AAUDIO_FORMAT_PCM_FLOAT)) return true;
        if (tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_FLOAT)) return true;
        if (tryOpen(inputSampleRate, AAUDIO_FORMAT_PCM_I16)) return true;
        return tryOpen(AAUDIO_UNSPECIFIED, AAUDIO_FORMAT_PCM_I16);
    }

    void closeStream() {
        playing.store(false, std::memory_order_release);
        if (stream) {
            AAudioStream_requestStop(stream);
            AAudioStream_close(stream);
            stream = nullptr;
        }
    }
};

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_com_aidj_app_NativeAAudio_create(
    JNIEnv*, jclass, jint sampleRate, jint channels, jboolean dvcBypass
) {
    auto* e = new AAudioEngine();
    if (!e->openStream(sampleRate, channels, dvcBypass == JNI_TRUE)) {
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
    std::memset(e->hist, 0, sizeof(e->hist));
    std::memset(e->lastOut, 0, sizeof(e->lastOut));
    std::memset(e->aaZ1, 0, sizeof(e->aaZ1));
    std::memset(e->aaZ2, 0, sizeof(e->aaZ2));
    e->flushLock.clear(std::memory_order_release);
}

JNIEXPORT void JNICALL Java_com_aidj_app_NativeAAudio_setVolume(JNIEnv*, jclass, jlong handle, jfloat vol) {
    auto* e = reinterpret_cast<AAudioEngine*>(handle);
    if (e) e->targetVolume.store(std::clamp(vol, 0.0f, 1.0f), std::memory_order_relaxed);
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
    uint64_t maxFill = std::clamp<uint64_t>(static_cast<uint64_t>(e->inputSampleRate) * 240ULL / 1000ULL, 8192ULL, 20480ULL);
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

    double hwMs = -1.0;
    if (e->stream) {
        int64_t hwWritten = AAudioStream_getFramesWritten(e->stream);
        int64_t tsFrame = 0;
        int64_t tsTimeNs = 0;
        if (AAudioStream_getTimestamp(e->stream, CLOCK_MONOTONIC, &tsFrame, &tsTimeNs) == AAUDIO_OK && tsTimeNs > 0) {
            struct timespec nowTs{};
            clock_gettime(CLOCK_MONOTONIC, &nowTs);
            int64_t nowNs = static_cast<int64_t>(nowTs.tv_sec) * 1000000000LL + static_cast<int64_t>(nowTs.tv_nsec);
            double framesToPlay = static_cast<double>(hwWritten - tsFrame);
            double timeDeltaMs = static_cast<double>(nowNs - tsTimeNs) / 1000000.0;
            double est = (framesToPlay * 1000.0) / static_cast<double>(std::max(8000, e->actualSampleRate)) - timeDeltaMs;
            if (std::isfinite(est) && est >= 0.0 && est <= 800.0) hwMs = est;
        }
        if (hwMs < 0.0) {
            int64_t hwRead = AAudioStream_getFramesRead(e->stream);
            int64_t hwPending = std::clamp<int64_t>(hwWritten - hwRead, 0, AAudioStream_getBufferSizeInFrames(e->stream));
            hwMs = (static_cast<double>(hwPending) * 1000.0) / static_cast<double>(std::max(8000, e->actualSampleRate));
        }
    } else {
        hwMs = 0.0;
    }
    return static_cast<jlong>(std::clamp(ringMs + hwMs, 0.0, 1500.0));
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
        const uint64_t rem = static_cast<uint64_t>(toWrite) - firstChunk;
        std::memcpy(e->ring.data(), inPtr + firstChunk * ch, static_cast<size_t>(rem) * ch * sizeof(float));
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
