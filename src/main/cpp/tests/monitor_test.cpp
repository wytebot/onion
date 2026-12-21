// Live monitor path (host test): the mic ring goes through the monitor effect chain and is added to the output,
// both while a take runs and with the transport stopped (idle monitor). Build:
//   g++ -O2 -std=c++17 -Wall -I.. monitor_test.cpp ../mixer.cpp ../wav.cpp ../fx.cpp -o monitor && ./monitor
#include "mixer.h"
#include "ring.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>
using namespace onion;
static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }
static const int R = 48000;
static void feed(SpscRing& ring, int n, float amp, int& ph) {
    std::vector<float> v(n);
    for (int i = 0; i < n; i++, ph++) v[i] = amp * std::sin(2.f * 3.14159265f * 220.f * (float)ph / R);
    ring.write(v.data(), (size_t)n);
}
static double rms(const std::vector<float>& v) { double s = 0; for (float x : v) s += (double)x * x; return v.empty() ? 0 : std::sqrt(s / v.size()); }

int main() {
    // 1. Idle monitor, no effects: the voice is heard with the transport stopped, mono to both channels.
    {
        Mixer m(R); SpscRing ring(1 << 16); int ph = 0;
        m.setIdleMonitor(true); m.setMonitor(true);
        std::vector<float> out(2 * 480), all;
        for (int b = 0; b < 40; b++) { feed(ring, 480, .5f, ph); m.render(out.data(), 480, &ring); if (b >= 4) all.insert(all.end(), out.begin(), out.end()); }
        require(rms(all) > .3, "idle monitor plays the mic with no effects");
        for (size_t i = 0; i + 1 < all.size(); i += 2) require(std::fabs(all[i] - all[i + 1]) < 1e-6f, "dry monitor is the same in both channels");
    }
    // 2. Off means silence: monitor off, or neither recording nor idle.
    {
        Mixer m(R); SpscRing ring(1 << 16); int ph = 0; std::vector<float> out(2 * 480);
        m.setMonitor(true);                                   // not recording, not idle: nothing
        feed(ring, 480, .5f, ph); m.render(out.data(), 480, &ring);
        require(rms(out) == 0.0, "no monitor without a take or idle monitor");
        m.setIdleMonitor(true); m.setMonitor(false);
        feed(ring, 480, .5f, ph); m.render(out.data(), 480, &ring);
        require(rms(out) == 0.0, "monitor off is silent");
    }
    // 3. Monitor effects change what is heard, and are what the user selected (compare dry and reverb).
    {
        std::vector<float> dry, wet;
        for (int pass = 0; pass < 2; pass++) {
            Mixer m(R); SpscRing ring(1 << 16); int ph = 0;
            m.setIdleMonitor(true); m.setMonitor(true);
            if (pass == 1) m.setMonitorFx("reverb", true, 80.f, 100.f, "");
            std::vector<float> out(2 * 480);
            for (int b = 0; b < 100; b++) {
                if (b < 50) feed(ring, 480, .4f, ph);          // 0.5 s of voice, then silence: the tail must keep ringing
                m.render(out.data(), 480, &ring);
                for (float x : out) require(std::isfinite(x) && std::fabs(x) <= 1.f, "monitor output finite and within range");
                if (b >= 55) (pass ? wet : dry).insert((pass ? wet : dry).end(), out.begin(), out.end());
            }
        }
        require(rms(dry) < 1e-6, "dry monitor is silent once the voice stops");
        require(rms(wet) > 1e-3, "reverb tail keeps ringing after the voice stops");
    }
    // 4. A take running with the transport running still gets the monitor (effects too), after the limiter.
    {
        Mixer m(R); SpscRing ring(1 << 16); int ph = 0;
        m.setRecording(true); m.setRunning(true); m.setMonitor(true);
        m.setMonitorFx("echo", true, 60.f, 60.f, "");
        std::vector<float> out(2 * 480), all;
        for (int b = 0; b < 40; b++) { feed(ring, 480, .4f, ph); m.render(out.data(), 480, &ring); if (b >= 4) all.insert(all.end(), out.begin(), out.end()); }
        require(rms(all) > .1, "monitor with effects is heard while a take runs");
    }
    // 5. Effect on/off while monitoring never produces non-finite samples or a huge step.
    {
        Mixer m(R); SpscRing ring(1 << 16); int ph = 0;
        m.setIdleMonitor(true); m.setMonitor(true);
        std::vector<float> out(2 * 256); float prev = 0, maxStep = 0;
        for (int b = 0; b < 200; b++) {
            if (b % 20 == 0) m.setMonitorFx("chorus", (b / 20) % 2 == 0, 70.f, -1.f, "");
            feed(ring, 256, .3f / kMonitorPreamp, ph); m.render(out.data(), 256, &ring);
            for (int i = 0; i < 256; i++) { require(std::isfinite(out[2 * i]), "finite"); maxStep = std::max(maxStep, std::fabs(out[2 * i] - prev)); prev = out[2 * i]; }
        }
        require(maxStep < .6f, "no click when a monitor effect is switched on or off");
    }
    // 6. A quiet raw mic (-30 dBFS) is heard loudly, with and without effects, also over a hot beat; never past full scale.
    for (int fx = 0; fx < 2; fx++) for (int withBeat = 0; withBeat < 2; withBeat++) {
        Mixer m(R); SpscRing ring(1 << 16); int ph = 0;
        std::vector<int16_t> pcm(2 * R, 30000);                        // square wave: a beat sitting near full scale
        for (int i = 0; i < R; i++) if ((i / 200) % 2) pcm[2 * i] = pcm[2 * i + 1] = -30000;
        if (withBeat) { auto t = std::make_shared<Track>(); t->id = "b"; t->data = pcm.data(); t->frames = R; m.setTrack(t); }
        m.setRecording(true); m.setRunning(true); m.setMonitor(true);
        if (fx) m.setMonitorFx("compressor", true, 60.f, 100.f, "");
        std::vector<float> out(2 * 480), all;
        for (int b = 0; b < 60; b++) {
            feed(ring, 480, .0316f, ph); m.render(out.data(), 480, &ring);
            for (float x : out) require(std::isfinite(x) && std::fabs(x) <= 1.f, "monitor over a beat stays in range");
            if (b >= 10) all.insert(all.end(), out.begin(), out.end());
        }
        if (!withBeat) require(rms(all) > .0316 * .707 * 2.5, "a quiet mic is at least 8 dB louder in the monitor");
    }
    std::puts("monitor: ok");
    return 0;
}
