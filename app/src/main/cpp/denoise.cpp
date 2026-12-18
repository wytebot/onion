// Native spectral denoise + automatic repair stages (web Auto Clean parity work).
// Offline, per channel, float in/out. No allocation inside the per-sample loops; memory is O(FFT size) except the output copy.
#include "vocal.h"
#include <algorithm>
#include <cmath>
#include <complex>
#include <cstdint>

namespace onion {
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

// ---- spectral denoise of one channel ----
std::vector<float> denoiseOne(const std::vector<float>& x, int sr, float strength) {
    const size_t n = x.size();
    int N = 512; while (N < sr * 0.032 && N < 8192) N <<= 1;
    const int hop = N / 4, bins = N / 2 + 1;
    if (n < (size_t)N * 2) return x;
    Fft fft(N);
    std::vector<float> win(N); for (int i = 0; i < N; i++) win[i] = std::sqrt(0.5f - 0.5f * std::cos(2 * PI * i / N));
    const size_t pad = (size_t)N, total = n + 2 * pad;
    std::vector<float> p(total, 0.f); std::copy(x.begin(), x.end(), p.begin() + pad);
    const size_t frames = (total - N) / hop + 1;
    std::vector<std::complex<float>> buf(N);
    auto analyse = [&](size_t f) { const float* s = &p[f * hop]; for (int i = 0; i < N; i++) buf[i] = {s[i] * win[i], 0.f}; fft.run(buf.data(), false); };

    // pass 1: frame energy over the voice band (80 Hz - 8 kHz)
    const int k0 = std::max(1, (int)(80.0 * N / sr)), k1 = std::min(bins - 1, (int)(8000.0 * N / sr));
    std::vector<float> fe(frames);
    for (size_t f = 0; f < frames; f++) { analyse(f); double e = 0; for (int k = k0; k <= k1; k++) e += std::norm(buf[k]); fe[f] = (float)e; }
    std::vector<float> sorted = fe; std::sort(sorted.begin(), sorted.end());
    const float lo = sorted[(size_t)(sorted.size() * 0.02)], cut = std::max(sorted[(size_t)(sorted.size() * 0.15)], lo * 1.0001f);
    // pass 2: noise PSD = mean power of the quietest frames (at least 8), smoothed across bins
    std::vector<double> acc(bins, 0.0); int used = 0;
    for (size_t f = 0; f < frames; f++) if (fe[f] <= cut) { analyse(f); for (int k = 0; k < bins; k++) acc[k] += std::norm(buf[k]); used++; }
    if (used < 8) { for (size_t f = 0; f < frames && used < 8; f++) if (fe[f] > cut && fe[f] <= sorted[std::min(sorted.size() - 1, (size_t)(sorted.size() * 0.3))]) { analyse(f); for (int k = 0; k < bins; k++) acc[k] += std::norm(buf[k]); used++; } }
    if (used == 0) return x;
    std::vector<float> noise(bins);
    for (int k = 0; k < bins; k++) { double s = 0; int c = 0; for (int j = std::max(0, k - 2); j <= std::min(bins - 1, k + 2); j++) { s += acc[j]; c++; } noise[k] = (float)(s / c / used) + 1e-12f; }
    const float quietE = (float)([&] { double s = 0; for (int k = k0; k <= k1; k++) s += noise[k]; return s; }());

    // pass 3: decision-directed Wiener gain, oversubtraction + floor scaled by strength, adaptive noise tracking in speech gaps
    strength = clamp01(strength);
    const float floorG = dbToLin(-(9.f + 21.f * strength)), expo = 1.f + 1.4f * strength, ddA = 0.93f;
    std::vector<float> prevClean(bins, 0.f), prevGain(bins, 1.f), gain(bins), out(total, 0.f), nz = noise;
    for (size_t f = 0; f < frames; f++) {
        analyse(f);
        double e = 0; for (int k = k0; k <= k1; k++) e += std::norm(buf[k]);
        const bool gap = e < quietE * 2.5;
        for (int k = 0; k < bins; k++) {
            const float pw = std::norm(buf[k]);
            if (gap) nz[k] = 0.97f * nz[k] + 0.03f * std::max(pw, noise[k] * 0.25f);
            const float nk = std::max(nz[k], 1e-12f), post = pw / nk;
            const float xi = ddA * (prevClean[k] / nk) + (1 - ddA) * std::max(post - 1.f, 0.f);
            gain[k] = std::max(floorG, std::pow(xi / (1.f + xi), expo));
        }
        for (int k = 0; k < bins; k++) {   // frequency smoothing (limits musical noise), then temporal smoothing
            const float s = 0.25f * gain[std::max(0, k - 1)] + 0.5f * gain[k] + 0.25f * gain[std::min(bins - 1, k + 1)];
            const float g = s > prevGain[k] ? prevGain[k] + (s - prevGain[k]) * 0.7f : prevGain[k] + (s - prevGain[k]) * 0.45f;
            prevGain[k] = g;
        }
        for (int k = 0; k < bins; k++) { buf[k] *= prevGain[k]; prevClean[k] = std::norm(buf[k]); }
        for (int k = 1; k < N / 2; k++) buf[N - k] = std::conj(buf[k]);
        buf[0] = {buf[0].real(), 0.f}; buf[N / 2] = {buf[N / 2].real(), 0.f};
        fft.run(buf.data(), true);
        float* o = &out[f * hop]; for (int i = 0; i < N; i++) o[i] += buf[i].real() / N * win[i];
    }
    // analysis and synthesis both use sqrt(Hann), so overlap-added power is Hann; at 75% overlap that sums to 2.
    std::vector<float> y(n); for (size_t i = 0; i < n; i++) y[i] = out[pad + i] * 0.5f;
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
    // breath: quiet, noisy (high HF share) 20 ms frames are lowered by up to ~9 dB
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
    std::vector<float> tgt(frames, 1.f);
    for (size_t f = 0; f < frames; f++) if (rms[f] < speech * 0.3f && rms[f] > floorV * 1.6f && hf[f] > 0.35f) tgt[f] = dbToLin(-9.f * amount);
    const double up = 1 - std::exp(-1.0 / (sr * 0.04)), dn = 1 - std::exp(-1.0 / (sr * 0.012)); double g = 1;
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
    Chan out; for (auto& c : in) { auto y = denoiseOne(c, sr, strength); finite(y); out.push_back(std::move(y)); } return out;
}
Chan declipVocal(const Chan& in, int sr) { Chan out = in; for (auto& c : out) declipOne(c, sr); return out; }
Chan repairVocal(const Chan& in, int sr, float amount) { Chan out = in; repairInPlace(out, sr, amount); return out; }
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
    for (auto& c : ch) declipOne(c, sr);
    ch = spectralDenoise(ch, sr, denoise);
    repairInPlace(ch, sr, 0.75f);
    if (phone > 0) ch = phoneVocal(ch, sr, phone);
    steadyInPlace(ch, sr, 0.85f, 0.13f + 0.05f * clamp01(loud));
    const auto m = mono(ch); double e = 0; size_t cnt = 0; for (float v : m) if (v > 0.002f) { e += (double)v * v; cnt++; }
    if (cnt) { const double rms = std::sqrt(e / cnt), want = 0.15 + 0.06 * clamp01(loud); const float gain = (float)std::min((double)dbToLin(6.f), want / std::max(rms, 1e-4)); if (gain > 1.f) for (auto& c : ch) for (auto& v : c) v *= gain; }
    softCeiling(ch, 0.89f);
    return ch;
}
}  // namespace onion
