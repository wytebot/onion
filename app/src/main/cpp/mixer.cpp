#include "mixer.h"
#include <algorithm>
#include <cmath>

namespace onion {

void Mixer::setTrack(std::shared_ptr<Track> t) {
    std::lock_guard<std::mutex> g(mu_);
    bool replaced = false;
    for (auto& e : tracks_) if (e->id == t->id) { e = t; replaced = true; break; }
    if (!replaced) tracks_.push_back(std::move(t));
    int64_t total = 0;
    for (auto& e : tracks_) total = std::max<int64_t>(total, e->offsetFrames.load() + e->frames - e->trimStartFrames.load() - e->trimEndFrames.load() + tailOf(*e));
    total_.store(total);
}

void Mixer::removeTrack(const std::string& id) {
    std::lock_guard<std::mutex> g(mu_);
    tracks_.erase(std::remove_if(tracks_.begin(), tracks_.end(), [&](const std::shared_ptr<Track>& t) { return t->id == id; }), tracks_.end());
    int64_t total = 0;
    for (auto& e : tracks_) total = std::max<int64_t>(total, e->offsetFrames.load() + e->frames - e->trimStartFrames.load() - e->trimEndFrames.load() + tailOf(*e));
    total_.store(total);
}

void Mixer::prefetch() {
    std::lock_guard<std::mutex> g(mu_);
    for (auto& t : tracks_) if (t->map) t->map->willNeed(0, t->map->size());
}

std::shared_ptr<Track> Mixer::find(const std::string& id) {
    std::lock_guard<std::mutex> g(mu_);
    for (auto& e : tracks_) if (e->id == id) return e;
    return nullptr;
}

void Mixer::render(float* out, int32_t n, SpscRing* mon) {
    std::fill(out, out + 2 * (size_t)n, 0.f);
    if (!running_.load(std::memory_order_acquire)) return;
    const int64_t base = playhead_.load(std::memory_order_relaxed);

    {
        std::unique_lock<std::mutex> lk(mu_, std::try_to_lock);
        if (lk.owns_lock()) {
            if (resetFxLater_.exchange(false)) for (auto& t : tracks_) if (t->fx) t->fx->requestReset();
            bool anySolo = false;
            int64_t total = 0;
            for (auto& t : tracks_) {
                if (t->solo.load(std::memory_order_relaxed)) anySolo = true;
                total = std::max<int64_t>(total, t->offsetFrames.load(std::memory_order_relaxed) + t->frames - t->trimStartFrames.load() - t->trimEndFrames.load() + tailOf(*t));
            }
            total_.store(total, std::memory_order_relaxed);
            const float k = 1.f / 32768.f;
            for (auto& t : tracks_) {
                if (t->frames == 0 || !t->data || t->mute.load(std::memory_order_relaxed)) continue;
                if (anySolo && !t->solo.load(std::memory_order_relaxed)) continue;
                const float vol = t->volume.load(std::memory_order_relaxed);
                const float pan = std::max(-1.f, std::min(1.f, t->pan.load(std::memory_order_relaxed)));
                const float ang = (pan + 1.f) * 0.25f * 3.14159265f;
                const float gl = vol * std::cos(ang) * 1.41421356f * k;  // centre = unity
                const float gr = vol * std::sin(ang) * 1.41421356f * k;
                const int64_t trimStart = t->trimStartFrames.load(std::memory_order_relaxed);
                const int64_t trimEnd = t->trimEndFrames.load(std::memory_order_relaxed);
                const int64_t start = base - t->offsetFrames.load(std::memory_order_relaxed) + trimStart;  // source frame for out[0]
                const bool useFx = t->fx && t->fx->active();
                const int64_t sourceEnd = std::max<int64_t>(trimStart, t->frames - trimEnd);
                const int64_t end = sourceEnd + (useFx ? t->fx->tailFrames() : 0);
                const int64_t i0 = std::max<int64_t>(0, trimStart - start);
                const int64_t i1 = std::min<int64_t>(n, end - start);
                const int64_t fadeIn = t->fadeInFrames.load(std::memory_order_relaxed);
                const int64_t fadeOut = t->fadeOutFrames.load(std::memory_order_relaxed);
                const int64_t clipFrames = sourceEnd - trimStart;
                const bool automationOn = t->automationOn.load(std::memory_order_relaxed);
                const float automationStart = t->automationStart.load(std::memory_order_relaxed), automationEnd = t->automationEnd.load(std::memory_order_relaxed);
                const int16_t* src = t->data;
                if (useFx) {
                    // Pre-fader effects: unity-gain stereo block -> chain -> fader/pan. Chunked so scratch_ stays fixed-size.
                    for (int64_t c0 = i0; c0 < i1; c0 += 4096) {
                        const int32_t cn = (int32_t)std::min<int64_t>(4096, i1 - c0);
                        for (int32_t j = 0; j < cn; j++) {
                            const int64_t sf = start + c0 + j;
                            float l = 0.f, r = 0.f;
                            if (sf >= trimStart && sf < sourceEnd) {
                                if (t->channels == 2) { l = src[2 * sf] * k; r = src[2 * sf + 1] * k; } else { l = r = src[sf] * k; }
                            }
                            scratch_[2 * j] = l; scratch_[2 * j + 1] = r;
                        }
                        t->fx->process(scratch_, cn);
                        const float ul = gl / k, ur = gr / k;   // gl/gr include 1/32768; scratch is already float
                        for (int32_t j = 0; j < cn; j++) { const int64_t local = start + c0 + j - trimStart; float env = 1.f; if (fadeIn > 0 && local < fadeIn) env *= (float)local / (float)fadeIn; if (fadeOut > 0 && local < clipFrames && local > clipFrames - fadeOut) env *= std::max(0.f, (float)(clipFrames - local) / (float)fadeOut); if (automationOn && local >= 0 && local < clipFrames) env *= automationStart + (automationEnd - automationStart) * ((float)local / (float)std::max<int64_t>(1, clipFrames)); out[2 * (c0 + j)] += scratch_[2 * j] * ul * env; out[2 * (c0 + j) + 1] += scratch_[2 * j + 1] * ur * env; }
                    }
                } else if (t->channels == 2) {
                    for (int64_t i = i0; i < i1; i++) {
                        const int16_t* s2 = src + 2 * (start + i);
                        const int64_t local = start + i - trimStart; float env = 1.f; if (fadeIn > 0 && local < fadeIn) env *= (float)local / (float)fadeIn; if (fadeOut > 0 && local < clipFrames && local > clipFrames - fadeOut) env *= std::max(0.f, (float)(clipFrames - local) / (float)fadeOut); if (automationOn && local >= 0 && local < clipFrames) env *= automationStart + (automationEnd - automationStart) * ((float)local / (float)std::max<int64_t>(1, clipFrames));
                        out[2 * i] += s2[0] * gl * env;
                        out[2 * i + 1] += s2[1] * gr * env;
                    }
                } else {
                    for (int64_t i = i0; i < i1; i++) {
                        const float v = (float)src[start + i];
                        const int64_t local = start + i - trimStart; float env = 1.f; if (fadeIn > 0 && local < fadeIn) env *= (float)local / (float)fadeIn; if (fadeOut > 0 && local < clipFrames && local > clipFrames - fadeOut) env *= std::max(0.f, (float)(clipFrames - local) / (float)fadeOut); if (automationOn && local >= 0 && local < clipFrames) env *= automationStart + (automationEnd - automationStart) * ((float)local / (float)std::max<int64_t>(1, clipFrames));
                        out[2 * i] += v * gl * env;
                        out[2 * i + 1] += v * gr * env;
                    }
                }
            }
        }
    }

    if (metro_.load(std::memory_order_relaxed)) {
        const int64_t perBeat = std::max<int64_t>(1, (int64_t)rate_ * 60 / bpm_.load(std::memory_order_relaxed));
        const int64_t clickLen = rate_ / 33;  // ~30 ms
        for (int32_t i = 0; i < n; i++) {
            const int64_t pos = base + i;
            const int64_t phase = pos % perBeat;
            if (phase < clickLen) {
                const bool downbeat = ((pos / perBeat) % 4) == 0;
                const float f = downbeat ? 1500.f : 1000.f;
                const float env = 1.f - (float)phase / (float)clickLen;
                const float s = std::sin(6.2831853f * f * (float)phase / (float)rate_) * env * env * 0.35f;
                out[2 * i] += s;
                out[2 * i + 1] += s;
            }
        }
    }

    if (mon && monitorOn_.load(std::memory_order_relaxed) && recording_.load(std::memory_order_relaxed)) {
        if (flushMonitor_.exchange(false)) mon->discard(mon->available());
        size_t avail = mon->available();
        if (avail > (size_t)n * 4) mon->discard(avail - (size_t)n * 2);  // keep monitor latency bounded
        float tmp[2048];
        int32_t done = 0;
        while (done < n) {
            int32_t chunk = std::min<int32_t>(n - done, 2048);
            size_t got = mon->read(tmp, (size_t)chunk);
            for (size_t i = 0; i < got; i++) { out[2 * (done + i)] += tmp[i]; out[2 * (done + i) + 1] += tmp[i]; }
            if ((int32_t)got < chunk) break;
            done += chunk;
        }
    }

    for (int32_t i = 0; i < 2 * n; i++) out[i] = std::max(-1.f, std::min(1.f, out[i]));

    const int64_t np = base + n;
    if (!recording_.load(std::memory_order_relaxed) && np >= total_.load(std::memory_order_relaxed)) {
        running_.store(false, std::memory_order_release);   // reached the end
        playhead_.store(0, std::memory_order_relaxed);
    } else {
        playhead_.store(np, std::memory_order_relaxed);
    }
}

}  // namespace onion
