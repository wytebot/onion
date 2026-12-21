#include "mixer.h"
#include "loudness.h"
#include <algorithm>
#include <cmath>
#include <chrono>
#include <unistd.h>

namespace onion {

void Mixer::publishSnapshotLocked() {
    auto next = std::make_unique<std::vector<std::shared_ptr<Track>>>(tracks_);
    const auto* ptr = next.get();
    retiredSnapshots_.push_back(std::move(next));
    activeTracks_.store(ptr, std::memory_order_release);
}

void Mixer::updateTotalLocked() {
    int64_t total = 0;
    for (auto& e : tracks_) total = std::max<int64_t>(total, e->offsetFrames.load() + e->frames - e->trimStartFrames.load() - e->trimEndFrames.load() + tailOf(*e));
    total_.store(total, std::memory_order_release);
}

void Mixer::setTrack(std::shared_ptr<Track> t) {
    std::lock_guard<std::mutex> g(mu_);
    bool replaced = false;
    for (auto& e : tracks_) if (e->id == t->id) { e = t; replaced = true; break; }
    if (!replaced) tracks_.push_back(std::move(t));
    publishSnapshotLocked();
    updateTotalLocked();
}

void Mixer::removeTrack(const std::string& id) {
    std::lock_guard<std::mutex> g(mu_);
    tracks_.erase(std::remove_if(tracks_.begin(), tracks_.end(), [&](const std::shared_ptr<Track>& t) { return t->id == id; }), tracks_.end());
    publishSnapshotLocked();
    updateTotalLocked();
}

void Mixer::prefetch() {
    const auto* list = activeTracks_.load(std::memory_order_acquire);
    if (list) for (auto& t : *list) if (t->map) t->map->willNeed(0, t->map->size());
    prefault(playhead_.load(std::memory_order_relaxed), rate_ * 5 / 2);   // first window is resident before playback starts
}

int64_t Mixer::prefault(int64_t base, int32_t windowFrames) {
    const auto* list = activeTracks_.load(std::memory_order_acquire);
    if (!list || windowFrames <= 0) return 0;
    static const int64_t page = std::max<long>(4096, sysconf(_SC_PAGESIZE));
    int64_t touched = 0;
    unsigned acc = 0;
    for (auto& t : *list) {
        if (!t->data || t->frames <= 0 || t->channels <= 0) continue;
        const int64_t trimStart = t->trimStartFrames.load(std::memory_order_relaxed), trimEnd = t->trimEndFrames.load(std::memory_order_relaxed);
        const int64_t srcEnd = std::min<int64_t>(t->frames, std::max<int64_t>(trimStart, t->frames - trimEnd));
        // Same mapping as mixBlock: source frame = playhead - offset + trimStart.
        int64_t s0 = base - t->offsetFrames.load(std::memory_order_relaxed) + trimStart, s1 = s0 + windowFrames;
        s0 = std::max<int64_t>(std::max<int64_t>(0, trimStart), std::min(s0, srcEnd));
        s1 = std::max<int64_t>(s0, std::min(s1, srcEnd));
        if (s1 <= s0) continue;
        const int64_t bytesPerFrame = (int64_t)t->channels * 2;
        const volatile unsigned char* a = reinterpret_cast<const volatile unsigned char*>(t->data) + s0 * bytesPerFrame;
        const volatile unsigned char* e = reinterpret_cast<const volatile unsigned char*>(t->data) + s1 * bytesPerFrame;
        for (const volatile unsigned char* q = a; q < e; q += page) { acc += *q; ++touched; }
        acc += *(e - 1);                                   // the last page of the window
    }
    pagesTouched_.fetch_add(touched, std::memory_order_relaxed);
    pageSink_.store(acc, std::memory_order_relaxed);                                       // keeps the reads observable
    return touched;
}

void Mixer::startPager() {
    if (pager_.joinable()) return;
    pagerStop_.store(false);
    pager_ = std::thread([this] {
        // Runs the page faults here, ahead of the playhead, so a slow eMMC read never lands inside onOut.
        while (!pagerStop_.load(std::memory_order_relaxed)) {
            if (running_.load(std::memory_order_acquire)) {
                prefault(playhead_.load(std::memory_order_relaxed), rate_ * 5 / 2);
                std::this_thread::sleep_for(std::chrono::milliseconds(40));
            } else {
                std::this_thread::sleep_for(std::chrono::milliseconds(100));
            }
        }
    });
}

void Mixer::stopPager() {
    pagerStop_.store(true);
    if (pager_.joinable()) pager_.join();
}

std::shared_ptr<Track> Mixer::find(const std::string& id) {
    const auto* list = activeTracks_.load(std::memory_order_acquire);
    if (list) for (auto& e : *list) if (e->id == id) return e;
    return nullptr;
}

namespace {
constexpr float kKnee = 0.95f;   // the limiter leaves peaks below this untouched (about -0.45 dBFS)
constexpr float kCeil = 0.989f;  // peaks approach this ceiling, about -0.1 dBFS, and never reach 1.0

// Gain that brings a peak of p onto the soft knee: 1 below the knee, then a smooth curve towards kCeil.
inline float limiterGain(float p) {
    if (p <= kKnee) return 1.f;
    const float out = kKnee + (kCeil - kKnee) * std::tanh((p - kKnee) / (kCeil - kKnee));
    return out / p;
}
// Gain of a clip's fade-in, fade-out and automation at position p (0 <= p < clipFrames).
inline float clipEnvelope(int64_t p, int64_t clipFrames, int64_t fadeIn, int64_t fadeOut, bool automationOn, float aStart, float aEnd) {
    float env = 1.f;
    if (fadeIn > 0 && p < fadeIn) env *= (float)p / (float)fadeIn;
    if (fadeOut > 0 && p > clipFrames - fadeOut) env *= std::max(0.f, (float)(clipFrames - p) / (float)fadeOut);
    if (automationOn) env *= aStart + (aEnd - aStart) * ((float)p / (float)std::max<int64_t>(1, clipFrames));
    return env;
}

}  // namespace

void Mixer::initLimiter() {
    const double r = rate_ > 0 ? rate_ : 48000;
    look_ = std::max<int32_t>(1, std::min<int32_t>(kLookMax - 1, (int32_t)(r * 0.005)));   // 5 ms lookahead
    attackC_ = (float)std::exp(-1.0 / (0.0005 * r));     // 0.5 ms attack
    releaseC_ = (float)std::exp(-1.0 / (0.060 * r));     // 60 ms release
    dcR_ = (float)std::exp(-2.0 * 3.14159265 * 20.0 / r); // DC blocker corner at 20 Hz
    resetLimiter();
}

void Mixer::resetLimiter() {
    pend_ = 0;
    limFresh_ = true;
    limEnv_ = 1.f;
    dcX1_[0] = dcX1_[1] = dcY1_[0] = dcY1_[1] = 0.f;
}

void Mixer::mixBlock(float* out, int32_t n, int64_t base) {
    std::fill(out, out + 2 * (size_t)n, 0.f);
    {
        const auto* tracks = activeTracks_.load(std::memory_order_acquire);
        if (resetFxLater_.exchange(false, std::memory_order_relaxed) && tracks)
            for (auto& t : *tracks) if (t->fx) t->fx->requestReset();
        bool anySolo = false;
        int64_t liveTotal = 0;
        if (tracks) for (auto& t : *tracks) {
            if (t->solo.load(std::memory_order_relaxed)) anySolo = true;
            liveTotal = std::max<int64_t>(liveTotal, t->offsetFrames.load(std::memory_order_relaxed) + t->frames - t->trimStartFrames.load(std::memory_order_relaxed) - t->trimEndFrames.load(std::memory_order_relaxed) + tailOf(*t));
        }
        total_.store(liveTotal, std::memory_order_relaxed);
        const float k = 1.f / 32768.f;
        if (tracks) for (auto& t : *tracks) {
                if (t->fx) t->fx->setTempo((float)bpm_.load(std::memory_order_relaxed));   // before the early-outs, so a muted track is current
                if (t->frames == 0 || !t->data || t->mute.load(std::memory_order_relaxed)) continue;
                if (anySolo && !t->solo.load(std::memory_order_relaxed)) continue;
                const float fader = std::isfinite(t->volume.load(std::memory_order_relaxed)) ? std::max(0.f, std::min(kTrackGainMaxLinear, t->volume.load(std::memory_order_relaxed))) : 1.f;
                const float lift = t->autoGain.load(std::memory_order_relaxed);
                const float liftTo = std::isfinite(lift) && lift > 0.f ? std::min(lift, 15.848932f) : 1.f;   // 15.85x = kMaxBoostDb (+24 dB)
                const float vol = fader;
                const float pan = std::isfinite(t->pan.load(std::memory_order_relaxed)) ? std::max(-1.f, std::min(1.f, t->pan.load(std::memory_order_relaxed))) : 0.f;
                if (!t->gainInitialized) { t->smoothedVolume = vol; t->smoothedPan = pan; t->smoothedLift = liftTo; t->gainInitialized = true; }
                const float liftFrom = t->smoothedLift, liftStep = (liftTo - liftFrom) / (float)std::max(1, n);
                auto liftAt = [&](int64_t i) { return liftFrom + liftStep * (float)(i + 1); };   // auto level, ramped over the block
                t->smoothedLift = liftTo;
                float curVol = t->smoothedVolume, curPan = t->smoothedPan;
                const float volStep = (vol - curVol) / (float)std::max(1, n);
                const float panStep = (pan - curPan) / (float)std::max(1, n);
                // A pan that is not moving (the normal case) needs cos/sin once per block, not once per sample.
                // A leftover difference below 1e-6 is snapped, so a finished ramp does not keep the trig path alive.
                const bool panFixed = std::fabs(pan - curPan) < 1e-6f;
                if (panFixed) curPan = pan;
                const float panStepUse = panFixed ? 0.f : panStep;
                float fixedCos = 0.f, fixedSin = 0.f;
                if (panFixed) { const float ang = (curPan + 1.f) * 0.25f * 3.14159265f; fixedCos = std::cos(ang); fixedSin = std::sin(ang); }
                auto nextGains = [&](float& gl, float& gr) {
                    curVol += volStep;
                    if (panFixed) { gl = curVol * fixedCos * 1.41421356f * k; gr = curVol * fixedSin * 1.41421356f * k; return; }
                    curPan += panStepUse;
                    const float ang = (curPan + 1.f) * 0.25f * 3.14159265f;
                    gl = curVol * std::cos(ang) * 1.41421356f * k;
                    gr = curVol * std::sin(ang) * 1.41421356f * k;
                };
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
                            const float g = liftAt(c0 + j); scratch_[2 * j] = applyLift(l, g); scratch_[2 * j + 1] = applyLift(r, g);
                        }
                        t->fx->process(scratch_, cn);
                        for (int32_t j = 0; j < cn; j++) { float gl, gr; nextGains(gl, gr); const int64_t local = start + c0 + j - trimStart; const float env = clipEnvelope(std::max<int64_t>(0, std::min(local, clipFrames - 1)), clipFrames, fadeIn, fadeOut, automationOn, automationStart, automationEnd); /* hold the last value over the FX tail */ out[2 * (c0 + j)] += scratch_[2 * j] * (gl / k) * env; out[2 * (c0 + j) + 1] += scratch_[2 * j + 1] * (gr / k) * env; }
                    }
                } else if (t->channels == 2) {
                    for (int64_t i = i0; i < i1; i++) {
                        float gl, gr; nextGains(gl, gr);
                        const int16_t* s2 = src + 2 * (start + i);
                        const int64_t local = start + i - trimStart; const float env = clipEnvelope(local, clipFrames, fadeIn, fadeOut, automationOn, automationStart, automationEnd);
                        const float g = liftAt(i);
                        out[2 * i] += applyLift(s2[0] * k, g) * (gl / k) * env;
                        out[2 * i + 1] += applyLift(s2[1] * k, g) * (gr / k) * env;
                    }
                } else {
                    for (int64_t i = i0; i < i1; i++) {
                        float gl, gr; nextGains(gl, gr);
                        const float v = applyLift(src[start + i] * k, liftAt(i)) / k;
                        const int64_t local = start + i - trimStart; const float env = clipEnvelope(local, clipFrames, fadeIn, fadeOut, automationOn, automationStart, automationEnd);
                        out[2 * i] += v * gl * env;
                        out[2 * i + 1] += v * gr * env;
                    }
                }
                // Float rounding leaves a finished ramp a few ulps short of the target; land on it so the next block is "fixed".
                if (std::fabs(pan - curPan) < 1e-4f) curPan = pan;
                t->smoothedVolume = curVol; t->smoothedPan = curPan;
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

}

void Mixer::renderChunk(float* out, int32_t n, SpscRing* mon) {
    if (resetAhead_.exchange(false, std::memory_order_acq_rel)) resetLimiter();   // a seek invalidates the mix ahead
    const int64_t base = playhead_.load(std::memory_order_relaxed);
    const int32_t span = n + look_;   // output frames plus their lookahead
    const int32_t have = pend_;       // frames already mixed (and filtered) on the previous call

    float* c = mixBuf_;
    std::copy(pendBuf_, pendBuf_ + 2 * (size_t)have, c);
    mixBlock(c + 2 * (size_t)have, span - have, base + have);

    // DC blocker on the newly mixed frames only; the carried frames were filtered when they were mixed.
    for (int32_t i = have; i < span; ++i) {
        for (int ch = 0; ch < 2; ++ch) {
            const float x = std::isfinite(c[2 * i + ch]) ? c[2 * i + ch] : 0.f;
            const float y = x - dcX1_[ch] + dcR_ * dcY1_[ch];
            dcX1_[ch] = x;
            dcY1_[ch] = y;
            c[2 * i + ch] = y;
        }
    }

    // Lookahead limiter. Output frame j takes the lowest gain target over frames [j, j+look_], so the gain is
    // already down when a peak arrives. A monotonic deque gives that minimum in O(1) per frame.
    int32_t head = 0, tail = 0;
    for (int32_t k = 0; k < span; ++k) {
        const float p = std::max(std::fabs(c[2 * k]), std::fabs(c[2 * k + 1]));
        tgt_[k] = limiterGain(p);
        while (tail > head && tgt_[dq_[tail - 1]] >= tgt_[k]) --tail;
        dq_[tail++] = k;
        if (k < look_) continue;
        const int32_t j = k - look_;
        while (dq_[head] < j) ++head;
        const float want = tgt_[dq_[head]];
        if (limFresh_) { limEnv_ = want; limFresh_ = false; }   // no history yet: start at the target, not at unity
        // Attack moves towards a lower gain, release back up. Both move towards the target and never overshoot it.
        limEnv_ = want < limEnv_ ? attackC_ * limEnv_ + (1.f - attackC_) * want
                                 : releaseC_ * limEnv_ + (1.f - releaseC_) * want;
        out[2 * j]     = std::max(-1.f, std::min(1.f, c[2 * j] * limEnv_));       // hard limit only as a last resort
        out[2 * j + 1] = std::max(-1.f, std::min(1.f, c[2 * j + 1] * limEnv_));
    }

    // Frames past this chunk are carried into the next call, already mixed and filtered.
    std::copy(c + 2 * (size_t)n, c + 2 * (size_t)span, pendBuf_);
    pend_ = look_;

    // The monitor is added after the limiter, so it keeps its own latency.
    if (mon && monitorOn_.load(std::memory_order_relaxed) && (recording_.load(std::memory_order_relaxed) || idleMon_.load(std::memory_order_relaxed)))
        addMonitor(out, n, mon);

    const int64_t np = base + n;
    if (!recording_.load(std::memory_order_relaxed) && np >= total_.load(std::memory_order_relaxed)) {
        running_.store(false, std::memory_order_release);   // reached the end
        playhead_.store(0, std::memory_order_relaxed);
        resetLimiter();
    } else {
        playhead_.store(np, std::memory_order_relaxed);
    }
}

void Mixer::addMonitor(float* out, int32_t n, SpscRing* mon) {
    if (flushMonitor_.exchange(false)) { mon->discard(mon->available()); monFx_->requestReset(); duck_ = 1.f; }
    size_t avail = mon->available();
    if (avail > (size_t)n * 4) mon->discard(avail - (size_t)n * 2);  // keep monitor latency bounded
    monFx_->setTempo((float)bpm_.load(std::memory_order_relaxed));
    const bool fx = monFx_->active();   // also true while a switched-off effect fades or a tail rings out
    const float from = monGainCur_, to = monGain_.load(std::memory_order_relaxed);
    const float step = (to - from) / (float)std::max<int32_t>(1, n);   // ramp over the block so dragging the slider doesn't click
    monGainCur_ = to;
    const float release = 1.f - std::exp(-1.f / (0.08f * (float)std::max(1, rate_)));
    for (int32_t done = 0; done < n;) {
        const int32_t chunk = std::min<int32_t>(n - done, 2048);
        const size_t got = mon->read(monTmp_, (size_t)chunk);
        // Mono mic, preamped, into the stereo chain. Missing frames are silence, so echo and reverb tails keep ringing.
        for (int32_t i = 0; i < chunk; i++) {
            const float v = (size_t)i < got ? softClip(monTmp_[i] * kMonitorPreamp) : 0.f;
            monSt_[2 * i] = v; monSt_[2 * i + 1] = v;
        }
        if (fx) monFx_->process(monSt_, chunk);
        for (int32_t i = 0; i < chunk; i++) {
            const float g = from + step * (float)(done + i + 1);
            float l = monSt_[2 * i] * g, r = monSt_[2 * i + 1] * g;
            l = std::isfinite(l) ? softClip(l) : 0.f;
            r = std::isfinite(r) ? softClip(r) : 0.f;
            float* o = out + 2 * (size_t)(done + i);
            // The voice goes on top; if the sum would pass full scale, the backing gives way (instantly, back over ~80 ms).
            const float voice = std::max(std::fabs(l), std::fabs(r)), back = std::max(std::fabs(o[0]), std::fabs(o[1]));
            const float need = voice + back > 0.989f ? (0.989f - voice) / back : 1.f;
            duck_ = need < duck_ ? need : duck_ + (need - duck_) * release;
            o[0] = o[0] * duck_ + l;
            o[1] = o[1] * duck_ + r;
        }
        done += chunk;
    }
}

void Mixer::render(float* out, int32_t frames, SpscRing* mon) {
    std::fill(out, out + 2 * (size_t)frames, 0.f);
    // Transport stopped but the mic is open for monitoring: no beat, only the live voice (through the monitor effects).
    if (!running_.load(std::memory_order_acquire)) {
        if (mon && monitorOn_.load(std::memory_order_relaxed) && idleMon_.load(std::memory_order_relaxed)) addMonitor(out, frames, mon);
        return;
    }
    for (int32_t done = 0; done < frames && running_.load(std::memory_order_acquire);) {
        const int32_t n = std::min<int32_t>(kChunk, frames - done);
        renderChunk(out + 2 * (size_t)done, n, mon);
        done += n;
    }
}

}  // namespace onion
