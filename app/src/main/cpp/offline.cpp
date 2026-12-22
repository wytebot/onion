#include "offline.h"
#include "loudness.h"
#include "wav.h"
#include <algorithm>
#include <cmath>
#include <cstdio>

namespace onion {

OfflineRender::OfflineRender(int sampleRate) : rate_(sampleRate) {}

std::shared_ptr<Track> OfflineRender::find(const std::string& id) const {
    for (auto& t : tracks_) if (t->id == id) return t;
    return nullptr;
}

bool OfflineRender::setTrack(const std::string& id, const std::string& path, float vol, float pan, bool mute, bool solo, int offsetMs) {
    if (rate_ <= 0) return false;
    auto t = std::make_shared<Track>();
    t->fx.reset(new FxChain(rate_));
    t->tune.reset(new LiveTune(rate_));
    t->id = id;
    if (!path.empty()) {
        MappedPcm mp;
        if (!mapWavPcm16(path, rate_, mp)) return false;
        t->channels = mp.channels; t->frames = mp.frames; t->data = mp.data; t->map = std::move(mp.file);
    }
    t->volume = std::isfinite(vol) ? std::max(0.f, std::min(kTrackGainMaxLinear, vol)) : 1.f;
    t->pan = std::isfinite(pan) ? std::max(-1.f, std::min(1.f, pan)) : 0.f;
    t->mute = mute; t->solo = solo;
    t->offsetFrames = (int64_t)offsetMs * rate_ / 1000;
    tracks_.erase(std::remove_if(tracks_.begin(), tracks_.end(), [&](const std::shared_ptr<Track>& e) { return e->id == id; }), tracks_.end());
    tracks_.push_back(std::move(t));
    return true;
}

float OfflineRender::setAutoLevel(const std::string& id, float targetDb) {
    auto t = find(id);
    if (!t || !t->data) return 0.f;
    const float g = autoLevelGain(measurePcm16(t->data, t->frames, t->channels, rate_), targetDb);
    t->autoGain.store(g, std::memory_order_relaxed);
    return 20.f * std::log10(g);
}

void OfflineRender::setClipEdit(const std::string& id, int trimStartMs, int trimEndMs, int fadeInMs, int fadeOutMs) {
    auto t = find(id); if (!t) return;
    int64_t start = std::max<int64_t>(0, (int64_t)trimStartMs * rate_ / 1000);
    int64_t end = std::max<int64_t>(0, (int64_t)trimEndMs * rate_ / 1000);
    end = std::min<int64_t>(end, std::max<int64_t>(0, t->frames - start));
    t->trimStartFrames = start; t->trimEndFrames = end;
    int64_t available = std::max<int64_t>(0, t->frames - start - end);
    t->fadeInFrames = std::min<int64_t>(available, (int64_t)fadeInMs * rate_ / 1000);
    t->fadeOutFrames = std::min<int64_t>(available, (int64_t)fadeOutMs * rate_ / 1000);
}

void OfflineRender::setAutomation(const std::string& id, bool enabled, float start, float end) {
    auto t = find(id); if (!t) return;
    t->automationOn = enabled;
    t->automationStart = std::max(0.f, std::min(kFaderMaxLinear, start));
    t->automationEnd = std::max(0.f, std::min(kFaderMaxLinear, end));
}

void OfflineRender::setFx(const std::string& trackId, const std::string& key, bool enabled, float amount, float mixPercent, const std::string& preset) {
    auto t = find(trackId);
    if (t && t->fx) t->fx->set(key, enabled, amount, mixPercent, preset);
}

double OfflineRender::renderMix(const std::string& wavPath) { return renderTo("", wavPath); }

double OfflineRender::renderStem(const std::string& trackId, const std::string& wavPath) {
    if (trackId.empty()) return -1.0;
    return renderTo(trackId, wavPath);
}

// `only` empty = the whole mix; otherwise just that track. Mixers here are local: the live engine never sees them.
double OfflineRender::renderTo(const std::string& only, const std::string& wavPath) {
    // The mix length comes from a mixer holding every track, so a stem matches the mix length exactly.
    Mixer full(rate_);
    full.setMetronome(false, bpm_);   // sets the tempo only; the click stays off
    for (auto& t : tracks_) full.setTrack(t);
    const int64_t total = full.totalFrames();
    if (total <= 0) return -1.0;

    Mixer off(rate_);
    off.setMetronome(false, bpm_);
    size_t picked = 0;
    for (auto& t : tracks_) if (only.empty() || t->id == only) { off.setTrack(t); ++picked; }
    if (picked == 0) return -1.0;

    WavWriter w;
    if (!w.open(wavPath, rate_, 2)) return -1.0;
    off.setKeyBlend(blend_, blendMask_);
    off.setRunning(true);
    std::vector<float> buf(2 * 4096);
    int64_t done = 0;
    while (done < total) {
        const int32_t n = (int32_t)std::min<int64_t>(4096, total - done);
        off.render(buf.data(), n, nullptr);
        if (!w.writeFloat(buf.data(), 2 * (size_t)n)) {
            w.close();
            std::remove(wavPath.c_str());
            return -1.0;
        }
        done += n;
    }
    w.close();
    return (double)total / rate_;
}

}  // namespace onion
