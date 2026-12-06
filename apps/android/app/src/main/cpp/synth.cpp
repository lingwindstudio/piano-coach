// Small polyphonic synth on Oboe for demo playback and the on-screen keyboard.
// Producers (UI and demo threads) push note commands into a ring; the audio callback drains it.
#include <algorithm>
#include <android/log.h>
#include <array>
#include <atomic>
#include <cmath>
#include <jni.h>
#include <memory>
#include <mutex>
#include <oboe/Oboe.h>

namespace {

constexpr int kVoices = 24;
constexpr int kRing = 256;
constexpr float kTwoPi = 6.28318530718f;
constexpr int kPedal = -2;

struct Command {
    int pitch;
    int velocity;
}; // velocity 0 = note off, -1 = all off, -2 = sustain pedal (pitch 1 down, 0 up)

struct Voice {
    int pitch = -1;
    bool held = false;
    bool sustained = false; // released while the pedal is down: still sounding
    float phase = 0, step = 0, amp = 0, gain = 0, decay = 0, release = 0;
    uint64_t age = 0;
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
        rate_ = static_cast<float>(stream_->getSampleRate());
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
        drain();
        auto *out = static_cast<float *>(data);
        for (int i = 0; i < frames; ++i) {
            float s = 0;
            for (auto &v : voices_) {
                if (v.pitch < 0) continue;
                float x = std::sin(v.phase) + 0.45f * std::sin(2 * v.phase) + 0.2f * std::sin(3 * v.phase) +
                          0.08f * std::sin(4 * v.phase);
                s += x * v.amp * v.gain;
                v.phase += v.step;
                if (v.phase > kTwoPi) v.phase -= kTwoPi;
                v.amp *= v.held ? v.decay : v.release;
                if (v.amp < 1e-4f) v.pitch = -1;
            }
            out[i] = std::tanh(s * 0.25f);
        }
        return oboe::DataCallbackResult::Continue;
    }

  private:
    void drain() {
        uint32_t t = tail_.load(std::memory_order_relaxed);
        uint32_t h = head_.load(std::memory_order_acquire);
        for (; t != h; ++t)
            apply(ring_[t % kRing]);
        tail_.store(t, std::memory_order_release);
    }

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
            for (auto &v : voices_)
                v.held = v.sustained = false;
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
        Voice *slot = nullptr;
        for (auto &v : voices_)
            if (v.pitch == c.pitch || v.pitch < 0) {
                slot = &v;
                break;
            }
        if (!slot) {
            slot = &voices_[0];
            for (auto &v : voices_)
                if (v.age < slot->age) slot = &v;
        }
        float freq = 440.0f * std::pow(2.0f, (c.pitch - 69) / 12.0f);
        float sustainSeconds = std::max(0.6f, 4.0f - (c.pitch - 21) * 0.04f);
        slot->pitch = c.pitch;
        slot->held = true;
        slot->sustained = false;
        slot->phase = 0;
        slot->step = kTwoPi * freq / rate_;
        slot->amp = 1.0f;
        slot->gain = c.velocity / 127.0f;
        slot->decay = std::exp(-1.0f / (sustainSeconds * rate_));
        slot->release = std::exp(-1.0f / (0.08f * rate_));
        slot->age = ++clock_;
    }

    std::shared_ptr<oboe::AudioStream> stream_;
    float rate_ = 48000;
    std::array<Voice, kVoices> voices_{};
    std::array<Command, kRing> ring_{};
    std::atomic<uint32_t> head_{0}, tail_{0};
    std::mutex producer_;
    uint64_t clock_ = 0;
    bool pedal_ = false;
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
