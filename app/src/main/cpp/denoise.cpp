// Native spectral denoise + automatic repair stages (web Auto Clean parity work).
// Offline, float in/out. Denoise runs all channels in lockstep with one shared gain (stereo image stays put); no allocation inside the per-sample loops.
#include "vocal.h"
#include <algorithm>
#include <atomic>
#include <cmath>
#include <complex>
#include <cstdint>

namespace onion {

// ---- cancellation and progress for the long offline stages (see vocal.h) ----
namespace {
std::atomic<bool> g_cancel{false};
std::atomic<float> g_progress{-1.f}, g_pBase{0.f}, g_pSpan{1.f};
}
void vocalCancel(bool on) { g_cancel.store(on, std::memory_order_relaxed); }
bool vocalCancelled() { return g_cancel.load(std::memory_order_relaxed); }
void vocalCheckCancel() { if (vocalCancelled()) throw VocalCancelled(); }
void vocalProgressReset() { g_progress.store(-1.f, std::memory_order_relaxed); g_pBase.store(0.f); g_pSpan.store(1.f); }
float vocalProgress() { return g_progress.load(std::memory_order_relaxed); }
void vocalReportProgress(float frac) { g_progress.store(g_pBase.load() + g_pSpan.load() * std::min(1.f, std::max(0.f, frac)), std::memory_order_relaxed); }
VocalProgressWindow::VocalProgressWindow(float a, float b) : ob(g_pBase.load()), os(g_pSpan.load()) { g_pBase.store(ob + os * a); g_pSpan.store(os * (b - a)); }
VocalProgressWindow::~VocalProgressWindow() { g_pBase.store(ob); g_pSpan.store(os); }

namespace {
constexpr double PI = 3.14159265358979323846;
inline float clamp01(float v) { return v < 0 ? 0 : v > 1 ? 1 : v; }
inline float dbToLin(float db) { return std::pow(10.f, db / 20.f); }

// ---- radix-2 FFT (in place, forward / inverse unscaled) ----
struct Fft {
    int n; std::vector<std::complex<float>> tw; std::vector<int> rev;
    explicit Fft(int n_) : n(n_), tw(n_ / 2), rev(n_) {
        for (int i = 0; i < n / 2; i++) tw[i] = std::polar(1.f, (float)(-2 * PI * i / n));
        int bits = 0; while ((1 << bits) < n) bits++;
        for (int i = 0; i < n; i++) { int r = 0; for (int b = 0; b < bits; b++) if (i & (1 << b)) r |= 1 << (bits - 1 - b); rev[i] = r; }
    }
    void run(std::complex<float>* a, bool inverse) const {
        for (int i = 0; i < n; i++) if (i < rev[i]) std::swap(a[i], a[rev[i]]);
        for (int len = 2; len <= n; len <<= 1) {
            const int half = len / 2, step = n / len;
            for (int i = 0; i < n; i += len) for (int k = 0; k < half; k++) {
                std::complex<float> w = tw[k * step]; if (inverse) w = std::conj(w);
                const std::complex<float> u = a[i + k], v = a[i + k + half] * w;
                a[i + k] = u + v; a[i + k + half] = u - v;
            }
        }
    }
};

// ---- RBJ biquad ----
struct BQ {
    double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1 = 0, z2 = 0;
    void set(int kind, int sr, double f, double gainDb, double q) {   // 0 hp, 1 peak, 2 lowshelf, 3 highshelf
        f = std::min(f, sr * 0.45); const double A = std::pow(10.0, gainDb / 40), w = 2 * PI * f / sr, cs = std::cos(w), sn = std::sin(w), al = sn / (2 * q);
        double B0, B1, B2, A0, A1, A2;
        if (kind == 0) { B0 = (1 + cs) / 2; B1 = -(1 + cs); B2 = (1 + cs) / 2; A0 = 1 + al; A1 = -2 * cs; A2 = 1 - al; }
        else if (kind == 1) { B0 = 1 + al * A; B1 = -2 * cs; B2 = 1 - al * A; A0 = 1 + al / A; A1 = -2 * cs; A2 = 1 - al / A; }
        else { const double s2 = 2 * std::sqrt(A) * al;
            if (kind == 2) { B0 = A * ((A + 1) - (A - 1) * cs + s2); B1 = 2 * A * ((A - 1) - (A + 1) * cs); B2 = A * ((A + 1) - (A - 1) * cs - s2); A0 = (A + 1) + (A - 1) * cs + s2; A1 = -2 * ((A - 1) + (A + 1) * cs); A2 = (A + 1) + (A - 1) * cs - s2; }
            else { B0 = A * ((A + 1) + (A - 1) * cs + s2); B1 = -2 * A * ((A - 1) + (A + 1) * cs); B2 = A * ((A + 1) + (A - 1) * cs - s2); A0 = (A + 1) - (A - 1) * cs + s2; A1 = 2 * ((A - 1) - (A + 1) * cs); A2 = (A + 1) - (A - 1) * cs - s2; } }
        b0 = B0 / A0; b1 = B1 / A0; b2 = B2 / A0; a1 = A1 / A0; a2 = A2 / A0; z1 = z2 = 0;
    }
    float tick(float x) { const double y = b0 * x + z1; z1 = b1 * x - a1 * y + z2; z2 = b2 * x - a2 * y; return (float)y; }
};

void finite(std::vector<float>& x) { for (auto& v : x) if (!std::isfinite(v)) v = 0.f; }

// ---- spectral denoise: all channels in lockstep, ONE Wiener gain per bin shared by every channel ----
// Linking the gain keeps the stereo image fixed: independent per-channel gains react to each side's own noise and make
// the image bubble. The gain is computed from the channel-mean power against the channel-mean noise PSD.
//
// Noise profile, two modes:
//  * gap mode (the take has real silence between phrases): mean power of the quietest frames, as before, but only frames
//    close to the floor are used, so a few quiet speech frames cannot leak into the profile.
//  * continuous mode (no real gap, e.g. a rap verse or a sung line with no pauses): the quietest 15% of frames are quiet
//    SPEECH, and using them as "noise" hollows the voice out. Instead the profile is a minimum-statistics floor (per-bin
//    minimum of smoothed power over ~3 s windows, bias-corrected), the adaptive gap tracking is switched off and the
//    effective strength and floor depth are capped, so an uncertain profile can only ever do a gentle clean-up.
constexpr float kContinuousMaxStrength = 0.4f;   // strength cap when no real noise-only gap was found
constexpr float kMinStatsBias = 2.2f;            // min of a smoothed periodogram under-reads the mean noise power by about this factor

Chan denoiseLinked(const Chan& in, int sr, float strength) {
    const int C = (int)in.size();
    if (C == 0) return in;
    size_t n = in[0].size(); for (const auto& c : in) n = std::min(n, c.size());
    int N = 512; while (N < sr * 0.032 && N < 8192) N <<= 1;
    const int hop = N / 4, bins = N / 2 + 1;
    if (n < (size_t)N * 2) return in;
    Fft fft(N);
    std::vector<float> win(N); for (int i = 0; i < N; i++) win[i] = std::sqrt(0.5f - 0.5f * std::cos(2 * PI * i / N));
    const size_t pad = (size_t)N, total = n + 2 * pad;
    const size_t frames = (total - N) / hop + 1;
    std::vector<std::vector<std::complex<float>>> buf(C, std::vector<std::complex<float>>(N));
    // Frames are read straight from the input with implicit zero padding (N samples each side): no padded copy of every channel.
    auto analyse = [&](size_t f) {
        const size_t start = f * hop;
        const bool inside = start >= pad && start + N <= pad + n;
        for (int c = 0; c < C; c++) {
            const float* src = in[c].data();
            for (int i = 0; i < N; i++) {
                const size_t pos = start + i;
                const float v = inside ? src[pos - pad] : (pos >= pad && pos < pad + n ? src[pos - pad] : 0.f);
                buf[c][i] = {v * win[i], 0.f};
            }
            fft.run(buf[c].data(), false);
        }
    };
    std::vector<float> pw(bins);
    auto meanPower = [&](int k) { float s = 0; for (int c = 0; c < C; c++) s += std::norm(buf[c][k]); return s / (float)C; };
    auto fillPower = [&]() { for (int k = 0; k < bins; k++) pw[k] = meanPower(k); };

    // pass 1: frame energy over the voice band (80 Hz - 8 kHz), channel mean. The continuous-mode noise floor tracker rides along on
    // the same FFT (it needs the identical power spectra), so a take without gaps is analysed twice in full rather than three times.
    const int k0 = std::max(1, (int)(80.0 * N / sr)), k1 = std::min(bins - 1, (int)(8000.0 * N / sr));
    const size_t sub = std::max<size_t>(8, (size_t)(0.8 * sr / hop));   // sub-window ~0.8 s; the floor is the min of the last 4 of them (~3 s)
    const size_t warm = std::min(frames, sub * 4);                       // pre-roll over the first ~3 s so the opening frames aren't judged by a tracker that has only seen speech
    std::vector<double> trackAcc(bins, 0.0);
    std::vector<float> ps(bins, 0.f), actMin(bins, 0.f); std::vector<std::vector<float>> hist(4, std::vector<float>(bins, 0.f)); size_t histN = 0, inSub = 0; bool init = false;
    auto track = [&](const float* p, bool collect) {
        for (int k = 0; k < bins; k++) {
            const float v = p[k];
            ps[k] = init ? 0.8f * ps[k] + 0.2f * v : v;
            actMin[k] = (init && inSub > 0) ? std::min(actMin[k], ps[k]) : ps[k];
        }
        init = true;
        if (++inSub >= sub) { hist[histN++ % 4] = actMin; inSub = 0; }
        if (collect) for (int k = 0; k < bins; k++) { float m = actMin[k]; for (size_t h = 0; h < std::min<size_t>(histN, 4); h++) m = std::min(m, hist[h][k]); trackAcc[k] += (double)m * kMinStatsBias; }
    };
    std::vector<float> warmPw; warmPw.reserve(warm * bins);              // the pre-roll frames are replayed once, with collection on, as the original two-loop version did
    std::vector<float> fe(frames);
    for (size_t f = 0; f < frames; f++) {
        if ((f & 15) == 0) { vocalCheckCancel(); vocalReportProgress(0.45f * (float)f / (float)frames); }
        analyse(f); fillPower();
        double e = 0; for (int k = k0; k <= k1; k++) e += pw[k]; fe[f] = (float)e;
        if (f < warm) {
            warmPw.insert(warmPw.end(), pw.begin(), pw.end());
            track(pw.data(), false);
            if (f + 1 == warm) for (size_t r = 0; r < warm; r++) track(&warmPw[r * bins], true);
        } else track(pw.data(), true);
    }
    warmPw = std::vector<float>();
    std::vector<float> sorted = fe; std::sort(sorted.begin(), sorted.end());
    if (sorted.back() < 1e-9f) return in;   // digital silence: nothing to clean
    const float lo = std::max(sorted[(size_t)(sorted.size() * 0.02)], 1e-12f), p15 = sorted[(size_t)(sorted.size() * 0.15)], p85 = sorted[(size_t)(sorted.size() * 0.85)];
    const float cut = std::max(std::min(p15, lo * 4.f), lo * 1.0001f);   // frames within ~6 dB of the floor
    int used = 0, run = 0, longest = 0;
    for (size_t f = 0; f < frames; f++) { if (fe[f] <= cut) { used++; longest = std::max(longest, ++run); } else run = 0; }
    // A real gap: enough floor-level frames, at least ~65 ms of them in a row, and a clear (>~10 dB) step up to the speech level.
    const bool hasGaps = used >= 12 && longest >= 6 && p85 >= lo * 12.f;

    // pass 2: noise PSD
    std::vector<double> acc(bins, 0.0); double accN = 0;
    if (hasGaps) {
        size_t done = 0;
        for (size_t f = 0; f < frames; f++) if (fe[f] <= cut) {
            if ((++done & 15) == 0) vocalCheckCancel();
            analyse(f); for (int k = 0; k < bins; k++) acc[k] += meanPower(k); accN += 1;
        }
    } else {
        acc = trackAcc;
        accN = (double)frames;
    }
    vocalReportProgress(0.5f);
    if (accN <= 0) return in;
    std::vector<float> est(bins); for (int k = 0; k < bins; k++) est[k] = (float)(acc[k] / accN);
    if (!hasGaps) {
        // A steady voiced harmonic never leaves its bin, so a per-bin time minimum reads it as noise. Noise is smooth across
        // frequency and harmonics are peaky: take the lower envelope over ~±300 Hz so only the valleys between harmonics count.
        const int W = std::max(3, (int)std::ceil(300.0 * N / sr)); std::vector<float> low(bins);
        for (int k = 0; k < bins; k++) { float m = est[k]; for (int j = std::max(0, k - W); j <= std::min(bins - 1, k + W); j++) m = std::min(m, est[j]); low[k] = m; }
        est = low;
    }
    std::vector<float> noise(bins);
    for (int k = 0; k < bins; k++) { double s = 0; int c = 0; for (int j = std::max(0, k - 2); j <= std::min(bins - 1, k + 2); j++) { s += est[j]; c++; } noise[k] = (float)(s / c) + 1e-12f; }
    const float quietE = (float)([&] { double s = 0; for (int k = k0; k <= k1; k++) s += noise[k]; return s; }());

    // pass 3: decision-directed Wiener gain (shared), oversubtraction + floor scaled by strength, adaptive noise tracking in speech gaps (gap mode only)
    strength = clamp01(strength); if (!hasGaps) strength = std::min(strength, kContinuousMaxStrength);
    const float floorG = dbToLin(-(9.f + 21.f * strength)), expo = 1.f + 1.4f * strength, ddA = 0.93f;
    std::vector<float> prevClean(bins, 0.f), prevGain(bins, 1.f), gain(bins), nz = noise;
    std::vector<std::vector<float>> out(C, std::vector<float>(total, 0.f));
    for (size_t f = 0; f < frames; f++) {
        if ((f & 15) == 0) { vocalCheckCancel(); vocalReportProgress(0.5f + 0.5f * (float)f / (float)frames); }
        analyse(f); fillPower();
        double e = 0; for (int k = k0; k <= k1; k++) e += pw[k];
        const bool gap = hasGaps && e < quietE * 2.5;
        for (int k = 0; k < bins; k++) {
            const float pwk = pw[k];
            if (gap) nz[k] = 0.97f * nz[k] + 0.03f * std::max(pwk, noise[k] * 0.25f);
            const float nk = std::max(nz[k], 1e-12f), post = pwk / nk;
            const float xi = ddA * (prevClean[k] / nk) + (1 - ddA) * std::max(post - 1.f, 0.f);
            gain[k] = std::max(floorG, std::pow(xi / (1.f + xi), expo));
        }
        for (int k = 0; k < bins; k++) {   // frequency smoothing (limits musical noise), then temporal smoothing
            const float s = 0.25f * gain[std::max(0, k - 1)] + 0.5f * gain[k] + 0.25f * gain[std::min(bins - 1, k + 1)];
            const float g = s > prevGain[k] ? prevGain[k] + (s - prevGain[k]) * 0.7f : prevGain[k] + (s - prevGain[k]) * 0.45f;
            prevGain[k] = g;
        }
        for (int k = 0; k < bins; k++) prevClean[k] = pw[k] * prevGain[k] * prevGain[k];
        for (int c = 0; c < C; c++) {
            auto& b = buf[c];
            for (int k = 0; k < bins; k++) b[k] *= prevGain[k];
            for (int k = 1; k < N / 2; k++) b[N - k] = std::conj(b[k]);
            b[0] = {b[0].real(), 0.f}; b[N / 2] = {b[N / 2].real(), 0.f};
            fft.run(b.data(), true);
            float* o = &out[c][f * hop]; for (int i = 0; i < N; i++) o[i] += b[i].real() / N * win[i];
        }
    }
    // analysis and synthesis both use sqrt(Hann), so overlap-added power is Hann; at 75% overlap that sums to 2.
    Chan y(C, std::vector<float>(n));
    for (int c = 0; c < C; c++) for (size_t i = 0; i < n; i++) y[c][i] = out[c][pad + i] * 0.5f;
    return y;
}

std::vector<float> mono(const Chan& c) { std::vector<float> m(c[0].size(), 0.f); for (auto& ch : c) for (size_t i = 0; i < m.size(); i++) m[i] += std::fabs(ch[i]) / (float)c.size(); return m; }

// ---- de-clip one channel: cubic Hermite across runs stuck at the peak ----
void declipOne(std::vector<float>& x, int sr) {
    const size_t maxRun = std::max<size_t>(8, (size_t)(sr / 1600));   // ~0.6 ms: longer flat tops are too uncertain to rebuild, so they are left alone
    const size_t n = x.size(); float pk = 0; for (float v : x) pk = std::max(pk, std::fabs(v));
    if (pk < 0.05f || n < 8) return;
    const float thr = pk * 0.995f;
    // Real clipping leaves many flat tops stuck at exactly the same level; a natural peak rarely does. Require several before touching anything.
    { int flat = 0; for (size_t k = 1; k + 1 < n && flat < 6; k++) if (std::fabs(x[k]) >= thr && std::fabs(x[k + 1]) >= thr && (x[k] < 0) == (x[k + 1] < 0) && std::fabs(x[k - 1]) < thr) flat++;
      if (flat < 6) return; }
    size_t i = 2;
    while (i + 3 < n) {
        if (std::fabs(x[i]) >= thr) {
            const float sgn = x[i] < 0 ? -1.f : 1.f; size_t j = i;
            while (j + 1 < n && std::fabs(x[j + 1]) >= thr && (x[j + 1] < 0) == (x[i] < 0)) j++;
            if (j - i + 1 >= 2 && j - i + 1 <= maxRun && j + 3 < n) {
                const float y0 = x[i - 1], y1 = x[j + 1], L = (float)(j - i + 2);
                const float m0 = (x[i - 1] - x[i - 2]) * L, m1 = (x[j + 2] - x[j + 1]) * L;
                const float cap = thr + 0.3f * std::max(std::fabs(m0), std::fabs(m1));   // overshoot stays proportional to the slope at the run edges
                for (size_t k = i; k <= j; k++) {
                    const float t = (float)(k - (i - 1)) / L, t2 = t * t, t3 = t2 * t;
                    const float v = (2 * t3 - 3 * t2 + 1) * y0 + (t3 - 2 * t2 + t) * m0 + (-2 * t3 + 3 * t2) * y1 + (t3 - t2) * m1;
                    x[k] = sgn > 0 ? std::min(std::max(v, thr), cap) : std::max(std::min(v, -thr), -cap);   // never below the clip level, never beyond the cap
                }
            }
            i = j + 1;
        } else i++;
    }
}

// ---- plosive + breath repair on a mono-analysed gain, applied to every channel ----
void repairInPlace(Chan& ch, int sr, float amount) {
    const size_t n = ch[0].size(); amount = clamp01(amount);
    // plosive: damp the <160 Hz component while it bursts far above its slow average
    const double lpA = std::exp(-2 * PI * 160 / sr), fastA = 1 - std::exp(-1.0 / (sr * 0.004)), slowA = 1 - std::exp(-1.0 / (sr * 0.35)), atk = 1 - std::exp(-1.0 / (sr * 0.002)), rel = 1 - std::exp(-1.0 / (sr * 0.03));
    for (auto& c : ch) {
        double l1 = 0, l2 = 0, fast = 0, slow = 1e-4, g = 1;
        for (size_t i = 0; i < n; i++) {
            l1 = lpA * l1 + (1 - lpA) * c[i]; l2 = lpA * l2 + (1 - lpA) * l1;
            const double a = std::fabs(l2); fast += (a - fast) * fastA; slow += (a - slow) * slowA;
            const double ratio = fast / (slow * 3.0 + 0.002), tg = ratio > 1 ? std::max(0.12, 1.0 - (1.0 - 1.0 / ratio) * amount) : 1.0;
            g += (tg - g) * (tg < g ? atk : rel);
            c[i] = (float)(c[i] - l2 * (1.0 - g));
        }
    }
    // breath: long, quiet, noisy stretches are lowered by up to ~9 dB. Soft unvoiced consonants (s, f, t, th) look the same
    // frame by frame (quiet, noisy, HF-heavy), so a frame is only breath if the STRETCH it belongs to is breath-shaped:
    //  * very bright frames (HF share >= kFricativeHf) are fricatives, never touched;
    //  * a run must last >= kMinBreathFrames (~100 ms): consonants are shorter, breaths are not;
    //  * a run's ends that sit within ~80 ms of speech (or a fricative) are trimmed by 3 frames (~60 ms): a consonant fused to a vowel is not breath;
    //  * depth ramps in with run length, so a borderline 100 ms run gets a light touch and a 250 ms+ breath the full amount.
    const size_t win = std::max<size_t>(64, (size_t)(sr * 0.02)); const size_t frames = n / win; if (frames < 8) return;
    std::vector<float> rms(frames), hf(frames); const double hpA = std::exp(-2 * PI * 4000 / sr);
    std::vector<double> px(ch.size(), 0.0), py(ch.size(), 0.0);
    for (size_t f = 0; f < frames; f++) {
        double e = 0, h = 0;
        for (size_t c = 0; c < ch.size(); c++) for (size_t i = f * win; i < (f + 1) * win; i++) { const double x = ch[c][i]; py[c] = hpA * (py[c] + x - px[c]); px[c] = x; e += x * x; h += py[c] * py[c]; }
        rms[f] = (float)std::sqrt(e / (win * ch.size())); hf[f] = (float)(h / (e + 1e-12));
    }
    std::vector<float> s = rms; std::sort(s.begin(), s.end());
    const float speech = s[(size_t)(s.size() * 0.8)], floorV = s[(size_t)(s.size() * 0.1)];
    constexpr float kFricativeHf = 0.72f; constexpr size_t kMinBreathFrames = 5, kTrimFrames = 3, kNearFrames = 4;
    auto cand = [&](size_t f) { return rms[f] < speech * 0.3f && rms[f] > floorV * 1.6f && hf[f] > 0.35f && hf[f] < kFricativeHf; };
    auto touchesSpeech = [&](size_t f) { return rms[f] >= speech * 0.3f || (hf[f] >= kFricativeHf && rms[f] > floorV * 1.6f); };
    std::vector<float> tgt(frames, 1.f);
    for (size_t f = 0; f < frames;) {
        if (!cand(f)) { f++; continue; }
        size_t a = f; while (f < frames && cand(f)) f++;
        size_t b = f;
        // "touching" looks ~80 ms out, not just at the next frame: a vowel's decay falls below the speech threshold well before the consonant starts
        bool before = false, after = false;
        for (size_t j = 1; j <= kNearFrames; j++) { if (a >= j && touchesSpeech(a - j)) before = true; if (b + j - 1 < frames && touchesSpeech(b + j - 1)) after = true; }
        if (before) a += kTrimFrames;
        if (after) b = b > kTrimFrames ? b - kTrimFrames : 0;
        if (b <= a || b - a < kMinBreathFrames) continue;
        const float depth = std::min(1.f, (float)(b - a - 3) / 6.f);
        for (size_t k = a; k < b; k++) tgt[k] = dbToLin(-9.f * amount * depth);
    }
    const double up = 1 - std::exp(-1.0 / (sr * 0.04)), dn = 1 - std::exp(-1.0 / (sr * 0.02)); double g = 1;
    for (size_t i = 0; i < n; i++) {
        const double t = tgt[std::min(frames - 1, i / win)]; g += (t - g) * (t < g ? dn : up);
        for (auto& c : ch) c[i] = (float)(c[i] * g);
    }
}

// ---- slow level rider toward a target RMS; gated so silence/noise is never lifted ----
void steadyInPlace(Chan& ch, int sr, float amount, float target) {
    const size_t n = ch[0].size(); amount = clamp01(amount); const size_t win = std::max<size_t>(128, (size_t)(sr * 0.05));
    const auto m = mono(ch); std::vector<float> rms; for (size_t o = 0; o + win <= n; o += win) { double e = 0; for (size_t i = o; i < o + win; i++) e += (double)m[i] * m[i]; rms.push_back((float)std::sqrt(e / win)); }
    if (rms.size() < 8) return;
    std::vector<float> s = rms; std::sort(s.begin(), s.end()); const float gate = std::max(0.004f, s[(size_t)(s.size() * 0.1)] * 3.f);
    std::vector<float> gains(rms.size(), 1.f); double env = 0; bool init = false; double g = 1;
    for (size_t f = 0; f < rms.size(); f++) {
        if (rms[f] > gate) { env = init ? env + (rms[f] - env) * 0.25 : rms[f]; init = true; const double want = std::max(0.5, std::min(2.5, (double)target / std::max(env, 1e-4)));
            g += (std::pow(want, amount) - g) * 0.12; }
        gains[f] = (float)g;
    }
    for (size_t i = 0; i < n; i++) { const double pos = (double)i / win - 0.5, f0 = std::floor(pos); const size_t a = (size_t)std::max(0.0, f0), b = std::min(gains.size() - 1, a + 1); const double t = std::max(0.0, pos - f0);
        const float k = (float)(gains[std::min(a, gains.size() - 1)] * (1 - t) + gains[b] * t); for (auto& c : ch) c[i] *= k; }
}

void softCeiling(Chan& ch, float ceilv) {
    const float knee = ceilv * 0.81f, span = ceilv - knee;
    for (auto& c : ch) for (auto& v : c) { if (!std::isfinite(v)) { v = 0; continue; } const float a = std::fabs(v); if (a > knee) v = (v < 0 ? -1.f : 1.f) * (knee + span * std::tanh((a - knee) / span)); }
}

void removeDc(Chan& ch) { for (auto& c : ch) { double m = 0; for (float v : c) m += v; m /= (double)std::max<size_t>(1, c.size()); for (auto& v : c) v -= (float)m; } }
}  // namespace

Chan spectralDenoise(const Chan& in, int sr, float strength) {
    Chan out = denoiseLinked(in, sr, strength); for (auto& c : out) finite(c); return out;
}
Chan declipVocal(const Chan& in, int sr) { Chan out = in; for (auto& c : out) declipOne(c, sr); return out; }
Chan repairVocal(const Chan& in, int sr, float amount) { Chan out = in; repairInPlace(out, sr, amount); return out; }
/** Repair Take in one float pass: de-clip every channel, then plosive + breath control. No 16-bit requantising between the two. */
Chan repairTakeChain(const Chan& in, int sr, float amount) { Chan out = in; for (auto& c : out) declipOne(c, sr); repairInPlace(out, sr, amount); return out; }
Chan steadyLevel(const Chan& in, int sr, float amount) { Chan out = in; steadyInPlace(out, sr, amount, 0.15f); softCeiling(out, 0.89f); return out; }

/** Phone-microphone correction: rumble/handling cut, proximity-box and harsh-presence dips, air restore for rolled-off MEMS mics. */
Chan phoneVocal(const Chan& in, int sr, float amount) {
    amount = clamp01(amount); Chan out = in; removeDc(out);
    for (auto& c : out) {
        BQ hp, box, harsh, air; hp.set(0, sr, 90, 0, .707); box.set(1, sr, 260, -2.5 * amount, 1.0); harsh.set(1, sr, 3300, -2.2 * amount, 1.3); air.set(3, sr, 10500, 3.0 * amount, .707);
        for (auto& v : c) v = air.tick(harsh.tick(box.tick(hp.tick(v))));
    }
    return out;
}

/** One-pass Auto Clean: declip, spectral denoise, plosive/breath repair, phone-mic fix, level rider, loudness finish. Float between stages (no 16-bit requantising). */
Chan autoCleanChain(const Chan& in, int sr, float denoise, float phone, float loud) {
    Chan ch = in; removeDc(ch);
    const float s = clamp01(denoise / 0.18f);   // the app passes 0.18 x strength
    for (auto& c : ch) declipOne(c, sr);
    vocalCheckCancel();
    { VocalProgressWindow w(0.f, 0.92f); ch = spectralDenoise(ch, sr, denoise); }   // the denoise is nearly all the time
    vocalCheckCancel(); vocalReportProgress(0.92f);
    repairInPlace(ch, sr, 0.35f * s);
    if (phone > 0) ch = phoneVocal(ch, sr, phone);
    steadyInPlace(ch, sr, 0.45f * s, 0.13f + 0.05f * clamp01(loud));
    const auto m = mono(ch); double e = 0; size_t cnt = 0; for (float v : m) if (v > 0.002f) { e += (double)v * v; cnt++; }
    if (cnt) { const double rms = std::sqrt(e / cnt), want = 0.15 + 0.06 * clamp01(loud); const float gain = (float)std::min((double)dbToLin(6.f), want / std::max(rms, 1e-4)); if (gain > 1.f) for (auto& c : ch) for (auto& v : c) v *= gain; }
    softCeiling(ch, 0.89f);
    return ch;
}
}  // namespace onion
