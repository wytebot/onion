// FX tail envelope: a fade-out or automation that ends at 0 must hold 0 across the reverb/echo tail. Before the
// fix, the envelope fell back to unity at the clip end, so the tail came back at full level and cut in abruptly.
#include "../mixer.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>
using namespace onion;

static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }

static const int kRate = 48000, kFrames = 48000;   // a 1 s clip

static std::shared_ptr<Track> makeTrack(std::vector<int16_t>& pcm) {
    auto t = std::make_shared<Track>();
    t->id = "v";
    t->fx.reset(new FxChain(kRate));
    t->data = pcm.data(); t->frames = (int64_t)pcm.size() / 2; t->channels = 2;
    return t;
}

// Renders the whole mix (clip plus FX tail) and returns the left channel.
static std::vector<float> renderAll(Mixer& m) {
    std::vector<float> out; float blk[2 * 512];
    m.setRunning(true);
    while (m.running() && out.size() < (size_t)(3 * kRate)) {
        m.render(blk, 512, nullptr);
        for (int i = 0; i < 512; ++i) out.push_back(blk[2 * i]);
    }
    return out;
}

static double rms(const std::vector<float>& x, size_t a, size_t b) {
    double s = 0; for (size_t i = a; i < b; ++i) s += (double)x[i] * x[i];
    return std::sqrt(s / (double)(b - a));
}

static std::vector<int16_t> tonePcm() {
    std::vector<int16_t> pcm(2 * (size_t)kFrames);
    for (int i = 0; i < kFrames; ++i) pcm[2 * i] = pcm[2 * i + 1] = (int16_t)std::lround(0.5 * 32767.0 * std::sin(2.0 * M_PI * 1000.0 * i / kRate));
    return pcm;
}

int main() {
    const size_t tailA = kFrames, tailB = kFrames + 24000;   // the first half second after the clip

    // Control: reverb with no fade. The tail must exist, or the checks below prove nothing.
    {
        auto pcm = tonePcm(); auto t = makeTrack(pcm);
        t->fx->set("reverb", true, 60.f, -1.f, "");
        Mixer m(kRate); m.setTrack(t);
        auto o = renderAll(m);
        const double mid = rms(o, 10000, 20000);
        const double tail = rms(o, tailA, tailB);
        std::printf("control: clip %.4f, tail %.4f (tail must exist)\n", mid, tail);
        require(tail > 0.05 * mid, "control: reverb tail must be audible without a fade");
    }

    // Fade-out over the last 0.5 s, reverb on: the tail must stay at the faded level (0), not return to full.
    {
        auto pcm = tonePcm(); auto t = makeTrack(pcm);
        t->fx->set("reverb", true, 60.f, -1.f, "");
        t->fadeOutFrames = 24000;
        Mixer m(kRate); m.setTrack(t);
        auto o = renderAll(m);
        const double mid = rms(o, 10000, 20000);
        const double tail = rms(o, tailA, tailB);
        std::printf("fade-out to 0: clip %.4f, tail %.4f\n", mid, tail);
        require(tail < 0.02 * mid, "fade-out ending at 0 must hold 0 across the FX tail (no jump back to full level)");
    }

    // Automation from 1 to 0 across the clip, reverb on: same rule.
    {
        auto pcm = tonePcm(); auto t = makeTrack(pcm);
        t->fx->set("reverb", true, 60.f, -1.f, "");
        t->automationOn = true;
        t->automationStart = 1.f;
        t->automationEnd = 0.f;
        Mixer m(kRate); m.setTrack(t);
        auto o = renderAll(m);
        const double early = rms(o, 2000, 6000);
        const double tail = rms(o, tailA, tailB);
        std::printf("automation 1->0: early %.4f, tail %.4f\n", early, tail);
        require(tail < 0.02 * early, "automation ending at 0 must hold 0 across the FX tail");
    }

    std::puts("PASS fx tail envelope: fade-out and automation ending at 0 hold across the reverb tail");
    return 0;
}
