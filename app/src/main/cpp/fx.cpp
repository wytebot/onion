#include "fx.h"
#include "fastmath.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <cstdint>

namespace onion {
namespace {
constexpr float PI = 3.14159265358979f;
constexpr int CH = 32;           // control grid in frames: while a setting is moving, derived values are refreshed every CH frames of the running sample clock
constexpr float REV_K = 2.0f;   // freeverb->web-IR level match, calibrated by the host test
inline float clampf(float v, float a, float b) { return v < a ? a : v > b ? b : v; }
inline float dbToLin(float db) { return std::pow(10.f, db / 20.f); }
inline float linToDb(float x) { return 20.f * std::log10(std::max(x, 1e-9f)); }
// Per-sample versions (compressor, gate, activity followers): polynomial log2/exp2, within 0.005 dB.
inline float fastDb(float x) { return fast::linToDb(x); }
inline float fastLin(float db) { return fast::dbToLin(db); }
inline float flush(float v) { return std::fabs(v) < 1e-20f ? 0.f : v; }

enum class T { LP, HP, BP, Peak, LowShelf, HighShelf };

// RBJ biquad matching Web Audio's BiquadFilterNode (Q of LP/HP is in dB there; shelves use slope 1).
struct Biquad {
    // Coefficients glide linearly to a new target over `ramp` samples instead of stepping, and a re-configuration keeps the filter
    // state (so changing a parameter never zeroes the memory of a running filter). The first configuration after a reset snaps.
    // Linear interpolation between two stable biquads stays stable (the stability region of (a1, a2) is convex).
    static constexpr int kRamp = 32;
    float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1[2] = {0, 0}, z2[2] = {0, 0};
    float t0 = 1, t1 = 0, t2 = 0, u1 = 0, u2 = 0;   // target coefficients
    float d0 = 0, d1 = 0, d2 = 0, e1 = 0, e2 = 0;   // per-sample step while gliding
    int left = 0; bool primed = false;
    void apply(float nb0, float nb1, float nb2, float na1, float na2, int ramp = kRamp) {
        if (!primed) { b0 = t0 = nb0; b1 = t1 = nb1; b2 = t2 = nb2; a1 = u1 = na1; a2 = u2 = na2; left = 0; primed = true; return; }
        if (nb0 == t0 && nb1 == t1 && nb2 == t2 && na1 == u1 && na2 == u2) return;   // same target: leave a glide in flight alone
        t0 = nb0; t1 = nb1; t2 = nb2; u1 = na1; u2 = na2;
        if (ramp <= 1) { b0 = t0; b1 = t1; b2 = t2; a1 = u1; a2 = u2; left = 0; return; }
        const float r = 1.f / (float)ramp;
        left = ramp; d0 = (t0 - b0) * r; d1 = (t1 - b1) * r; d2 = (t2 - b2) * r; e1 = (u1 - a1) * r; e2 = (u2 - a2) * r;
    }
    inline void step() {
        if (left > 0) {
            if (--left == 0) { b0 = t0; b1 = t1; b2 = t2; a1 = u1; a2 = u2; }
            else { b0 += d0; b1 += d1; b2 += d2; a1 += e1; a2 += e2; }
        }
    }
    void set(T t, float fs, float f, float q, float gainDb = 0, int ramp = kRamp) {
        f = clampf(f, 10.f, fs * 0.49f);
        const float w = 2 * PI * f / fs, cw = std::cos(w), sw = std::sin(w);
        float B0, B1, B2, A0, A1, A2;
        if (t == T::LP || t == T::HP) {
            const float alpha = sw / (2 * std::pow(10.f, q / 20.f));
            A0 = 1 + alpha; A1 = -2 * cw; A2 = 1 - alpha;
            if (t == T::LP) { B0 = (1 - cw) / 2; B1 = 1 - cw; B2 = B0; } else { B0 = (1 + cw) / 2; B1 = -(1 + cw); B2 = B0; }
        } else if (t == T::BP) {
            const float alpha = sw / (2 * std::max(q, 0.01f));
            B0 = alpha; B1 = 0; B2 = -alpha; A0 = 1 + alpha; A1 = -2 * cw; A2 = 1 - alpha;
        } else if (t == T::Peak) {
            const float A = std::pow(10.f, gainDb / 40.f), alpha = sw / (2 * std::max(q, 0.01f));
            B0 = 1 + alpha * A; B1 = -2 * cw; B2 = 1 - alpha * A; A0 = 1 + alpha / A; A1 = -2 * cw; A2 = 1 - alpha / A;
        } else {
            const float A = std::pow(10.f, gainDb / 40.f), alpha = sw / 2 * std::sqrt(2.f), sq = 2 * std::sqrt(A) * alpha;
            if (t == T::LowShelf) {
                B0 = A * ((A + 1) - (A - 1) * cw + sq); B1 = 2 * A * ((A - 1) - (A + 1) * cw); B2 = A * ((A + 1) - (A - 1) * cw - sq);
                A0 = (A + 1) + (A - 1) * cw + sq; A1 = -2 * ((A - 1) + (A + 1) * cw); A2 = (A + 1) + (A - 1) * cw - sq;
            } else {
                B0 = A * ((A + 1) + (A - 1) * cw + sq); B1 = -2 * A * ((A - 1) + (A + 1) * cw); B2 = A * ((A + 1) + (A - 1) * cw - sq);
                A0 = (A + 1) - (A - 1) * cw + sq; A1 = 2 * ((A - 1) - (A + 1) * cw); A2 = (A + 1) - (A - 1) * cw - sq;
            }
        }
        apply(B0 / A0, B1 / A0, B2 / A0, A1 / A0, A2 / A0, ramp);
    }
    inline float run(float x, int c) {
        if (c == 0) step();   // coefficients advance once per sample, on the first channel
        const float y = b0 * x + z1[c];
        z1[c] = flush(b1 * x - a1 * y + z2[c]);
        z2[c] = flush(b2 * x - a2 * y);
        return y;
    }
    void clear() { z1[0] = z1[1] = z2[0] = z2[1] = 0; }
    /** Back to an unconfigured identity filter: the next set() snaps instead of gliding. */
    void reset() { clear(); b0 = t0 = 1; b1 = b2 = a1 = a2 = t1 = t2 = u1 = u2 = 0; left = 0; primed = false; }
};

struct Cascade {  // a few biquads in series; fixed capacity so (re)configuring never touches the heap
    static constexpr int CAP = 8;
    Biquad s[CAP]; int n = 0;
    /** Keeps the stages that stay (state and coefficients), so a re-configuration glides instead of zeroing the filters.
     *  Stages beyond `count` are dropped and come back fresh. */
    void resize(int count) { n = count < 0 ? 0 : count > CAP ? CAP : count; for (int i = n; i < CAP; i++) s[i].reset(); }
    void reset() { for (int i = 0; i < CAP; i++) s[i].reset(); }
    void clear() { for (int i = 0; i < n; i++) s[i].clear(); }
    inline float run(float x, int c) { for (int i = 0; i < n; i++) x = s[i].run(x, c); return x; }
};

/** Tiny fixed-capacity list for the configuration code (no allocation). */
template <class T, int CAP> struct FixedVec {
    T v[CAP]; int n = 0;
    void push_back(const T& x) { if (n < CAP) v[n++] = x; }
    int size() const { return n; }
    T& operator[](int i) { return v[i]; }
    const T& operator[](int i) const { return v[i]; }
    T* begin() { return v; } T* end() { return v + n; }
    FixedVec() = default;
    FixedVec(std::initializer_list<T> l) { for (const T& x : l) push_back(x); }
};

// Feed-forward compressor with soft knee, stereo-linked detector (no Web Audio auto make-up: `makeupDb` is explicit).
struct Comp {
    float thr = -20, ratio = 3, knee = 12, makeupDb = 0, ac = 0, rc = 0, gr = 0;
    void cfg(float fs, float t, float r, float k, float att, float rel, float mk) {
        thr = clampf(t, -100, 0); ratio = clampf(r, 1, 20); knee = clampf(k, 0, 40); makeupDb = mk;
        ac = 1.f - std::exp(-1.f / (std::max(att, 1e-4f) * fs)); rc = 1.f - std::exp(-1.f / (std::max(rel, 1e-3f) * fs));
    }
    inline float gain(float l, float r) {
        const float db = fastDb(std::max(std::fabs(l), std::fabs(r))), over = db - thr, s = 1.f / ratio - 1.f;
        float g = 0;
        if (2 * over > knee) g = s * over; else if (2 * over > -knee) { const float x = over + knee / 2; g = s * x * x / (2 * std::max(knee, 1e-3f)); }
        const float target = -g;
        gr += (target - gr) * (target > gr ? ac : rc);
        return fastLin(-gr + makeupDb * std::min(1.f, std::max(0.f, gr) / 6.f));   // makeup only while compressing: a quiet passage gets none
    }
    void clear() { gr = 0; }
};

struct Delay {
    std::vector<float> buf; int w = 0;
    void init(int n) { buf.assign((size_t)std::max(n, 2), 0.f); w = 0; }
    inline void push(float x) { buf[(size_t)w] = x; if (++w >= (int)buf.size()) w = 0; }
    inline float tap(float d) const {  // fractional delay in samples, linear interpolation
        const int n = (int)buf.size();
        float p = (float)w - d; while (p < 0) p += (float)n;
        const int i0 = (int)p % n, i1 = (i0 + 1) % n; const float f = p - std::floor(p);
        return buf[(size_t)i0] + (buf[(size_t)i1] - buf[(size_t)i0]) * f;
    }
    void clear() { std::fill(buf.begin(), buf.end(), 0.f); }
};

// Openness of a gate that follows a signal's level: 0 below -50 dBFS, 1 above -20 dBFS. The envelope rises at kA, falls at kR.
inline float activityFollow(float& env, float l, float r, float kA, float kR) {
    const float lv = std::max(std::fabs(l), std::fabs(r));
    env += (lv - env) * (lv > env ? kA : kR);
    return clampf((fastDb(env) + 50.f) / 30.f, 0.f, 1.f);
}

// Effect keys in a fixed order: the audio thread indexes arrays with these instead of looking up strings.
enum K { K_highpass, K_gate, K_eq, K_bass, K_deesser, K_compressor, K_saturation, K_chorus, K_echo, K_reverb, K_stereo, K_limiter,
    K_flanger, K_phaser, K_tremolo, K_bitcrusher, K_autopan, K_ringRobot, K_ringBell, K_ringTremor, K_lofitape, K_vinyl, K_sweepLow, K_sweepBand, K_sweepTide,
    K_voiceHigh, K_voiceBaby, K_voiceBehind, K_exciter, K_transient, K_autowah, K_spring, K_parallel, K_vocalDepth, K_COUNT };
const char* const kKeyNames[K_COUNT] = {"highpass", "gate", "eq", "bass", "deesser", "compressor", "saturation", "chorus", "echo", "reverb", "stereo", "limiter",
    "flanger", "phaser", "tremolo", "bitcrusher", "autopan", "ringRobot", "ringBell", "ringTremor", "lofitape", "vinyl", "sweepLow", "sweepBand", "sweepTide",
    "voiceHigh", "voiceBaby", "voiceBehind", "exciter", "transient", "autowah", "spring", "parallel", "vocalDepth"};
int keyIndex(const std::string& k) { for (int i = 0; i < K_COUNT; i++) if (k == kKeyNames[i]) return i; return -1; }

/** Preset name in a fixed buffer: copying it never allocates (std::string would for names over 15 chars). */
struct Name {
    char c[32];
    Name() { c[0] = 0; }
    void assign(const std::string& s) { size_t n = std::min<size_t>(s.size(), sizeof c - 1); std::memcpy(c, s.data(), n); std::memset(c + n, 0, sizeof c - n); }
    bool operator==(const char* o) const { return std::strcmp(c, o) == 0; }
    bool operator!=(const Name& o) const { return std::memcmp(c, o.c, sizeof c) != 0; }
};
struct Spec { float amount = 50, mix = 1; Name preset; bool on = false; };

/** One effect's settings handed from the control thread to the audio thread without a lock (seqlock; the audio side never waits and never allocates). */
struct Slot {
    static constexpr int W = 3 + 8;
    std::atomic<uint32_t> seq{0}; std::atomic<uint32_t> w[W];
    Slot() { for (auto& x : w) x.store(0, std::memory_order_relaxed); }
    void publish(const Spec& sp) {   // single writer at a time (FxChain::set holds a writers-only mutex)
        uint32_t q[W]; std::memcpy(&q[0], &sp.amount, 4); std::memcpy(&q[1], &sp.mix, 4); q[2] = sp.on ? 1u : 0u; std::memcpy(&q[3], sp.preset.c, 32);
        const uint32_t s0 = seq.load(std::memory_order_relaxed);
        seq.store(s0 + 1, std::memory_order_relaxed); std::atomic_thread_fence(std::memory_order_release);
        for (int i = 0; i < W; i++) w[i].store(q[i], std::memory_order_relaxed);
        seq.store(s0 + 2, std::memory_order_release);
    }
    /** Audio thread: true and `out` filled when there is a new, consistent version; false when unchanged or a write is in progress (retry next block). */
    bool poll(uint32_t& seen, Spec& out) const {
        const uint32_t s1 = seq.load(std::memory_order_acquire);
        if (s1 == seen || (s1 & 1u)) return false;
        uint32_t q[W]; for (int i = 0; i < W; i++) q[i] = w[i].load(std::memory_order_relaxed);
        std::atomic_thread_fence(std::memory_order_acquire);
        if (seq.load(std::memory_order_relaxed) != s1) return false;
        std::memcpy(&out.amount, &q[0], 4); std::memcpy(&out.mix, &q[1], 4); out.on = q[2] != 0; std::memcpy(out.preset.c, &q[3], 32);
        seen = s1; return true;
    }
};

// Freeverb-style room used for reverb, spring and the distant voice. `decay` is the RT60 in seconds.
struct Rev {
    struct Comb { Delay d; int len = 0; float fb = 0, store = 0; };
    struct Ap { Delay d; int len = 0; };
    Comb cl[8], cr[8]; Ap al[4], ar[4]; Delay pre; int preN = 0; float preCur = 0; bool preInit = false; float damp = .5f; Biquad hp, lp; int fs = 48000;
    void init(int rate) {
        fs = rate; pre.init(rate / 5);
        static const int cd[8] = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617}, ad[4] = {556, 441, 341, 225};
        for (int i = 0; i < 8; i++) { cl[i].len = std::max(8, cd[i] * rate / 44100); cr[i].len = std::max(8, (cd[i] + 23) * rate / 44100); cl[i].d.init(cl[i].len); cr[i].d.init(cr[i].len); }
        for (int i = 0; i < 4; i++) { al[i].len = std::max(8, ad[i] * rate / 44100); ar[i].len = std::max(8, (ad[i] + 23) * rate / 44100); al[i].d.init(al[i].len); ar[i].d.init(ar[i].len); }
    }
    void setup(float decay, float damping, float preSec, float lpHz, float hpHz) {
        damp = clampf(damping, .05f, .85f); preN = (int)(preSec * fs);
        if (!preInit) { preCur = (float)preN; preInit = true; }   // later changes slew in run(): the pre-delay tap never jumps
        for (int i = 0; i < 8; i++) { cl[i].fb = std::pow(10.f, -3.f * cl[i].len / (decay * fs)); cr[i].fb = std::pow(10.f, -3.f * cr[i].len / (decay * fs)); }
        hp.set(T::HP, (float)fs, hpHz, .7f); lp.set(T::LP, (float)fs, lpHz, .7f);
    }
    inline void run(float in, float& oL, float& oR) {
        pre.push(in);
        { const float dp = (float)preN - preCur; preCur = std::fabs(dp) <= .5f ? (float)preN : preCur + (dp > 0 ? .5f : -.5f); }
        const float x = (preN > 0 || preCur > 0.f ? pre.tap(preCur) : in) * .015f;
        float l = 0, r = 0;
        for (int k = 0; k < 8; k++) {
            float y = flush(cl[k].d.tap((float)cl[k].len - 1 + 1e-3f)); cl[k].store = y * (1 - damp) + cl[k].store * damp; cl[k].d.push(x + cl[k].store * cl[k].fb); l += y;
            y = flush(cr[k].d.tap((float)cr[k].len - 1 + 1e-3f)); cr[k].store = y * (1 - damp) + cr[k].store * damp; cr[k].d.push(x + cr[k].store * cr[k].fb); r += y;
        }
        for (int k = 0; k < 4; k++) {
            { const float b = al[k].d.tap((float)al[k].len - 1 + 1e-3f), o = -l + b; al[k].d.push(l + b * .5f); l = o; }
            { const float b = ar[k].d.tap((float)ar[k].len - 1 + 1e-3f), o = -r + b; ar[k].d.push(r + b * .5f); r = o; }
        }
        oL = lp.run(hp.run(l, 0), 0); oR = lp.run(hp.run(r, 1), 1);
    }
    void clear() { pre.clear(); hp.reset(); lp.reset(); preInit = false; for (auto& c : cl) { c.d.clear(); c.store = 0; } for (auto& c : cr) { c.d.clear(); c.store = 0; } for (auto& a : al) a.d.clear(); for (auto& a : ar) a.d.clear(); }
};
}  // namespace

bool fxSupported(const std::string& k) { return keyIndex(k) >= 0; }

struct FxChain::Impl {
    int fs;
    std::mutex wmu;                      // control threads only (set()); the audio thread never takes it
    Spec ctl[K_COUNT];                   // control-side copy, guarded by wmu
    Slot slots[K_COUNT];                 // lock-free hand-off to the audio thread
    uint32_t seen[K_COUNT] = {0};        // audio thread: last slot version applied
    Spec cur[K_COUNT];                   // audio thread: latest settings (the target)
    // What actually runs. amount/mix glide toward `cur`; a preset change or an on/off change is a short crossfade through the dry signal
    // (enStart -> enEnd across one control chunk). Nothing here is read by another thread.
    Spec vw[K_COUNT];
    float enStart[K_COUNT], enEnd[K_COUNT];
    bool swp[K_COUNT] = {false};         // fading out so the preset can change
    bool busy = false;                   // something is gliding or fading: process in grid-aligned chunks
    int chunkPhase = 0;                  // frames into the current control chunk where this block starts

    // per-stage state
    Cascade hp, eq, tel, bassBody, bassRumble, bassLo, bassHp, bassLp, ds_band, satTone, fbLp, fbHp, revHpL, revHpR, revLpL, revLpR, chBand;
    float gateEnv = 0, gateKA = 0, gateKR = 0; bool gateOpen = false;
    Comp comp1, comp2, ds_comp, lim;
    Delay chA, chB, echoL, echoR, limA, limB;
    Delay msBuf; float msPh = 0;        // Micro-pitch double (a Stereo Width preset): its own line, so it can run together with the chorus
    float echoTs = 0;                    // current echo time in frames; glides towards the tempo target
    float lfoA = 0, lfoB = 0, lfoC = 0;
    Rev rvMain, rvSpring, rvDist;
    float revBoost = 1.f;
    float revEnvL = 0, revEnvR = 0;      // input level followers for the reverb image
    // modulation / misc state
    Delay flA, lfA, lfB, tapeA, tapeB;
    Biquad swF[3], awF, exHp, trFast, trSlow, trBody, vhHp, vhShelf, vbHp, vbPk, vbHs, vdLp, vdPk, vdHs, vdPre2;
    Biquad tapeHp, tapeLp, hissHp, hissLp, bcLp1, bcLp2, vinHp, vinLp, ringLp;
    Comp vdComp, parComp;
    Biquad vdBody, vdPres, vdAir;
    Biquad phAp[6][1];
    float ph[24] = {0};
    uint32_t seed = 12345;
    float vinNoiseLp = 0, popAmp = 0, popTail = 0; int popLeft = 0; float popSgn = 1;
    float vinEnv = 0, tapeEnv = 0;       // input level followers that open the hiss/crackle beds
    float envFast = 0, envSlow = 0, awEnv = 0;
    int ctr = 1; bool cfgDirty = true;
    std::atomic<float> bpm{120.f};       // project tempo, set from any thread (see FxChain::setTempo)
    // Running sample count across blocks. Coefficient updates are keyed to it, so the result does not depend on block size.
    int64_t sampleClock = 0;
    float flFb[2] = {0, 0}, tapeWow = 0;
    float bcHold[2] = {0, 0}; int bcCount = 0;
    inline float noise() { seed = seed * 1664525u + 1013904223u; return (float)(seed >> 8) / 8388608.f - 1.f; }

    explicit Impl(int rate) : fs(rate) {
        for (int k = 0; k < K_COUNT; k++) enStart[k] = enEnd[k] = 0.f;
        chA.init(fs / 10); chB.init(fs / 10); msBuf.init(fs / 10); echoL.init((int)(fs * 2.5f)); echoR.init((int)(fs * 2.5f));   // room for a dotted quarter at 40 BPM
        limA.init((int)(fs * .004f) + 4); limB.init((int)(fs * .004f) + 4);
        flA.init((int)(fs * .06f)); lfA.init((int)(fs * .06f)); lfB.init((int)(fs * .06f)); tapeA.init((int)(fs * .06f)); tapeB.init((int)(fs * .06f));
        rvMain.init(fs); rvSpring.init(fs); rvDist.init(fs);
    }

    static float defMix(const std::string& k) {
        // Default wet levels when the control has no Mix of its own.
        if (k == "bass") return .9f;
        if (k == "saturation") return .45f;
        if (k == "chorus") return .55f;
        if (k == "echo") return .35f;
        if (k == "reverb") return .32f;
        if (k == "stereo") return .7f;
        if (k == "spring") return .25f;
        return 1.f;
    }

    // ---- stage configuration (parameters ported from audio.ts) ----
    void cfgHighpass(const Spec& s) {
        const float a = s.amount;
        if (s.preset == "Plosive cleanup" || s.preset == "Thin radio") {
            const float f = s.preset == "Plosive cleanup" ? 130 + a * .6f : 300 + a * 1.2f;
            hp.resize(2); hp.s[0].set(T::HP, (float)fs, f, .54f); hp.s[1].set(T::HP, (float)fs, f, 1.3f);
        } else { const float f = clampf(55 + a * .5f, 55, 90); hp.resize(2); hp.s[0].set(T::HP, (float)fs, f, -5.33f); hp.s[1].set(T::HP, (float)fs, f, 2.32f); }   // Q is in dB: a flat 4th-order Butterworth, no bump above the cut
    }
    struct Band { T t; float f, q, g; };
    void cfgEq(const Spec& s) {
        const float F = (float)fs, a = s.amount, p0 = 0;
        (void)p0;
        FixedVec<Band, 8> bands;
        float k = clampf(a / 34.f, .2f, 3.f);
        const Name& p = s.preset;
        auto hpBand = [](float f) { return Band{T::HP, f, .7f, 0}; };
        if (p == "Telephone") {
            const float ta = clampf(a / 100.f, 0, 1), h = 300 + ta * 500, l = 5200 - ta * 2800;
            bands = {{T::HP, h, .8f, 0}, {T::HP, h, .8f, 0}, {T::LP, l, .8f, 0}, {T::LP, l, .8f, 0}, {T::Peak, 1700, 1.4f, 3 + ta * 9}};
        } else {
            FixedVec<Band, 8> sp;
            if (p == "Brightness") sp = {{T::Peak, 220, .9f, -1.5f}, {T::Peak, 5000, .8f, 3}, {T::HighShelf, 9500, .7f, 5}};
            else if (p == "Mid-range scoop") sp = {{T::LowShelf, 90, .7f, 2}, {T::Peak, 700, .8f, -6}, {T::Peak, 3500, 1, 2}, {T::HighShelf, 10000, .7f, 2.5f}};
            else if (p == "Low and high boost") sp = {{T::LowShelf, 150, .7f, 3.5f}, {T::Peak, 320, 1.05f, -3.5f}, {T::Peak, 3800, .82f, 4}, {T::HighShelf, 10000, .7f, 4.5f}};
            else if (p == "Behind you") { sp = {hpBand(140), {T::LowShelf, 220, .7f, 2}, {T::Peak, 2800, .8f, -7}, {T::Peak, 5200, .8f, -6}, {T::HighShelf, 4200, .7f, -11}}; k = clampf(a / 60.f, .3f, 1.6f); }
            else if (p == "Deep & clear") sp = {hpBand(70), {T::LowShelf, 110, .7f, 6}, {T::Peak, 260, 1, -3.5f}, {T::Peak, 3000, .9f, 4.5f}, {T::HighShelf, 10000, .7f, 4}};
            else { sp = {{T::Peak, 150, .85f, 1.2f}, {T::Peak, 360, 1.f, -2.5f}, {T::Peak, 4800, .9f, 2.5f}, {T::HighShelf, 11000, .7f, 2.5f}}; k = clampf(a / 55.f, .2f, 3.f); }   // Vocal clarity (default)
            for (auto& b : sp) { if (b.t != T::HP) b.g = clampf(b.g * k, -12, 12); bands.push_back(b); }
        }
        eq.resize(bands.size());
        for (int i = 0; i < bands.size(); i++) eq.s[i].set(bands[i].t, F, bands[i].f, bands[i].q, bands[i].g);
    }
    void cfgBass(const Spec& s) {
        const float F = (float)fs, a = clampf(s.amount / 100.f, 0, 1);
        // Four voicings, not four levels. Warmth: round low mids. Deep bass: weight around 75 to 110 Hz. Bass lift: punch around 160 to 220 Hz and brighter
        // harmonics, so the bass is heard on small speakers. Massive deep: sub shelf near 55 Hz with a cleared low mid.
        const Name& p = s.preset;
        const bool deep = p == "Deep bass", lift = p == "Bass lift", massive = p == "Massive deep";
        bassBody.resize(3);
        const bool chest = p == "Chest body";   // +2 to +4 dB around 120 to 200 Hz and nothing else; the Bass & Punch card
        if (chest) { bassBody.s[0].set(T::Peak, F, 155, 1.1f, 1.f + 1.5f * a); bassBody.s[1].set(T::Peak, F, 155, 1.1f, 0); bassBody.s[2].set(T::Peak, F, 320, 1.05f, -1.f * a); }
        else if (deep) { bassBody.s[0].set(T::LowShelf, F, 75, .72f, 3 + 8 * a); bassBody.s[1].set(T::Peak, F, 110, .9f, 1 + 4 * a); bassBody.s[2].set(T::Peak, F, 320, 1.05f, -(1.5f + 2 * a)); }
        else if (lift) { bassBody.s[0].set(T::LowShelf, F, 100, .72f, 1.5f + 3.5f * a); bassBody.s[1].set(T::Peak, F, 165, 1.2f, 2.5f + 6 * a); bassBody.s[2].set(T::Peak, F, 230, 1.f, 1 + 3.5f * a); }
        else if (massive) { bassBody.s[0].set(T::LowShelf, F, 55, .72f, 4 + 9 * a); bassBody.s[1].set(T::Peak, F, 90, .8f, 2 + 4 * a); bassBody.s[2].set(T::Peak, F, 300, 1.05f, -(2 + 3 * a)); }
        else { bassBody.s[0].set(T::LowShelf, F, 125, .72f, 2 + 5.5f * a); bassBody.s[1].set(T::Peak, F, 190, .82f, 1 + 4.5f * a); bassBody.s[2].set(T::Peak, F, 320, 1.05f, -(1 + 1.2f * a)); }
        bassRumble.resize(1); bassRumble.s[0].set(T::HP, F, massive || chest ? 30.f : deep ? 38.f : 75.f, .707f);
        bassLo.resize(1); bassLo.s[0].set(T::LP, F, lift ? 200.f : (deep || massive) ? 110.f : 160.f, .707f);
        bassHp.resize(1); bassHp.s[0].set(T::HP, F, lift ? 180.f : massive ? 100.f : 140.f, .707f);
        bassLp.resize(1); bassLp.s[0].set(T::LP, F, lift ? 520.f : massive ? 260.f : 350.f, .707f);
    }
    void cfgDeess(const Spec& s) {
        const Name& p = s.preset; const float a = clampf(s.amount, 0, 100);
        const float fc = p == "Air control" ? 9000.f : p == "Strong S control" ? 5800.f : 7200.f, q = p == "Air control" ? 1.f : p == "Strong S control" ? .9f : 1.1f;
        ds_band.resize(1); ds_band.s[0].set(T::BP, (float)fs, fc, q);
        // The detector listens to a narrow band whose level sits well below the full signal, so the threshold has to be low for anything to trigger.
        // Amount moves it from -18 dB (gentle, already audible) to -38 dB (strong), with the ratio rising 3 -> 10.
        // Strong from the first part of the slider: low threshold and a high ratio, on the S band only.
        const bool soft = !(p == "Air control") && !(p == "Strong S control");   // Soft S control, the default
        ds_comp.cfg((float)fs, (soft ? -28.f : -31.f) - a * .22f, (soft ? 6.f : 8.f) + a * .12f, 6, .0005f, .06f, 0);
    }
    struct CS { float thr, ratio, knee, att, rel, mk; };
    void cfgComp(const Spec& s) {
        const Name& p = s.preset; const float a = s.amount;
        CS sp = {-20, 3.5f, 12, .012f, .11f, 2.5f};                                          // Vocal
        if (p == "Gentle") sp = {-18, 2.5f, 18, .018f, .16f, 1.5f};
        else if (p == "Rap punch") sp = {-22, 4.5f, 6, .018f, .08f, 3};
        else if (p == "Vocal leveler") sp = {-26, 3.2f, 14, .02f, .22f, 3};
        else if (p == "Heavy") sp = {-24, 6, 4, .008f, .075f, 3.5f};
        else if (p == "Massive") sp = {-30, 9, 2, .005f, .06f, 4.5f};
        comp1.cfg((float)fs, sp.thr - (a - 50) * .08f, std::min(12.f, sp.ratio * (.75f + a / 200.f)), std::max(2.f, sp.knee - a * .06f), sp.att, sp.rel, sp.mk * clampf(a / 50.f, 0.f, 2.f));
        if (p == "Vocal leveler") comp2.cfg((float)fs, -16 - (a - 50) * .05f, 5, 6, .004f, .07f, 0); else comp2.cfg((float)fs, 0, 1, 0, .01f, .1f, 0);
    }
    // Transparent peak: gentle, slow release, no added colour. Loudness catch: lower threshold and a hotter drive, so the level rises clearly.
    // Firm ceiling: brick-wall, very fast release, and a soft clipper in front that shaves the peaks (audible edge, tightest ceiling).
    void cfgLimiter(const Spec& s) {
        if (s.preset == "Loudness catch") lim.cfg((float)fs, -5.5f, 20, 3, .001f, .10f, -.5f);
        else if (s.preset == "Firm ceiling") lim.cfg((float)fs, -2.5f, 20, 0, .0005f, .035f, -.5f);
        else lim.cfg((float)fs, -1.5f, 20, 0, .002f, .18f, -.5f);
    }
    void cfgSat(const Spec& s) {
        const Name& p = s.preset;
        satTone.resize(1);
        if (p == "Warm tape") satTone.s[0].set(T::HighShelf, (float)fs, 13000, .7f, -.8f);
        else if (p == "Vintage drive") satTone.s[0].set(T::LP, (float)fs, 9500, .7f);
        else satTone.s[0].set(T::HighShelf, (float)fs, 9000, .7f, -1.5f);
    }
    void cfgRev(const Spec& s) {
        struct RS { float t, pre, damp; };
        RS sp = {1.55f, .035f, .5f};                                                          // Medium room
        const Name& p = s.preset;
        // Each room has its own colour, not just its own length. Large hall: lively and fairly bright. Cathedral: very long, late and dark.
        // Long and narrow: a band-limited, almost mono tail (see the width in processChunk). Stereo width: short, bright and spread wide.
        float lp = 8500.f, hp = 460.f;
        if (p == "Small club") sp = {.95f, .025f, .55f};
        else if (p == "Large hall") { sp = {3.6f, .035f, .45f}; lp = 7500.f; hp = 260.f; }
        else if (p == "Cathedral") { sp = {5.2f, .085f, .75f}; lp = 4500.f; hp = 200.f; }
        else if (p == "Long and narrow") { sp = {2.8f, .018f, .55f}; lp = 4800.f; hp = 480.f; }
        else if (p == "Stereo width") { sp = {2.0f, .012f, .35f}; lp = 11000.f; hp = 220.f; }
        const float amt = std::round(clampf(s.amount, 0, 100) / 10.f) * 10.f;
        float decay = std::min(sp.t * (.7f + amt / 160.f), 6.f);
        // Short room behind a lead vocal: 0.6 to 1.0 s whatever the Amount, with the send high-passed at 300 Hz.
        if (p == "Vocal ambience") { decay = .6f + .004f * clampf(s.amount, 0, 100); sp.pre = .012f; sp.damp = .5f; lp = 9000.f; hp = 300.f; }
        rvMain.setup(decay, sp.damp * .9f, sp.pre, lp, hp);
    }
    void cfgSpring(const Spec& s) {
        float decay = 2.2f, dark = .35f; if (s.preset == "Dub tank") { decay = 3.8f; dark = .75f; } else if (s.preset == "Short spring") { decay = 1.1f; dark = .25f; }
        const float a = clampf(s.amount, 0, 100) / 100.f;
        rvSpring.setup(decay * (.6f + .6f * a), .3f + dark * .6f, .004f, s.preset == "Dub tank" ? 2800.f : 6000.f, 300.f);
    }
    void cfgDist(const Spec& s) {
        const float a = clampf(s.amount, 0, 100) / 100.f;
        rvDist.setup(std::min(1.55f * (.7f + (40 + a * 50) / 160.f), 3.f), .45f, .015f + a * .03f, 8500.f, 330.f);
        vdLp.set(T::LP, (float)fs, clampf(5000 - a * 3600, 1400, 5000), .6f); vdPk.set(T::Peak, (float)fs, 2800, .8f, -3 - a * 7); vdHs.set(T::HighShelf, (float)fs, 4500, .7f, -4 - a * 9);
    }
    void cfgEcho(const Spec& s) {
        (void)s;
        fbLp.resize(1); fbHp.resize(1);
        // The repeats are filtered differently per preset, so the presets differ in tone and not only in time.
        const Name& p = s.preset; float lp = 3500.f, hp = 180.f;
        if (p == "Resonant buzz") { lp = 2600.f; hp = 700.f; }          // narrow band: the repeats ring
        else if (p == "Coin drop") { lp = 1700.f; hp = 320.f; }          // each repeat drops away dark and thin
        else if (p == "Slapback") { lp = 7500.f; hp = 120.f; }           // one bright, close repeat
        else if (p == "Dotted quarter") { lp = 2800.f; hp = 200.f; }     // ambient, dark tail
        else if (p == "Triplet bounce") { lp = 5200.f; hp = 160.f; }
        else if (p == "Slinky") { lp = 4200.f; hp = 220.f; }
        fbLp.s[0].set(T::LP, (float)fs, lp, .707f); fbHp.s[0].set(T::HP, (float)fs, hp, .707f);
    }

    void cfgDepth(const Spec& s) {
        const float a = clampf(s.amount / 100.f, 0, 1);
        // Presets shape the tone: Smooth lead tames presence and air and compresses a little more;
        // Forward and warm adds body and presence.
        const Name& p = s.preset;
        // Vocal depth: a cleared-out low mid with presence and air on top, so the voice steps forward of the beat.
        // Smooth lead: tamed presence and air with a firmer, slower compressor. Forward and warm: body and a strong presence lift, light compression.
        const bool warm = p == "Forward and warm", smooth = p == "Smooth lead";
        const float body = warm ? 4.2f * a : smooth ? 1.5f * a : -5.f * a;
        const float pres = warm ? 5.5f * a : smooth ? -3.5f * a : 3.5f * a;
        const float air = warm ? 1.5f * a : smooth ? -4.5f * a : 3.f * a;
        const float presHz = warm ? 2200.f : smooth ? 3400.f : 3000.f, bodyHz = warm ? 200.f : smooth ? 320.f : 280.f;
        vdComp.cfg((float)fs, (smooth ? -24.f : warm ? -14.f : -18.f) - 10 * a, smooth ? 2.6f + 4.f * a : warm ? 1.8f + 1.4f * a : 2.2f + 2.8f * a, 8, smooth ? .02f : warm ? .008f : .012f, smooth ? .22f : warm ? .09f : .11f, 1.2f * a);
        vdBody.set(T::Peak, (float)fs, bodyHz, .8f, body); vdPres.set(T::Peak, (float)fs, presHz, .85f, pres); vdAir.set(T::HighShelf, (float)fs, 9000, .7f, air);
    }
    void cfgParallel(const Spec& s) {
        float thr = -36, ratio = 12, att = .003f, rel = .15f;
        if (s.preset == "Heavy parallel") { thr = -46; ratio = 20; att = .001f; rel = .25f; } else if (s.preset == "Smooth glue") { thr = -28; ratio = 5; att = .012f; rel = .3f; }
        const float a = clampf(s.amount / 100.f, 0, 1);
        const float c = .5f + .5f * a;   // at a low Amount the preset keeps half its threshold and ratio, so the three presets stay different (the blend still follows Amount)
        parComp.cfg((float)fs, thr * c, 1 + (ratio - 1) * c, 6, att, rel, -thr * a * .35f);
    }

    void cfgKey(int k, const Spec& n) {
        switch (k) {
            case K_highpass: cfgHighpass(n); break; case K_eq: cfgEq(n); break; case K_bass: cfgBass(n); break;
            case K_deesser: cfgDeess(n); break; case K_compressor: cfgComp(n); break; case K_limiter: cfgLimiter(n); break;
            case K_saturation: cfgSat(n); break; case K_reverb: cfgRev(n); break; case K_echo: cfgEcho(n); break;
            case K_spring: cfgSpring(n); break; case K_voiceBehind: cfgDist(n); break; case K_vocalDepth: cfgDepth(n); break; case K_parallel: cfgParallel(n); break;
            case K_gate: gateKA = 1.f - std::exp(-1.f / (.003f * (float)fs)); gateKR = 1.f - std::exp(-1.f / (.12f * (float)fs)); break;
            default: break;
        }
    }
    /** One effect back to a silent, unconfigured state (filters and delay memory), so it starts clean when it is switched on or changes preset. */
    void resetKey(int k) {
        switch (k) {
            case K_highpass: hp.reset(); break;
            case K_gate: gateEnv = 0; gateOpen = false; break;
            case K_eq: eq.reset(); break;
            case K_bass: bassBody.reset(); bassRumble.reset(); bassLo.reset(); bassHp.reset(); bassLp.reset(); break;
            case K_deesser: ds_band.reset(); ds_comp.clear(); break;
            case K_compressor: comp1.clear(); comp2.clear(); break;
            case K_saturation: satTone.reset(); break;
            case K_chorus: chA.clear(); chB.clear(); break;
            case K_stereo: msBuf.clear(); msPh = 0; break;
            case K_echo: echoL.clear(); echoR.clear(); fbLp.reset(); fbHp.reset(); break;
            case K_reverb: rvMain.clear(); revEnvL = revEnvR = 0; break;
            case K_limiter: lim.clear(); limA.clear(); limB.clear(); break;
            case K_flanger: lfA.clear(); lfB.clear(); flFb[0] = flFb[1] = 0; break;
            case K_phaser: for (auto& p : phAp) p[0].reset(); break;
            case K_bitcrusher: bcLp1.reset(); bcLp2.reset(); bcCount = 0; bcHold[0] = bcHold[1] = 0.f; break;
            case K_lofitape: tapeA.clear(); tapeB.clear(); tapeHp.reset(); tapeLp.reset(); hissHp.reset(); hissLp.reset(); tapeEnv = 0; break;
            case K_vinyl: vinHp.reset(); vinLp.reset(); vinNoiseLp = 0; popLeft = 0; vinEnv = 0; break;
            case K_sweepLow: case K_sweepBand: case K_sweepTide: swF[k - K_sweepLow].reset(); break;
            case K_voiceHigh: vhHp.reset(); vhShelf.reset(); break;
            case K_voiceBaby: vbHp.reset(); vbPk.reset(); vbHs.reset(); break;
            case K_voiceBehind: rvDist.clear(); vdLp.reset(); vdPk.reset(); vdHs.reset(); break;
            case K_exciter: exHp.reset(); break;
            case K_transient: trFast.reset(); trSlow.reset(); trBody.reset(); break;
            case K_autowah: awF.reset(); awEnv = 0; break;
            case K_spring: rvSpring.clear(); break;
            case K_parallel: parComp.clear(); break;
            case K_vocalDepth: vdComp.clear(); vdBody.reset(); vdPres.reset(); vdAir.reset(); break;
            default: break;
        }
    }
    /** Runs `k` with exactly the settings `n`, fully faded in or out. Used at the start of a render and for a chain that has not run yet. */
    void snapKey(int k, const Spec& n) {
        vw[k] = n; swp[k] = false; enStart[k] = enEnd[k] = n.on ? 1.f : 0.f;
        resetKey(k); cfgKey(k, vw[k]); cfgDirty = true;
    }

    /** Audio thread, once per block. Picks up settings published since the last block, without locking or allocating.
     *  It only records the new target (and starts a switched-on effect from silence); glides and fades are advanced by advance(). */
    void applyPending() {
        for (int k = 0; k < K_COUNT; k++) {
            Spec n = cur[k];
            if (!slots[k].poll(seen[k], n)) continue;
            cur[k] = n;
            if (sampleClock == 0) { snapKey(k, n); continue; }       // nothing has played yet: no one can hear a step
            if (n.on && !vw[k].on) {                                   // switched on: start clean and fade in
                resetKey(k); vw[k] = n; swp[k] = false; enStart[k] = enEnd[k] = 0.f; cfgKey(k, vw[k]); cfgDirty = true;
            }
        }
        busy = anyBusy();
    }
    bool anyBusy() const {
        for (int k = 0; k < K_COUNT; k++) {
            if (enStart[k] != enEnd[k] || vw[k].on != cur[k].on) return true;
            if (!vw[k].on) continue;
            if (swp[k] || enEnd[k] != 1.f || vw[k].amount != cur[k].amount || vw[k].mix != cur[k].mix || vw[k].preset != cur[k].preset) return true;
        }
        return false;
    }
    /** Audio thread, on the CH-frame grid of the running sample clock (so the result does not depend on the block size).
     *  amount/mix move toward the target and the derived coefficients follow in small steps; a preset change fades the effect out through
     *  the dry signal, switches it while silent, and fades it back in; switching off fades out before the effect stops running. */
    void advance() {
        const float fadeStep = (float)CH / std::max(1.f, .012f * (float)fs);
        const float kG = 1.f - std::exp(-(float)CH / (.015f * (float)fs));
        for (int k = 0; k < K_COUNT; k++) {
            enStart[k] = enEnd[k];
            const Spec& t = cur[k]; Spec& v = vw[k];
            if (!v.on) continue;
            if (!t.on) {                                                 // fade out, then stop
                enEnd[k] = std::max(0.f, enEnd[k] - fadeStep); swp[k] = false;
                if (enEnd[k] <= 0.f) { enEnd[k] = 0.f; v.on = false; }
                continue;
            }
            if (swp[k] || v.preset != t.preset) {
                swp[k] = true; enEnd[k] = std::max(0.f, enEnd[k] - fadeStep);
                if (enEnd[k] <= 0.f) { resetKey(k); v = t; cfgKey(k, v); cfgDirty = true; swp[k] = false; }
                continue;
            }
            if (enEnd[k] < 1.f) enEnd[k] = std::min(1.f, enEnd[k] + fadeStep);
            const float da = t.amount - v.amount, dm = t.mix - v.mix;
            if (da != 0.f || dm != 0.f) {
                v.amount = std::fabs(da) < .005f ? t.amount : v.amount + da * kG;
                v.mix = std::fabs(dm) < 5e-5f ? t.mix : v.mix + dm * kG;
                cfgKey(k, v); cfgDirty = true;
            }
        }
        busy = anyBusy();
    }
    /** Fades an effect against the dry signal it was given. Free when the effect is fully in (the normal case). */
    struct Fade {
        Impl& d; int k; float* io; int n; bool act; float dry[2 * CH];
        Fade(Impl& dd, int kk, float* p, int nn) : d(dd), k(kk), io(p), n(nn), act(dd.enStart[kk] != 1.f || dd.enEnd[kk] != 1.f) {
            if (act) std::memcpy(dry, io, sizeof(float) * 2 * (size_t)std::min(n, CH));
        }
        ~Fade() {
            if (!act) return;
            const float e0 = d.enStart[k], e1 = d.enEnd[k];
            for (int i = 0; i < n && i < CH; i++) {
                const float f = e0 + (e1 - e0) * ((float)(d.chunkPhase + i + 1) / (float)CH);
                io[2 * i] = dry[2 * i] + (io[2 * i] - dry[2 * i]) * f; io[2 * i + 1] = dry[2 * i + 1] + (io[2 * i + 1] - dry[2 * i + 1]) * f;
            }
        }
    };
    void clearAll() {
        for (auto* c : {&hp, &eq, &tel, &bassBody, &bassRumble, &bassLo, &bassHp, &bassLp, &ds_band, &satTone, &fbLp, &fbHp, &revHpL, &revHpR, &revLpL, &revLpR, &chBand}) c->clear();
        comp1.clear(); comp2.clear(); ds_comp.clear(); lim.clear();
        chA.clear(); chB.clear(); msBuf.clear(); msPh = 0; echoL.clear(); echoR.clear(); flA.clear(); lfA.clear(); lfB.clear(); tapeA.clear(); tapeB.clear();
        rvMain.clear(); rvSpring.clear(); rvDist.clear();
        for (auto& b : swF) b.clear();
        awF.clear(); exHp.clear(); trFast.clear(); trSlow.clear(); trBody.clear(); tapeHp.clear(); tapeLp.clear(); hissHp.clear(); hissLp.clear(); vinHp.clear(); vinLp.clear();
        vdComp.clear(); parComp.clear(); vdBody.clear(); vdPres.clear(); vdAir.clear(); vhHp.clear(); vhShelf.clear(); vbHp.clear(); vbPk.clear(); vbHs.clear(); bcLp1.clear(); bcLp2.clear();
        for (auto& p : phAp) p[0].clear();
        for (float& v : ph) { v = 0; }
        envFast = envSlow = awEnv = 0; flFb[0] = flFb[1] = 0; vinNoiseLp = 0; popLeft = 0;
        gateEnv = 0; lfoA = lfoB = lfoC = 0;
        // A new render or a seek starts the sample clock over, and every effect starts exactly at its current settings.
        sampleClock = 0;
        for (int k = 0; k < K_COUNT; k++) snapKey(k, cur[k]);
        busy = false;
    }
};

FxChain::FxChain(int sr) : d_(new Impl(sr)) {}
FxChain::~FxChain() = default;

void FxChain::setTempo(float bpm) { d_->bpm.store(bpm, std::memory_order_relaxed); }

void FxChain::set(const std::string& key, bool enabled, float amount, float mixPercent, const std::string& preset) {
    const int k = keyIndex(key);
    if (k < 0) return;
    std::lock_guard<std::mutex> g(d_->wmu);   // serialises control threads only; process() never takes it
    Spec s; s.on = enabled; s.amount = amount; s.preset.assign(preset); s.mix = mixPercent >= 0 ? clampf(mixPercent / 100.f, 0, 1) : Impl::defMix(key);
    d_->ctl[k] = s; d_->slots[k].publish(s);
    bool any = false; int64_t tail = 0;
    for (int i = 0; i < K_COUNT; i++) if (d_->ctl[i].on) {
        any = true;
        if (i == K_reverb) tail = std::max<int64_t>(tail, (int64_t)(std::min(6.f, 5.5f) * d_->fs));
        if (i == K_echo) tail = std::max<int64_t>(tail, (int64_t)(2.5f * d_->fs));
        if (i == K_spring) tail = std::max<int64_t>(tail, (int64_t)(4.f * d_->fs));
        if (i == K_voiceBehind) tail = std::max<int64_t>(tail, (int64_t)(2.f * d_->fs));
        if (i == K_flanger || i == K_lofitape) tail = std::max<int64_t>(tail, (int64_t)(.5f * d_->fs));
        if (i == K_limiter) tail = std::max<int64_t>(tail, (int64_t)(.01f * d_->fs));   // the lookahead delay must drain past the clip
    }
    active_.store(any); tail_.store(tail);
    epoch_.fetch_add(1, std::memory_order_release); fading_.store(true, std::memory_order_release);   // the audio thread must run once more to apply it, even when this switched the last effect off
}

void FxChain::process(float* io, int32_t n) {
    Impl& d = *d_;
    const uint32_t epoch = epoch_.load(std::memory_order_acquire);
    if (reset_.exchange(false)) d.clearAll();
    d.applyPending();   // lock-free: reads the per-effect seqlock slots
    // Steady state (nothing moving) is one pass over the whole block. While a setting glides or an effect fades, the block is cut at the
    // CH-frame grid of the running sample clock, so the result is the same for any block size.
    int32_t pos = 0;
    while (pos < n) {
        const int phase = (int)(d.sampleClock % CH);
        if (d.busy && phase == 0) d.advance();
        int32_t len = n - pos;
        if (d.busy) len = std::min<int32_t>(len, CH - phase);
        d.chunkPhase = phase;
        processChunk(io + 2 * (size_t)pos, len);
        pos += len;
    }
    if (d.busy) fading_.store(true, std::memory_order_release);
    else if (epoch_.load(std::memory_order_acquire) == epoch) fading_.store(false, std::memory_order_release);
}

void FxChain::processChunk(float* io, int32_t n) {
    Impl& d = *d_;
    const bool cfgChanged = d.cfgDirty; d.cfgDirty = false; d.ctr = cfgChanged ? 0 : 1;
    auto on = [&](int k) -> Spec* { Spec& sp = d.vw[k]; return sp.on ? &sp : nullptr; };
    const float F = (float)d.fs;

    if (on(K_highpass)) { Impl::Fade fd(d, K_highpass, io, n);
        for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) io[2 * i + c] = d.hp.run(io[2 * i + c], c);
    }
    if (Spec* s = on(K_gate)) { Impl::Fade fd(d, K_gate, io, n);
        const Name& p = s->preset; const float a = s->amount;
        const float thr = -62 + a * .42f + (p == "Room noise" ? 6.f : p == "Strong gate" ? -4.f : 5.f), ratio = p == "Strong gate" ? 3.2f : p == "Room noise" ? 3.f : 1.7f, floorDb = p == "Strong gate" ? -14.f : p == "Room noise" ? -12.f : -8.f;
        if (a > 0) for (int32_t i = 0; i < n; i++) {
            const float lv = std::max(std::fabs(io[2 * i]), std::fabs(io[2 * i + 1]));
            // Fast attack (3 ms) so a word starts cleanly; slow release (120 ms) so word endings do not chatter.
            d.gateEnv += (lv - d.gateEnv) * (lv > d.gateEnv ? d.gateKA : d.gateKR);
            const float db = fastDb(d.gateEnv * 1.5708f);   // x pi/2: average of a rectified sine -> peak
            // Hysteresis: once open, the gate shuts only 3 dB below the threshold, so level wobble at the threshold cannot chatter.
            const float t = d.gateOpen ? thr - 3.f : thr;
            d.gateOpen = db > t;
            const float g = clampf((db - t) * (ratio - 1), floorDb, 0);
            const float gl = fastLin(g); io[2 * i] *= gl; io[2 * i + 1] *= gl;
        }
    }
    if (on(K_eq)) { Impl::Fade fd(d, K_eq, io, n); for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) io[2 * i + c] = d.eq.run(io[2 * i + c], c); }
    if (Spec* s = on(K_bass)) { Impl::Fade fd(d, K_bass, io, n);
        const float a = clampf(s->amount / 100.f, 0, 1), m = s->mix, p0 = s->preset == "Massive deep" ? 1.f : s->preset == "Deep bass" ? .9f : s->preset == "Bass lift" ? .7f : .5f, hv = a * p0;
        const float pre = 2.0f + 1.2f * hv, hg = .07f + .15f * hv, bias = .08f, norm = std::tanh(2.4f), off = std::tanh(2.4f * bias);
        for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) {
            const float x = io[2 * i + c];
            float y = d.bassBody.run(d.bassRumble.run(x, c), c);
            if (hv > .02f) { const float lo = d.bassLo.run(x, c) * pre, sh = (std::tanh(2.4f * (lo + bias)) - off) / norm; y += d.bassLp.run(d.bassHp.run(sh, c), c) * hg; }
            io[2 * i + c] = x * (1 - m) + y * m;
        }
    }
    if (on(K_deesser)) {
        Impl::Fade fd(d, K_deesser, io, n);
        for (int32_t i = 0; i < n; i++) {
            const float bl = d.ds_band.run(io[2 * i], 0), br = d.ds_band.run(io[2 * i + 1], 1);
            const float g = d.ds_comp.gain(bl, br);
            io[2 * i] += bl * (g - 1); io[2 * i + 1] += br * (g - 1);
        }
    }
    if (Spec* s = on(K_compressor)) { Impl::Fade fd(d, K_compressor, io, n);
        const bool two = s->preset == "Vocal leveler";
        for (int32_t i = 0; i < n; i++) {
            float g = d.comp1.gain(io[2 * i], io[2 * i + 1]); io[2 * i] *= g; io[2 * i + 1] *= g;
            if (two) { g = d.comp2.gain(io[2 * i], io[2 * i + 1]); io[2 * i] *= g; io[2 * i + 1] *= g; }
        }
    }
    if (Spec* s = on(K_saturation)) { Impl::Fade fd(d, K_saturation, io, n);
        const Name& p = s->preset;
        const float drive = 1 + clampf(s->amount, 0, 100) / 100.f * (p == "Vintage drive" ? 2.2f : 1.4f), bias = p == "Tube colour" ? .22f : p == "Warm tape" ? .08f : 0.f;
        const float norm = std::tanh(drive * (1 + bias)) - std::tanh(drive * bias), ref = std::max(1e-3f, norm);
        const float comp = p == "Warm tape" ? ref / (drive / std::pow(std::cosh(drive * bias), 2.f)) : dbToLin(-.55f * linToDb(std::max(1.f, drive / std::tanh(drive))));
        const float m = s->mix;
        for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) {
            const float x = clampf(io[2 * i + c], -1.f, 1.f);
            float y = p == "Vintage drive" ? clampf((1.5f * x * drive / (1 + std::fabs(x * drive))) / (1.5f * drive / (1 + drive)), -1.f, 1.f) : (std::tanh(drive * (x + bias)) - std::tanh(drive * bias)) / ref;
            y = d.satTone.run(y * comp, c);
            io[2 * i + c] = io[2 * i + c] * (1 - m) + y * m;
        }
    }
    // ---- exciter / transient / auto-wah / spring (before chorus, as in audio.ts) ----
    if (Spec* s = on(K_exciter)) { Impl::Fade fd(d, K_exciter, io, n);
        const Name& p = s->preset; const float a = clampf(s->amount / 100.f, 0, 1), hz = p == "Presence boost" ? 2200.f : p == "Crisp edge" ? 4000.f : 6500.f, k = 1 + 3 * a + (p == "Crisp edge" ? .5f : 0.f), norm = std::tanh(k), wetG = a > 0 ? clampf(s->mix, 0, 1) * norm / k * (.25f + .75f * a) : 0.f;   // Amount scales the added harmonics; 0 adds nothing
        if (d.ctr == 0) d.exHp.set(T::HP, F, hz, .707f);
        for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) { const float h = d.exHp.run(io[2 * i + c], c); io[2 * i + c] += std::tanh(k * h) / norm * wetG; }
    }
    if (Spec* s = on(K_transient)) { Impl::Fade fd(d, K_transient, io, n);
        const Name& p = s->preset; const float a = clampf(s->amount / 100.f, 0, 1);
        const float wA = (p == "Tight decay" ? 1.1f : p == "Soft attack" ? -.9f : 3.0f) * a, wD = (p == "Tight decay" ? -1.8f : p == "Soft attack" ? .15f : 0.f) * a;
        if (d.ctr == 0) { d.trFast.set(T::LP, F, 65, .707f); d.trSlow.set(T::LP, F, 6, .707f); d.trBody.set(T::Peak, F, 190, .55f, 7.f * a); }   // body: up to +7 dB, wide enough for small speakers
        for (int32_t i = 0; i < n; i++) {
            const float r = .5f * (std::fabs(io[2 * i]) + std::fabs(io[2 * i + 1])), fa = d.trFast.run(r, 0), sl = d.trSlow.run(r, 0);
            const float atk = clampf((fa - sl) / (std::fabs(fa) + 1e-3f), 0, 1), dec = clampf((sl - fa) / (std::fabs(sl) + 1e-3f), 0, 1);
            const float g = clampf(1 + wA * atk + wD * dec, .35f, 3.0f);
            for (int c = 0; c < 2; c++) {
                float y = d.trBody.run(io[2 * i + c], c) * g * (1.f + .4f * a);
                y += .6f * a * (std::tanh(2.f * y) * .5f - y) + .12f * a * y * std::fabs(y);   // density and harmonics carry the weight on speakers with no deep bass
                const float m = std::fabs(y);
                io[2 * i + c] = m <= .8f ? y : std::copysign(.8f + .18f * std::tanh((m - .8f) / .18f), y);   // the bigger hits stay under full scale
            }
        }
    }
    if (Spec* s = on(K_autowah)) { Impl::Fade fd(d, K_autowah, io, n);
        const Name& p = s->preset; const bool quack = p == "Quack", swell = p == "Gentle swell"; const float a = clampf(s->amount / 100.f, 0, 1);
        // Classic wah: a wide, medium-Q sweep that follows the playing. Quack: sharp, high-Q and fast, so each note snaps open. Gentle swell: low Q, slow bloom.
        const float base = quack ? 650.f : swell ? 300.f : 300.f, range = (quack ? 2600.f : swell ? 900.f : 1500.f) * a, Q = quack ? 8.f : swell ? 1.4f : 2.5f, mk = swell ? 2.2f : quack ? 6.f : 3.8f, m = s->mix;
        const float ek = 1.f - std::exp(-2 * PI * (quack ? 110.f : 25.f) / F);
        for (int32_t i = 0; i < n; i++) {
            const float lv = .5f * (std::fabs(io[2 * i]) + std::fabs(io[2 * i + 1])); d.awEnv += (lv - d.awEnv) * ek;
            if (((d.sampleClock + i) & 15) == 0) d.awF.set(T::BP, F, base + d.awEnv * range * 4.f, Q, 0.f, 16);
            for (int c = 0; c < 2; c++) io[2 * i + c] = io[2 * i + c] * (1 - m) + d.awF.run(io[2 * i + c], c) * mk * m;
        }
    }
    if (Spec* s = on(K_spring)) { Impl::Fade fd(d, K_spring, io, n);
        const float m = s->mix, wet = m * 1.4f * REV_K * .6f * (.5f + s->amount / 110.f);   // Amount: how much spring, as well as how long
        for (int32_t i = 0; i < n; i++) {
            float oL, oR; d.rvSpring.run(.5f * (io[2 * i] + io[2 * i + 1]), oL, oR);
            io[2 * i] = io[2 * i] * (1 - m) + oL * wet; io[2 * i + 1] = io[2 * i + 1] * (1 - m) + oR * wet;
        }
    }
    if (Spec* s = on(K_chorus)) { Impl::Fade fd(d, K_chorus, io, n);
        const Name& p = s->preset; const float a = s->mix;
        // Subtle double: a near-static short double close to the voice. Wide chorus: moving, spread hard left and right. Thick vocal: three voices, deep movement.
        const bool thick = p == "Thick vocal", wideC = p == "Wide chorus", dbl = !thick && !wideC;
        const float r1 = wideC ? .52f : thick ? .24f : .28f, depth = (.0007f + s->amount * .00009f) * (dbl ? .45f : thick ? 1.5f : 1.f);
        const float b1 = dbl ? .018f : thick ? .012f : .014f, b2 = dbl ? .026f : thick ? .020f : .022f, spread = dbl ? .45f : .78f;
        const float dryC = std::cos(a * PI * .5f);   // equal-power dry: falls 3 dB at half mix, not 6 dB
        const float gl0 = std::cos((-spread + 1) * .25f * PI), gr0 = std::sin((-spread + 1) * .25f * PI), gl1 = std::cos((spread + 1) * .25f * PI), gr1 = std::sin((spread + 1) * .25f * PI);
        for (int32_t i = 0; i < n; i++) {
            const float mono = .5f * (io[2 * i] + io[2 * i + 1]);
            d.chA.push(mono); d.chB.push(mono);
            d.lfoA += 2 * PI * r1 / F; d.lfoB += 2 * PI * r1 * 1.37f / F; if (d.lfoA > 2 * PI) d.lfoA -= 2 * PI; if (d.lfoB > 2 * PI) d.lfoB -= 2 * PI;
            const float x0 = d.chA.tap((b1 + depth * std::sin(d.lfoA)) * F), x1 = d.chB.tap((b2 + depth * std::sin(d.lfoB)) * F);
            float wl = x0 * gl0 + x1 * gl1, wr = x0 * gr0 + x1 * gr1;
            if (thick) { d.lfoC += 2 * PI * r1 * .71f / F; if (d.lfoC > 2 * PI) d.lfoC -= 2 * PI; const float x2 = d.chA.tap((.030f + depth * .8f * std::sin(d.lfoC)) * F) * .7f; wl += x2; wr += x2; }
            io[2 * i] = io[2 * i] * dryC + wl * a; io[2 * i + 1] = io[2 * i + 1] * dryC + wr * a;
        }
    }
    if (Spec* s = on(K_stereo); s && s->preset == "Micro-pitch double") { Impl::Fade fd(d, K_stereo, io, n);
        // -9 cents on the left, +9 cents on the right and 15 ms later. Added around the untouched voice, which stays the loudest part,
        // so a phone speaker (mono) still plays it clearly. Each shifter is two crossfaded taps sweeping a 20 ms window.
        const float a = clampf(s->amount / 100.f, 0, 1), g = a > 0 ? clampf(s->mix, 0, 1) * (.35f + .5f * a) : 0.f;
        const float win = .020f * F, base = .001f * F, haas = .015f * F;
        static const float rate = std::pow(2.f, 9.f / 1200.f) - 1.f;
        for (int32_t i = 0; i < n; i++) {
            d.msBuf.push(.5f * (io[2 * i] + io[2 * i + 1]));
            d.msPh += rate / win; if (d.msPh >= 1.f) d.msPh -= 1.f;
            const float p0 = d.msPh, p1 = p0 < .5f ? p0 + .5f : p0 - .5f;
            const float s0 = std::sin(PI * p0), w0 = s0 * s0, w1 = 1.f - w0;
            // growing delay = lower pitch (left), shrinking delay = higher pitch (right)
            const float l = d.msBuf.tap(base + p0 * win) * w0 + d.msBuf.tap(base + p1 * win) * w1;
            const float r = d.msBuf.tap(base + haas + (1.f - p0) * win) * w0 + d.msBuf.tap(base + haas + (1.f - p1) * win) * w1;
            io[2 * i] += l * g; io[2 * i + 1] += r * g;
        }
    }
    if (Spec* s = on(K_echo)) { Impl::Fade fd(d, K_echo, io, n);
        // Rhythmic presets are beat fractions of the project tempo; the rest keep fixed millisecond times.
        struct EchoTime { const char* name; float beats; float ms; };
        static constexpr EchoTime kEchoTimes[] = {
            {"8th note bounce", .5f, 0}, {"Dotted quarter", 1.5f, 0}, {"Triplet bounce", 2.f / 3.f, 0},
            {"Right to left", .75f, 0}, {"Slinky", .625f, 0}, {"Ping-pong", .875f, 0},
            {"Quarter note", 1.f, 0}, {"Sixteenth note", .25f, 0},
            {"Resonant buzz", 0, 90}, {"Slapback", 0, 110}, {"Coin drop", 0, 160}};
        float beats = .375f, fixedMs = 0.f;   // default: a dotted 8th, about 180 ms at 120 BPM
        for (const auto& e : kEchoTimes) if (s->preset == e.name) { beats = e.beats; fixedMs = e.ms; break; }
        const float quarterMs = 60000.f / clampf(d.bpm.load(std::memory_order_relaxed), 40.f, 300.f);
        const float target = clampf((fixedMs > 0 ? fixedMs : beats * quarterMs) / 1000.f, .02f, 2.4f) * F;
        if (d.echoTs <= 0.f) d.echoTs = target;
        const float glide = 1.f - std::exp(-1.f / (.05f * F));   // time changes glide over ~50 ms: a tempo change does not click
        const bool pp = s->preset == "Ping-pong" || s->preset == "Right to left";
        float fb = clampf(std::min(72.f, 8 + s->amount * .5f) / 100.f, 0, .78f); if (pp) fb = std::max(.35f, fb);
        const bool slinky = s->preset == "Slinky";
        if (s->preset == "Slapback") fb = .06f;                          // a single close repeat
        else if (s->preset == "Resonant buzz") fb = std::max(fb, .66f); // many fast repeats that ring together
        else if (s->preset == "Coin drop") fb = std::min(.7f, fb * 1.25f);
        const float ea = clampf(s->amount / 100.f, 0, 1), m = s->amount > 0 ? s->mix * (.45f + .55f * ea) : 0.f;   // Amount: repeat level as well as feedback
        const float dryE = std::cos(m * PI * .5f);   // equal-power dry
        for (int32_t i = 0; i < n; i++) {
            d.echoTs += (target - d.echoTs) * glide;
            float t = d.echoTs;
            if (slinky) { d.ph[15] += 2 * PI * 3.2f / F; if (d.ph[15] > 2 * PI) d.ph[15] -= 2 * PI; t *= 1.f + .006f * std::sin(d.ph[15]); }   // springy: the repeats wobble in pitch
            const float l = io[2 * i], r = io[2 * i + 1];
            float wl, wr;
            if (!pp) {
                wl = d.echoL.tap(t); wr = d.echoR.tap(t);
                d.echoL.push(l + d.fbHp.run(d.fbLp.run(wl, 0), 0) * fb); d.echoR.push(r + d.fbHp.run(d.fbLp.run(wr, 1), 1) * fb);
            } else {   // mono in -> L tap, then crossed to R, each repeat darker
                const float in = .5f * (l + r);
                const float dl = d.echoL.tap(t), dr = d.echoR.tap(t);
                d.echoL.push(in + d.fbHp.run(d.fbLp.run(dr, 0), 0) * fb); d.echoR.push(d.fbHp.run(d.fbLp.run(dl, 1), 1) * fb);
                wl = dl; wr = dr;
            }
            if (s->preset == "Right to left") std::swap(wl, wr);   // first repeat on the right
            io[2 * i] = l * dryE + wl * m; io[2 * i + 1] = r * dryE + wr * m;
        }
    }
    // ---- vocal depth / parallel compression (after echo, before reverb) ----
    if (Spec* s = on(K_vocalDepth)) { Impl::Fade fd(d, K_vocalDepth, io, n);
        const float m = s->mix;
        for (int32_t i = 0; i < n; i++) {
            const float g = d.vdComp.gain(io[2 * i], io[2 * i + 1]);
            for (int c = 0; c < 2; c++) { float w = io[2 * i + c] * g; w = d.vdAir.run(d.vdPres.run(d.vdBody.run(w, c), c), c); io[2 * i + c] = io[2 * i + c] * (1 - m) + w * m; }
        }
    }
    if (Spec* s = on(K_parallel)) { Impl::Fade fd(d, K_parallel, io, n);
        const float m = s->amount > 0 ? clampf(s->mix, 0, 1) * (.2f + .8f * clampf(s->amount / 100.f, 0, 1)) : 0.f;   // blend grows with Amount so a small value is a light lift, not a level jump
        for (int32_t i = 0; i < n; i++) { const float g = d.parComp.gain(io[2 * i], io[2 * i + 1]); io[2 * i] += io[2 * i] * g * m; io[2 * i + 1] += io[2 * i + 1] * g * m; }
    }
    if (Spec* s = on(K_reverb)) { Impl::Fade fd(d, K_reverb, io, n);
        // Equal-power dry: falls 3 dB at half mix, not 6 dB, so the vocal stays present as the room grows.
        const float m = s->mix, wet = m * (.65f + s->amount / 180.f) * REV_K, dry = std::cos(m * PI * .5f);
        const float kEnv = 1.f - std::exp(-1.f / (.02f * F));   // ~20 ms level followers for the input's left/right balance
        const float revWide = s->preset == "Stereo width" ? 2.2f : s->preset == "Long and narrow" ? .3f : 1.f;   // width of the tail itself
        for (int32_t i = 0; i < n; i++) {
            const float l = io[2 * i], r = io[2 * i + 1];
            d.revEnvL += (std::fabs(l) - d.revEnvL) * kEnv; d.revEnvR += (std::fabs(r) - d.revEnvR) * kEnv;
            // The reverb is fed mono, so its tail is balanced. The input's recent left/right balance (-1..1) tilts the tail
            // towards the side the source is on, so a left-hand source stays on the left: its image is kept.
            const float bal = (d.revEnvL - d.revEnvR) / (d.revEnvL + d.revEnvR + 1e-6f);
            float oL, oR; d.rvMain.run(.5f * (l + r), oL, oR);
            { const float M = .5f * (oL + oR), S = .5f * (oL - oR) * revWide; oL = M + S; oR = M - S; }
            io[2 * i] = l * dry + oL * (1.f + .35f * bal) * wet; io[2 * i + 1] = r * dry + oR * (1.f - .35f * bal) * wet;
        }
    }
    if (Spec* s = on(K_stereo); s && !(s->preset == "Micro-pitch double")) { Impl::Fade fd(d, K_stereo, io, n);
        const Name& p = s->preset;
        // Each preset has its own ceiling, so Natural width and Wide vocal stay apart however far the slider goes (they used to meet at the same cap).
        const bool narrowP = p == "Narrow centre", wideP = p == "Wide vocal";
        const float width = std::min(narrowP ? .55f : wideP ? 2.4f : 1.5f, (narrowP ? .2f : wideP ? 2.15f : 1.45f) * (.55f + s->amount / 75.f)), a = (1 + width) / 2, b = (1 - width) / 2, m = s->mix;
        for (int32_t i = 0; i < n; i++) {
            const float l = io[2 * i], r = io[2 * i + 1];
            io[2 * i] = l * (1 - m) + (a * l + b * r) * m; io[2 * i + 1] = r * (1 - m) + (a * r + b * l) * m;
        }
    }
    // ---- modulation and colour (after stereo, before the voice characters and limiter) ----
    if (Spec* s = on(K_flanger)) { Impl::Fade fd(d, K_flanger, io, n);
        // Classic sweep: positive feedback, the familiar comb sweep. Jet plane: slow, deep, with NEGATIVE feedback (a hollow, through-zero-like whoosh).
        // Subtle width: a longer base delay, shallow and almost without feedback, so it only thickens and widens.
        const Name& p = s->preset; const bool jet = p == "Jet plane", sub = p == "Subtle width";
        const float rate = jet ? .12f : sub ? .4f : .25f, fbv = jet ? -.8f : sub ? .1f : .5f, k = .4f + s->amount / 100.f * 1.2f;
        const float baseD = jet ? .0045f : sub ? .0075f : .004f;
        const float lfoHz = rate * (.6f + s->amount / 100.f), depth = jet ? std::min(.0042f, .0028f * k) : sub ? std::min(.0035f, .0012f * k) : std::min(.0035f, .0022f * k), m = s->mix;
        for (int32_t i = 0; i < n; i++) {
            d.ph[1] += 2 * PI * lfoHz / F; if (d.ph[1] > 2 * PI) d.ph[1] -= 2 * PI;
            const float dl = (baseD + depth * std::sin(d.ph[1])) * F;
            for (int c = 0; c < 2; c++) {
                Delay& dd = c ? d.lfB : d.lfA; const float x = io[2 * i + c], w = dd.tap(dl);
                dd.push(x + w * fbv); io[2 * i + c] = x * (1 - m) + w * m;
            }
        }
    }
    if (Spec* s = on(K_phaser)) { Impl::Fade fd(d, K_phaser, io, n);
        const Name& p = s->preset; const float rate = p == "Deep sweep" ? .12f : p == "Vintage swirl" ? .6f : .3f, span = (p == "Deep sweep" ? 650.f : p == "Vintage swirl" ? 420.f : 280.f) * (.5f + s->amount / 100.f), m = s->mix;
        const int stages = p == "Vintage swirl" ? 4 : 6;
        for (int32_t i = 0; i < n; i++) {
            d.ph[2] += 2 * PI * rate / F; if (d.ph[2] > 2 * PI) d.ph[2] -= 2 * PI;
            if (((d.sampleClock + i) & 7) == 0) { const float l = std::sin(d.ph[2]); for (int k = 0; k < stages; k++) { Biquad& b = d.phAp[k][0]; const float fc = clampf(450.f + k * 380.f + span * l, 60.f, F * .45f);
                const float w = 2 * PI * fc / F, alpha = std::sin(w) / (2 * .9f), cw = std::cos(w), a0 = 1 + alpha; b.apply((1 - alpha) / a0, -2 * cw / a0, (1 + alpha) / a0, -2 * cw / a0, (1 - alpha) / a0, 8); } }
            for (int c = 0; c < 2; c++) { float w = io[2 * i + c]; for (int k = 0; k < stages; k++) w = d.phAp[k][0].run(w, c); io[2 * i + c] = io[2 * i + c] * (1 - m) + w * m; }
        }
    }
    if (Spec* s = on(K_tremolo)) { Impl::Fade fd(d, K_tremolo, io, n);
        const Name& p = s->preset; const float dp = clampf(s->amount / 100.f * (p == "Hard chop" ? 1.f : p == "Vintage tremolo" ? .8f : .55f), .05f, .95f), hz = p == "Hard chop" ? 8.f : p == "Vintage tremolo" ? 5.5f : 4.2f, m = s->mix;
        for (int32_t i = 0; i < n; i++) {
            d.ph[3] += hz / F; if (d.ph[3] >= 1.f) d.ph[3] -= 1.f;
            const float lfo = p == "Hard chop" ? (d.ph[3] < .5f ? 1.f : -1.f) : p == "Vintage tremolo" ? 4.f * std::fabs(d.ph[3] - .5f) - 1.f : std::sin(2 * PI * d.ph[3]);
            const float g = (1 - dp / 2) + dp / 2 * lfo;
            for (int c = 0; c < 2; c++) io[2 * i + c] = io[2 * i + c] * (1 - m) + io[2 * i + c] * g * m;
        }
    }
    if (Spec* s = on(K_bitcrusher)) { Impl::Fade fd(d, K_bitcrusher, io, n);
        const Name& p = s->preset; const float a = s->amount / 100.f, bits = p == "Arcade 8-bit" ? clampf(8 - a * 4, 3, 8) : p == "Crunch" ? clampf(7 - a * 5, 2, 7) : clampf(12 - a * 7, 4, 12), levels = std::pow(2.f, bits - 1);
        const float bw = clampf(p == "Arcade 8-bit" ? 9000 - a * 4500 : p == "Crunch" ? 7000 - a * 3500 : 16000 - a * 9000, 2500, 16000), m = s->mix;
        if (d.ctr == 0) { d.bcLp1.set(T::LP, F, bw, .707f); d.bcLp2.set(T::LP, F, bw, .707f); }
        // Sample-and-hold: the quantised value is taken only every `hold` samples, which lowers the effective sample rate.
        const int hold = std::max(1, (int)std::lround(1.f + a * (p == "Arcade 8-bit" ? 6.f : p == "Crunch" ? 8.f : 3.f)));
        for (int32_t i = 0; i < n; i++) {
            const bool take = d.bcCount <= 0;
            for (int c = 0; c < 2; c++) {
                const float x = clampf(d.bcLp1.run(io[2 * i + c], c), -1.f, 1.f), q = std::round(x * levels) / levels;
                if (take) d.bcHold[c] = q;
                const float w = d.bcLp2.run(d.bcHold[c], c);
                io[2 * i + c] = io[2 * i + c] * (1 - m) + w * m;
            }
            if (take) d.bcCount = hold;
            d.bcCount--;
        }
    }
    if (Spec* s = on(K_autopan)) { Impl::Fade fd(d, K_autopan, io, n);
        const Name& p = s->preset; const float a = clampf(s->amount / 100.f, 0, 1);
        // "Rate N" (N = 1..12): the FX page's Auto panning card. A smooth sweep whose speed is the step (0.2 Hz up to about 5 Hz) and whose width is the strength.
        const bool rate = std::strncmp(p.c, "Rate ", 5) == 0;
        const float rateHz = rate ? .2f * std::pow(1.35f, (float)(clampf((float)std::atoi(p.c + 5), 1.f, 12.f) - 1.f)) : 0.f;
        const float hz = rate ? rateHz : p == "Fast flutter" ? 5.5f : p == "Hard ping" ? 1.6f : .45f;
        const float depth = rate ? a : clampf(.7f + a * .3f, .7f, 1.f) * (p == "Hard ping" ? .95f : 1.f);
        const float k = p == "Fast flutter" ? 1.4f : 2.f, norm = std::tanh(k), m = s->mix;
        for (int32_t i = 0; i < n; i++) {
            d.ph[4] += hz / F; if (d.ph[4] >= 1.f) d.ph[4] -= 1.f;
            const float raw = p == "Hard ping" ? (d.ph[4] < .5f ? 1.f : -1.f) : p == "Fast flutter" ? 4.f * std::fabs(d.ph[4] - .5f) - 1.f : std::sin(2 * PI * d.ph[4]);
            d.ph[5] += (raw - d.ph[5]) * (1.f - std::exp(-2 * PI * 40.f / F));   // smoothed so the square never clicks
            const float sh = p == "Hard ping" ? d.ph[5] : std::tanh(k * d.ph[5]) / norm, pan = clampf(sh * depth, -1.f, 1.f), ang = (pan + 1) * .25f * PI;
            const float mono = .5f * (io[2 * i] + io[2 * i + 1]), wl = mono * std::cos(ang) * 1.4142f, wr = mono * std::sin(ang) * 1.4142f;
            io[2 * i] = io[2 * i] * (1 - m) + wl * m; io[2 * i + 1] = io[2 * i + 1] * (1 - m) + wr * m;
        }
    }
    for (const int rk : {K_ringRobot, K_ringBell, K_ringTremor}) if (Spec* s = on(rk)) { Impl::Fade fd(d, rk, io, n);
        const int key = rk; const float a = s->amount / 100.f, f = key == K_ringBell ? 300 + a * 900 : key == K_ringTremor ? 5 + a * 20 : 40 + a * 110, m = s->mix; const int slot = key == K_ringBell ? 6 : key == K_ringTremor ? 7 : 8;
        for (int32_t i = 0; i < n; i++) { d.ph[slot] += f / F; if (d.ph[slot] >= 1.f) d.ph[slot] -= 1.f; const float car = std::sin(2 * PI * d.ph[slot]) * 1.5f; for (int c = 0; c < 2; c++) io[2 * i + c] = io[2 * i + c] * (1 - m) + io[2 * i + c] * car * m; }
    }
    if (Spec* s = on(K_lofitape)) { Impl::Fade fd(d, K_lofitape, io, n);
        // Three tapes, three characters. Warm cassette: gentle roll-off, light wow, a little hiss. Worn VHS: dull top, fast flutter, thin low end,
        // bright hiss and level dropouts. Warped cassette: a big slow pitch wobble with the top end mostly intact.
        const Name& p = s->preset; const float a = s->amount / 100.f, m = s->mix;
        const bool vhs = p == "Worn VHS", warp = p == "Warped cassette";
        const float wow = warp ? .0075f : vhs ? .0022f : .0016f, hissMul = vhs ? 1.4f : warp ? .6f : .5f;
        const float lpHz = vhs ? clampf(6200 - a * 2800, 2800, 6200) : warp ? clampf(9000 - a * 3000, 5500, 9000) : clampf(8200 - a * 4500, 3400, 9000);
        const float hpHz = vhs ? 150.f : 70.f, hissHz = vhs ? 3000.f : 4500.f;
        if (d.ctr == 0) { d.tapeHp.set(T::HP, F, hpHz, .7f); d.tapeLp.set(T::LP, F, lpHz, .7f); d.hissHp.set(T::HP, F, hissHz, .7f); d.hissLp.set(T::LP, F, 12000, .7f); }
        const float wowHz = warp ? .3f + a * .2f : vhs ? .8f + a * .4f : .55f + a * .5f, flHz = vhs ? 11.f + a * 3.f : warp ? 5.f : 6.8f + a * 2, wowD = wow * (.3f + a * .7f), flD = (vhs ? .0004f : .00025f) * (.3f + a * .9f), hg = (.0035f + a * .012f) * hissMul;
        const float dropHz = warp ? wowHz * 2.1f : .9f, dropD = vhs ? .28f * (.3f + a * .7f) : warp ? .26f * (.3f + a * .7f) : 0.f;   // VHS: slow level dropouts. Warped: the level wobbles with the pitch
        const float actA = 1.f - std::exp(-1.f / (.005f * F)), actR = 1.f - std::exp(-1.f / (.4f * F));
        for (int32_t i = 0; i < n; i++) {
            const float act = activityFollow(d.tapeEnv, io[2 * i], io[2 * i + 1], actA, actR);
            d.ph[9] += 2 * PI * wowHz / F; d.ph[10] += 2 * PI * flHz / F; if (d.ph[9] > 2 * PI) d.ph[9] -= 2 * PI; if (d.ph[10] > 2 * PI) d.ph[10] -= 2 * PI;
            d.ph[14] += 2 * PI * dropHz / F; if (d.ph[14] > 2 * PI) d.ph[14] -= 2 * PI;
            const float dropG = 1.f - dropD * (.5f + .5f * std::sin(d.ph[14])) * (.5f + .5f * std::sin(d.ph[14] * 2.3f));
            const float dl = (.012f + wowD * std::sin(d.ph[9]) + flD * std::sin(d.ph[10])) * F, hiss = d.hissLp.run(d.hissHp.run(d.noise(), 0), 0) * hg * act;
            for (int c = 0; c < 2; c++) { Delay& dd = c ? d.tapeB : d.tapeA; dd.push(io[2 * i + c]); const float w = d.tapeLp.run(d.tapeHp.run(dd.tap(dl), c), c) * dropG + hiss; io[2 * i + c] = io[2 * i + c] * (1 - m) + w * m; }
        }
    }
    if (Spec* s = on(K_vinyl)) { Impl::Fade fd(d, K_vinyl, io, n);
        // Dusty record: a soft bed with a few clear pops. Heavy crackle: a dense, bright, constant crackle. Old 78: band-limited, boxy and loud.
        const Name& p = s->preset; const bool heavy = p == "Heavy crackle", old78 = p == "Old 78";
        const float a = s->amount / 100.f, gain = (.03f + a * .22f) * (heavy ? 1.6f : old78 ? 1.3f : 1.f), bedK = heavy ? .13f : old78 ? .08f : .04f;
        if (d.ctr == 0) { if (old78) { d.vinHp.set(T::HP, F, 500, .7f); d.vinLp.set(T::LP, F, 4200, .7f); } else if (heavy) { d.vinHp.set(T::HP, F, 900, .7f); d.vinLp.set(T::LP, F, 12000, .7f); } else { d.vinHp.set(T::HP, F, 1400, .7f); d.vinLp.set(T::LP, F, 8000, .7f); } }
        const float popProb = (heavy ? 130.f : old78 ? 55.f : 26.f) / F;
        const float actA = 1.f - std::exp(-1.f / (.005f * F)), actR = 1.f - std::exp(-1.f / (.4f * F));
        for (int32_t i = 0; i < n; i++) {
            const float act = activityFollow(d.vinEnv, io[2 * i], io[2 * i + 1], actA, actR);
            d.vinNoiseLp += (d.noise() - d.vinNoiseLp) * .25f; float bed = d.vinNoiseLp * bedK;
            if (d.popLeft <= 0 && (d.noise() * .5f + .5f) < popProb) { const float r = d.noise() * .5f + .5f; d.popAmp = r * r * ((d.noise() > .86f) ? 1.f : .45f); d.popSgn = d.noise() > 0 ? 1.f : -1.f; d.popLeft = 20 + (int)((d.noise() * .5f + .5f) * 120); d.popTail = (float)d.popLeft; }
            if (d.popLeft > 0) { const int k = (int)(d.popTail - d.popLeft); bed += d.popSgn * d.popAmp * std::exp(-k / (d.popTail * .3f)) * (k & 1 ? -1.f : 1.f) * .6f; d.popLeft--; }
            const float w = d.vinLp.run(d.vinHp.run(bed, 0), 0) * gain * act; io[2 * i] += w; io[2 * i + 1] += w;
        }
    }
    for (int sk = 0; sk < 3; sk++) {
        const int key = K_sweepLow + sk;
        if (Spec* s = on(key)) { Impl::Fade fd(d, key, io, n);
            const bool bp = sk == 1, slow = sk == 2; const float a = s->amount / 100.f, lfoHz = slow ? .12f : bp ? .5f : .3f, depthC = 700 + a * 1100, base = bp ? 1400.f : 2200.f, q = bp ? 3.2f : 2.2f, trim = bp ? 2.4f : .85f, m = s->mix;
            for (int32_t i = 0; i < n; i++) {
                d.ph[11 + sk] += 2 * PI * lfoHz / F; if (d.ph[11 + sk] > 2 * PI) d.ph[11 + sk] -= 2 * PI;
                if (((d.sampleClock + i) & 15) == 0) d.swF[sk].set(bp ? T::BP : T::LP, F, base * std::pow(2.f, depthC * std::sin(d.ph[11 + sk]) / 1200.f), q, 0.f, 16);
                for (int c = 0; c < 2; c++) io[2 * i + c] = io[2 * i + c] * (1 - m) + d.swF[sk].run(io[2 * i + c], c) * trim * m;
            }
        }
    }
    if (Spec* s = on(K_voiceHigh)) { Impl::Fade fd(d, K_voiceHigh, io, n);
        const float a = s->amount / 100.f; if (d.ctr == 0) { d.vhHp.set(T::HP, F, 180, .7f); d.vhShelf.set(T::HighShelf, F, 6000, .7f, 2 + a * 6); }
        for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) io[2 * i + c] = d.vhShelf.run(d.vhHp.run(io[2 * i + c], c), c) * s->mix + io[2 * i + c] * (1 - s->mix);
    }
    if (Spec* s = on(K_voiceBaby)) { Impl::Fade fd(d, K_voiceBaby, io, n);
        const float a = s->amount / 100.f; if (d.ctr == 0) { d.vbHp.set(T::HP, F, 220, .7f); d.vbPk.set(T::Peak, F, 3400, .9f, 4 + a * 6); d.vbHs.set(T::HighShelf, F, 8000, .7f, 3 + a * 3); }
        for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) io[2 * i + c] = d.vbHs.run(d.vbPk.run(d.vbHp.run(io[2 * i + c], c), c), c) * s->mix + io[2 * i + c] * (1 - s->mix);
    }
    if (Spec* s = on(K_voiceBehind)) { Impl::Fade fd(d, K_voiceBehind, io, n);
        const float a = s->amount / 100.f, dg = .7f - a * .4f, rg = (.7f + a * 1.0f) * REV_K * .5f, m = s->mix;
        for (int32_t i = 0; i < n; i++) {
            const float mono = .5f * (io[2 * i] + io[2 * i + 1]); float oL, oR; d.rvDist.run(mono, oL, oR);
            for (int c = 0; c < 2; c++) { const float dir = d.vdHs.run(d.vdPk.run(d.vdLp.run(io[2 * i + c], c), c), c); const float w = dir * dg + (c ? oR : oL) * rg * .3f; io[2 * i + c] = io[2 * i + c] * (1 - m) + w * m; }
        }
    }
    if (Spec* s = on(K_limiter)) { Impl::Fade fd(d, K_limiter, io, n);
        const bool firm = s->preset == "Firm ceiling";
        const float drive = dbToLin(std::min(4.f, std::max(0.f, (s->preset == "Loudness catch" ? 3.5f : firm ? 2.f : 0.f) + s->amount * .01f)));
        const float clipK = 1.7f, clipN = 1.f / std::tanh(clipK);   // Firm ceiling: tanh soft clip; the harder the knee, the more edge the peaks get
        // 3 ms lookahead: the gain follows the incoming sample, and is applied to the sample from 3 ms earlier.
        for (int32_t i = 0; i < n; i++) {
            float l = io[2 * i] * drive, r = io[2 * i + 1] * drive;
            if (firm) { l = std::tanh(clipK * l) * clipN * .9f; r = std::tanh(clipK * r) * clipN * .9f; }
            const float g = d.lim.gain(l, r);
            d.limA.push(l); d.limB.push(r);
            io[2 * i] = clampf(d.limA.tap(.003f * F) * g, -1.f, 1.f); io[2 * i + 1] = clampf(d.limB.tap(.003f * F) * g, -1.f, 1.f);
        }
    }
    d.sampleClock += n;
}

}  // namespace onion
