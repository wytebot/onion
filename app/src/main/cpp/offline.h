#pragma once
#include <memory>
#include <string>
#include <vector>
#include "mixer.h"

namespace onion {

// Offline render context. It owns its own tracks, FX chains and Mixers, and opens no audio streams, so it can run
// while the live Engine plays or records a different project. It shares nothing mutable with the live engine.
//
// Not thread-safe: one caller at a time. Create a new instance for each render, so DSP state starts clean and
// a render never depends on an earlier one.
class OfflineRender {
public:
    explicit OfflineRender(int sampleRate);

    // Same settings the live Engine takes, with the same clamping and unit conversions.
    bool setTrack(const std::string& id, const std::string& path, float vol, float pan, bool mute, bool solo, int offsetMs);
    float setAutoLevel(const std::string& id, float targetDb);
    void setKeyBlend(float s, int mask) { blend_ = s; blendMask_ = mask; }
    void setBalance(const std::string& id, bool on) { if (auto t = find(id)) t->balance.store(on); }
    void setStudioMic(const std::string& id, bool on) { if (auto t = find(id)) t->studio.store(on); }
    void setClipEdit(const std::string& id, int trimStartMs, int trimEndMs, int fadeInMs, int fadeOutMs);
    void setAutomation(const std::string& id, bool enabled, float start, float end);
    void setFx(const std::string& trackId, const std::string& key, bool enabled, float amount, float mixPercent, const std::string& preset);

    // Blocking. Writes a stereo PCM16 WAV and returns its length in seconds, or -1 on failure.
    double renderMix(const std::string& wavPath);
    // One track alone, padded to the full mix length so stems line up with the mix. Returns seconds or -1.
    double renderStem(const std::string& trackId, const std::string& wavPath);
    /** Project tempo for tempo-synced effects. Applies to every render made after this call. */
    void setTempo(int bpm) { bpm_ = bpm; }

private:
    std::shared_ptr<Track> find(const std::string& id) const;
    double renderTo(const std::string& only, const std::string& wavPath);

    int rate_;
    int bpm_ = 120;
    float blend_ = 0.f;
    int blendMask_ = 0xFFF;
    std::vector<std::shared_ptr<Track>> tracks_;
};

}  // namespace onion
