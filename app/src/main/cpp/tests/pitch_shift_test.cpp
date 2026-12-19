// Host checks for the time-preserving pitch shift used by the voice effects (vocal.cpp:pitchShiftChan).
// The clip keeps its length, so beats stay in sync, and the pitch moves by the requested interval.
#include "../vocal.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>
using namespace onion;

static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }

// Frequency from rising zero crossings across the middle of the clip, away from the edges.
static double frequency(const std::vector<float>& x, int sr) {
    const size_t a = x.size() / 4, b = 3 * x.size() / 4;
    int crossings = 0;
    for (size_t i = a + 1; i < b; ++i) if (x[i - 1] < 0.f && x[i] >= 0.f) ++crossings;
    return crossings * (double)sr / (double)(b - a);
}

int main() {
    const int sr = 48000;
    const double seconds = 1.5;
    const size_t n = (size_t)(seconds * sr);
    std::vector<float> tone(n);
    for (size_t i = 0; i < n; ++i) tone[i] = 0.5f * (float)std::sin(2.0 * M_PI * 220.0 * (double)i / sr);

    const float intervals[] = {0.f, 7.f, 12.f, -5.f};
    for (float semis : intervals) {
        Chan out = pitchShiftChan(Chan{tone}, sr, semis, true);
        require(out.size() == 1, "one channel out");
        require(out[0].size() == n, "pitch shift must keep the clip length (beat sync)");
        for (float v : out[0]) require(std::isfinite(v), "pitch shift output must be finite");
        if (semis == 0.f) continue;
        const double want = 220.0 * std::pow(2.0, semis / 12.0);
        const double got = frequency(out[0], sr);
        std::printf("shift %+5.1f st: want %.1f Hz, got %.1f Hz\n", semis, want, got);
        require(std::fabs(got - want) / want < 0.05, "pitch must move by the requested interval within 5%");
    }
    std::printf("PASS pitch shift: length kept, pitch within 5%%\n");
    return 0;
}
