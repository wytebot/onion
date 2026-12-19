// Denoise cancellation + progress: cancel aborts quickly and throws before any output, progress is monotonic 0..1 and ends near 1,
// a cancelled flag can be re-armed, and Auto Clean reports one continuous progress across its stages.
#include "vocal.h"
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <random>
#include <thread>
using namespace onion;
static int fails = 0;
static void require(bool ok, const char* msg) { std::printf("%s %s\n", ok ? "PASS" : "FAIL", msg); if (!ok) fails++; }
static std::vector<float> voice(int sr, double sec) {
    std::mt19937 g(3); std::normal_distribution<float> nd(0, 1); std::vector<float> x((size_t)(sr * sec));
    for (size_t i = 0; i < x.size(); i++) { const float t = (float)i / sr; x[i] = 0.3f * ((std::fmod(t, 1.5f) < 0.8f) ? 1.f : 0.f) * std::sin(2 * 3.14159f * 200 * t) + 0.01f * nd(g); }
    return x;
}
int main() {
    const int sr = 48000; Chan in = {voice(sr, 20)};
    // 1. an uncancelled run reports monotonic progress and ends at/near 1
    vocalCancel(false); vocalProgressReset();
    std::atomic<bool> done{false}; std::vector<float> seen;
    std::thread poll([&] { while (!done) { seen.push_back(vocalProgress()); std::this_thread::sleep_for(std::chrono::milliseconds(2)); } });
    Chan out = spectralDenoise(in, sr, 0.7f);
    done = true; poll.join();
    bool mono = true; float last = -1; for (float p : seen) { if (p < 0) continue; if (p + 1e-6f < last) mono = false; last = p; }
    require(out[0].size() == in[0].size(), "uncancelled run returns the full take");
    require(mono && last > 0.9f, "progress is monotonic and reaches > 0.9 before the run returns");
    // 2. cancel before the call: throws on the first poll
    vocalCancel(true); bool threw = false;
    try { spectralDenoise(in, sr, 0.7f); } catch (const VocalCancelled&) { threw = true; }
    require(threw, "cancel set before the call aborts it");
    // 3. cancel mid-run: aborts well before a full run would end
    vocalCancel(false);
    auto t0 = std::chrono::steady_clock::now(); spectralDenoise(in, sr, 0.7f); const double full = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
    threw = false; t0 = std::chrono::steady_clock::now();
    std::thread killer([&] { std::this_thread::sleep_for(std::chrono::duration<double>(full * 0.25)); vocalCancel(true); });
    try { spectralDenoise(in, sr, 0.7f); } catch (const VocalCancelled&) { threw = true; }
    const double cut = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count(); killer.join();
    std::printf("   full run %.3f s, cancelled at 25%% -> returned after %.3f s\n", full, cut);
    require(threw && cut < full * 0.6, "cancel at 25% of the run aborts well before the end");
    // 4. re-arm
    vocalCancel(false); threw = false;
    try { out = spectralDenoise(in, sr, 0.7f); } catch (const VocalCancelled&) { threw = true; }
    require(!threw && out[0].size() == in[0].size(), "re-armed flag lets the next job finish");
    // 5. Auto Clean: windowed progress stays in 0..1 and ends near 0.92+
    vocalProgressReset(); autoCleanChain(in, sr, .7f, .6f, .5f);
    require(vocalProgress() >= 0.92f && vocalProgress() <= 1.f, "Auto Clean reports through its repair stages (>= 0.92)");
    // 6. cancel inside the chain
    vocalCancel(true); threw = false;
    try { autoCleanChain(in, sr, .7f, .6f, .5f); } catch (const VocalCancelled&) { threw = true; }
    vocalCancel(false);
    require(threw, "Auto Clean aborts on cancel");
    std::printf(fails ? "FAILED\n" : "ALL PASS\n");
    return fails ? 1 : 0;
}
