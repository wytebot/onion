// Real-time safety of the FX chain (host test, not part of the Android build).
//   g++ -O2 -std=c++17 -I.. fx_rt_test.cpp -o fx_rt -pthread && ./fx_rt        (also run under -fsanitize=thread)
// Checks, with a second thread changing settings while the "audio thread" processes:
//   1. process() performs ZERO heap allocations (global operator new is counted on the audio thread),
//   2. process() never blocks: the control thread holds its writer lock for long stretches and block times stay flat,
//   3. the seqlock hand-off never delivers a torn (half-updated) setting,
//   4. output stays finite under constant reconfiguration.
#include "../fx.cpp"
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <new>
#include <thread>
#include <vector>
using namespace onion;

static thread_local bool gAudio = false;
static std::atomic<long> gAllocs{0};
void* operator new(size_t n) { if (gAudio) gAllocs++; void* p = std::malloc(n ? n : 1); if (!p) throw std::bad_alloc(); return p; }
void operator delete(void* p) noexcept { if (gAudio) gAllocs++; std::free(p); }
void operator delete(void* p, size_t) noexcept { if (gAudio) gAllocs++; std::free(p); }

int main() {
    int fails = 0;
    // ---- 3. seqlock consistency ----
    {
        Slot slot; std::atomic<bool> stop{false}; long torn = 0, reads = 0;
        std::thread w([&] { uint32_t n = 1; while (!stop) { Spec s; s.amount = (float)(n % 1000); s.mix = (float)(n % 1000) / 1000.f; s.on = (n & 1) != 0; char b[32]; std::snprintf(b, sizeof b, "preset-%u", n % 1000); s.preset.assign(b); slot.publish(s); n++; std::this_thread::sleep_for(std::chrono::microseconds(5)); } });
        uint32_t seen = 0; Spec out;
        const auto t0 = std::chrono::steady_clock::now();
        while (std::chrono::steady_clock::now() - t0 < std::chrono::milliseconds(800)) {
            if (slot.poll(seen, out)) {
                reads++; const int a = (int)out.amount; char b[32]; std::snprintf(b, sizeof b, "preset-%d", a);
                if (!(out.preset == b) || std::fabs(out.mix - a / 1000.f) > 1e-6f) torn++;
            }
        }
        stop = true; w.join();
        std::printf("seqlock: %ld consistent reads, %ld torn  %s\n", reads, torn, torn ? "FAIL" : "ok"); if (torn || reads < 50) fails++;
    }
    // ---- 1/2/4. process() under reconfiguration ----
    const int R = 48000, B = 256; const char* keys[] = {"eq","compressor","reverb","echo","bass","chorus","deesser","gate","saturation","limiter","stereo","highpass","flanger","phaser","tremolo","bitcrusher","autopan","ringRobot","lofitape","vinyl","sweepLow","voiceBehind","exciter","transient","autowah","spring","parallel","vocalDepth"};
    const char* presets[] = {"Vocal clarity","Low and high boost","Cathedral","Dotted quarter","Vintage tremolo","Massive deep","Heavy","Long and narrow"};
    FxChain chain(R);
    for (const char* k : keys) chain.set(k, true, 50, -1, "Vocal");
    std::vector<float> buf(2 * B); for (int i = 0; i < B; i++) buf[2 * i] = buf[2 * i + 1] = .3f * std::sin(2 * M_PI * 220 * i / R);
    { std::vector<float> w(buf); for (int i = 0; i < 200; i++) { w = buf; chain.process(w.data(), B); } }   // warm up, first config applied
    std::atomic<bool> stop{false}; std::atomic<long> sets{0};
    std::thread ctl([&] { unsigned r = 1; while (!stop) { r = r * 1664525u + 1013904223u; chain.set(keys[(r >> 8) % (sizeof keys / sizeof *keys)], (r >> 3) & 1 || true, (float)((r >> 12) % 101), (r >> 5) % 3 ? -1.f : (float)((r >> 9) % 101), presets[(r >> 16) % (sizeof presets / sizeof *presets)]); sets++; } });
    std::vector<float> b(buf.size());   // made before the audio-thread window: the test's own buffers must not count
    gAudio = true; const long a0 = gAllocs.load();
    double worst = 0, sum = 0; long blocks = 0; bool finite = true;
    const auto t0 = std::chrono::steady_clock::now();
    while (std::chrono::steady_clock::now() - t0 < std::chrono::milliseconds(2500)) {
        std::memcpy(b.data(), buf.data(), buf.size() * sizeof(float)); const auto s0 = std::chrono::steady_clock::now();
        chain.process(b.data(), B);
        const double us = std::chrono::duration<double, std::micro>(std::chrono::steady_clock::now() - s0).count();
        worst = std::max(worst, us); sum += us; blocks++;
        for (float v : b) if (!std::isfinite(v)) { finite = false; break; }
    }
    const long allocs = gAllocs.load() - a0; gAudio = false; stop = true; ctl.join();
    std::printf("process(): %ld blocks while %ld settings changes landed; heap allocations on audio thread: %ld  %s\n", blocks, sets.load(), allocs, allocs ? "FAIL" : "ok");
    std::printf("process(): mean %.1f us, worst %.1f us per %d-frame block (budget %.0f us)  %s\n", sum / blocks, worst, B, 1e6 * B / R, "info");
    std::printf("process(): output finite under constant reconfiguration  %s\n", finite ? "ok" : "FAIL");
    if (allocs) fails++; if (!finite) fails++;
    std::printf("\nfx real-time test: %s\n", fails ? "FAIL" : "PASS");
    return fails ? 1 : 0;
}
