// Sensitivity audit: how much does each effect change the sound at small slider values?
// g++ -O2 -std=c++17 -I.. sens_test.cpp ../fx.cpp -o sens && ./sens
#include "fx.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>
using namespace onion;
static const int R = 48000, N = R * 3;
static std::vector<float> sig() {
    std::vector<float> x(2 * (size_t)N); unsigned s = 12345;
    for (int i = 0; i < N; i++) { double t = (double)i / R, env = .5 + .5 * std::sin(2 * M_PI * 3 * t), v = 0;
        for (int h = 1; h <= 8; h++) v += std::sin(2 * M_PI * 190 * h * t) / h;
        s = s * 1664525u + 1013904223u; double nz = ((s >> 8) / 16777216.0 - .5) * .02;
        float f = (float)(.3 * env * v + nz); x[2 * i] = f; x[2 * i + 1] = .8f * f; }
    return x;
}
// Relative difference vs dry, in dB: 20log10(rms(wet-dry)/rms(dry)). Higher = more audible change.
static double diffDb(const std::vector<float>& a, const std::vector<float>& b) {
    double e = 0, d = 0; for (size_t i = 0; i < a.size(); i++) { e += (double)a[i] * a[i]; double q = a[i] - b[i]; d += q * q; }
    return 10 * std::log10(std::max(d, 1e-20) / std::max(e, 1e-20));
}
int main() {
    struct E { const char* k; const char* p; }; 
    std::vector<E> es = {{"compressor","Vocal"},{"eq","Vocal clarity"},{"echo","Slapback"},{"reverb","Medium room"},{"bass","Warmth"},{"chorus","Subtle double"},{"gate","Gentle"},{"deesser","Soft S control"},{"saturation","Warm tape"},{"limiter","Transparent peak"},{"stereo","Natural width"},{"highpass","Vocal rumble cut"},{"flanger","Classic sweep"},{"phaser","Warm phase"},{"tremolo","Soft pulse"},{"bitcrusher","Lo-fi grit"},{"autopan","Smooth sweep"},{"ringRobot","Robot voice"},{"ringBell","Metallic bell"},{"ringTremor","Slow tremor"},{"lofitape","Warm cassette"},{"vinyl","Dusty record"},{"sweepLow","Low-pass sweep"},{"sweepBand","Band-pass sweep"},{"sweepTide","Slow tide"},{"voiceHigh","Super high"},{"voiceBaby","Baby voice"},{"voiceBehind","Distant voice"},{"exciter","Air lift"},{"transient","Punchy attack"},{"autowah","Classic wah"},{"spring","Surf twang"},{"parallel","New York punch"},{"vocalDepth","Vocal depth"}};
    auto in = sig(); int amts[] = {5, 10, 25, 50, 100};
    std::printf("%-12s %-18s  change vs dry (dB, higher=more audible)   a=5  a=10  a=25  a=50  a=100   ratio(10 vs 100)\n", "effect", "preset");
    int failures = 0;
    double dryEnergy = 0; for (float v : in) dryEnergy += (double)v * v;
    for (auto& e : es) {
        double r[5], outRms[5];
        // The de-esser only reacts to real sibilance, so give it a loud S-band tone to work on.
        const bool ess = std::string(e.k) == "deesser"; const auto plain = in;
        if (ess) for (int i = 0; i < N; i++) { const float q = (float)(.3 * std::sin(2 * M_PI * 7200.0 * i / R)); in[2 * i] += q; in[2 * i + 1] += q; }
        for (int j = 0; j < 5; j++) {
            FxChain c(R); c.set(e.k, true, (float)amts[j], -1, e.p); auto o = in;
            for (int p = 0; p < N; p += 512) c.process(o.data() + 2 * p, std::min(512, N - p));
            double energy = 0; bool finite = true;
            for (float v : o) { finite = finite && std::isfinite(v); energy += (double)v * v; }
            outRms[j] = std::sqrt(energy / o.size()); r[j] = diffDb(in, o);
            if (!finite || !std::isfinite(r[j]) || !std::isfinite(outRms[j])) {
                std::fprintf(stderr, "FAIL %s/%s amount %d: non-finite output\n", e.k, e.p, amts[j]); ++failures;
            }
            if (energy < dryEnergy * 1e-8) {
                std::fprintf(stderr, "FAIL %s/%s amount %d: silent output\n", e.k, e.p, amts[j]); ++failures;
            }
            // A deliberately conservative ceiling: ordinary tone effects may change level,
            // but a single effect must not create an uncontrolled >18 dB gain jump.
            if (energy > dryEnergy * 63.1) {
                std::fprintf(stderr, "FAIL %s/%s amount %d: >18 dB RMS gain jump\n", e.k, e.p, amts[j]); ++failures;
            }
        }
        in = plain;
        if (r[4] < -55.0) { std::fprintf(stderr, "FAIL %s/%s: effectively flat at 100%% (%.1f dB)\n", e.k, e.p, r[4]); ++failures; }
        // The amount control should not reverse dramatically. A small dip is expected for
        // phase/modulation effects, but a >9 dB reversal indicates a broken taper/parameter.
        for (int j=1; j<5; ++j) if (r[j] > -50.0 && r[j-1] > -50.0 && r[j] + 9.0 < r[j-1]) {
            std::fprintf(stderr, "FAIL %s/%s: non-monotonic response %d%% %.1f -> %d%% %.1f dB\n", e.k, e.p, amts[j-1], r[j-1], amts[j], r[j]); ++failures;
        }
        std::printf("%-12s %-18s  %27s %6.1f %5.1f %5.1f %5.1f %5.1f   %+.1f dB%s\n", e.k, e.p, "", r[0], r[1], r[2], r[3], r[4], r[4] - r[1], (r[1] < -20 ? "   <-- WEAK at 10" : ""));
    }
    std::printf("sensitivity assertions: %s (%d failures)\n", failures ? "FAIL" : "PASS", failures);
    if (failures) std::exit(1);
}
