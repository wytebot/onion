// Click test for live effect changes (host test, not part of the Android build).
//   g++ -O2 -std=c++17 -I.. fx_smooth_test.cpp ../fx.cpp -o fx_smooth && ./fx_smooth
//
// Plays a smooth two-tone signal through one effect and changes a setting in the middle, the way a slider or a preset tap does:
//   amount  15 -> 95        mix  20 -> 100        preset  A -> B        off (on -> off)        on (off -> on)
// A "click" is a sample-to-sample jump in the 60 ms after the change that is much larger than the largest jump the same effect
// produces on its own, measured in the 300 ms before the change and in the settled 100 ms after it (so effects that are rough by
// design, such as the bit crusher or vinyl crackle, are judged against themselves).
// It also checks that a transition is the same for any block size, because live playback and export cut blocks differently.
// Exit code 1 on any click or any block-size difference.
#include "fx.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <string>
#include <vector>
using namespace onion;

namespace {
struct Effect { std::string key; std::vector<std::string> presets; };
// Mirrors data/Effects.kt (see fx_audit_test.cpp).
const std::vector<Effect> kEffects = {
    {"compressor", {"Vocal leveler", "Gentle", "Vocal", "Rap punch", "Heavy", "Massive"}},
    {"eq", {"Vocal clarity", "Brightness", "Mid-range scoop", "Low and high boost", "Deep & clear", "Telephone", "Behind you"}},
    {"echo", {"Right to left", "8th note bounce", "Resonant buzz", "Slinky", "Coin drop", "Slapback", "Dotted quarter", "Ping-pong", "Triplet bounce", "Quarter note", "Sixteenth note"}},
    {"reverb", {"Stereo width", "Large hall", "Small club", "Long and narrow", "Cathedral", "Medium room"}},
    {"bass", {"Warmth", "Deep bass", "Bass lift", "Massive deep"}},
    {"chorus", {"Subtle double", "Wide chorus", "Thick vocal"}},
    {"gate", {"Gentle", "Room noise", "Strong gate"}},
    {"deesser", {"Soft S control", "Strong S control", "Air control"}},
    {"saturation", {"Warm tape", "Tube colour", "Vintage drive"}},
    {"limiter", {"Transparent peak", "Loudness catch", "Firm ceiling"}},
    {"stereo", {"Natural width", "Wide vocal", "Narrow centre"}},
    {"highpass", {"Vocal rumble cut", "Plosive cleanup", "Thin radio"}},
    {"flanger", {"Classic sweep", "Jet plane", "Subtle width"}},
    {"phaser", {"Warm phase", "Deep sweep", "Vintage swirl"}},
    {"tremolo", {"Soft pulse", "Vintage tremolo", "Hard chop"}},
    {"bitcrusher", {"Lo-fi grit", "Arcade 8-bit", "Crunch"}},
    {"autopan", {"Smooth sweep", "Fast flutter", "Hard ping"}},
    {"ringRobot", {"Robot voice"}}, {"ringBell", {"Metallic bell"}}, {"ringTremor", {"Slow tremor"}},
    {"lofitape", {"Warm cassette", "Worn VHS", "Warped cassette"}},
    {"vinyl", {"Dusty record", "Heavy crackle", "Old 78"}},
    {"sweepLow", {"Low-pass sweep"}}, {"sweepBand", {"Band-pass sweep"}}, {"sweepTide", {"Slow tide"}},
    {"voiceHigh", {"Super high"}}, {"voiceBaby", {"Baby voice"}}, {"voiceBehind", {"Distant voice"}},
    {"exciter", {"Air lift", "Presence boost", "Crisp edge"}},
    {"transient", {"Punchy attack", "Tight decay", "Soft attack"}},
    {"autowah", {"Classic wah", "Quack", "Gentle swell"}},
    {"spring", {"Surf twang", "Dub tank", "Short spring"}},
    {"parallel", {"New York punch", "Heavy parallel", "Smooth glue"}},
    {"vocalDepth", {"Vocal depth", "Smooth lead", "Forward and warm"}},
};

constexpr int R = 48000;
constexpr int kChange = 19200;          // 0.4 s; a multiple of 32, 64, 128 and 480, so every block size below applies the change at the same frame
constexpr int kTotal = R;               // 1 s
enum Scenario { Amount, Mix, Preset, Off, On, kScenarios };
const char* kScenarioName[] = {"amount", "mix", "preset", "off", "on"};

std::vector<float> signal() {
    std::vector<float> x(2 * (size_t)kTotal);
    for (int i = 0; i < kTotal; i++) {
        const double t = (double)i / R;
        const float v = (float)(.3 * std::sin(2 * M_PI * 220 * t) + .1 * std::sin(2 * M_PI * 1300 * t));
        x[2 * i] = v; x[2 * i + 1] = .9f * v;
    }
    return x;
}

// Left channel out. The change is applied between blocks at frame kChange.
std::vector<float> render(const Effect& e, Scenario sc, int block) {
    FxChain c(R);
    const std::string& a = e.presets[0]; const std::string& b = e.presets.size() > 1 ? e.presets[1] : e.presets[0];
    switch (sc) {
        case Amount: c.set(e.key, true, 15, -1, a); break;
        case Mix: c.set(e.key, true, 60, 20, a); break;
        case Preset: c.set(e.key, true, 60, -1, a); break;
        case Off: c.set(e.key, true, 60, -1, a); break;
        case On: break;
        default: break;
    }
    auto buf = signal();
    std::vector<float> out(kTotal);
    for (int pos = 0; pos < kTotal;) {
        const int limit = pos < kChange ? kChange : kTotal;
        const int n = std::min(block, limit - pos);
        if (pos == kChange) {
            switch (sc) {
                case Amount: c.set(e.key, true, 95, -1, a); break;
                case Mix: c.set(e.key, true, 60, 100, a); break;
                case Preset: c.set(e.key, true, 60, -1, b); break;
                case Off: c.set(e.key, false, 60, -1, a); break;
                case On: c.set(e.key, true, 60, -1, a); break;
                default: break;
            }
        }
        c.process(buf.data() + 2 * (size_t)pos, n);
        pos += n;
    }
    for (int i = 0; i < kTotal; i++) out[(size_t)i] = buf[2 * (size_t)i];
    return out;
}

double maxJump(const std::vector<float>& y, int from, int to) {
    double m = 0;
    for (int i = std::max(1, from); i < to && i < (int)y.size(); i++) m = std::max(m, (double)std::fabs(y[(size_t)i] - y[(size_t)i - 1]));
    return m;
}
}  // namespace

int main() {
    int clicks = 0, diffs = 0, runs = 0;
    std::printf("%-12s %-8s %10s %10s %7s  %s\n", "effect", "change", "jump", "own max", "ratio", "status");
    for (const auto& e : kEffects) {
        for (int sc = 0; sc < kScenarios; sc++) {
            if (sc == Preset && e.presets.size() < 2) continue;
            const auto y = render(e, (Scenario)sc, 512);
            bool finite = true; for (float v : y) if (!std::isfinite(v)) { finite = false; break; }
            const double own = std::max(maxJump(y, kChange - 14400, kChange), maxJump(y, kChange + 19200, kChange + 24000));
            const double jump = maxJump(y, kChange, kChange + 2880);
            const bool click = jump > 2.0 * own + 0.01;
            // Same transition at other block sizes: must match.
            double d = 0;
            for (int blk : {64, 128, 480}) { const auto z = render(e, (Scenario)sc, blk); for (size_t i = 0; i < y.size(); i++) d = std::max(d, (double)std::fabs(y[i] - z[i])); }
            const bool differ = d > 1e-4;
            runs++; if (click || !finite) clicks++; if (differ) diffs++;
            if (click || differ || !finite)
                std::printf("%-12s %-8s %10.5f %10.5f %7.2f  %s%s%s (block diff %.1e)\n", e.key.c_str(), kScenarioName[sc], jump, own, jump / std::max(own, 1e-9),
                            click ? "CLICK " : "", differ ? "BLOCK-DEPENDENT " : "", finite ? "" : "NON-FINITE", d);
        }
    }
    std::printf("\n%d transitions checked: %d clicks, %d block-size differences  %s\n", runs, clicks, diffs, clicks || diffs ? "FAIL" : "PASS");
    return clicks || diffs ? 1 : 0;
}
