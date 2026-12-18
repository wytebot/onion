#include "fx.h"
#include <algorithm>
#include <cmath>
#include <cstring>
#include <map>

namespace onion {
namespace {
constexpr float PI = 3.14159265358979f;
constexpr float REV_K = 4.0f;   // freeverb->web-IR level match, calibrated by the host test
inline float clampf(float v, float a, float b) { return v < a ? a : v > b ? b : v; }
inline float dbToLin(float db) { return std::pow(10.f, db / 20.f); }
inline float linToDb(float x) { return 20.f * std::log10(std::max(x, 1e-9f)); }
inline float flush(float v) { return std::fabs(v) < 1e-20f ? 0.f : v; }

enum class T { LP, HP, BP, Peak, LowShelf, HighShelf };

// RBJ biquad matching Web Audio's BiquadFilterNode (Q of LP/HP is in dB there; shelves use slope 1).
struct Biquad {
    float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1[2] = {0, 0}, z2[2] = {0, 0};
    void set(T t, float fs, float f, float q, float gainDb = 0) {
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
        b0 = B0 / A0; b1 = B1 / A0; b2 = B2 / A0; a1 = A1 / A0; a2 = A2 / A0;
    }
    inline float run(float x, int c) {
        const float y = b0 * x + z1[c];
        z1[c] = flush(b1 * x - a1 * y + z2[c]);
        z2[c] = flush(b2 * x - a2 * y);
        return y;
    }
    void clear() { z1[0] = z1[1] = z2[0] = z2[1] = 0; }
};

struct Cascade {  // a few biquads in series
    std::vector<Biquad> s;
    void clear() { for (auto& b : s) b.clear(); }
    inline float run(float x, int c) { for (auto& b : s) x = b.run(x, c); return x; }
};

// Feed-forward compressor with soft knee, stereo-linked detector (no Web Audio auto make-up: `makeupDb` is explicit).
struct Comp {
    float thr = -20, ratio = 3, knee = 12, makeupDb = 0, ac = 0, rc = 0, gr = 0;
    void cfg(float fs, float t, float r, float k, float att, float rel, float mk) {
        thr = clampf(t, -100, 0); ratio = clampf(r, 1, 20); knee = clampf(k, 0, 40); makeupDb = mk;
        ac = 1.f - std::exp(-1.f / (std::max(att, 1e-4f) * fs)); rc = 1.f - std::exp(-1.f / (std::max(rel, 1e-3f) * fs));
    }
    inline float gain(float l, float r) {
        const float db = linToDb(std::max(std::fabs(l), std::fabs(r))), over = db - thr, s = 1.f / ratio - 1.f;
        float g = 0;
        if (2 * over > knee) g = s * over; else if (2 * over > -knee) { const float x = over + knee / 2; g = s * x * x / (2 * std::max(knee, 1e-3f)); }
        const float target = -g;
        gr += (target - gr) * (target > gr ? ac : rc);
        return dbToLin(-gr + makeupDb);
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

struct Spec { float amount = 50, mix = 1; std::string preset; bool on = false; };

// Freeverb-style room used for reverb, spring and the distant voice. `decay` is the RT60 in seconds.
struct Rev {
    struct Comb { Delay d; int len = 0; float fb = 0, store = 0; };
    struct Ap { Delay d; int len = 0; };
    Comb cl[8], cr[8]; Ap al[4], ar[4]; Delay pre; int preN = 0; float damp = .5f; Biquad hp, lp; int fs = 48000;
    void init(int rate) {
        fs = rate; pre.init(rate / 5);
        static const int cd[8] = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617}, ad[4] = {556, 441, 341, 225};
        for (int i = 0; i < 8; i++) { cl[i].len = std::max(8, cd[i] * rate / 44100); cr[i].len = std::max(8, (cd[i] + 23) * rate / 44100); cl[i].d.init(cl[i].len); cr[i].d.init(cr[i].len); }
        for (int i = 0; i < 4; i++) { al[i].len = std::max(8, ad[i] * rate / 44100); ar[i].len = std::max(8, (ad[i] + 23) * rate / 44100); al[i].d.init(al[i].len); ar[i].d.init(ar[i].len); }
    }
    void setup(float decay, float damping, float preSec, float lpHz, float hpHz) {
        damp = clampf(damping, .05f, .85f); preN = (int)(preSec * fs);
        for (int i = 0; i < 8; i++) { cl[i].fb = std::pow(10.f, -3.f * cl[i].len / (decay * fs)); cr[i].fb = std::pow(10.f, -3.f * cr[i].len / (decay * fs)); }
        hp.set(T::HP, (float)fs, hpHz, .7f); lp.set(T::LP, (float)fs, lpHz, .7f);
    }
    inline void run(float in, float& oL, float& oR) {
        pre.push(in);
        const float x = (preN > 0 ? pre.tap((float)preN) : in) * .015f;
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
    void clear() { pre.clear(); hp.clear(); lp.clear(); for (auto& c : cl) { c.d.clear(); c.store = 0; } for (auto& c : cr) { c.d.clear(); c.store = 0; } for (auto& a : al) a.d.clear(); for (auto& a : ar) a.d.clear(); }
};
}  // namespace

bool fxSupported(const std::string& k) {
    static const char* keys[] = {"highpass", "gate", "eq", "bass", "deesser", "compressor", "saturation", "chorus", "echo", "reverb", "stereo", "limiter",
        "flanger", "phaser", "tremolo", "bitcrusher", "autopan", "ringRobot", "ringBell", "ringTremor", "lofitape", "vinyl", "sweepLow", "sweepBand", "sweepTide",
        "voiceHigh", "voiceBaby", "voiceBehind", "exciter", "transient", "autowah", "spring", "parallel", "vocalDepth"};
    for (auto s : keys) if (k == s) return true;
    return false;
}

struct FxChain::Impl {
    int fs;
    std::mutex mu;                       // guards pending_ only; the audio thread uses try_lock
    std::map<std::string, Spec> pending, cur;
    bool dirty = false;

    // per-stage state
    Cascade hp, eq, tel, bassBody, bassRumble, bassLo, bassHp, bassLp, ds_band, satTone, fbLp, fbHp, revHpL, revHpR, revLpL, revLpR, chBand;
    float gateEnv = 0, gateK = 0;
    Comp comp1, comp2, ds_comp, lim;
    Delay chA, chB, echoL, echoR;
    float lfoA = 0, lfoB = 0;
    Rev rvMain, rvSpring, rvDist;
    float revBoost = 1.f;
    // modulation / misc state
    Delay flA, lfA, lfB, tapeA, tapeB;
    Biquad swF[3], awF, exHp, trFast, trSlow, vhHp, vhShelf, vbHp, vbPk, vbHs, vdLp, vdPk, vdHs, vdPre2;
    Biquad tapeHp, tapeLp, hissHp, hissLp, bcLp1, bcLp2, vinHp, vinLp, ringLp;
    Comp vdComp, parComp;
    Biquad vdBody, vdPres, vdAir;
    Biquad phAp[6][1];
    float ph[24] = {0};
    uint32_t seed = 12345;
    float vinNoiseLp = 0, popAmp = 0, popTail = 0; int popLeft = 0; float popSgn = 1;
    float envFast = 0, envSlow = 0, awEnv = 0;
    int ctr = 1; bool cfgDirty = true;
    // Running sample count across blocks. Coefficient updates are keyed to it, so the result does not depend on block size.
    int64_t sampleClock = 0;
    float flFb[2] = {0, 0}, tapeWow = 0;
    float bcHold[2] = {0, 0}; int bcCount = 0;
    inline float noise() { seed = seed * 1664525u + 1013904223u; return (float)(seed >> 8) / 8388608.f - 1.f; }

    explicit Impl(int rate) : fs(rate) {
        chA.init(fs / 10); chB.init(fs / 10); echoL.init((int)(fs * 1.5f)); echoR.init((int)(fs * 1.5f));
        flA.init((int)(fs * .06f)); lfA.init((int)(fs * .06f)); lfB.init((int)(fs * .06f)); tapeA.init((int)(fs * .06f)); tapeB.init((int)(fs * .06f));
        rvMain.init(fs); rvSpring.init(fs); rvDist.init(fs);
    }

    static float defMix(const std::string& k) {
        if (k == "bass") return .75f;
        if (k == "saturation") return .22f;
        if (k == "chorus") return .28f;
        if (k == "echo") return .12f;
        if (k == "reverb") return .14f;
        if (k == "stereo") return .45f;
        return 1.f;
    }

    // ---- stage configuration (parameters ported from audio.ts) ----
    void cfgHighpass(const Spec& s) {
        hp.s.clear();
        const float a = s.amount;
        if (s.preset == "Plosive cleanup" || s.preset == "Thin radio") {
            const float f = s.preset == "Plosive cleanup" ? 130 + a * .6f : 300 + a * 1.2f;
            hp.s.resize(2); hp.s[0].set(T::HP, (float)fs, f, .54f); hp.s[1].set(T::HP, (float)fs, f, 1.3f);
        } else { hp.s.resize(1); hp.s[0].set(T::HP, (float)fs, clampf(55 + a * .5f, 55, 90), .707f); }
    }
    struct Band { T t; float f, q, g; };
    void cfgEq(const Spec& s) {
        const float F = (float)fs, a = s.amount, p0 = 0;
        (void)p0;
        std::vector<Band> bands;
        float k = clampf(a / 34.f, .2f, 3.f);
        const std::string& p = s.preset;
        auto hpBand = [](float f) { return Band{T::HP, f, .7f, 0}; };
        if (p == "Telephone") {
            const float ta = clampf(a / 100.f, 0, 1), h = 300 + ta * 500, l = 5200 - ta * 2800;
            bands = {{T::HP, h, .8f, 0}, {T::HP, h, .8f, 0}, {T::LP, l, .8f, 0}, {T::LP, l, .8f, 0}, {T::Peak, 1700, 1.4f, 3 + ta * 9}};
        } else {
            std::vector<Band> sp;
            if (p == "Brightness") sp = {{T::Peak, 220, .9f, -1.5f}, {T::Peak, 5000, .8f, 3}, {T::HighShelf, 9500, .7f, 5}};
            else if (p == "Mid-range scoop") sp = {{T::LowShelf, 90, .7f, 2}, {T::Peak, 700, .8f, -6}, {T::Peak, 3500, 1, 2}, {T::HighShelf, 10000, .7f, 2.5f}};
            else if (p == "Low and high boost") sp = {{T::LowShelf, 150, .7f, 3.5f}, {T::Peak, 320, 1.05f, -3.5f}, {T::Peak, 3800, .82f, 4}, {T::HighShelf, 10000, .7f, 4.5f}};
            else if (p == "Behind you") { sp = {hpBand(140), {T::LowShelf, 220, .7f, 2}, {T::Peak, 2800, .8f, -7}, {T::Peak, 5200, .8f, -6}, {T::HighShelf, 4200, .7f, -11}}; k = clampf(a / 60.f, .3f, 1.6f); }
            else if (p == "Deep & clear") sp = {hpBand(70), {T::LowShelf, 110, .7f, 6}, {T::Peak, 260, 1, -3.5f}, {T::Peak, 3000, .9f, 4.5f}, {T::HighShelf, 10000, .7f, 4}};
            else sp = {{T::Peak, 280, 1, -3}, {T::Peak, 3200, .9f, 3.5f}, {T::HighShelf, 10500, .7f, 3}};   // Vocal clarity (default)
            for (auto& b : sp) { if (b.t != T::HP) b.g = clampf(b.g * k, -12, 12); bands.push_back(b); }
        }
        eq.s.assign(bands.size(), Biquad());
        for (size_t i = 0; i < bands.size(); i++) eq.s[i].set(bands[i].t, F, bands[i].f, bands[i].q, bands[i].g);
    }
    void cfgBass(const Spec& s) {
        const float F = (float)fs, a = clampf(s.amount / 100.f, 0, 1);
        bassBody.s.assign(3, Biquad());
        bassBody.s[0].set(T::LowShelf, F, 125, .72f, 2 + 5.5f * a); bassBody.s[1].set(T::Peak, F, 190, .82f, 1 + 4.5f * a); bassBody.s[2].set(T::Peak, F, 320, 1.05f, -(1 + 1.2f * a));
        bassRumble.s.assign(1, Biquad()); bassRumble.s[0].set(T::HP, F, 75, .707f);
        bassLo.s.assign(1, Biquad()); bassLo.s[0].set(T::LP, F, 160, .707f);
        bassHp.s.assign(1, Biquad()); bassHp.s[0].set(T::HP, F, 140, .707f);
        bassLp.s.assign(1, Biquad()); bassLp.s[0].set(T::LP, F, 350, .707f);
    }
    void cfgDeess(const Spec& s) {
        const std::string& p = s.preset; const float a = clampf(s.amount, 0, 100);
        const float fc = p == "Air control" ? 9000.f : p == "Strong S control" ? 5800.f : 6800.f, q = p == "Air control" ? 1.f : p == "Strong S control" ? 1.1f : 1.4f;
        ds_band.s.assign(1, Biquad()); ds_band.s[0].set(T::BP, (float)fs, fc, q);
        ds_comp.cfg((float)fs, -12 - a * .06f, 3 + a / 20.f + (p == "Strong S control" ? 3 : 0), 6, .001f, .06f, 0);
    }
    struct CS { float thr, ratio, knee, att, rel, mk; };
    void cfgComp(const Spec& s) {
        const std::string& p = s.preset; const float a = s.amount;
        CS sp = {-20, 3.5f, 12, .012f, .11f, 2.5f};                                          // Vocal
        if (p == "Gentle") sp = {-18, 2.5f, 18, .018f, .16f, 1.5f};
        else if (p == "Rap punch") sp = {-22, 4.5f, 6, .018f, .08f, 3};
        else if (p == "Vocal leveler") sp = {-26, 3.2f, 14, .02f, .22f, 3};
        else if (p == "Heavy") sp = {-24, 6, 4, .008f, .075f, 3.5f};
        else if (p == "Massive") sp = {-30, 9, 2, .005f, .06f, 4.5f};
        comp1.cfg((float)fs, sp.thr - (a - 50) * .08f, std::min(12.f, sp.ratio * (.75f + a / 200.f)), std::max(2.f, sp.knee - a * .06f), sp.att, sp.rel, sp.mk);
        if (p == "Vocal leveler") comp2.cfg((float)fs, -16 - (a - 50) * .05f, 5, 6, .004f, .07f, 0); else comp2.cfg((float)fs, 0, 1, 0, .01f, .1f, 0);
    }
    void cfgLimiter(const Spec& s) {
        lim.cfg((float)fs, -1.5f, 20, 0, .001f, s.preset == "Transparent peak" ? .14f : .08f, -.5f);
    }
    void cfgSat(const Spec& s) {
        const std::string& p = s.preset;
        satTone.s.assign(1, Biquad());
        if (p == "Warm tape") satTone.s[0].set(T::HighShelf, (float)fs, 13000, .7f, -.8f);
        else if (p == "Vintage drive") satTone.s[0].set(T::LP, (float)fs, 9500, .7f);
        else satTone.s[0].set(T::HighShelf, (float)fs, 9000, .7f, -1.5f);
    }
    void cfgRev(const Spec& s) {
        struct RS { float t, pre, damp; };
        RS sp = {1.55f, .035f, .5f};                                                          // Medium room
        const std::string& p = s.preset;
        if (p == "Small club") sp = {.95f, .025f, .55f}; else if (p == "Large hall") sp = {4, .048f, .55f}; else if (p == "Cathedral") sp = {5.5f, .055f, .55f};
        else if (p == "Long and narrow") sp = {2.8f, .018f, .55f}; else if (p == "Stereo width") sp = {2.0f, .012f, .45f};
        const float amt = std::round(clampf(s.amount, 0, 100) / 10.f) * 10.f;
        const bool dark = p == "Cathedral" || p == "Large hall" || p == "Long and narrow";
        rvMain.setup(std::min(sp.t * (.7f + amt / 160.f), 6.f), sp.damp * .9f, sp.pre, dark ? 6500.f : 8500.f, 330.f);
    }
    void cfgSpring(const Spec& s) {
        float decay = 2.2f, dark = .35f; if (s.preset == "Dub tank") { decay = 3.2f; dark = .6f; } else if (s.preset == "Short spring") { decay = 1.1f; dark = .25f; }
        const float a = clampf(s.amount, 0, 100) / 100.f;
        rvSpring.setup(decay * (.6f + .6f * a), .3f + dark * .6f, .004f, s.preset == "Dub tank" ? 3800.f : 6000.f, 300.f);
    }
    void cfgDist(const Spec& s) {
        const float a = clampf(s.amount, 0, 100) / 100.f;
        rvDist.setup(std::min(1.55f * (.7f + (40 + a * 50) / 160.f), 3.f), .45f, .015f + a * .03f, 8500.f, 330.f);
        vdLp.set(T::LP, (float)fs, clampf(5000 - a * 3600, 1400, 5000), .6f); vdPk.set(T::Peak, (float)fs, 2800, .8f, -3 - a * 7); vdHs.set(T::HighShelf, (float)fs, 4500, .7f, -4 - a * 9);
    }
    void cfgEcho(const Spec& s) {
        (void)s;
        fbLp.s.assign(1, Biquad()); fbHp.s.assign(1, Biquad());
        fbLp.s[0].set(T::LP, (float)fs, 3500, .707f); fbHp.s[0].set(T::HP, (float)fs, 180, .707f);
    }

    void cfgDepth(const Spec& s) {
        const float a = clampf(s.amount / 100.f, 0, 1);
        // Presets shape the tone: Smooth lead tames presence and air and compresses a little more;
        // Forward and warm adds body and presence.
        const std::string& p = s.preset;
        const bool warm = p == "Forward and warm", smooth = p == "Smooth lead";
        const float body = warm ? 1.2f * a : smooth ? -.6f * a : -1.5f * a;
        const float pres = warm ? 3.f * a : smooth ? .8f * a : 1.8f * a;
        const float air = warm ? .4f * a : smooth ? .1f * a : .7f * a;
        const float ratio = smooth ? 1.3f : 1.f;
        vdComp.cfg((float)fs, -18 - 10 * a, (2.2f + 2.8f * a) * ratio, 8, .012f, .11f, 1.2f * a);
        vdBody.set(T::Peak, (float)fs, 260, .8f, body); vdPres.set(T::Peak, (float)fs, 2600, .85f, pres); vdAir.set(T::HighShelf, (float)fs, 9000, .7f, air);
    }
    void cfgParallel(const Spec& s) {
        float thr = -36, ratio = 12, att = .003f, rel = .15f;
        if (s.preset == "Heavy parallel") { thr = -46; ratio = 20; att = .001f; rel = .25f; } else if (s.preset == "Smooth glue") { thr = -28; ratio = 5; att = .012f; rel = .3f; }
        const float a = clampf(s.amount / 100.f, 0, 1);
        parComp.cfg((float)fs, thr * a, 1 + (ratio - 1) * a, 6, att, rel, -thr * a * .35f);
    }

    void applyPending() {
        std::map<std::string, Spec> p; { p = pending; dirty = false; }
        for (auto& kv : p) {
            auto& old = cur[kv.first]; const Spec& n = kv.second;
            const bool changed = old.on != n.on || old.amount != n.amount || old.preset != n.preset || old.mix != n.mix;
            old = n;
            if (!changed) continue;
            cfgDirty = true;
            const std::string& k = kv.first;
            if (k == "highpass") cfgHighpass(n); else if (k == "eq") cfgEq(n); else if (k == "bass") cfgBass(n);
            else if (k == "deesser") cfgDeess(n); else if (k == "compressor") cfgComp(n); else if (k == "limiter") cfgLimiter(n);
            else if (k == "saturation") cfgSat(n); else if (k == "reverb") cfgRev(n); else if (k == "echo") cfgEcho(n);
            else if (k == "spring") cfgSpring(n); else if (k == "voiceBehind") cfgDist(n); else if (k == "vocalDepth") cfgDepth(n); else if (k == "parallel") cfgParallel(n);
            if (k == "gate") gateK = 1.f - std::exp(-2 * PI * 20.f / fs);
        }
    }
    void clearAll() {
        for (auto* c : {&hp, &eq, &tel, &bassBody, &bassRumble, &bassLo, &bassHp, &bassLp, &ds_band, &satTone, &fbLp, &fbHp, &revHpL, &revHpR, &revLpL, &revLpR, &chBand}) c->clear();
        comp1.clear(); comp2.clear(); ds_comp.clear(); lim.clear();
        chA.clear(); chB.clear(); echoL.clear(); echoR.clear(); flA.clear(); lfA.clear(); lfB.clear(); tapeA.clear(); tapeB.clear();
        rvMain.clear(); rvSpring.clear(); rvDist.clear();
        for (auto& b : swF) b.clear();
        awF.clear(); exHp.clear(); trFast.clear(); trSlow.clear(); tapeHp.clear(); tapeLp.clear(); hissHp.clear(); hissLp.clear(); vinHp.clear(); vinLp.clear();
        vdComp.clear(); parComp.clear(); vdBody.clear(); vdPres.clear(); vdAir.clear(); vhHp.clear(); vhShelf.clear(); vbHp.clear(); vbPk.clear(); vbHs.clear(); bcLp1.clear(); bcLp2.clear();
        for (auto& p : phAp) p[0].clear();
        for (float& v : ph) { v = 0; }
        envFast = envSlow = awEnv = 0; flFb[0] = flFb[1] = 0; vinNoiseLp = 0; popLeft = 0;
        gateEnv = 0; lfoA = lfoB = 0;
    }
};

FxChain::FxChain(int sr) : d_(new Impl(sr)) {}
FxChain::~FxChain() = default;

void FxChain::set(const std::string& key, bool enabled, float amount, float mixPercent, const std::string& preset) {
    if (!fxSupported(key)) return;
    std::lock_guard<std::mutex> g(d_->mu);
    Spec s; s.on = enabled; s.amount = amount; s.preset = preset; s.mix = mixPercent >= 0 ? clampf(mixPercent / 100.f, 0, 1) : Impl::defMix(key);
    d_->pending[key] = s; d_->dirty = true;
    bool any = false; int64_t tail = 0;
    for (auto& kv : d_->pending) if (kv.second.on) {
        any = true;
        if (kv.first == "reverb") tail = std::max<int64_t>(tail, (int64_t)(std::min(6.f, 5.5f) * d_->fs));
        if (kv.first == "echo") tail = std::max<int64_t>(tail, (int64_t)(2.5f * d_->fs));
        if (kv.first == "spring") tail = std::max<int64_t>(tail, (int64_t)(4.f * d_->fs));
        if (kv.first == "voiceBehind") tail = std::max<int64_t>(tail, (int64_t)(2.f * d_->fs));
        if (kv.first == "flanger" || kv.first == "lofitape") tail = std::max<int64_t>(tail, (int64_t)(.5f * d_->fs));
    }
    active_.store(any); tail_.store(tail);
}

void FxChain::process(float* io, int32_t n) {
    Impl& d = *d_;
    if (d.mu.try_lock()) { if (d.dirty) d.applyPending(); d.mu.unlock(); }
    if (reset_.exchange(false)) d.clearAll();
    const bool cfgChanged = d.cfgDirty; d.cfgDirty = false; d.ctr = cfgChanged ? 0 : 1;
    auto on = [&](const char* k) -> Spec* { auto it = d.cur.find(k); return it != d.cur.end() && it->second.on ? &it->second : nullptr; };
    const float F = (float)d.fs;

    if (on("highpass")) {
        for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) io[2 * i + c] = d.hp.run(io[2 * i + c], c);
    }
    if (Spec* s = on("gate")) {
        const std::string& p = s->preset; const float a = s->amount;
        const float thr = -62 + a * .42f + (p == "Room noise" ? 6.f : p == "Strong gate" ? 9.f : 0.f), ratio = p == "Strong gate" ? 3.2f : p == "Room noise" ? 2.f : 1.2f, floorDb = p == "Strong gate" ? -14.f : -12.f;
        if (a > 0) for (int32_t i = 0; i < n; i++) {
            const float lv = std::max(std::fabs(io[2 * i]), std::fabs(io[2 * i + 1]));
            d.gateEnv += (lv - d.gateEnv) * d.gateK;
            const float db = linToDb(d.gateEnv * 1.5708f), g = clampf((db - thr) * (ratio - 1), floorDb, 0);   // x pi/2: average of a rectified sine -> peak
            const float gl = dbToLin(g); io[2 * i] *= gl; io[2 * i + 1] *= gl;
        }
    }
    if (on("eq")) for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) io[2 * i + c] = d.eq.run(io[2 * i + c], c);
    if (Spec* s = on("bass")) {
        const float a = clampf(s->amount / 100.f, 0, 1), m = s->mix, p0 = s->preset == "Massive deep" ? 1.f : s->preset == "Deep bass" ? .9f : s->preset == "Bass lift" ? .7f : .5f, hv = a * p0;
        const float pre = 2.0f + 1.2f * hv, hg = .07f + .15f * hv, bias = .08f, norm = std::tanh(2.4f), off = std::tanh(2.4f * bias);
        for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) {
            const float x = io[2 * i + c];
            float y = d.bassBody.run(d.bassRumble.run(x, c), c);
            if (hv > .02f) { const float lo = d.bassLo.run(x, c) * pre, sh = (std::tanh(2.4f * (lo + bias)) - off) / norm; y += d.bassLp.run(d.bassHp.run(sh, c), c) * hg; }
            io[2 * i + c] = x * (1 - m) + y * m;
        }
    }
    if (on("deesser")) for (int32_t i = 0; i < n; i++) {
        const float bl = d.ds_band.run(io[2 * i], 0), br = d.ds_band.run(io[2 * i + 1], 1);
        const float g = d.ds_comp.gain(bl, br);
        io[2 * i] += bl * (g - 1); io[2 * i + 1] += br * (g - 1);
    }
    if (Spec* s = on("compressor")) {
        const bool two = s->preset == "Vocal leveler";
        for (int32_t i = 0; i < n; i++) {
            float g = d.comp1.gain(io[2 * i], io[2 * i + 1]); io[2 * i] *= g; io[2 * i + 1] *= g;
            if (two) { g = d.comp2.gain(io[2 * i], io[2 * i + 1]); io[2 * i] *= g; io[2 * i + 1] *= g; }
        }
    }
    if (Spec* s = on("saturation")) {
        const std::string& p = s->preset;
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
    if (Spec* s = on("exciter")) {
        const std::string& p = s->preset; const float a = clampf(s->amount / 100.f, 0, 1), hz = p == "Presence boost" ? 2200.f : p == "Crisp edge" ? 4000.f : 6500.f, k = 1 + 3 * a + (p == "Crisp edge" ? .5f : 0.f), norm = std::tanh(k), wetG = clampf(s->mix, 0, 1) * norm / k;
        if (d.ctr == 0) d.exHp.set(T::HP, F, hz, .707f);
        for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) { const float h = d.exHp.run(io[2 * i + c], c); io[2 * i + c] += std::tanh(k * h) / norm * wetG; }
    }
    if (Spec* s = on("transient")) {
        const std::string& p = s->preset; const float a = clampf(s->amount / 100.f, 0, 1);
        const float wA = (p == "Tight decay" ? .78f : p == "Soft attack" ? -.32f : 1.85f) * a, wS = (p == "Tight decay" ? -.12f : p == "Soft attack" ? .28f : .18f) * a;
        if (d.ctr == 0) { d.trFast.set(T::LP, F, 65, .707f); d.trSlow.set(T::LP, F, 6, .707f); }
        for (int32_t i = 0; i < n; i++) {
            const float r = .5f * (std::fabs(io[2 * i]) + std::fabs(io[2 * i + 1])), fa = d.trFast.run(r, 0), sl = d.trSlow.run(r, 0);
            const float g = clampf(1 + wA * fa + (wS - wA) * sl, .45f, 1.55f); io[2 * i] *= g; io[2 * i + 1] *= g;
        }
    }
    if (Spec* s = on("autowah")) {
        const std::string& p = s->preset; const bool quack = p == "Quack", swell = p == "Gentle swell"; const float a = clampf(s->amount / 100.f, 0, 1);
        const float base = quack ? 500.f : swell ? 300.f : 350.f, range = (quack ? 1200.f : swell ? 900.f : 1800.f) * a, Q = quack ? 5.f : swell ? 1.4f : 3.f, mk = swell ? 1.2f : 1.6f, m = s->mix;
        const float ek = 1.f - std::exp(-2 * PI * (quack ? 40.f : 25.f) / F);
        for (int32_t i = 0; i < n; i++) {
            const float lv = .5f * (std::fabs(io[2 * i]) + std::fabs(io[2 * i + 1])); d.awEnv += (lv - d.awEnv) * ek;
            if (((d.sampleClock + i) & 15) == 0) d.awF.set(T::BP, F, base + d.awEnv * range * 4.f, Q);
            for (int c = 0; c < 2; c++) io[2 * i + c] = io[2 * i + c] * (1 - m) + d.awF.run(io[2 * i + c], c) * mk * m;
        }
    }
    if (Spec* s = on("spring")) {
        const float m = s->mix, wet = m * 1.4f * REV_K * .6f;
        for (int32_t i = 0; i < n; i++) {
            float oL, oR; d.rvSpring.run(.5f * (io[2 * i] + io[2 * i + 1]), oL, oR);
            d.ph[0] += 2 * PI * (i & 1 ? 31.f : 27.f) / F * 0.f;   // placeholder to keep state layout stable
            io[2 * i] = io[2 * i] * (1 - m) + oL * wet; io[2 * i + 1] = io[2 * i + 1] * (1 - m) + oR * wet;
        }
    }
    if (Spec* s = on("chorus")) {
        const std::string& p = s->preset; const float a = s->mix;
        const float r1 = p == "Wide chorus" ? .52f : p == "Thick vocal" ? .24f : .31f, depth = .0007f + s->amount * .00009f;
        const float gl0 = std::cos((-.78f + 1) * .25f * PI), gr0 = std::sin((-.78f + 1) * .25f * PI), gl1 = std::cos((.78f + 1) * .25f * PI), gr1 = std::sin((.78f + 1) * .25f * PI);
        for (int32_t i = 0; i < n; i++) {
            const float mono = .5f * (io[2 * i] + io[2 * i + 1]);
            d.chA.push(mono); d.chB.push(mono);
            d.lfoA += 2 * PI * r1 / F; d.lfoB += 2 * PI * r1 * 1.37f / F; if (d.lfoA > 2 * PI) d.lfoA -= 2 * PI; if (d.lfoB > 2 * PI) d.lfoB -= 2 * PI;
            const float x0 = d.chA.tap((.014f + depth * std::sin(d.lfoA)) * F), x1 = d.chB.tap((.022f + depth * std::sin(d.lfoB)) * F);
            const float wl = x0 * gl0 + x1 * gl1, wr = x0 * gr0 + x1 * gr1;
            io[2 * i] = io[2 * i] * (1 - a) + wl * a; io[2 * i + 1] = io[2 * i + 1] * (1 - a) + wr * a;
        }
    }
    if (Spec* s = on("echo")) {
        static const std::map<std::string, float> ms = {{"Right to left", 420}, {"8th note bounce", 240}, {"Resonant buzz", 90}, {"Slinky", 310}, {"Coin drop", 160}, {"Slapback", 110}, {"Dotted quarter", 360}, {"Ping-pong", 430}, {"Triplet bounce", 320}};
        auto it = ms.find(s->preset); const float t = clampf((it == ms.end() ? 180.f : it->second) / 1000.f, .02f, 1.4f) * F;
        const bool pp = s->preset == "Ping-pong" || s->preset == "Right to left";
        float fb = clampf(std::min(72.f, 8 + s->amount * .5f) / 100.f, 0, .78f); if (pp) fb = std::max(.35f, fb);
        const float m = s->mix;
        for (int32_t i = 0; i < n; i++) {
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
            io[2 * i] = l * (1 - m) + wl * m; io[2 * i + 1] = r * (1 - m) + wr * m;
        }
    }
    // ---- vocal depth / parallel compression (after echo, before reverb) ----
    if (Spec* s = on("vocalDepth")) {
        const float m = s->mix;
        for (int32_t i = 0; i < n; i++) {
            const float g = d.vdComp.gain(io[2 * i], io[2 * i + 1]);
            for (int c = 0; c < 2; c++) { float w = io[2 * i + c] * g; w = d.vdAir.run(d.vdPres.run(d.vdBody.run(w, c), c), c); io[2 * i + c] = io[2 * i + c] * (1 - m) + w * m; }
        }
    }
    if (Spec* s = on("parallel")) {
        const float m = clampf(s->mix, 0, 1);
        for (int32_t i = 0; i < n; i++) { const float g = d.parComp.gain(io[2 * i], io[2 * i + 1]); io[2 * i] += io[2 * i] * g * m; io[2 * i + 1] += io[2 * i + 1] * g * m; }
    }
    if (Spec* s = on("reverb")) {
        const float m = s->mix, wet = m * (.65f + s->amount / 180.f) * REV_K;
        for (int32_t i = 0; i < n; i++) {
            float oL, oR; d.rvMain.run(.5f * (io[2 * i] + io[2 * i + 1]), oL, oR);
            io[2 * i] = io[2 * i] * (1 - m) + oL * wet; io[2 * i + 1] = io[2 * i + 1] * (1 - m) + oR * wet;
        }
    }
    if (Spec* s = on("stereo")) {
        const std::string& p = s->preset;
        const float width = std::min(2.4f, (p == "Narrow centre" ? .2f : p == "Wide vocal" ? 2.15f : 1.45f) * (.55f + s->amount / 75.f)), a = (1 + width) / 2, b = (1 - width) / 2, m = s->mix;
        for (int32_t i = 0; i < n; i++) {
            const float l = io[2 * i], r = io[2 * i + 1];
            io[2 * i] = l * (1 - m) + (a * l + b * r) * m; io[2 * i + 1] = r * (1 - m) + (a * r + b * l) * m;
        }
    }
    // ---- modulation and colour (after stereo, before the voice characters and limiter) ----
    if (Spec* s = on("flanger")) {
        const std::string& p = s->preset; const float rate = p == "Jet plane" ? .12f : p == "Subtle width" ? .4f : .25f, fbv = p == "Jet plane" ? .72f : p == "Subtle width" ? .2f : .45f, k = .4f + s->amount / 100.f * 1.2f;
        const float lfoHz = rate * (.6f + s->amount / 100.f), depth = std::min(.0035f, .0022f * k), m = s->mix;
        for (int32_t i = 0; i < n; i++) {
            d.ph[1] += 2 * PI * lfoHz / F; if (d.ph[1] > 2 * PI) d.ph[1] -= 2 * PI;
            const float dl = (.004f + depth * std::sin(d.ph[1])) * F;
            for (int c = 0; c < 2; c++) {
                Delay& dd = c ? d.lfB : d.lfA; const float x = io[2 * i + c], w = dd.tap(dl);
                dd.push(x + w * fbv); io[2 * i + c] = x * (1 - m) + w * m;
            }
        }
    }
    if (Spec* s = on("phaser")) {
        const std::string& p = s->preset; const float rate = p == "Deep sweep" ? .12f : p == "Vintage swirl" ? .6f : .3f, span = (p == "Deep sweep" ? 650.f : p == "Vintage swirl" ? 420.f : 280.f) * (.5f + s->amount / 100.f), m = s->mix;
        const int stages = p == "Vintage swirl" ? 4 : 6;
        for (int32_t i = 0; i < n; i++) {
            d.ph[2] += 2 * PI * rate / F; if (d.ph[2] > 2 * PI) d.ph[2] -= 2 * PI;
            if (((d.sampleClock + i) & 7) == 0) { const float l = std::sin(d.ph[2]); for (int k = 0; k < stages; k++) { Biquad& b = d.phAp[k][0]; const float fc = clampf(450.f + k * 380.f + span * l, 60.f, F * .45f);
                const float w = 2 * PI * fc / F, alpha = std::sin(w) / (2 * .9f), cw = std::cos(w), a0 = 1 + alpha; b.b0 = (1 - alpha) / a0; b.b1 = -2 * cw / a0; b.b2 = (1 + alpha) / a0; b.a1 = -2 * cw / a0; b.a2 = (1 - alpha) / a0; } }
            for (int c = 0; c < 2; c++) { float w = io[2 * i + c]; for (int k = 0; k < stages; k++) w = d.phAp[k][0].run(w, c); io[2 * i + c] = io[2 * i + c] * (1 - m) + w * m; }
        }
    }
    if (Spec* s = on("tremolo")) {
        const std::string& p = s->preset; const float dp = clampf(s->amount / 100.f * (p == "Hard chop" ? 1.f : p == "Vintage tremolo" ? .8f : .55f), .05f, .95f), hz = p == "Hard chop" ? 8.f : p == "Vintage tremolo" ? 5.5f : 4.2f, m = s->mix;
        for (int32_t i = 0; i < n; i++) {
            d.ph[3] += hz / F; if (d.ph[3] >= 1.f) d.ph[3] -= 1.f;
            const float lfo = p == "Hard chop" ? (d.ph[3] < .5f ? 1.f : -1.f) : p == "Vintage tremolo" ? 4.f * std::fabs(d.ph[3] - .5f) - 1.f : std::sin(2 * PI * d.ph[3]);
            const float g = (1 - dp / 2) + dp / 2 * lfo;
            for (int c = 0; c < 2; c++) io[2 * i + c] = io[2 * i + c] * (1 - m) + io[2 * i + c] * g * m;
        }
    }
    if (Spec* s = on("bitcrusher")) {
        const std::string& p = s->preset; const float a = s->amount / 100.f, bits = p == "Arcade 8-bit" ? clampf(8 - a * 4, 3, 8) : p == "Crunch" ? clampf(7 - a * 5, 2, 7) : clampf(12 - a * 7, 4, 12), levels = std::pow(2.f, bits - 1);
        const float bw = clampf(p == "Arcade 8-bit" ? 9000 - a * 4500 : p == "Crunch" ? 7000 - a * 3500 : 16000 - a * 9000, 2500, 16000), m = s->mix;
        if (d.ctr == 0) { d.bcLp1.set(T::LP, F, bw, .707f); d.bcLp2.set(T::LP, F, bw, .707f); }
        for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) { const float x = clampf(d.bcLp1.run(io[2 * i + c], c), -1.f, 1.f), q = std::round(x * levels) / levels, w = d.bcLp2.run(q, c); io[2 * i + c] = io[2 * i + c] * (1 - m) + w * m; }
    }
    if (Spec* s = on("autopan")) {
        const std::string& p = s->preset; const float a = clampf(s->amount / 100.f, 0, 1), hz = p == "Fast flutter" ? 5.5f : p == "Hard ping" ? 1.6f : .45f, depth = clampf(.7f + a * .3f, .7f, 1.f) * (p == "Hard ping" ? .95f : 1.f);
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
    for (const char* rk : {"ringRobot", "ringBell", "ringTremor"}) if (Spec* s = on(rk)) {
        const std::string key = rk; const float a = s->amount / 100.f, f = key == "ringBell" ? 300 + a * 900 : key == "ringTremor" ? 5 + a * 20 : 40 + a * 110, m = s->mix; const int slot = key == "ringBell" ? 6 : key == "ringTremor" ? 7 : 8;
        for (int32_t i = 0; i < n; i++) { d.ph[slot] += f / F; if (d.ph[slot] >= 1.f) d.ph[slot] -= 1.f; const float car = std::sin(2 * PI * d.ph[slot]) * 1.5f; for (int c = 0; c < 2; c++) io[2 * i + c] = io[2 * i + c] * (1 - m) + io[2 * i + c] * car * m; }
    }
    if (Spec* s = on("lofitape")) {
        const std::string& p = s->preset; const float a = s->amount / 100.f, wow = p == "Warped cassette" ? .004f : p == "Worn VHS" ? .0028f : .0016f, hissMul = p == "Worn VHS" ? 1.f : p == "Warped cassette" ? .8f : .5f, m = s->mix;
        if (d.ctr == 0) { d.tapeHp.set(T::HP, F, 70, .7f); d.tapeLp.set(T::LP, F, clampf(10500 - a * 5500, 3500, 11000), .7f); d.hissHp.set(T::HP, F, 4500, .7f); d.hissLp.set(T::LP, F, 12000, .7f); }
        const float wowHz = .55f + a * .5f, flHz = 6.8f + a * 2, wowD = wow * (.3f + a * .7f), flD = .00025f * (.3f + a * .9f), hg = (.0035f + a * .012f) * hissMul;
        for (int32_t i = 0; i < n; i++) {
            d.ph[9] += 2 * PI * wowHz / F; d.ph[10] += 2 * PI * flHz / F; if (d.ph[9] > 2 * PI) d.ph[9] -= 2 * PI; if (d.ph[10] > 2 * PI) d.ph[10] -= 2 * PI;
            const float dl = (.012f + wowD * std::sin(d.ph[9]) + flD * std::sin(d.ph[10])) * F, hiss = d.hissLp.run(d.hissHp.run(d.noise(), 0), 0) * hg;
            for (int c = 0; c < 2; c++) { Delay& dd = c ? d.tapeB : d.tapeA; dd.push(io[2 * i + c]); const float w = d.tapeLp.run(d.tapeHp.run(dd.tap(dl), c), c) + hiss; io[2 * i + c] = io[2 * i + c] * (1 - m) + w * m; }
        }
    }
    if (Spec* s = on("vinyl")) {
        const std::string& p = s->preset; const float a = s->amount / 100.f, gain = (.03f + a * .22f) * (p == "Heavy crackle" ? 1.6f : p == "Old 78" ? 1.3f : 1.f);
        if (d.ctr == 0) { if (p == "Old 78") { d.vinHp.set(T::HP, F, 500, .7f); d.vinLp.set(T::LP, F, 4200, .7f); } else { d.vinHp.set(T::HP, F, 1200, .7f); d.vinLp.set(T::LP, F, 9000, .7f); } }
        const float popProb = 38.f * (p == "Heavy crackle" ? 1.15f : 1.f) / F;
        for (int32_t i = 0; i < n; i++) {
            d.vinNoiseLp += (d.noise() - d.vinNoiseLp) * .25f; float bed = d.vinNoiseLp * .05f;
            if (d.popLeft <= 0 && (d.noise() * .5f + .5f) < popProb) { const float r = d.noise() * .5f + .5f; d.popAmp = r * r * ((d.noise() > .86f) ? 1.f : .45f); d.popSgn = d.noise() > 0 ? 1.f : -1.f; d.popLeft = 20 + (int)((d.noise() * .5f + .5f) * 120); d.popTail = (float)d.popLeft; }
            if (d.popLeft > 0) { const int k = (int)(d.popTail - d.popLeft); bed += d.popSgn * d.popAmp * std::exp(-k / (d.popTail * .3f)) * (k & 1 ? -1.f : 1.f) * .6f; d.popLeft--; }
            const float w = d.vinLp.run(d.vinHp.run(bed, 0), 0) * gain; io[2 * i] += w; io[2 * i + 1] += w;
        }
    }
    for (int sk = 0; sk < 3; sk++) {
        const char* key = sk == 0 ? "sweepLow" : sk == 1 ? "sweepBand" : "sweepTide";
        if (Spec* s = on(key)) {
            const bool bp = sk == 1, slow = sk == 2; const float a = s->amount / 100.f, lfoHz = slow ? .12f : bp ? .5f : .3f, depthC = 700 + a * 1100, base = bp ? 1400.f : 2200.f, q = bp ? 3.2f : 2.2f, trim = bp ? 1.8f : .85f, m = s->mix;
            for (int32_t i = 0; i < n; i++) {
                d.ph[11 + sk] += 2 * PI * lfoHz / F; if (d.ph[11 + sk] > 2 * PI) d.ph[11 + sk] -= 2 * PI;
                if (((d.sampleClock + i) & 15) == 0) d.swF[sk].set(bp ? T::BP : T::LP, F, base * std::pow(2.f, depthC * std::sin(d.ph[11 + sk]) / 1200.f), q);
                for (int c = 0; c < 2; c++) io[2 * i + c] = io[2 * i + c] * (1 - m) + d.swF[sk].run(io[2 * i + c], c) * trim * m;
            }
        }
    }
    if (Spec* s = on("voiceHigh")) {
        const float a = s->amount / 100.f; if (d.ctr == 0) { d.vhHp.set(T::HP, F, 180, .7f); d.vhShelf.set(T::HighShelf, F, 6000, .7f, 2 + a * 6); }
        for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) io[2 * i + c] = d.vhShelf.run(d.vhHp.run(io[2 * i + c], c), c) * s->mix + io[2 * i + c] * (1 - s->mix);
    }
    if (Spec* s = on("voiceBaby")) {
        const float a = s->amount / 100.f; if (d.ctr == 0) { d.vbHp.set(T::HP, F, 220, .7f); d.vbPk.set(T::Peak, F, 3400, .9f, 4 + a * 6); d.vbHs.set(T::HighShelf, F, 8000, .7f, 3 + a * 3); }
        for (int32_t i = 0; i < n; i++) for (int c = 0; c < 2; c++) io[2 * i + c] = d.vbHs.run(d.vbPk.run(d.vbHp.run(io[2 * i + c], c), c), c) * s->mix + io[2 * i + c] * (1 - s->mix);
    }
    if (Spec* s = on("voiceBehind")) {
        const float a = s->amount / 100.f, dg = .7f - a * .4f, rg = (.7f + a * 1.0f) * REV_K * .5f, m = s->mix;
        for (int32_t i = 0; i < n; i++) {
            const float mono = .5f * (io[2 * i] + io[2 * i + 1]); float oL, oR; d.rvDist.run(mono, oL, oR);
            for (int c = 0; c < 2; c++) { const float dir = d.vdHs.run(d.vdPk.run(d.vdLp.run(io[2 * i + c], c), c), c); const float w = dir * dg + (c ? oR : oL) * rg * .3f; io[2 * i + c] = io[2 * i + c] * (1 - m) + w * m; }
        }
    }
    if (Spec* s = on("limiter")) {
        const float drive = dbToLin(std::min(2.5f, std::max(0.f, (s->preset == "Loudness catch" ? 1.5f : 0.f) + s->amount * .01f)));
        for (int32_t i = 0; i < n; i++) {
            float l = io[2 * i] * drive, r = io[2 * i + 1] * drive;
            const float g = d.lim.gain(l, r); io[2 * i] = clampf(l * g, -1.f, 1.f); io[2 * i + 1] = clampf(r * g, -1.f, 1.f);
        }
    }
    d.sampleClock += n;
}

}  // namespace onion
