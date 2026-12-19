// Host checks for item 7: spectral denoise and vocal repair robustness (denoise.cpp), and the float-only chains.
//   g++ -O2 -std=c++17 -I.. denoise_robust_test.cpp ../vocal.cpp ../wav.cpp ../fx.cpp ../denoise.cpp ../mixer.cpp -o t && ./t
//
//  1. A continuous take with no silent gap must not be hollowed out (the quietest 15% of frames are quiet SPEECH there).
//  2. A take WITH real gaps still gets the full clean-up (gap mode is unchanged in effect).
//  3. Digital silence and short input pass through untouched.
//  4. Stereo: one shared gain, so the L/R balance and the pan image hold still.
//  5. Breath reduction leaves soft s / f / t alone and still lowers a real breath.
//  6. Repair Take and Auto Clean + tune run in float: bit-identical to chaining the float stages, no 16-bit step between.
#include "../vocal.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <random>
#include <vector>
using namespace onion;

static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }
static double rmsR(const std::vector<float>& x, size_t a, size_t b) { double e = 0; for (size_t i = a; i < b; i++) e += (double)x[i] * x[i]; return std::sqrt(e / (double)(b - a)); }
static double dB(double r) { return 20 * std::log10(r); }
static double snr(const std::vector<float>& y, const std::vector<float>& ref, size_t a, size_t b) { double e = 0, r = 0; for (size_t i = a; i < b; i++) { const double d = y[i] - ref[i]; e += d * d; r += (double)ref[i] * ref[i]; } return 10 * std::log10(r / e); }

// Harmonic voice with a continuous phase (no chirp): f0 + vibrato, syllable-rate amplitude modulation.
// gated=true puts real silence between phrases (1.1 s of every 2 s), otherwise the envelope never drops below (1 - depth).
static std::vector<float> voice(size_t n, int sr, bool gated, double depth, double vibHz) {
    std::vector<float> v(n); double ph = 0;
    for (size_t i = 0; i < n; i++) {
        const double t = (double)i / sr, seg = std::fmod(t, 2.0), syl = 0.5 + 0.5 * std::sin(2 * M_PI * 3.5 * t);
        const double env = gated ? ((seg > 0.5 && seg < 1.6) ? (0.6 + 0.4 * std::sin(2 * M_PI * 3.5 * t)) : 0.0) : (1 - depth) + depth * syl;
        ph += 2 * M_PI * (170 + vibHz * std::sin(2 * M_PI * 2.3 * t)) / sr;
        double s = 0; for (int h = 1; h <= 14; h++) s += std::sin(h * ph) / h;
        v[i] = (float)(0.2 * env * s);
    }
    return v;
}

int main() {
    const int sr = 48000; const size_t n = (size_t)sr * 8; std::mt19937 g(3); std::normal_distribution<float> nd(0, 1);

    // ---- 1. continuous take ----
    for (double vib : {0.0, 4.0, 25.0}) {
        const auto clean = voice(n, sr, false, 0.65, vib); std::vector<float> x(n); for (size_t i = 0; i < n; i++) x[i] = clean[i] + 0.012f * nd(g);
        const auto y = spectralDenoise({x}, sr, 0.7f)[0];
        const double sIn = snr(x, clean, sr, n - sr), sOut = snr(y, clean, sr, n - sr), lvl = dB(rmsR(y, sr, n - sr) / rmsR(x, sr, n - sr));
        std::printf("1. continuous take, vibrato %4.1f Hz: SNR vs clean in %.1f dB -> out %.1f dB, level %+.2f dB\n", vib, sIn, sOut, lvl);
        require(sOut >= sIn - 3.0, "continuous take: denoise must not make the voice measurably worse than the input");
        require(std::fabs(lvl) <= 1.5, "continuous take: voice level must hold within 1.5 dB (old code hollowed it out by ~8 dB)");
    }
    // ---- 2. gaps still cleaned ----
    {
        const auto clean = voice(n, sr, true, 0.0, 6.0); std::vector<float> x(n); for (size_t i = 0; i < n; i++) x[i] = clean[i] + 0.012f * nd(g);
        const auto y = spectralDenoise({x}, sr, 0.7f)[0];
        const size_t a = (size_t)(sr * 2.8), b = (size_t)(sr * 3.5);   // speech
        const double red = dB(rmsR(x, 0, sr / 3) / rmsR(y, 0, sr / 3)), sIn = snr(x, clean, a, b), sOut = snr(y, clean, a, b);
        std::printf("2. take with gaps: gap noise reduced %.1f dB, speech SNR in %.1f dB -> out %.1f dB\n", red, sIn, sOut);
        require(red >= 15.0, "gap mode: noise between phrases must still drop >= 15 dB");
        require(sOut >= sIn - 3.0, "gap mode: speech must not be damaged");
    }
    // ---- 3. silence / short ----
    {
        Chan z = {std::vector<float>((size_t)sr * 2, 0.f)}; const auto o = spectralDenoise(z, sr, 0.8f)[0];
        bool same = o.size() == z[0].size(); for (float v : o) if (v != 0.f) same = false;
        require(same, "digital silence must come back as digital silence, same length");
        Chan t = {std::vector<float>(100, 0.1f)}; require(spectralDenoise(t, sr, .5f)[0].size() == 100, "short input keeps its length");
        std::printf("3. digital silence and short input pass through\n");
    }
    // ---- 4. stereo link ----
    {
        const auto vg = voice(n, sr, true, 0.0, 6.0); std::vector<float> L(n), R(n);
        for (size_t i = 0; i < n; i++) { L[i] = vg[i] + 0.02f * nd(g); R[i] = 0.5f * vg[i] + 0.02f * nd(g); }   // voice panned: R is exactly half of L (true balance 6.02 dB)
        auto wob = [&](const std::vector<float>& a, const std::vector<float>& b) {
            std::vector<double> d; const size_t w = sr / 50;
            for (int seg = 0; seg < 4; seg++) for (size_t o = (size_t)((seg * 2 + 0.8) * sr); o + w < (size_t)((seg * 2 + 1.5) * sr); o += w) d.push_back(dB(rmsR(a, o, o + w) / rmsR(b, o, o + w)));
            double m = 0; for (double v : d) m += v; m /= (double)d.size(); double s = 0; for (double v : d) s += (v - m) * (v - m); return std::make_pair(m, std::sqrt(s / (double)d.size()));
        };
        auto proj = [&](const std::vector<float>& y) { double num = 0, den = 0; for (size_t i = (size_t)(0.8 * sr); i < (size_t)(1.5 * sr); i++) { num += (double)y[i] * vg[i]; den += (double)vg[i] * vg[i]; } return num / den; };
        const Chan lk = spectralDenoise({L, R}, sr, 0.7f); const std::vector<float> uL = spectralDenoise({L}, sr, 0.7f)[0], uR = spectralDenoise({R}, sr, 0.7f)[0];
        const auto wl = wob(lk[0], lk[1]), wu = wob(uL, uR); const double driftL = std::fabs(proj(lk[0]) - 2 * proj(lk[1])), driftU = std::fabs(proj(uL) - 2 * proj(uR));
        std::printf("4. stereo: balance linked %.2f dB (sd %.2f) vs per-channel %.2f dB (sd %.2f), true 6.02; voice gain mismatch linked %.3f vs per-channel %.3f\n", wl.first, wl.second, wu.first, wu.second, driftL, driftU);
        require(std::fabs(wl.first - 6.02) <= 0.3, "linked: L/R balance must stay within 0.3 dB of the true panning");
        require(wl.second <= 0.3, "linked: L/R balance must not wobble");
        require(driftL <= 0.015 && driftL < driftU, "linked: both channels must get the same voice gain (image does not drift)");
        std::vector<float> same(n); for (size_t i = 0; i < n; i++) same[i] = vg[i] + 0.02f * nd(g);
        const auto id = spectralDenoise({same, same}, sr, 0.7f); bool eq = true; for (size_t i = 0; i < n; i++) if (id[0][i] != id[1][i]) { eq = false; break; }
        require(eq, "identical channels stay bit-identical");
    }
    // ---- 5. breath vs soft consonants ----
    {
        const size_t m = (size_t)sr * 11; std::vector<float> s(m); for (size_t i = 0; i < m; i++) s[i] = 0.002f * nd(g);
        auto vowel = [&](size_t a, size_t len) { for (size_t i = a; i < a + len && i < m; i++) { const double t = (double)i / sr, env = std::sin(M_PI * (double)(i - a) / (double)len); double sum = 0; for (int h = 1; h <= 10; h++) sum += std::sin(2 * M_PI * 180 * h * t) / h; s[i] += (float)(0.25 * env * sum); } };
        auto noise = [&](size_t a, size_t len, double amp, bool bright, bool lowish) {   // bright: HP-filtered hiss (s); lowish: mixed with a low-passed copy (breath, f)
            double hs = 0, hp = 0, lp = 0;
            for (size_t i = a; i < a + len; i++) { const double xx = amp * nd(g); double y = xx;
                if (bright) { hs = 0.7 * (hs + xx - hp); hp = xx; y = hs * 1.4; } else if (lowish) { lp += 0.5 * (xx - lp); y = xx * 0.5 + lp * 0.7; }
                s[i] += (float)(y * std::sin(M_PI * (double)(i - a) / (double)len)); } };
        struct Seg { const char* name; size_t a, b; double maxLossDb, minCutDb; } seg[5]; double vowelDb = 0; size_t vi = 0, vl = 0;
        for (int k = 0; k < 5; k++) {
            const size_t base = (size_t)(k * 2.0 * sr) + sr / 2; vowel(base, sr * 3 / 10);
            const size_t sa = base + sr * 3 / 10 + sr / 100, sl = sr * 7 / 100; noise(sa, sl, 0.03, true, false);                                   // soft "s", 70 ms
            const size_t ta = sa + sl + sr / 50, tl = sr * 14 / 1000; for (size_t i = ta; i < ta + tl; i++) s[i] += 0.035f * nd(g);                   // "t" burst, 14 ms
            const size_t v2 = ta + tl + sr / 40; vowel(v2, sr * 3 / 10);
            const size_t fa = v2 + sr * 3 / 10 + sr / 100, fl = sr * 9 / 100; noise(fa, fl, 0.03, false, true);                                      // broadband "f", 90 ms, touching the vowel
            const size_t ba = fa + fl + sr * 25 / 100, bl = sr * 38 / 100; noise(ba, bl, 0.03, false, true);                                         // breath, 380 ms, in the gap
            if (k == 1) { seg[0] = {"soft s", sa, sa + sl, 0.5, 0}; seg[1] = {"t burst", ta, ta + tl, 0.5, 0}; seg[2] = {"soft f", fa, fa + fl, 0.5, 0}; seg[3] = {"breath", ba, ba + bl, 99, 4.0}; vi = base; vl = sr * 3 / 10; }
        }
        const auto o = repairVocal({s}, sr, 0.75f)[0]; vowelDb = dB(rmsR(o, vi, vi + vl) / rmsR(s, vi, vi + vl));
        for (int q = 0; q < 4; q++) {
            const double ch = dB(rmsR(o, seg[q].a, seg[q].b) / rmsR(s, seg[q].a, seg[q].b));
            std::printf("5. repair %-7s %+6.2f dB\n", seg[q].name, ch);
            require(ch >= -seg[q].maxLossDb, "soft unvoiced consonant dulled by breath reduction");
            if (seg[q].minCutDb > 0) require(-ch >= seg[q].minCutDb, "real breath not reduced");
        }
        std::printf("5. repair vowel   %+6.2f dB\n", vowelDb); require(std::fabs(vowelDb) <= 0.5, "voiced speech must be untouched by repair");
    }
    // ---- 6. float chains ----
    {
        const size_t m = (size_t)sr * 3; std::vector<float> v(m); double ph = 0;
        for (size_t i = 0; i < m; i++) { ph += 2 * M_PI * 440.0 * std::pow(2.0, 30.0 / 1200.0) / sr; double sum = 0; for (int h = 1; h <= 8; h++) sum += std::sin(h * ph) / h; v[i] = 0.25f * (float)sum + 0.004f * nd(g); }   // A4 + 30 cents
        std::vector<float> clipped(v); for (auto& x : clipped) x = std::max(-0.3f, std::min(0.3f, x));
        const auto chain = repairTakeChain({clipped}, sr, 0.75f)[0], ref = repairVocal(declipVocal({clipped}, sr), sr, 0.75f)[0];
        double d = 0; for (size_t i = 0; i < m; i++) d = std::max(d, (double)std::fabs(chain[i] - ref[i]));
        std::printf("6. repairTakeChain vs declip->repair in float: max difference %.1e\n", d); require(d == 0.0, "repairTakeChain must equal the float composition exactly");

        const std::vector<float> tuned = autoCleanTuned({v}, sr, .75f, .6f, .5f, "C", "Major", 88.f, 18.f)[0], cleanOnly = autoCleanChain({v}, sr, .75f, .6f, .5f)[0], ref2 = autoTune({cleanOnly}, sr, "C", "Major", 88.f, 18.f)[0];
        double d2 = 0, moved = 0; for (size_t i = 0; i < m; i++) { d2 = std::max(d2, (double)std::fabs(tuned[i] - ref2[i])); moved = std::max(moved, (double)std::fabs(tuned[i] - cleanOnly[i])); }
        std::printf("6. autoCleanTuned vs autoTune(autoCleanChain): max difference %.1e; tuning moved the audio by up to %.3f\n", d2, moved);
        require(d2 == 0.0, "autoCleanTuned must equal the float composition exactly");
        require(moved > 0.01, "88 on autoTune's 0..100 scale must actually retune a 30-cent-flat note");
        const auto noop = autoTune({cleanOnly}, sr, "C", "Major", 0.88f, 18.f)[0]; double d3 = 0; for (size_t i = 0; i < m; i++) d3 = std::max(d3, (double)std::fabs(noop[i] - cleanOnly[i]));
        std::printf("6. autoTune strength 0.88 (the old Kotlin value) changes the audio by up to %.1e: a silent no-op, so Kotlin passes 88\n", d3);
        require(d3 == 0.0, "documented: strength 0.88 on the 0..100 scale does nothing");
    }
    std::printf("PASS denoise robustness: continuous takes, gap mode, silence, stereo link, breath vs consonants, float chains\n");
    return 0;
}
