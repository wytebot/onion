#pragma once
#include <cmath>
#include <algorithm>
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>
#include "fx.h"
#include "livetune.h"
#include "ring.h"
#include "studiomic.h"
#include "wav.h"

namespace onion {

// Fader range of every layer: -48 dB to +18 dB (linear 0 .. 10^(18/20)). Mirrors VolumeScale.kt.
constexpr float kFaderMaxLinear = 7.9432823f;
// A track's total gain: its layer fader times its own clip volume, each up to +18 dB, so up to +36 dB together. Mirrors VolumeScale.MAX_TRACK_LINEAR.
constexpr float kTrackGainMaxLinear = kFaderMaxLinear * kFaderMaxLinear;

struct Track {
    std::string id;
    std::shared_ptr<MappedFile> map;   // keeps the mapping alive
    const int16_t* data = nullptr;     // interleaved PCM16 inside the mapping (null when frames == 0)
    int channels = 2;
    int64_t frames = 0;
    std::atomic<float> volume{1.f};
    std::atomic<float> pan{0.f};
    // Constant loudness trim measured when the audio was loaded (loudness.h). Never below 1; the fader still works on top of it.
    std::atomic<float> autoGain{1.f};
    // Audio-render-thread-owned state; ramps fader/pan changes across the next block.
    float smoothedVolume = 1.f, smoothedPan = 0.f;
    bool gainInitialized = false;
    float smoothedLift = 1.f;
    std::atomic<bool> studio{false};   // vocal and choir tracks: StudioMic before the effects; never the beat
    StudioMic mic;
    MicIntake intake;                  // mono takes: low-pass and shake tamer before the tuner, rider and effects
    std::atomic<bool> balance{false};  // lead vocals only (not choir stacks): ride quiet phrases up
    VocalRider rider;
    bool riderReady = false;
    std::unique_ptr<LiveTune> tune;    // background key blend; set once when the track is made
    std::atomic<bool> mute{false};
    std::atomic<bool> solo{false};
    std::atomic<int64_t> offsetFrames{0};
    std::atomic<int64_t> trimStartFrames{0}, trimEndFrames{0}, fadeInFrames{0}, fadeOutFrames{0};
    std::atomic<bool> automationOn{false}; std::atomic<float> automationStart{1.f}, automationEnd{1.f};
    std::unique_ptr<FxChain> fx;       // per-track effects; set once by Engine::setTrack
};

// Real-time mixer. Track-list writers publish immutable snapshots. The callback reads a stable
// raw snapshot pointer and never takes the writer mutex or allocates; retired snapshots live
// until Mixer destruction so a callback can never observe freed list storage.
class Mixer {
public:
    explicit Mixer(int sampleRate) : rate_(sampleRate), monFx_(new FxChain(sampleRate)), monTune_(new LiveTune(sampleRate)) { monIntake_.prepare(sampleRate); monMic_.prepare(sampleRate); monRider_.prepare(sampleRate); initLimiter(); publishSnapshotLocked(); }
    ~Mixer() { stopPager(); }

    void setTrack(std::shared_ptr<Track> t);
    void removeTrack(const std::string& id);
    void refreshTotal() { std::lock_guard<std::mutex> g(mu_); updateTotalLocked(); }
    std::shared_ptr<Track> find(const std::string& id);

    void render(float* out, int32_t frames, SpscRing* monitor);

    void setRunning(bool r) { running_.store(r, std::memory_order_release); }
    bool running() const { return running_.load(std::memory_order_acquire); }
    void setRecording(bool r) { recording_.store(r); }
    void seek(int64_t frame) { playhead_.store(frame < 0 ? 0 : frame); resetFxLater_.store(true); resetAhead_.store(true); }
    int64_t position() const { return playhead_.load(); }
    int64_t totalFrames() const { return total_.load(); }
    void setMetronome(bool on, int bpm) { bpm_.store(bpm < 30 ? 30 : bpm); metro_.store(on); }
    void setMonitor(bool on) { monitorOn_.store(on); if (on) flushMonitor_.store(true); }
    /** Any thread. Level of the live monitor only (linear, -48..+18 dB like the layer faders). The recorded take is not changed. */
    void setMonitorVolume(float v) { monGain_.store(std::isfinite(v) ? std::max(0.f, std::min(kTrackGainMaxLinear, v)) : 1.f); }   // Studio x FX page, like a track
    /** Output adaptation: 0 auto/neutral, 1 phone speaker, 2 earpiece, 3 headphones, 4 external speaker. */
    void setSonicProfile(int profile, float strength) { sonicProfile_.store(std::max(0, std::min(4, profile)), std::memory_order_relaxed); sonicStrength_.store(std::max(0.f, std::min(1.f, strength)), std::memory_order_relaxed); }
    /** True while the mic is open only for monitoring (no take running): the monitor then plays with the transport stopped too. */
    void setIdleMonitor(bool on) { idleMon_.store(on); }
    /** Any thread. The effect chain the live monitor runs through; the same settings the armed layer's effects will have on the take. */
    void setMonitorFx(const std::string& key, bool enabled, float amount, float mixPercent, const std::string& preset) { monFx_->set(key, enabled, amount, mixPercent, preset); }
    /** Preamp, level rider and StudioMic on the live monitor. On by default; host tests turn it off to check routing alone. */
    void setMonitorStudio(bool on) { monStudio_.store(on); }
    /** Any thread. Gentle pitch correction to the project key on every vocal and choir track (0 = off). */
    void setKeyBlend(float strength, int scaleMask) { blend_.store(std::max(0.f, std::min(1.f, strength))); blendMask_.store(scaleMask); }
    void setMonitorTune(float strength, int scaleMask) { monTune_->set(strength, scaleMask); }
    int rate() const { return rate_; }
    /** Asks the OS to read every track's audio into the page cache (call off the audio thread: play, seek, record start). */
    void prefetch();
    /**
     * Reads (touches) every page of each track's audio for [base, base + windowFrames) on the calling thread, so the OS
     * pages it in from storage here and not inside the audio callback. Off the audio thread only. Returns pages touched.
     */
    int64_t prefault(int64_t base, int32_t windowFrames);
    /** Starts a background thread that keeps the next ~2.5 s of every track resident while the transport runs. */
    void startPager();
    void stopPager();
    int64_t pagesTouched() const { return pagesTouched_.load(std::memory_order_relaxed); }
    /** Clears effect tails (delay lines, reverb) on every track; the next block starts clean. */
    void resetFx() { const auto* list = activeTracks_.load(std::memory_order_acquire); if (list) for (auto& t : *list) if (t->fx) t->fx->requestReset(); }
    /** The current tracks (shared, so volume/pan/mute/solo stay in sync). For offline rendering. */
    std::vector<std::shared_ptr<Track>> snapshot() { const auto* list = activeTracks_.load(std::memory_order_acquire); return list ? *list : std::vector<std::shared_ptr<Track>>{}; }

private:
    int rate_;
    std::unique_ptr<FxChain> monFx_;   // live monitor effects (audio thread processes; any thread sets)
    std::unique_ptr<LiveTune> monTune_;
    std::atomic<bool> idleMon_{false};
    std::atomic<bool> monStudio_{true};
    std::atomic<float> blend_{0.f};
    std::atomic<int> blendMask_{0xFFF};
    float mono_[4096];       // audio thread only
    StudioMic monMic_;       // audio thread only
    MicIntake monIntake_;    // audio thread only: first stage on the live mic
    VocalRider monRider_;    // audio thread only
    float monTmp_[2048];
    // Live monitor clock-drift buffer (audio thread only): mono mic frames read from the ring but not yet played.
    static constexpr int32_t kMonQMax = 8192;
    float monQ_[kMonQMax];
    int32_t monQn_ = 0;
    float monPrev_ = 0.f;    // the frame just before monQ_[0]
    double monFrac_ = 0.0;   // read position between monPrev_ and monQ_[0], in frames
    void monResample(SpscRing* mon, float* dst, int32_t n);   // fills n mono frames, drift-corrected, zeros when the mic runs dry
    std::atomic<float> monGain_{1.f};
    std::atomic<int> sonicProfile_{0};
    std::atomic<float> sonicStrength_{0.65f};
    float sonicLow_[2] = {0.f, 0.f}, sonicMid_[2] = {0.f, 0.f}, sonicEnv_ = 0.f, sonicGain_ = 1.f;
    void processSonic(float* out, int32_t n);
    float monGainCur_ = 1.f;           // audio thread only: ramps towards monGain_
    float monSt_[2 * 2048];
    void addMonitor(float* out, int32_t n, SpscRing* mon);   // audio thread: mic ring -> monitor effects -> added to out
    std::mutex mu_;
    std::vector<std::shared_ptr<Track>> tracks_;
    std::vector<std::unique_ptr<std::vector<std::shared_ptr<Track>>>> retiredSnapshots_;
    std::atomic<const std::vector<std::shared_ptr<Track>>*> activeTracks_{nullptr};
    void publishSnapshotLocked();
    void updateTotalLocked();
    std::atomic<bool> running_{false}, recording_{false}, metro_{false}, monitorOn_{false}, flushMonitor_{false};
    std::atomic<int> bpm_{120};
    std::atomic<bool> resetFxLater_{false};
    float scratch_[2 * 4096];          // per-track effect block (audio thread only)
    static int64_t tailOf(const Track& t) { return t.fx ? t.fx->tailFrames() : 0; }
    std::atomic<int64_t> playhead_{0}, total_{0};
    std::thread pager_;
    std::atomic<bool> pagerStop_{false};
    std::atomic<int64_t> pagesTouched_{0};
    std::atomic<unsigned> pageSink_{0};

    // Master stage. The mix is rendered kLook frames ahead of the playhead, so the limiter sees the peaks before
    // they reach the output: no output delay, and the metronome and monitor timing stay the same.
    static constexpr int32_t kChunk = 1024, kLookMax = 1024;
    void initLimiter();
    void resetLimiter();
    void mixBlock(float* out, int32_t n, int64_t base);   // the track and metronome mix for frames [base, base+n)
    void renderChunk(float* out, int32_t n, SpscRing* mon);
    int32_t look_ = 0, pend_ = 0;                          // lookahead frames, and how many are already mixed
    bool limFresh_ = true;
    std::atomic<bool> resetAhead_{false};
    float attackC_ = 0.f, releaseC_ = 0.f, dcR_ = 0.f, limEnv_ = 1.f;
    float dcX1_[2] = {0.f, 0.f}, dcY1_[2] = {0.f, 0.f};
    float mixBuf_[2 * (kChunk + kLookMax)];
    float pendBuf_[2 * kLookMax];
    float tgt_[kChunk + kLookMax];
    int32_t dq_[kChunk + kLookMax];
};

}  // namespace onion
