#include "mixer.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <chrono>
#include <fcntl.h>
#include <sys/mman.h>
#include <thread>
#include <unistd.h>
#include <vector>
using namespace onion;
static void require(bool ok, const char* why) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", why); std::exit(1); } }
static std::vector<int16_t> sine(int frames, float amp, float hz, int rate = 48000) {
    std::vector<int16_t> v((size_t)frames * 2);
    for (int i = 0; i < frames; i++) { int16_t s = (int16_t)(amp * 32767.f * std::sin(6.2831853f * hz * i / rate)); v[2 * i] = s; v[2 * i + 1] = s; }
    return v;
}
static std::shared_ptr<Track> track(const char* id, const int16_t* data, int64_t frames, float vol = 1.f, float pan = 0.f) {
    auto t = std::make_shared<Track>(); t->id = id; t->data = data; t->frames = frames; t->channels = 2; t->volume = vol; t->pan = pan; return t;
}
static double rms(const float* x, int n, int ch) { double a = 0; for (int i = 0; i < n; i++) a += (double)x[2 * i + ch] * x[2 * i + ch]; return std::sqrt(a / n); }

int main() {
    const int R = 48000;
    // 1. Pan law is unchanged by hoisting the trig: steady-state L/R ratio = cos/sin of the equal-power angle,
    //    including after a pan move has finished ramping, and a moving pan still ends exactly on target.
    {
        auto pcm = sine(R * 2, .3f, 1000.f);
        Mixer m(R); auto t = track("a", pcm.data(), (int64_t)pcm.size() / 2, 1.f, -0.4f); m.setTrack(t);
        m.setRunning(true);
        std::vector<float> out(2 * 480);
        for (int b = 0; b < 4; b++) m.render(out.data(), 480, nullptr);
        t->pan = 0.5f;                                     // move: the next block ramps with per-sample trig
        for (int b = 0; b < 6; b++) m.render(out.data(), 480, nullptr);   // finished ramp, hoisted path
        const double l = rms(out.data(), 480, 0), r = rms(out.data(), 480, 1);
        const double ang = (0.5 + 1.0) * 0.25 * 3.14159265358979;
        const double want = std::cos(ang) / std::sin(ang);
        std::printf("1. pan 0.5 after a ramp: L/R %.5f (equal-power %.5f)\n", l / r, want);
        require(std::fabs(l / r - want) / want < 0.003, "steady pan must follow the equal-power law after a ramp");
        require(std::fabs(t->smoothedPan - 0.5f) < 1e-6f, "smoothed pan must land on the target");
    }
    // 2. Page pre-fault: touches exactly the pages of the window, clamps to the clip (offset, trim, past the end),
    //    and with a real mapped file it makes the pages resident (mincore) when the cache had been dropped.
    {
        const char* path = "/tmp/onion_perf_test.raw";
        const int frames = R * 20;                          // 20 s stereo: ~3.7 MB
        std::vector<int16_t> pcm((size_t)frames * 2, 1234);
        FILE* f = std::fopen(path, "wb"); require(f != nullptr, "temp file");
        std::fwrite(pcm.data(), 2, pcm.size(), f); std::fflush(f); fsync(fileno(f)); std::fclose(f);
        int fd = open(path, O_RDONLY); require(fd >= 0, "open temp file");
        posix_fadvise(fd, 0, 0, POSIX_FADV_DONTNEED);
        const size_t bytes = pcm.size() * 2;
        void* map = mmap(nullptr, bytes, PROT_READ, MAP_PRIVATE, fd, 0); require(map != MAP_FAILED, "mmap");
        const long page = sysconf(_SC_PAGESIZE);
        auto resident = [&](size_t from, size_t len) {
            std::vector<unsigned char> vec((len + page - 1) / page);
            mincore((char*)map + from, len, vec.data());
            size_t n = 0; for (auto v : vec) n += v & 1; return std::pair<size_t, size_t>(n, vec.size());
        };
        Mixer m(R);
        auto t = track("m", (const int16_t*)map, frames); m.setTrack(t);
        const size_t winBytes = (size_t)(R * 5 / 2) * 4;
        auto before = resident(0, winBytes);
        const int64_t touched = m.prefault(0, R * 5 / 2);
        auto after = resident(0, winBytes);
        std::printf("2. prefault 2.5 s window: %lld pages touched; resident before %zu/%zu, after %zu/%zu\n", (long long)touched, before.first, before.second, after.first, after.second);
        require(touched >= (int64_t)(winBytes / page) && touched <= (int64_t)(winBytes / page) + 2, "touches one read per page of the window");
        require(after.first == after.second, "the whole window is resident after prefault");
        if (before.first * 2 > before.second) std::printf("   (note: the file was already cached here, so the before/after residency change is not demonstrated on this machine)\n");
        // Clamping: offset moves the window, trim shortens it, past-the-end and negative bases touch nothing out of range.
        t->offsetFrames = R * 3; t->trimStartFrames = R; t->trimEndFrames = R;
        const int64_t a = m.prefault(0, R);                 // playhead before the clip starts: window begins at trimStart
        require(a >= 0, "window before the clip");
        require(m.prefault(R * 100, R) == 0, "playhead far past the clip touches nothing");
        require(m.prefault(-R * 50, R) == 0, "playhead far before the clip touches nothing");
        require(m.prefault(R * 3 + R * 17, R * 5) <= (int64_t)(R * 2 * 4 / page) + 2, "window is clamped to the trimmed clip end");
        require(m.prefault(0, 0) == 0 && m.prefault(0, -5) == 0, "empty window touches nothing");
        munmap(map, bytes); close(fd); unlink(path);
    }
    // 3. The pager thread runs only while the transport runs, and never changes what the mixer outputs.
    {
        auto pcm = sine(R * 6, .25f, 440.f);
        Mixer plain(R), paged(R);
        plain.setTrack(track("p", pcm.data(), (int64_t)pcm.size() / 2, .8f, .3f));
        paged.setTrack(track("p", pcm.data(), (int64_t)pcm.size() / 2, .8f, .3f));
        paged.startPager();
        std::this_thread::sleep_for(std::chrono::milliseconds(250));
        const int64_t idle = paged.pagesTouched();
        paged.setRunning(true); plain.setRunning(true);
        std::this_thread::sleep_for(std::chrono::milliseconds(250));
        const int64_t running = paged.pagesTouched();
        std::printf("3. pager pages touched: idle %lld, running %lld\n", (long long)idle, (long long)running);
        require(running > idle, "the pager touches pages while the transport runs");
        std::vector<float> a(2 * 480), b(2 * 480); double maxDiff = 0;
        for (int blk = 0; blk < 200; blk++) {
            plain.render(a.data(), 480, nullptr); paged.render(b.data(), 480, nullptr);
            for (size_t i = 0; i < a.size(); i++) maxDiff = std::max(maxDiff, (double)std::fabs(a[i] - b[i]));
        }
        std::printf("   output with the pager vs without: max difference %.1e\n", maxDiff);
        require(maxDiff == 0.0, "the pager must not change the mix");
        paged.stopPager(); paged.stopPager();               // idempotent
    }
    // 4. Render cost with 8 stacked tracks and a fixed pan (informational).
    {
        auto pcm = sine(R * 10, .1f, 300.f);
        Mixer m(R);
        for (int i = 0; i < 8; i++) { char id[8]; std::snprintf(id, sizeof id, "t%d", i); m.setTrack(track(id, pcm.data(), (int64_t)pcm.size() / 2, 1.f, (i - 4) * .2f)); }
        m.setRunning(true);
        std::vector<float> out(2 * 480);
        for (int i = 0; i < 20; i++) m.render(out.data(), 480, nullptr);
        auto t0 = std::chrono::steady_clock::now();
        const int N = 400;
        for (int i = 0; i < N; i++) m.render(out.data(), 480, nullptr);
        const double us = std::chrono::duration<double, std::micro>(std::chrono::steady_clock::now() - t0).count() / N;
        std::printf("4. 8 tracks, fixed pan: %.1f us per 480-frame callback on this PC (budget 10000 us)\n", us);
    }
    std::printf("PASS perf: pan law kept with hoisted trig, prefault window and clamping, pager is output-neutral\n");
    return 0;
}
