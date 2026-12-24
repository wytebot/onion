#include "mixer.h"
#include <algorithm>
#include <cmath>
#include <cstring>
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
            for (auto& t : *tracks) { if (t->fx) t->fx->requestReset(); t->mic.reset(); t->intake.reset(); t->rider.reset(0.f); if (t->tune) t->tune->reset(); }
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
                const float vol = fader;
                const float liftTo = std::isfinite(lift) && lift >= 1.f ? std::min(lift, 6.f) : 1.f;   // auto level, applied before the effects; 6x = the +15 dB cap
                const float pan = std::isfinite(t->pan.load(std::memory_order_relaxed)) ? std::max(-1.f, std::min(1.f, t->pan.load(std::memory_order_relaxed))) : 0.f;
                if (!t->gainInitialized) { t->smoothedLift = liftTo; t->smoothedVolume = vol; t->smoothedPan = pan; t->gainInitialized = true; }
                float curVol = t->smoothedVolume, curPan = t->smoothedPan;
                const float volStep = (vol - curVol) / (float)std::max(1, n);
                const float liftFrom = t->smoothedLift, liftStep = (liftTo - liftFrom) / (float)std::max(1, n);
                t->smoothedLift = liftTo;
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
                const bool studio = t->studio.load(std::memory_order_relaxed);
                if (studio && !t->mic.ready()) t->mic.prepare(rate_);
                const float blend = blend_.load(std::memory_order_relaxed);
                const bool mono = studio && t->channels == 1;   // recorded takes; stereo material is left as it is
                if (mono && !t->intake.ready()) t->intake.prepare(rate_);
                const bool tuned = mono && blend > 0.f && t->tune;
                const bool ride = mono && t->balance.load(std::memory_order_relaxed);
                if (tuned) t->tune->set(blend, blendMask_.load(std::memory_order_relaxed));
                if (ride && !t->riderReady) { t->rider.prepare(rate_); t->rider.reset(0.f); t->riderReady = true; }
                const int64_t lead = tuned ? rate_ / 200 : 0;   // read 5 ms ahead to make up for the tuner's delay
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
                if (useFx || studio) {
                    // Auto level -> soft clip -> StudioMic (vocals) -> effects -> fader/pan. Chunked so scratch_ stays fixed-size.
                    for (int64_t c0 = i0; c0 < i1; c0 += 4096) {
                        const int32_t cn = (int32_t)std::min<int64_t>(4096, i1 - c0);
                        for (int32_t j = 0; j < cn; j++) {
                            const int64_t sf = start + c0 + j + lead;
                            float l = 0.f, r = 0.f;
                            if (sf >= trimStart && sf < sourceEnd) {
                                if (t->channels == 2) { l = src[2 * sf] * k; r = src[2 * sf + 1] * k; } else { l = r = src[sf] * k; }
                            }
                            scratch_[2 * j] = l; scratch_[2 * j + 1] = r;
                        }
                        if (mono) {   // mono take: intake first, so the tuner, rider and effects all hear the cleaned voice
                            for (int32_t j = 0; j < cn; j++) mono_[j] = scratch_[2 * j];
                            t->intake.process(mono_, cn);
                            for (int32_t j = 0; j < cn; j++) scratch_[2 * j] = scratch_[2 * j + 1] = mono_[j];
                        }
                        if (tuned) {
                            for (int32_t j = 0; j < cn; j++) mono_[j] = scratch_[2 * j];
                            t->tune->process(mono_, cn);
                            for (int32_t j = 0; j < cn; j++) scratch_[2 * j] = scratch_[2 * j + 1] = mono_[j];
                        }
                        for (int32_t j = 0; j < cn; j++) {
                            const float g = liftFrom + liftStep * (float)(c0 + j + 1);
                            float l = scratch_[2 * j] * g, r = scratch_[2 * j + 1] * g;
                            if (ride) { t->rider.process(&l, 1); r = l; }
                            scratch_[2 * j] = softClip(l); scratch_[2 * j + 1] = softClip(r);
                        }
                        if (studio) t->mic.process(scratch_, cn);
                        if (useFx) t->fx->process(scratch_, cn);
                        for (int32_t j = 0; j < cn; j++) { float gl, gr; nextGains(gl, gr); const int64_t local = start + c0 + j - trimStart; const float env = clipEnvelope(std::max<int64_t>(0, std::min(local, clipFrames - 1)), clipFrames, fadeIn, fadeOut, automationOn, automationStart, automationEnd); /* hold the last value over the FX tail */ out[2 * (c0 + j)] += scratch_[2 * j] * (gl / k) * env; out[2 * (c0 + j) + 1] += scratch_[2 * j + 1] * (gr / k) * env; }
                    }
                } else if (t->channels == 2) {
                    for (int64_t i = i0; i < i1; i++) {
                        float gl, gr; nextGains(gl, gr);
                        const float g = liftFrom + liftStep * (float)(i + 1); gl *= g; gr *= g;
                        const int16_t* s2 = src + 2 * (start + i);
                        const int64_t local = start + i - trimStart; const float env = clipEnvelope(local, clipFrames, fadeIn, fadeOut, automationOn, automationStart, automationEnd);
                        out[2 * i] += s2[0] * gl * env;
                        out[2 * i + 1] += s2[1] * gr * env;
                    }
                } else {
                    for (int64_t i = i0; i < i1; i++) {
                        float gl, gr; nextGains(gl, gr);
                        const float g = liftFrom + liftStep * (float)(i + 1); gl *= g; gr *= g;
                        const float v = (float)src[start + i];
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
    // Device-aware perceptual output stage. Fixed-state, allocation-free and callback-safe.
    processSonic(out, n);

    const int64_t np = base + n;
    if (!recording_.load(std::memory_order_relaxed) && np >= total_.load(std::memory_order_relaxed)) {
        running_.store(false, std::memory_order_release);   // reached the end
        playhead_.store(0, std::memory_order_relaxed);
        resetLimiter();
    } else {
        playhead_.store(np, std::memory_order_relaxed);
    }
}

// Soft knee for the boosted live monitor: linear below 0.9, then a smooth bend that approaches 0.999 and never reaches 1.0.
inline float monitorKnee(float x) {
    if (!std::isfinite(x)) return 0.f;
    const float a = std::fabs(x);
    if (a <= 0.9f) return x;
    const float y = 0.9f + 0.099f * std::tanh((a - 0.9f) / 0.099f);
    return x < 0.f ? -y : y;
}

// The mic and the speaker run on separate clocks, so the mic ring slowly gains or loses frames. Reading the ring at a
// ratio that follows its fill level (linear interpolation) pulls the fill back to a 5 ms cushion without the hard jumps
// that used to click. The ratio stays within +-0.2%, far too small to hear as pitch.
void Mixer::monResample(SpscRing* mon, float* dst, int32_t n) {
    const double target = (double)n + (double)rate_ * 0.005;   // this block plus a 5 ms cushion; less than a block would run dry
    const double buffered = (double)monQn_ + (double)mon->available();
    const double err = std::max(-1.0, std::min(1.0, (buffered - target) / target));
    const double r = 1.0 + 0.002 * err;
    const int32_t want = (int32_t)std::ceil((double)n * r) + 2;
    if (monQn_ < want) {
        const int32_t need = std::min(want - monQn_, kMonQMax - monQn_);
        monQn_ += (int32_t)mon->read(monQ_ + monQn_, (size_t)std::max(0, need));
    }
    // Stage index 0 is monPrev_, index k is monQ_[k-1]. Positions past the queue read as silence.
    const int32_t S = 1 + monQn_;
    auto at = [&](int32_t k) { return k == 0 ? monPrev_ : monQ_[k - 1]; };
    for (int32_t i = 0; i < n; i++) {
        const double p = monFrac_ + (double)i * r;
        const int32_t k = (int32_t)p;
        const float f = (float)(p - (double)k);
        float v = 0.f;
        if (k + 1 < S) v = at(k) + (at(k + 1) - at(k)) * f;
        else if (k < S) v = at(k) * (1.f - f);
        dst[i] = std::isfinite(v) ? v : 0.f;
    }
    const double pos = monFrac_ + (double)n * r;
    const int32_t c = (int32_t)pos;
    if (c <= monQn_) {
        if (c > 0) {
            monPrev_ = monQ_[c - 1];
            std::memmove(monQ_, monQ_ + c, (size_t)(monQn_ - c) * sizeof(float));
            monQn_ -= c;
        }
        monFrac_ = pos - (double)c;
    } else {
        // The mic ran dry: start again from silence at the current position, so the gap is silent, not a repeated frame.
        monPrev_ = 0.f; monQn_ = 0; monFrac_ = pos - (double)c;
    }
}

void Mixer::processSonic(float* out, int32_t n) {
    const int profile = sonicProfile_.load(std::memory_order_relaxed);
    const float amount = sonicStrength_.load(std::memory_order_relaxed);
    if (profile == 0 || amount <= 0.001f) return; // neutral/auto not resolved: preserve the original mix
    const float lowHz = profile == 2 ? 190.f : (profile == 1 ? 115.f : 85.f);
    const float midHz = profile == 2 ? 1800.f : 1100.f;
    const float aLow = 1.f - std::exp(-6.2831853f * lowHz / (float)rate_);
    const float aMid = 1.f - std::exp(-6.2831853f * midHz / (float)rate_);
    const float strength = amount;
    const float lowBoost = profile == 1 ? 0.10f : (profile == 2 ? -0.16f : (profile == 4 ? 0.04f : 0.f));
    const float midBoost = profile == 1 ? 0.13f : (profile == 2 ? 0.18f : (profile == 4 ? 0.06f : 0.f));
    const float highBoost = profile == 1 ? 0.08f : (profile == 2 ? 0.06f : (profile == 4 ? 0.04f : 0.f));
    const float ceiling = profile == 3 ? 0.89125094f : 0.89125094f; // -1 dBFS sample ceiling; conservative on tiny transducers too
    const float attack = std::exp(-1.f / (0.003f * (float)rate_));
    const float release = std::exp(-1.f / (0.090f * (float)rate_));
    for (int32_t i = 0; i < n; ++i) {
        float x[2] = {out[2*i], out[2*i+1]};
        float peak = std::max(std::fabs(x[0]), std::fabs(x[1]));
        sonicEnv_ = peak > sonicEnv_ ? attack * sonicEnv_ + (1.f-attack)*peak : release * sonicEnv_ + (1.f-release)*peak;
        // Gentle level rider only when signal is already healthy; never amplify silence/noise.
        const float target = sonicEnv_ > 0.10f ? std::min(1.18f, 0.92f / sonicEnv_) : 1.f;
        sonicGain_ += (target - sonicGain_) * (target < sonicGain_ ? 0.035f : 0.0015f);
        for (int ch=0; ch<2; ++ch) {
            sonicLow_[ch] += aLow * (x[ch] - sonicLow_[ch]);
            sonicMid_[ch] += aMid * (x[ch] - sonicMid_[ch]);
            const float low = sonicLow_[ch];
            const float mid = sonicMid_[ch] - low;
            const float high = x[ch] - sonicMid_[ch];
            float y = x[ch] + strength * (lowBoost*low + midBoost*mid + highBoost*high);
            y *= sonicGain_;
            // Smooth soft knee followed by a hard safety ceiling.
            const float a = std::fabs(y);
            if (a > ceiling * 0.78f) { const float over = a - ceiling*0.78f; y = std::copysign(ceiling*0.78f + (ceiling*0.22f)*std::tanh(over/(ceiling*0.22f)), y); }
            out[2*i+ch] = std::max(-ceiling, std::min(ceiling, y));
        }
    }
}

void Mixer::addMonitor(float* out, int32_t n, SpscRing* mon) {
    if (flushMonitor_.exchange(false)) { mon->discard(mon->available()); monFx_->requestReset(); monMic_.reset(); monIntake_.reset(); monRider_.reset(); monQn_ = 0; monPrev_ = 0.f; monFrac_ = 0.0; }
    monFx_->setTempo((float)bpm_.load(std::memory_order_relaxed));
    const bool fx = monFx_->active();   // also true while a switched-off effect fades or a tail rings out
    const float from = monGainCur_, to = monGain_.load(std::memory_order_relaxed);
    const float step = (to - from) / (float)std::max<int32_t>(1, n);   // ramp over the block so dragging the slider doesn't click
    monGainCur_ = to;
    int32_t done = 0;
    while (done < n) {
        const int32_t chunk = std::min<int32_t>(n - done, 2048);
        monResample(mon, monTmp_, chunk);   // always a full chunk: a dry mic gives silence, not a short block
        const bool studio = monStudio_.load(std::memory_order_relaxed);
        if (studio) monIntake_.process(monTmp_, chunk);   // first stage on the live mic
        monTune_->process(monTmp_, chunk);
        if (studio) monRider_.process(monTmp_, chunk);
        // Mono mic into the stereo chain. Missing frames are silence, so echo and reverb tails keep ringing after the voice stops.
        for (int32_t i = 0; i < chunk; i++) { const float v = monTmp_[i]; monSt_[2 * i] = v; monSt_[2 * i + 1] = v; }
        if (studio) monMic_.process(monSt_, chunk);
        if (fx) monFx_->process(monSt_, chunk);
        for (int32_t i = 0; i < 2 * chunk; i++) { const float v = monSt_[i] * (from + step * (float)(done + i / 2 + 1)); out[2 * (size_t)done + i] += std::isfinite(v) ? v : 0.f; }
        done += chunk;
    }
    // Always on: it is transparent below 0.9, and without the output stage it is what stops beat + voice from hard-clipping.
    for (int32_t i = 0; i < 2 * n; i++) out[i] = monitorKnee(out[i]);   // effects or the fader can boost (up to +18 dB): bend the peaks, don't hard-clip them
}

void Mixer::render(float* out, int32_t frames, SpscRing* mon) {
    std::fill(out, out + 2 * (size_t)frames, 0.f);
    // Transport stopped but the mic is open for monitoring: no beat, only the live voice (through the monitor effects).
    if (!running_.load(std::memory_order_acquire)) {
        if (mon && monitorOn_.load(std::memory_order_relaxed) && idleMon_.load(std::memory_order_relaxed)) addMonitor(out, frames, mon);
        processSonic(out, frames);
        return;
    }
    for (int32_t done = 0; done < frames && running_.load(std::memory_order_acquire);) {
        const int32_t n = std::min<int32_t>(kChunk, frames - done);
        renderChunk(out + 2 * (size_t)done, n, mon);
        done += n;
    }
}

}  // namespace onion
