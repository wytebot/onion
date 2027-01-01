#include "vocal.h"
#include "wav.h"
#include "filter.h"
#include <algorithm>
#include <cmath>
#include <cstring>
#include <map>

namespace onion {
namespace {
constexpr double PI = 3.14159265358979323846;
constexpr float VOICED_CONF = .30f;
inline double rnd(double x) { return std::floor(x + 0.5); }
inline float clamp01(float v) { return v < 0 ? 0 : v > 1 ? 1 : v; }
inline float dbToLin(float db) { return std::pow(10.f, db / 20.f); }
float medianOf(std::vector<float> v) { if (v.empty()) return 0; std::sort(v.begin(), v.end()); return v[v.size() / 2]; }

int tonicOf(const std::string& k) {
    static const std::map<std::string, int> m = {{"C", 0}, {"C#", 1}, {"Db", 1}, {"D", 2}, {"D#", 3}, {"Eb", 3}, {"E", 4}, {"F", 5}, {"F#", 6}, {"Gb", 6}, {"G", 7}, {"G#", 8}, {"Ab", 8}, {"A", 9}, {"A#", 10}, {"Bb", 10}, {"B", 11}};
    auto it = m.find(k); return it == m.end() ? 0 : it->second;
}
std::vector<int> stepsOf(const std::string& s) {
    if (s == "Minor") return {0, 2, 3, 5, 7, 8, 10};
    if (s == "Harmonic Minor") return {0, 2, 3, 5, 7, 8, 11};
    if (s == "Pentatonic Major") return {0, 2, 4, 7, 9};
    if (s == "Pentatonic Minor") return {0, 3, 5, 7, 10};
    return {0, 2, 4, 5, 7, 9, 11};
}
float nearestScaleNote(float midi, int tonic, const std::vector<int>& steps) {
    const int base = (int)std::floor(midi / 12);
    float best = midi, dist = 1e30f;
    for (int o = base - 1; o <= base + 1; o++) for (int st : steps) { const float n = (float)(o * 12 + tonic + st), d = std::fabs(n - midi); if (d < dist) { dist = d; best = n; } }
    return best;
}
std::vector<float> toMono(const Chan& c) {
    std::vector<float> m(c[0].size(), 0.f);
    for (auto& ch : c) for (size_t i = 0; i < m.size(); i++) m[i] += ch[i] / (float)c.size();
    return m;
}

// ---- one-pole biquad helpers for polish (RBJ, same as vocalPro.ts) ----
struct BQ { double b0, b1, b2, a1, a2; };
BQ coeffs(int kind /*0 hp,1 peak,2 lowshelf,3 highshelf*/, double sr, double freq, double gainDb, double q) {
    const double A = std::pow(10.0, gainDb / 40), w = 2 * PI * std::min(freq, sr * .45) / sr, c = std::cos(w), sn = std::sin(w), alpha = sn / (2 * q);
    double b0 = 1, b1 = 0, b2 = 0, a0 = 1, a1 = 0, a2 = 0;
    if (kind == 0) { b0 = (1 + c) / 2; b1 = -(1 + c); b2 = b0; a0 = 1 + alpha; a1 = -2 * c; a2 = 1 - alpha; }
    else if (kind == 1) { b0 = 1 + alpha * A; b1 = -2 * c; b2 = 1 - alpha * A; a0 = 1 + alpha / A; a1 = -2 * c; a2 = 1 - alpha / A; }
    else {
        const double beta = 2 * std::sqrt(A) * alpha;
        if (kind == 2) { b0 = A * ((A + 1) - (A - 1) * c + beta); b1 = 2 * A * ((A - 1) - (A + 1) * c); b2 = A * ((A + 1) - (A - 1) * c - beta); a0 = (A + 1) + (A - 1) * c + beta; a1 = -2 * ((A - 1) + (A + 1) * c); a2 = (A + 1) + (A - 1) * c - beta; }
        else { b0 = A * ((A + 1) + (A - 1) * c + beta); b1 = -2 * A * ((A - 1) + (A + 1) * c); b2 = A * ((A + 1) + (A - 1) * c - beta); a0 = (A + 1) - (A - 1) * c + beta; a1 = 2 * ((A - 1) - (A + 1) * c); a2 = (A + 1) - (A - 1) * c - beta; }
    }
    return {b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0};
}
void applyBQ(Chan& ch, int sr, int kind, double freq, double gain, double q) {
    const BQ k = coeffs(kind, sr, freq, gain, q);
    for (auto& s : ch) {
        double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
        for (auto& v : s) { double x = std::isfinite(v) ? v : 0, y = k.b0 * x + k.b1 * x1 + k.b2 * x2 - k.a1 * y1 - k.a2 * y2; if (!std::isfinite(y)) y = 0; x2 = x1; x1 = x; y2 = y1; y1 = y; v = (float)y; }
    }
}

std::vector<float> fundamentalEnvelope(const std::vector<float>& x, int sr, double cutoff = 700) {
    const size_t n = x.size(); std::vector<float> out(n);
    const double alpha = 1 - std::exp(-2 * PI * cutoff / sr); double y = 0;
    for (size_t i = 0; i < n; i++) { y += alpha * (x[i] - y); out[i] = (float)y; }
    y = 0; for (size_t i = n; i-- > 0;) { y += alpha * (out[i] - y); out[i] = (float)y; }
    return out;
}

Chan psolaTune(const Chan& channels, int sr, const std::vector<float>& srcF0, const std::vector<float>& dstF0, const std::vector<float>& conf, int hop, bool voiceMode) {
    const int n = (int)channels[0].size();
    std::vector<int> marks; double cursor = 0;
    const std::vector<float> markSignal = fundamentalEnvelope(channels[0], sr);
    bool markWasUnvoiced = true;
    while (cursor < n) {
        const int fi = std::min((int)srcF0.size() - 1, (int)std::floor(cursor / hop)); const float f = srcF0[(size_t)fi];
        if (f <= 0) { markWasUnvoiced = true; cursor += std::max(1.0, std::floor(sr * .008)); continue; }
        const double period = sr / f; const int search = std::max(2, (int)std::floor(period * .22));
        const int expected = (int)rnd(cursor); int lo = std::max(1, expected - search), hi = std::min(n - 2, expected + search);
        if (markWasUnvoiced) { lo = std::max(1, (int)rnd(cursor)); hi = std::min(n - 2, (int)rnd(cursor + period)); markWasUnvoiced = false; }
        if (hi < lo) break;
        int peak = lo; for (int i = lo; i <= hi; i++) if (markSignal[(size_t)i] > markSignal[(size_t)peak]) peak = i;
        marks.push_back(peak); cursor = peak + period;
    }
    if (marks.size() < 3) return channels;
    Chan out(channels.size(), std::vector<float>((size_t)n, 0.f)); std::vector<float> weights((size_t)n, 0.f);
    double t = marks[0]; size_t markIndex = 0; int guard = 0; bool wasUnvoiced = true;
    struct Run { double a, b; int h; }; std::vector<Run> runs; double runStart = -1, lastT = 0; int lastHalf = 0;
    while (t < n && guard++ < n) {
        const int fi = std::min((int)srcF0.size() - 1, std::max(0, (int)std::floor(t / hop)));
        const float srcHz = srcF0[(size_t)fi], dstHz = dstF0[(size_t)fi], cf = conf[(size_t)fi];
        if (srcHz <= 0 || dstHz <= 0 || cf < VOICED_CONF) {
            if (runStart >= 0) { runs.push_back({runStart, lastT, lastHalf}); runStart = -1; }
            wasUnvoiced = true; t += std::max(1.0, std::floor(sr * .006)); continue;
        }
        while (markIndex + 1 < marks.size() && std::fabs(marks[markIndex + 1] - t) <= std::fabs(marks[markIndex] - t)) markIndex++;
        if (wasUnvoiced) { while (markIndex > 0 && std::fabs(marks[markIndex - 1] - t) < std::fabs(marks[markIndex] - t)) markIndex--; t = marks[markIndex]; wasUnvoiced = false; }
        const int center = marks[markIndex];
        const int period = std::max(24, std::min((int)(sr / 65.0), (int)rnd(sr / srcHz))), half = std::max(16, period);
        if (runStart < 0) runStart = t; lastT = t; lastHalf = half;
        const int tr = (int)rnd(t), outFrom = std::max(0, tr - half), outTo = std::min(n, tr + half);
        for (int oi = outFrom; oi < outTo; oi++) {
            const int rel = oi - tr, si = std::max(0, std::min(n - 1, center + rel));
            const float w = (float)(.5 + .5 * std::cos(PI * rel / half));
            weights[(size_t)oi] += w;
            for (size_t ch = 0; ch < channels.size(); ch++) out[ch][(size_t)oi] += channels[ch][(size_t)si] * w;
        }
        t += sr / dstHz;
    }
    if (runStart >= 0) runs.push_back({runStart, lastT, lastHalf});
    if (voiceMode) {
        std::vector<float> mask((size_t)n, 0.f); const int ramp = std::max(8, (int)rnd(sr * .008));
        for (auto& r : runs) {
            const int a = std::max(0, (int)rnd(r.a) - r.h), b = std::min(n, (int)rnd(r.b) + r.h), rr = std::min(ramp, (b - a) / 2);
            for (int i = a; i < b; i++) { const float up = std::min(1.f, (float)(i - a) / std::max(1, rr)), down = std::min(1.f, (float)(b - 1 - i) / std::max(1, rr)); mask[(size_t)i] = std::max(mask[(size_t)i], std::min(up, down)); }
        }
        Chan res(channels.size(), std::vector<float>((size_t)n));
        for (size_t ch = 0; ch < channels.size(); ch++) for (int i = 0; i < n; i++) {
            const float proc = weights[(size_t)i] > .0001f ? out[ch][(size_t)i] / std::max(1.f, weights[(size_t)i]) : 0.f, m = mask[(size_t)i] * .995f;
            res[ch][(size_t)i] = channels[ch][(size_t)i] * (1 - m) + proc * m;
        }
        for (auto& r : runs) {
            const int a = std::max(0, (int)rnd(r.a) - r.h), b = std::min(n, (int)rnd(r.b) + r.h); if (b - a < 256) continue;
            double es = 0, eo = 0; for (size_t ch = 0; ch < channels.size(); ch++) for (int i = a; i < b; i++) { es += (double)channels[ch][(size_t)i] * channels[ch][(size_t)i]; eo += (double)res[ch][(size_t)i] * res[ch][(size_t)i]; }
            if (eo < 1e-12) continue; const float g = (float)std::max(1.0, std::min(2.8, std::sqrt(es / eo))); if (g <= 1.01f) continue;
            for (size_t ch = 0; ch < channels.size(); ch++) for (int i = a; i < b; i++) res[ch][(size_t)i] *= 1 + (g - 1) * mask[(size_t)i];
        }
        return res;
    }
    Chan res = out;
    for (size_t ch = 0; ch < channels.size(); ch++) for (int i = 0; i < n; i++) {
        if (weights[(size_t)i] > .0001f) { const float p = out[ch][(size_t)i] / weights[(size_t)i], wet = std::min(1.f, weights[(size_t)i]) * .98f; res[ch][(size_t)i] = channels[ch][(size_t)i] * (1 - wet) + p * wet; }
        else res[ch][(size_t)i] = channels[ch][(size_t)i];
    }
    return res;
}

// f0 track + stabilisation shared by autoTune and harmonize
struct Track { std::vector<float> f0, conf, stable; int hop = 0; };
Track analyse(const std::vector<float>& mono, int sr) {
    Track t; const int n = (int)mono.size();
    const int windowSize = std::min(4096, std::max(2048, (int)rnd(sr * .085)));
    t.hop = std::max(256, (int)rnd(sr * .012));
    for (int start = 0; start < n; start += t.hop) {
        const int center = std::max(0, std::min(n - windowSize, start - (windowSize - t.hop) / 2));
        PitchResult r = estimatePitch(mono, sr, center, std::min(windowSize, n - center));
        t.f0.push_back(r.hz); t.conf.push_back(r.confidence);
    }
    const size_t m = t.f0.size(); t.stable.assign(m, 0.f);
    for (size_t i = 0; i < m; i++) {
        if (t.f0[i] <= 0 || t.conf[i] < VOICED_CONF) continue;
        std::vector<float> local; for (size_t u = (i >= 2 ? i - 2 : 0); u < std::min(m, i + 3); u++) if (t.f0[u] > 0) local.push_back(t.f0[u]);
        if (local.size() < 2) { t.stable[i] = t.f0[i]; continue; }
        const float med = medianOf(local);
        t.stable[i] = std::fabs(12 * std::log2(t.f0[i] / med)) > 5 ? med : t.f0[i];
    }
    return t;
}
}  // namespace

std::vector<float> antiAliasDecimate(const std::vector<float>& data, int start, int n, int down) {
    // Windowed-sinc low-pass at 0.9 of the decimated Nyquist, then one output per `down` input samples. A plain
    // average lets a lot of energy above that Nyquist fold back into the pitch search.
    const int half = 8 * down;
    const std::vector<float> h = dsp::sincTable(0.45 / down, half, 1);
    const long size = (long)data.size();
    std::vector<float> x((size_t)n);
    for (int i = 0; i < n; i++) {
        const long centre = (long)start + (long)i * down;
        double acc = 0.0;
        for (int j = 0; j < 2 * half; j++) {
            const long at = centre + (j - half + 1);
            if (at >= 0 && at < size) acc += (double)h[(size_t)j] * data[(size_t)at];
        }
        x[(size_t)i] = (float)acc;
    }
    return x;
}

PitchResult estimatePitch(const std::vector<float>& data, int sr, int start, int size) {
    const int down = 4, frame = std::min(size, (int)data.size() - start), n = frame / down;
    if (n < 256) return {0, 0};
    const int minLag = std::max(2, sr / (1000 * down)), maxLag = std::min(sr / (65 * down), n / 2 - 2);
    std::vector<float> x = antiAliasDecimate(data, start, n, down); double mean = 0;
    for (float v : x) mean += v;
    mean /= n; double energy = 0; for (int i = 0; i < n; i++) { x[(size_t)i] -= (float)mean; energy += (double)x[(size_t)i] * x[(size_t)i]; }
    if (energy / n < 0.000012) return {0, 0};
    std::vector<float> cmnd((size_t)maxLag + 1, 1.f); double running = 0;
    for (int lag = 1; lag <= maxLag; lag++) { double sum = 0; for (int i = 0; i < n - lag; i += 2) { const double d = x[(size_t)i] - x[(size_t)(i + lag)]; sum += d * d; } running += sum; cmnd[(size_t)lag] = running ? (float)(sum * lag / running) : 1.f; }
    int chosen = -1;
    for (int lag = minLag; lag <= maxLag; lag++) if (cmnd[(size_t)lag] < .16f) { while (lag + 1 <= maxLag && cmnd[(size_t)lag + 1] < cmnd[(size_t)lag]) lag++; chosen = lag; break; }
    if (chosen < 0) { float best = .28f; for (int lag = minLag; lag <= maxLag; lag++) if (cmnd[(size_t)lag] < best) { best = cmnd[(size_t)lag]; chosen = lag; } }
    if (chosen < 0) return {0, 0};
    {
        bool halved = false; const double hl = chosen / 2.0; const int lo1 = std::max(minLag, (int)std::floor(.9 * hl)), hi1 = std::min(maxLag, (int)std::ceil(1.1 * hl));
        if (hl >= minLag) { int bestH = -1; for (int lag = lo1; lag <= hi1; lag++) if (bestH < 0 || cmnd[(size_t)lag] < cmnd[(size_t)bestH]) bestH = lag; if (bestH > 0 && cmnd[(size_t)bestH] < cmnd[(size_t)chosen] + .08f && cmnd[(size_t)bestH] < .22f) { chosen = bestH; halved = true; } }
        if (!halved && 1.1 * 2 * chosen <= maxLag) {
            const int lo2 = std::max(minLag, (int)std::floor(.9 * 2 * chosen)), hi2 = (int)std::ceil(1.1 * 2 * chosen); int best2 = -1;
            for (int lag = lo2; lag <= std::min(hi2, maxLag); lag++) if (best2 < 0 || cmnd[(size_t)lag] < cmnd[(size_t)best2]) best2 = lag;
            if (best2 > 0 && cmnd[(size_t)best2] + .1f < cmnd[(size_t)chosen] && cmnd[(size_t)best2] < .22f) chosen = best2;
        }
    }
    const float a = cmnd[(size_t)std::max(minLag, chosen - 1)], b = cmnd[(size_t)chosen], c = cmnd[(size_t)std::min(maxLag, chosen + 1)], den = 2 * (2 * b - a - c);
    const float offset = std::fabs(den) > .000001f ? std::max(-.5f, std::min(.5f, (c - a) / den)) : 0.f;
    const float hz = sr / (down * (chosen + offset)), confidence = std::max(0.f, std::min(1.f, 1 - b));
    return (hz >= 65 && hz <= 1000) ? PitchResult{hz, confidence} : PitchResult{0, 0};
}

Chan autoTune(const Chan& channels, int sr, const std::string& key, const std::string& scale, float strength, float retuneMs) {
    const int tonic = tonicOf(key); const auto steps = stepsOf(scale);
    Track t = analyse(toMono(channels), sr); const size_t m = t.stable.size();
    const float amt = std::pow(std::max(0.f, std::min(100.f, strength)) / 100.f, 1.25f);
    std::vector<float> target(m, 0.f);
    std::vector<float> pitch(m, 0.f);
    for (size_t i = 0; i < m; i++) if (t.stable[i] > 0 && t.conf[i] >= VOICED_CONF) pitch[i] = 69 + 12 * std::log2(t.stable[i] / 440.f);
    // The note comes from the pitch around each frame (about one vibrato cycle each way), so vibrato cannot flip it.
    // Frames more than a semitone away belong to another note and are left out. The correction is per frame.
    const size_t reach = (size_t)std::max(1, (int)rnd(sr * .09 / t.hop));
    for (size_t i = 0; i < m; i++) {
        if (pitch[i] <= 0) continue;
        float sum = 0; int count = 0;
        for (size_t u = i > reach ? i - reach : 0; u < std::min(m, i + reach + 1); u++) if (pitch[u] > 0 && std::fabs(pitch[u] - pitch[i]) < 1.f) { sum += pitch[u]; count++; }
        const float note = nearestScaleNote(sum / (float)count, tonic, steps), delta = (note - pitch[i]) * amt;
        target[i] = t.stable[i] * std::pow(2.f, delta / 12.f);
    }
    float maxCorr = 0; for (size_t i = 0; i < m; i++) if (target[i] > 0 && t.stable[i] > 0) maxCorr = std::max(maxCorr, std::fabs(12 * std::log2(target[i] / t.stable[i])));
    if (maxCorr < .025f) return channels;
    const double alpha = 1 - std::exp(-(double)t.hop / sr / (std::max(2.f, std::min(60.f, retuneMs)) / 1000.0));
    std::vector<float> corr(m, 0.f), fwd(m, 0.f), bwd(m, 0.f); std::vector<char> valid(m, 0);
    for (size_t i = 0; i < m; i++) if (target[i] > 0 && t.stable[i] > 0) { corr[i] = 1200 * std::log2(target[i] / t.stable[i]); valid[i] = 1; }
    { double y = 0; for (size_t i = 0; i < m; i++) { if (!valid[i]) { y = 0; continue; } y = (i > 0 && valid[i - 1]) ? y + (corr[i] - y) * alpha : corr[i]; fwd[i] = (float)y; } }
    { double y = 0; for (size_t i = m; i-- > 0;) { if (!valid[i]) { y = 0; continue; } y = (i < m - 1 && valid[i + 1]) ? y + (corr[i] - y) * alpha : corr[i]; bwd[i] = (float)y; } }
    for (size_t i = 0; i < m; i++) if (valid[i]) target[i] = t.stable[i] * std::pow(2.f, ((fwd[i] + bwd[i]) / 2) / 1200.f);
    return psolaTune(channels, sr, t.stable, target, t.conf, t.hop, false);
}

Chan autoCleanTuned(const Chan& in, int sr, float denoise, float phone, float loud, const std::string& key, const std::string& scale, float tuneStrength, float retuneMs) {
    Chan cleaned; { VocalProgressWindow w(0.f, 0.8f); cleaned = autoCleanChain(in, sr, denoise, phone, loud); }
    vocalCheckCancel(); vocalReportProgress(0.8f);
    return autoTune(cleaned, sr, key, scale, tuneStrength, retuneMs);
}

static std::vector<float> alignToRef(const std::vector<float>& ref, const std::vector<float>& sig, int sr) {
    const int n = (int)std::min(ref.size(), sig.size()), win = std::max(8, (int)rnd(sr * .0005)), frames = n / win, maxLag = 30;
    if (frames < maxLag * 4) return sig;
    auto envOf = [&](const std::vector<float>& a) {
        std::vector<float> raw((size_t)frames), sm((size_t)frames);
        for (int f = 0; f < frames; f++) { float s = 0; for (int k = 0; k < win; k++) s += std::fabs(a[(size_t)(f * win + k)]); raw[(size_t)f] = s / win; }
        const int h = 4; double mean = 0;
        for (int f = 0; f < frames; f++) { float s = 0; int c = 0; for (int u = std::max(0, f - h); u <= std::min(frames - 1, f + h); u++) { s += raw[(size_t)u]; c++; } sm[(size_t)f] = s / c; mean += sm[(size_t)f]; }
        mean /= frames; for (auto& v : sm) v -= (float)mean; return sm; };
    auto a = envOf(ref), b = envOf(sig); std::vector<double> score((size_t)(2 * maxLag + 1)); double best = -1e300, ea = 0, eb = 0; int bi = maxLag;
    for (int f = maxLag; f < frames - maxLag; f++) { ea += (double)a[(size_t)f] * a[(size_t)f]; eb += (double)b[(size_t)f] * b[(size_t)f]; }
    if (ea < 1e-9 || eb < 1e-9) return sig;
    for (int l = -maxLag; l <= maxLag; l++) { double c = 0; for (int f = maxLag; f < frames - maxLag; f++) c += (double)a[(size_t)f] * b[(size_t)(f + l)]; score[(size_t)(l + maxLag)] = c; if (c > best) { best = c; bi = l + maxLag; } }
    if ((best - score[(size_t)maxLag]) / std::sqrt(ea * eb) < .005) return sig;
    double frac = 0; if (bi > 0 && bi < 2 * maxLag) { const double y0 = score[(size_t)bi - 1], y1 = score[(size_t)bi], y2 = score[(size_t)bi + 1], den = y0 - 2 * y1 + y2; if (std::fabs(den) > 1e-12) frac = std::max(-.5, std::min(.5, .5 * (y0 - y2) / den)); }
    const int lag = (int)rnd(((bi - maxLag) + frac) * win);
    if (lag == 0) return sig;
    std::vector<float> out(sig.size(), 0.f);
    if (lag > 0) { for (size_t i = (size_t)lag; i < sig.size(); i++) out[i - (size_t)lag] = sig[i]; } else { for (size_t i = 0; i + (size_t)(-lag) < sig.size(); i++) out[i + (size_t)(-lag)] = sig[i]; }
    return out;
}

static std::vector<float> shiftOne(const std::vector<float>& input, float semitones) {
    const double ratio = std::pow(2.0, semitones / 12.0); const int n = (int)input.size(), windowSize = 1024, hop = 256, search = 72;
    std::vector<float> out((size_t)n, 0.f), weight((size_t)n, 0.f);
    const int lead = windowSize, shortLength = lead + std::max(windowSize, (int)std::ceil(n / ratio)) + windowSize;
    std::vector<float> sh((size_t)shortLength, 0.f);
    for (int i = 0; i < shortLength; i++) { const double pos = (i - lead) * ratio; if (pos < 0 || pos >= n) continue; const int a = (int)std::floor(pos), b = std::min(n - 1, a + 1); const double f = pos - a; sh[(size_t)i] = (float)(input[(size_t)a] * (1 - f) + input[(size_t)b] * f); }
    int previous = -1;
    for (int outPos = 0; outPos < n; outPos += hop) {
        const int expected = (int)rnd((outPos + windowSize / 2.0) / ratio - windowSize / 2.0) + lead; int chosen = std::max(0, std::min(shortLength - windowSize, expected));
        if (previous >= 0) { float best = -1e30f; const int lo = std::max(0, expected - search), hi = std::min(shortLength - windowSize, expected + search);
            for (int c = lo; c <= hi; c += 4) { float corr = 0; for (int j = 0; j < std::min(128, windowSize - hop); j += 4) { if (outPos + j < n) corr += out[(size_t)(outPos + j)] * sh[(size_t)(c + j)]; } if (corr > best) { best = corr; chosen = c; } } }
        const int count = std::min({windowSize, n - outPos, shortLength - chosen});
        for (int j = 0; j < count; j++) { const float w = (float)(.5 - .5 * std::cos(2 * PI * j / (windowSize - 1))); out[(size_t)(outPos + j)] += sh[(size_t)(chosen + j)] * w; weight[(size_t)(outPos + j)] += w; }
        previous = chosen;
    }
    for (int i = 0; i < n; i++) out[(size_t)i] = weight[(size_t)i] > .0001f ? out[(size_t)i] / weight[(size_t)i] : 0.f;
    return out;
}

Chan resampleRate(const Chan& in, double rate) {
    // Plays the audio `rate` times faster (pitch and speed together, like Web Audio playbackRate). Catmull-Rom interpolation.
    Chan out;
    for (auto& c0 : in) {
        // Speeding up drops samples, so low-pass first: content above the new Nyquist would fold back as aliases.
        const std::vector<float> filtered = rate > 1.0 ? dsp::lowpassSame(c0, 0.47 / rate, 16 * (int)std::ceil(rate)) : std::vector<float>();
        const std::vector<float>& c = rate > 1.0 ? filtered : c0;
        const size_t n = c.size(); const size_t m = (size_t)std::max(1.0, std::floor((double)n / rate)); std::vector<float> o(m);
        for (size_t i = 0; i < m; i++) {
            const double pos = (double)i * rate; const long i1 = (long)std::floor(pos); const double f = pos - (double)i1;
            auto at = [&](long k) { return c[(size_t)std::max(0L, std::min((long)n - 1, k))]; };
            const double y0 = at(i1 - 1), y1 = at(i1), y2 = at(i1 + 1), y3 = at(i1 + 2);
            o[i] = (float)(y1 + .5 * f * (y2 - y0 + f * (2 * y0 - 5 * y1 + 4 * y2 - y3 + f * (3 * (y1 - y2) + y3 - y0))));
        }
        out.push_back(std::move(o));
    }
    return out;
}

Chan pitchShiftChan(const Chan& in, int sr, float semitones, bool align) {
    Chan out; for (auto& c : in) out.push_back(shiftOne(c, semitones));
    if (align) for (size_t i = 0; i < out.size(); i++) out[i] = alignToRef(in[i], out[i], sr);
    return out;
}

Chan harmonize(const Chan& channels, int sr, const std::string& key, const std::string& scale, int degrees, int octaves, bool fixed, float fixedSemitones) {
    const int tonic = tonicOf(key); const auto steps = stepsOf(scale); const int len = (int)steps.size();
    Track t = analyse(toMono(channels), sr); const size_t m = t.stable.size();
    size_t voiced = 0; for (float f : t.stable) if (f > 0) voiced++;
    auto fallback = [&]() { Chan v = pitchShiftChan(channels, sr, fixedSemitones, false); for (size_t i = 0; i < v.size(); i++) v[i] = alignToRef(channels[i], v[i], sr); return v; };
    if (voiced < 8) return fallback();
    std::vector<float> filled = t.stable, fconf = t.conf; const int maxGap = std::max(2, (int)rnd(.07 / ((double)t.hop / sr)));
    for (size_t i = 0; i < m;) {
        if (t.stable[i] > 0) { i++; continue; }
        size_t j = i; while (j < m && t.stable[j] <= 0) j++;
        if (i > 0 && j < m && t.stable[i - 1] > 0 && t.stable[j] > 0 && (int)(j - i) <= maxGap && std::fabs(12 * std::log2(t.stable[j] / t.stable[i - 1])) < 2) {
            const double a = std::log2(t.stable[i - 1]), b = std::log2(t.stable[j]);
            for (size_t k = i; k < j; k++) { filled[k] = (float)std::pow(2.0, a + (b - a) * (double)(k - i + 1) / (double)(j - i + 1)); fconf[k] = std::max(fconf[k], .5f); }
        }
        i = j;
    }
    std::vector<float> baseNote(m, 0.f), interval(m, 0.f); std::vector<char> valid(m, 0);
    for (size_t i = 0; i < m; i++) if (filled[i] > 0) { baseNote[i] = nearestScaleNote(69 + 12 * std::log2(filled[i] / 440.f), tonic, steps); valid[i] = 1; }
    auto idxOf = [&](float note, bool& ok) { const int rel = (int)std::lround(note) - tonic, oct = (int)std::floor(rel / 12.0), r12 = ((rel % 12) + 12) % 12; int pos = -1; for (int k = 0; k < len; k++) if (steps[(size_t)k] == r12) pos = k; ok = pos >= 0; return oct * len + pos; };
    auto noteAt = [&](int idx) { const int oct = (int)std::floor((double)idx / len), pos = ((idx % len) + len) % len; return 12 * oct + tonic + steps[(size_t)pos]; };
    for (size_t i = 0; i < m; i++) {
        if (!valid[i]) continue;
        std::vector<float> win; for (size_t u = (i >= 3 ? i - 3 : 0); u <= std::min(m - 1, i + 3); u++) if (valid[u]) win.push_back(baseNote[u]);
        const float base = medianOf(win); bool ok; const int idx = idxOf(base, ok);
        if (!ok && !fixed) { valid[i] = 0; continue; }
        interval[i] = fixed ? fixedSemitones : (float)(noteAt(idx + degrees) - base + 12 * octaves);
    }
    const double alpha = 1 - std::exp(-(double)t.hop / sr / .035); std::vector<float> fwd(m, 0.f), bwd(m, 0.f);
    { double y = 0; for (size_t i = 0; i < m; i++) { if (!valid[i]) { y = 0; continue; } y = (i > 0 && valid[i - 1]) ? y + (interval[i] - y) * alpha : interval[i]; fwd[i] = (float)y; } }
    { double y = 0; for (size_t i = m; i-- > 0;) { if (!valid[i]) { y = 0; continue; } y = (i < m - 1 && valid[i + 1]) ? y + (interval[i] - y) * alpha : interval[i]; bwd[i] = (float)y; } }
    std::vector<float> target(m, 0.f), src(m, 0.f);
    for (size_t i = 0; i < m; i++) if (valid[i]) { target[i] = std::max(55.f, std::min(1400.f, filled[i] * std::pow(2.f, (fwd[i] + bwd[i]) / 2 / 12.f))); src[i] = filled[i]; }
    Chan v = psolaTune(channels, sr, src, target, fconf, t.hop, true);
    for (size_t i = 0; i < v.size(); i++) v[i] = alignToRef(channels[i], v[i], sr);
    return v;
}

// ---- polish (vocalPro.ts) ----
static Chan hysteresisClean(const Chan& ch, int sr, float reduceDb) {
    Chan out = ch; const int n = (int)ch[0].size(); const int win = std::max(64, (int)std::floor(sr * 0.02));
    std::vector<float> mono((size_t)n, 0.f); for (auto& c : ch) for (int i = 0; i < n; i++) mono[(size_t)i] += std::fabs(c[(size_t)i]) / (float)ch.size();
    std::vector<float> rms; for (int o = 0; o + win <= n; o += win) { double e = 0; for (int i = o; i < o + win; i++) e += (double)mono[(size_t)i] * mono[(size_t)i]; rms.push_back((float)std::sqrt(e / win)); }
    if (rms.empty()) return out;
    std::vector<float> sorted = rms; std::sort(sorted.begin(), sorted.end());
    const float floorV = sorted[(size_t)std::floor(sorted.size() * 0.1)], loud = sorted[(size_t)std::floor(sorted.size() * 0.9)];
    const float open = std::max(0.002f, floorV * 3.2f), close = open * 0.6f;
    if (loud < open * 2) return out;
    const double envAtt = 1 - std::exp(-1.0 / (sr * 0.002)), envRel = 1 - std::exp(-1.0 / (sr * 0.03)), gRise = 1 - std::exp(-1.0 / (sr * 0.01)), gFall = 1 - std::exp(-1.0 / (sr * 0.05));
    const float closedGain = dbToLin(-std::fabs(reduceDb)); const int hold = (int)std::floor(sr * 0.12);
    double env = 0, g = 1; bool isOpen = false; int holdLeft = 0;
    for (int i = 0; i < n; i++) {
        const double a = mono[(size_t)i]; env += (a - env) * (a > env ? envAtt : envRel);
        if (env > open) { isOpen = true; holdLeft = hold; } else if (env > close) holdLeft = hold; else if (holdLeft > 0) holdLeft--; else isOpen = false;
        const double tg = isOpen ? 1.0 : closedGain; g += (tg - g) * (tg > g ? gRise : gFall);
        for (size_t c = 0; c < ch.size(); c++) out[c][(size_t)i] = (float)(ch[c][(size_t)i] * g);
    }
    return out;
}

Chan denoiseVocal(const Chan& input, int sr, float strength) {
    const float reduceDb = 8.f + clamp01(strength) * 16.f;
    return hysteresisClean(input, sr, reduceDb);
}

Chan polishVocal(const Chan& input, int sr, float clean, float power, float width) {
    clean = clamp01(clean); power = clamp01(power); width = clamp01(width);
    Chan ch = input; const size_t n = ch[0].size();
    for (auto& c : ch) { double mean = 0; for (float v : c) mean += v; mean /= (double)std::max<size_t>(1, n); for (auto& v : c) v -= (float)mean; }
    if (clean > 0) ch = hysteresisClean(ch, sr, 6 + clean * 14);
    // Tone: no low-end boost (the old +2 dB at 135 Hz made takes boomy), a firmer cut where mud lives, more presence and air for clarity.
    applyBQ(ch, sr, 0, 80, 0, .707); applyBQ(ch, sr, 1, 250, -3.5, 1.0); applyBQ(ch, sr, 1, 950, -1.5, 1.3); applyBQ(ch, sr, 1, 3800, 2.5, .9); applyBQ(ch, sr, 3, 10500, 3.5, .707);
    {   // De-ess: the presence and air boosts also lift "s" sounds. Turn the top band down only while it dominates (at most about 6 dB).
        const float split = (float)(1.0 - std::exp(-2 * PI * 5000 / sr)), att = (float)std::exp(-1.0 / (sr * 0.002)), rel = (float)std::exp(-1.0 / (sr * 0.060));
        std::vector<float> low(ch.size(), 0.f), hi(ch.size(), 0.f); float envHi = 0, envAll = 0;
        for (size_t i = 0; i < n; i++) {
            float h = 0, x = 0;
            for (size_t c = 0; c < ch.size(); c++) { low[c] += split * (ch[c][i] - low[c]); hi[c] = ch[c][i] - low[c]; h = std::max(h, std::fabs(hi[c])); x = std::max(x, std::fabs(ch[c][i])); }
            envHi = h + (envHi - h) * (h > envHi ? att : rel); envAll = x + (envAll - x) * (x > envAll ? att : rel);
            const float share = envHi / (envAll + 1e-9f);
            if (envHi <= 0.01f || share <= 0.45f) continue;
            const float cut = std::min(0.55f, (share - 0.45f) * 1.8f);
            for (size_t c = 0; c < ch.size(); c++) ch[c][i] -= hi[c] * cut;
        }
    }
    auto monoAbs = [&]() { std::vector<float> m(n, 0.f); for (auto& c : ch) for (size_t i = 0; i < n; i++) m[i] += std::fabs(c[i]) / (float)ch.size(); return m; };
    if (power > 0) {   // parallel compression
        const float mx = power * 0.45f, thr = dbToLin(-22), ratio = 4, makeup = dbToLin(4 * power);
        const double att = std::exp(-1.0 / (sr * 0.010)), rel = std::exp(-1.0 / (sr * 0.12));
        auto env = monoAbs(); double g = 1;
        for (size_t i = 0; i < n; i++) {
            const double target = env[i] > thr ? std::pow(env[i] / thr, 1.0 / ratio - 1) : 1.0;
            g = target < g ? target + (g - target) * att : target + (g - target) * rel;
            const float k = (float)((1 - mx) + mx * g * makeup); for (auto& c : ch) c[i] *= k;
        }
    }
    { const float drive = 1.04f + power * 0.16f, norm = std::tanh(drive) / drive; for (auto& c : ch) for (auto& v : c) v = std::isfinite(v) ? std::tanh(v * drive) / norm : 0.f; }
    if (power > 0) {   // liftLevel
        auto mono = monoAbs(); double e = 0; size_t cnt = 0; for (float v : mono) if (v > 0.0005f) { e += (double)v * v; cnt++; }
        const double rms = cnt ? std::sqrt(e / cnt) : 0.0;
        if (rms > 0) { const float gain = (float)std::min((double)dbToLin(3 + power * 4), (0.16 + power * 0.04) / rms); for (auto& c : ch) for (auto& v : c) v *= gain; }
    }
    if (width > 0) {   // widen
        if (ch.size() > 1) { const float sg = 1 + width * 0.55f; for (size_t i = 0; i < n; i++) { const float mid = (ch[0][i] + ch[1][i]) / 2, side = (ch[0][i] - ch[1][i]) / 2 * sg; ch[0][i] = mid + side; ch[1][i] = mid - side; } }
        else {
            const std::vector<float> mid = ch[0]; std::vector<float> L(n), R(n), hp(n);
            const double mix = 0.12 + 0.06 * width, minDelay = sr * 0.008, span = sr * 0.010, hpA = std::exp(-2 * PI * 400 / sr); double low = 0, prev = 0;
            for (size_t i = 0; i < n; i++) { const double x = mid[i]; low = hpA * (low + x - prev); prev = x; hp[i] = (float)low; }
            for (size_t i = 0; i < n; i++) {
                const double delay = minDelay + (0.5 + 0.5 * std::sin(2 * PI * 0.23 * (double)i / sr)) * span, pos = (double)i - delay; double x = 0;
                if (pos >= 0) { const size_t i0 = (size_t)std::floor(pos); const double f = pos - (double)i0; x = hp[i0] * (1 - f) + hp[std::min(n - 1, i0 + 1)] * f; }
                const float side = (float)(x * mix); L[i] = mid[i] + side; R[i] = mid[i] - side;
            }
            ch = {L, R};
        }
    }
    const float ceilv = 0.89f, knee = 0.72f, span = ceilv - knee;   // soft ceiling
    for (auto& c : ch) for (auto& v : c) { if (!std::isfinite(v)) { v = 0; continue; } const float ax = std::fabs(v); v = ax <= knee ? v : (v < 0 ? -1.f : 1.f) * (knee + span * std::tanh((ax - knee) / span)); }
    return ch;
}

bool loadAudio(const std::string& path, Audio& out) {
    WavInfo wi; if (!probeWav(path, wi)) return false;
    Pcm pcm; if (!readWav(path, wi.rate, pcm) || pcm.frames <= 0) return false;
    out.rate = wi.rate; out.ch.assign((size_t)pcm.channels, std::vector<float>((size_t)pcm.frames));
    for (int64_t i = 0; i < pcm.frames; i++) for (int c = 0; c < pcm.channels; c++) out.ch[(size_t)c][(size_t)i] = pcm.samples[(size_t)(i * pcm.channels + c)] / 32768.f;
    return true;
}
bool saveAudio(const std::string& path, const Audio& a) {
    if (a.ch.empty()) return false; const size_t n = a.ch[0].size(), nc = std::min<size_t>(2, a.ch.size());
    std::vector<int16_t> s(n * nc);
    for (size_t i = 0; i < n; i++) for (size_t c = 0; c < nc; c++) { float v = a.ch[c][i]; if (!std::isfinite(v)) v = 0; v = std::max(-1.f, std::min(1.f, v)); s[i * nc + c] = (int16_t)std::lround(v * 32767.f); }
    const std::string tmp = path + ".tmp";
    if (!writePcm16Wav(tmp, a.rate, (int)nc, s.data(), (int64_t)n)) { remove(tmp.c_str()); return false; }
    return rename(tmp.c_str(), path.c_str()) == 0;
}

}  // namespace onion
