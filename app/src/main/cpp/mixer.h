#pragma once
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>
#include "fx.h"
#include "ring.h"
#include "wav.h"

namespace onion {

struct Track {
    std::string id;
    std::shared_ptr<MappedFile> map;   // keeps the mapping alive
    const int16_t* data = nullptr;     // interleaved PCM16 inside the mapping (null when frames == 0)
    int channels = 2;
    int64_t frames = 0;
    std::atomic<float> volume{1.f};
    std::atomic<float> pan{0.f};
    std::atomic<bool> mute{false};
    std::atomic<bool> solo{false};
    std::atomic<int64_t> offsetFrames{0};
    std::atomic<int64_t> trimStartFrames{0}, trimEndFrames{0}, fadeInFrames{0}, fadeOutFrames{0};
    std::atomic<bool> automationOn{false}; std::atomic<float> automationStart{1.f}, automationEnd{1.f};
    std::unique_ptr<FxChain> fx;       // per-track effects; set once by Engine::setTrack
};

// Real-time mixer. render() is called from the audio callback and never blocks or allocates.
// Track list changes take a mutex; render() uses try_lock and outputs silence for that one block if it loses.
class Mixer {
public:
    explicit Mixer(int sampleRate) : rate_(sampleRate) {}

    void setTrack(std::shared_ptr<Track> t);
    void removeTrack(const std::string& id);
    void refreshTotal() { std::lock_guard<std::mutex> g(mu_); int64_t total = 0; for (auto& e : tracks_) total = std::max<int64_t>(total, e->offsetFrames.load() + e->frames - e->trimStartFrames.load() - e->trimEndFrames.load() + tailOf(*e)); total_.store(total); }
    std::shared_ptr<Track> find(const std::string& id);

    void render(float* out, int32_t frames, SpscRing* monitor);

    void setRunning(bool r) { running_.store(r, std::memory_order_release); }
    bool running() const { return running_.load(std::memory_order_acquire); }
    void setRecording(bool r) { recording_.store(r); }
    void seek(int64_t frame) { playhead_.store(frame < 0 ? 0 : frame); resetFxLater_.store(true); }
    int64_t position() const { return playhead_.load(); }
    int64_t totalFrames() const { return total_.load(); }
    void setMetronome(bool on, int bpm) { bpm_.store(bpm < 30 ? 30 : bpm); metro_.store(on); }
    void setMonitor(bool on) { monitorOn_.store(on); if (on) flushMonitor_.store(true); }
    int rate() const { return rate_; }
    /** Asks the OS to read every track's audio into the page cache (call off the audio thread: play, seek, record start). */
    void prefetch();
    /** Clears effect tails (delay lines, reverb) on every track; the next block starts clean. */
    void resetFx() { std::lock_guard<std::mutex> g(mu_); for (auto& t : tracks_) if (t->fx) t->fx->requestReset(); }
    /** The current tracks (shared, so volume/pan/mute/solo stay in sync). For offline rendering. */
    std::vector<std::shared_ptr<Track>> snapshot() { std::lock_guard<std::mutex> g(mu_); return tracks_; }

private:
    int rate_;
    std::mutex mu_;
    std::vector<std::shared_ptr<Track>> tracks_;
    std::atomic<bool> running_{false}, recording_{false}, metro_{false}, monitorOn_{false}, flushMonitor_{false};
    std::atomic<int> bpm_{120};
    std::atomic<bool> resetFxLater_{false};
    float scratch_[2 * 4096];          // per-track effect block (audio thread only)
    static int64_t tailOf(const Track& t) { return t.fx ? t.fx->tailFrames() : 0; }
    std::atomic<int64_t> playhead_{0}, total_{0};
};

}  // namespace onion
