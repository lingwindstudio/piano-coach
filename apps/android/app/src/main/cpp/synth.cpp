// Polyphonic piano for demo playback and the on-screen keyboard (AN37).
// Plays the bundled Salamander Grand Piano samples (CC BY 3.0, see NOTICE) once they are loaded; until
// then, or if loading fails, an additive tone. Producers (UI and demo threads) push note commands into
// a ring; the Oboe callback drains it. The same Engine renders offline for tests (nativeRender).
#include <algorithm>
#include <android/asset_manager_jni.h>
#include <android/log.h>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <jni.h>
#include <memory>
#include <mutex>
#include <oboe/Oboe.h>
#include <string>
#include <thread>
#include <vector>

#define STB_VORBIS_HEADER_ONLY
#include "third_party/stb_vorbis.c"

namespace {

constexpr int kVoices = 48;
constexpr int kRing = 256;
constexpr float kTwoPi = 6.28318530718f;
constexpr int kPedal = -2;
constexpr int kRoots = 30;          // A0, C1, D#1 ... C8: every 3rd key
constexpr int kLayers = 4;          // Salamander v4, v8, v12, v16
constexpr int kLayerTop[kLayers] = {48, 72, 100, 127};
constexpr int kFirstUndamped = 89;  // F6 and up have no dampers on a grand

struct Command {
    int pitch;
    int velocity;
}; // velocity 0 = note off, -1 = all off, -2 = sustain pedal (pitch 1 down, 0 up)

struct Sample {
    std::vector<int16_t> pcm;
    float rate = 0;
};

/** The loaded samples; complete before it is published, never changed or freed afterwards. */
struct Bank {
    std::array<Sample, kRoots * kLayers> samples;
    const Sample &at(int root, int layer) const { return samples[root * kLayers + layer]; }
};

std::mutex gBankLock;
std::atomic<const Bank *> gBank{nullptr};

struct Voice {
    int pitch = -1;
    bool held = false;
    bool sustained = false; // released while the pedal is down: still sounding
    float gain = 0, amp = 0, release = 0;
    uint64_t age = 0;
    // Sample voice
    const Sample *sample = nullptr;
    double pos = 0, step = 0;
    // Additive voice
    float phase = 0, phaseStep = 0, decay = 0;
};

class Engine {
  public:
    explicit Engine(float rate, const Bank *bank) : rate_(rate), fixedBank_(bank) {}

    void apply(const Command &c) {
        if (c.velocity == kPedal) {
            pedal_ = c.pitch != 0;
            if (!pedal_)
                for (auto &v : voices_)
                    if (v.sustained) v.held = v.sustained = false;
            return;
        }
        if (c.velocity < 0) {
            pedal_ = false;
            for (auto &v : voices_) {
                v.held = v.sustained = false;
                v.release = fastRelease();
            }
            return;
        }
        if (c.velocity == 0) {
            for (auto &v : voices_)
                if (v.pitch == c.pitch && v.held) {
                    if (pedal_)
                        v.sustained = true;
                    else
                        v.held = false;
                }
            return;
        }
        noteOn(c.pitch, c.velocity);
    }

    void render(float *out, int frames) {
        for (int i = 0; i < frames; ++i) {
            float s = 0;
            for (auto &v : voices_) {
                if (v.pitch < 0) continue;
                s += v.sample ? sampleFrame(v) : additiveFrame(v);
            }
            // Soft limit: linear for normal levels, never past full scale with many loud notes.
            out[i] = std::tanh(s * 0.7f);
        }
    }

  private:
    const Bank *bank() const { return fixedBank_ ? fixedBank_ : gBank.load(std::memory_order_acquire); }

    float fastRelease() const { return std::exp(-1.0f / (0.02f * rate_)); }

    float sampleFrame(Voice &v) {
        const auto &pcm = v.sample->pcm;
        auto i = static_cast<size_t>(v.pos);
        if (i + 1 >= pcm.size()) {
            v.pitch = -1;
            return 0;
        }
        float f = static_cast<float>(v.pos - static_cast<double>(i));
        float x = (pcm[i] + (pcm[i + 1] - pcm[i]) * f) * (1.0f / 32768.0f);
        v.pos += v.step;
        float y = x * v.amp * v.gain;
        if (!v.held) {
            v.amp *= v.release;
            if (v.amp < 1e-4f) v.pitch = -1;
        }
        return y;
    }

    float additiveFrame(Voice &v) {
        float x = std::sin(v.phase) + 0.45f * std::sin(2 * v.phase) + 0.2f * std::sin(3 * v.phase) +
                  0.08f * std::sin(4 * v.phase);
        v.phase += v.phaseStep;
        if (v.phase > kTwoPi) v.phase -= kTwoPi;
        v.amp *= v.held ? v.decay : v.release;
        if (v.amp < 1e-4f) v.pitch = -1;
        return x * v.amp * v.gain * 0.35f;
    }

    void noteOn(int pitch, int velocity) {
        // A key struck again: the old string is damped quickly, as the hammer would.
        for (auto &v : voices_)
            if (v.pitch == pitch) {
                v.held = v.sustained = false;
                v.release = fastRelease();
            }
        Voice *slot = nullptr;
        for (auto &v : voices_)
            if (v.pitch < 0) {
                slot = &v;
                break;
            }
        if (!slot) {
            slot = &voices_[0];
            for (auto &v : voices_)
                if (v.age < slot->age) slot = &v;
        }
        *slot = Voice{};
        slot->pitch = pitch;
        slot->held = true;
        slot->amp = 1.0f;
        slot->age = ++clock_;
        const Bank *b = bank();
        int root = std::clamp((pitch - 21 + 1) / 3, 0, kRoots - 1);
        int layer = 0;
        while (layer < kLayers - 1 && velocity > kLayerTop[layer])
            ++layer;
        if (b && !b->at(root, layer).pcm.empty()) {
            const Sample &s = b->at(root, layer);
            slot->sample = &s;
            slot->step = s.rate / rate_ * std::pow(2.0, (pitch - (21 + 3 * root)) / 12.0);
            slot->gain = 0.5f + 0.5f * static_cast<float>(velocity) / kLayerTop[layer];
            float releaseSeconds = pitch >= kFirstUndamped ? 3.0f : 0.06f;
            slot->release = std::exp(-1.0f / (releaseSeconds * rate_));
        } else {
            float freq = 440.0f * std::pow(2.0f, (pitch - 69) / 12.0f);
            float sustainSeconds = std::max(0.6f, 4.0f - (pitch - 21) * 0.04f);
            slot->phaseStep = kTwoPi * freq / rate_;
            slot->gain = velocity / 127.0f;
            slot->decay = std::exp(-1.0f / (sustainSeconds * rate_));
            slot->release = std::exp(-1.0f / (0.08f * rate_));
        }
    }

    float rate_;
    const Bank *fixedBank_; // offline renders pin their bank (or none, for the additive tone)
    std::array<Voice, kVoices> voices_{};
    uint64_t clock_ = 0;
    bool pedal_ = false;
};

class Synth : public oboe::AudioStreamDataCallback {
  public:
    bool start() {
        oboe::AudioStreamBuilder b;
        b.setDirection(oboe::Direction::Output)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Shared)
            ->setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(oboe::ChannelCount::Mono)
            ->setDataCallback(this);
        if (b.openStream(stream_) != oboe::Result::OK) return false;
        engine_ = std::make_unique<Engine>(static_cast<float>(stream_->getSampleRate()), nullptr);
        return stream_->requestStart() == oboe::Result::OK;
    }

    void stop() {
        if (stream_) {
            stream_->stop();
            stream_->close();
            stream_.reset();
        }
    }

    void push(int pitch, int velocity) {
        std::lock_guard<std::mutex> lock(producer_);
        uint32_t h = head_.load(std::memory_order_relaxed);
        if (h - tail_.load(std::memory_order_acquire) >= kRing) return; // full: drop
        ring_[h % kRing] = {pitch, velocity};
        head_.store(h + 1, std::memory_order_release);
    }

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream *, void *data, int32_t frames) override {
        uint32_t t = tail_.load(std::memory_order_relaxed);
        uint32_t h = head_.load(std::memory_order_acquire);
        for (; t != h; ++t)
            engine_->apply(ring_[t % kRing]);
        tail_.store(t, std::memory_order_release);
        engine_->render(static_cast<float *>(data), frames);
        return oboe::DataCallbackResult::Continue;
    }

  private:
    std::shared_ptr<oboe::AudioStream> stream_;
    std::unique_ptr<Engine> engine_;
    std::array<Command, kRing> ring_{};
    std::atomic<uint32_t> head_{0}, tail_{0};
    std::mutex producer_;
};

Synth *gSynth = nullptr;
std::mutex gLifecycle;

} // namespace

#define SYNTH_JNI(ret, name)                                                                                           \
    extern "C" JNIEXPORT ret JNICALL Java_io_github_lingshf_pianocoach_playback_NativeSynth_##name

SYNTH_JNI(jboolean, nativeStart)(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(gLifecycle);
    if (gSynth) return true;
    auto *s = new Synth();
    if (!s->start()) {
        __android_log_print(ANDROID_LOG_ERROR, "PianoCoachSynth", "could not open the audio stream");
        delete s;
        return false;
    }
    gSynth = s;
    return true;
}

SYNTH_JNI(void, nativeStop)(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(gLifecycle);
    if (!gSynth) return;
    gSynth->stop();
    delete gSynth;
    gSynth = nullptr;
}

SYNTH_JNI(void, nativeNote)(JNIEnv *, jclass, jint pitch, jint velocity) {
    std::lock_guard<std::mutex> lock(gLifecycle);
    if (gSynth) gSynth->push(pitch, velocity);
}

/** Decodes assets/piano/NNN_L.ogg (first channel) into [sample]; an error message, or empty on success. */
static std::string decode(AAssetManager *assets, int root, int layer, Sample &sample) {
    char name[32];
    snprintf(name, sizeof name, "piano/%03d_%d.ogg", 21 + 3 * root, layer);
    AAsset *asset = AAssetManager_open(assets, name, AASSET_MODE_BUFFER);
    if (!asset) return std::string("missing ") + name;
    int channels = 0, rate = 0;
    short *pcm = nullptr;
    int frames = stb_vorbis_decode_memory(static_cast<const unsigned char *>(AAsset_getBuffer(asset)),
                                          static_cast<int>(AAsset_getLength(asset)), &channels, &rate, &pcm);
    AAsset_close(asset);
    if (frames < 2 || channels < 1 || rate <= 0) {
        free(pcm);
        return std::string("could not decode ") + name;
    }
    sample.rate = static_cast<float>(rate);
    sample.pcm.resize(static_cast<size_t>(frames));
    for (int i = 0; i < frames; ++i)
        sample.pcm[i] = pcm[i * channels];
    free(pcm);
    return {};
}

/**
 * Decodes every piano sample and makes them the live sound, all or nothing (AN37). Returns null on success, else why
 * the additive tone stays. Blocking; safe to call again (a published bank is kept).
 */
SYNTH_JNI(jstring, nativeLoadSamples)(JNIEnv *env, jclass, jobject jassets) {
    std::lock_guard<std::mutex> lock(gBankLock);
    if (gBank.load()) return nullptr;
    AAssetManager *assets = AAssetManager_fromJava(env, jassets);
    auto bank = std::make_unique<Bank>();
    constexpr int kThreads = 4;
    std::array<std::string, kThreads> errors;
    std::vector<std::thread> threads;
    for (int t = 0; t < kThreads; ++t)
        threads.emplace_back([&, t] {
            for (int i = t; i < kRoots * kLayers && errors[t].empty(); i += kThreads)
                errors[t] = decode(assets, i / kLayers, i % kLayers, bank->samples[i]);
        });
    for (auto &t : threads)
        t.join();
    for (auto &e : errors)
        if (!e.empty()) return env->NewStringUTF(e.c_str());
    gBank.store(bank.release(), std::memory_order_release); // lives for the process
    return nullptr;
}

/**
 * Renders [frames] frames at [rate] offline. [events] holds (frame, pitch, velocity) triples in frame
 * order, velocities as in [nativeNote]. With [samples] it uses the published bank (null if none), else
 * the additive tone.
 */
SYNTH_JNI(jfloatArray, nativeRender)(JNIEnv *env, jclass, jint rate, jintArray events, jint frames, jboolean samples) {
    const Bank *bank = gBank.load(std::memory_order_acquire);
    if (samples && !bank) return nullptr;
    static const Bank kEmpty{};
    Engine engine(static_cast<float>(rate), samples ? bank : &kEmpty);
    std::vector<jint> ev(static_cast<size_t>(env->GetArrayLength(events)));
    env->GetIntArrayRegion(events, 0, static_cast<jsize>(ev.size()), ev.data());
    std::vector<float> out(static_cast<size_t>(frames));
    int at = 0;
    for (size_t e = 0; e + 2 < ev.size() || at < frames;) {
        int next = e + 2 < ev.size() ? std::min<int>(ev[e], frames) : frames;
        if (next > at) {
            engine.render(out.data() + at, next - at);
            at = next;
        }
        if (e + 2 < ev.size()) {
            engine.apply({ev[e + 1], ev[e + 2]});
            e += 3;
        } else if (at >= frames) {
            break;
        }
    }
    jfloatArray result = env->NewFloatArray(frames);
    env->SetFloatArrayRegion(result, 0, frames, out.data());
    return result;
}
