#pragma once
// Native port of the web app's per-track effect chain (audio.ts connectTrackEffects), vocal essentials first.
// Every effect in the catalogue except `pitch` runs here; `pitch` (and the playback-rate part of voiceHigh/voiceBaby) is baked offline by vocal.cpp.
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace onion {

bool fxSupported(const std::string& key);

class FxChain {
public:
    explicit FxChain(int sampleRate);
    ~FxChain();
    /** Any thread. The project tempo, for tempo-synced effects (echo). Takes effect at the next audio block. */
    void setTempo(float bpm);
    /** Any thread. Takes effect at the next audio block; never blocks the audio thread. */
    void set(const std::string& key, bool enabled, float amount, float mixPercent /* <0 = effect default */, const std::string& preset);
    /** Audio thread. Interleaved stereo, in place. */
    void process(float* io, int32_t frames);
    /** True while any effect is on, and for a moment after a change so a switched-off effect can fade out. */
    bool active() const { return active_.load(std::memory_order_relaxed) || fading_.load(std::memory_order_acquire); }
    /** Frames of echo/reverb tail to keep rendering after the clip ends. */
    int64_t tailFrames() const { return tail_.load(std::memory_order_relaxed); }
    void requestReset() { reset_.store(true); }
private:
    void processChunk(float* io, int32_t frames);
    struct Impl;
    std::unique_ptr<Impl> d_;
    std::atomic<bool> active_{false}, reset_{false}, fading_{false};
    std::atomic<uint32_t> epoch_{0};
    std::atomic<int64_t> tail_{0};
};

}  // namespace onion
