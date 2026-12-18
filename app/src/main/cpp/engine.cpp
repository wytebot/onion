#include "engine.h"
#include <android/log.h>
#include <algorithm>
#include <chrono>
#include <cmath>

#define LOG_TAG "OnionEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace onion {

class Engine::OutCb : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    explicit OutCb(Engine* e) : e_(e) {}
    oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* data, int32_t n) override {
        return e_->onOut(static_cast<float*>(data), n);
    }
    void onErrorAfterClose(oboe::AudioStream*, oboe::Result r) override { e_->onOutError(r); }
private:
    Engine* e_;
};

class Engine::InCb : public oboe::AudioStreamDataCallback {
public:
    explicit InCb(Engine* e) : e_(e) {}
    oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* data, int32_t n) override {
        return e_->onIn(static_cast<const float*>(data), n);
    }
private:
    Engine* e_;
};

Engine::Engine() = default;

Engine::~Engine() {
    shuttingDown_ = true;
    if (recording_) stopRecord();
    std::lock_guard<std::mutex> g(streamMu_);
    if (out_) { out_->requestStop(); out_->close(); out_.reset(); }
    if (in_) { in_->requestStop(); in_->close(); in_.reset(); }
}

bool Engine::openOutput() {
    oboe::AudioStreamBuilder b;
    b.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setFormatConversionAllowed(true)
        ->setChannelConversionAllowed(true)
        ->setDataCallback(outCb_)
        ->setErrorCallback(outCb_);
    if (rate_ > 0) b.setSampleRate(rate_)->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium);
    oboe::Result r = b.openStream(out_);
    if (r != oboe::Result::OK) { LOGE("open output failed: %s", oboe::convertToText(r)); out_.reset(); return false; }
    if (rate_ == 0) rate_ = out_->getSampleRate();
    out_->setBufferSizeInFrames(out_->getFramesPerBurst() * 2);
    LOGI("output: %d Hz, burst %d, api %s", out_->getSampleRate(), out_->getFramesPerBurst(), oboe::convertToText(out_->getAudioApi()));
    return true;
}

bool Engine::init() {
    outCb_ = std::make_shared<OutCb>(this);
    inCb_ = std::make_shared<InCb>(this);
    std::lock_guard<std::mutex> g(streamMu_);
    if (!openOutput()) return false;
    mixer_ = std::make_unique<Mixer>(rate_);
    return true;
}

std::string Engine::info() const {
    if (!out_) return "Oboe (no output)";
    return std::string("Oboe · ") + oboe::convertToText(out_->getAudioApi()) + " · " + std::to_string(rate_) + " Hz · burst " + std::to_string(out_->getFramesPerBurst());
}

bool Engine::setTrack(const std::string& id, const std::string& path, float vol, float pan, bool mute, bool solo, int offsetMs) {
    if (!mixer_) return false;
    auto t = std::make_shared<Track>();
    t->fx.reset(new FxChain(rate_));
    t->id = id;
    if (!path.empty()) {
        MappedPcm mp;
        if (!mapWavPcm16(path, rate_, mp)) { LOGE("could not map %s", path.c_str()); return false; }
        t->channels = mp.channels; t->frames = mp.frames; t->data = mp.data; t->map = std::move(mp.file);
        if (t->map) t->map->willNeed(0, t->map->size());
    }
    t->volume = vol; t->pan = pan; t->mute = mute; t->solo = solo;
    t->offsetFrames = (int64_t)offsetMs * rate_ / 1000;
    mixer_->setTrack(std::move(t));
    return true;
}

void Engine::updateTrack(const std::string& id, float vol, float pan, bool mute, bool solo, int offsetMs) {
    if (!mixer_) return;
    auto t = mixer_->find(id);
    if (!t) return;
    t->volume = vol; t->pan = pan; t->mute = mute; t->solo = solo;
    t->offsetFrames = (int64_t)offsetMs * rate_ / 1000;
}

void Engine::setClipEdit(const std::string& id, int trimStartMs, int trimEndMs, int fadeInMs, int fadeOutMs) {
    if (!mixer_) return;
    auto t = mixer_->find(id); if (!t) return;
    int64_t start = std::max<int64_t>(0, (int64_t)trimStartMs * rate_ / 1000);
    int64_t end = std::max<int64_t>(0, (int64_t)trimEndMs * rate_ / 1000);
    end = std::min<int64_t>(end, std::max<int64_t>(0, t->frames - start));
    t->trimStartFrames = start; t->trimEndFrames = end;
    int64_t available = std::max<int64_t>(0, t->frames - start - end);
    t->fadeInFrames = std::min<int64_t>(available, (int64_t)fadeInMs * rate_ / 1000);
    t->fadeOutFrames = std::min<int64_t>(available, (int64_t)fadeOutMs * rate_ / 1000);
    mixer_->refreshTotal();
}

void Engine::setAutomation(const std::string& id, bool enabled, float start, float end) {
    if (!mixer_) return; auto t = mixer_->find(id); if (!t) return;
    t->automationOn = enabled; t->automationStart = std::max(0.f, std::min(1.5f, start)); t->automationEnd = std::max(0.f, std::min(1.5f, end));
}

void Engine::setFx(const std::string& trackId, const std::string& key, bool enabled, float amount, float mixPercent, const std::string& preset) {
    if (!mixer_) return;
    auto t = mixer_->find(trackId);
    if (t && t->fx) { t->fx->set(key, enabled, amount, mixPercent, preset); mixer_->refreshTotal(); }
}

void Engine::removeTrack(const std::string& id) { if (mixer_) mixer_->removeTrack(id); }

void Engine::startOutput() {
    std::lock_guard<std::mutex> g(streamMu_);
    if (!out_ && !openOutput()) return;
    if (!outStarted_) {
        oboe::Result r = out_->requestStart();
        if (r == oboe::Result::OK) outStarted_ = true; else LOGE("start output: %s", oboe::convertToText(r));
    }
}

void Engine::stopOutput() {
    std::lock_guard<std::mutex> g(streamMu_);
    if (out_ && outStarted_) out_->requestStop();
    outStarted_ = false;
}

bool Engine::play() {
    if (!mixer_ || recording_) return false;
    if (mixer_->totalFrames() <= 0) return false;
    if (mixer_->position() >= mixer_->totalFrames()) mixer_->seek(0);
    mixer_->setRecording(false);
    mixer_->prefetch();
    mixer_->resetFx();
    mixer_->setRunning(true);
    startOutput();
    return outStarted_;
}

void Engine::pause() { if (mixer_) { mixer_->setRunning(false); stopOutput(); } }

void Engine::stop() {
    if (recording_) { stopRecord(); return; }
    if (mixer_) { mixer_->setRunning(false); mixer_->seek(0); stopOutput(); }
}

void Engine::seek(double sec) { if (mixer_) { mixer_->seek((int64_t)(std::max(0.0, sec) * rate_)); mixer_->prefetch(); } }

double Engine::positionSec() const { return mixer_ ? (double)mixer_->position() / rate_ : 0.0; }

bool Engine::running() {
    // Query only: this is polled by the UI. Stream parking is scheduled by the Kotlin
    // engine on its loader thread so streamMu_ can never stall the UI thread.
    return mixer_ && mixer_->running();
}

oboe::DataCallbackResult Engine::onOut(float* data, int32_t frames) {
    mixer_->render(data, frames, &monRing_);
    // Calibration probe: a short 3 kHz burst, stamped with the time it is handed to the stream.
    const int burst = std::max(1, rate_ * 3 / 1000);
    if (probePos_ < 0 && probeArmed_.exchange(false)) {
        probePos_ = 0;
        probeNs_.store(std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch()).count());
    }
    if (probePos_ >= 0) {
        for (int32_t i = 0; i < frames && probePos_ < burst; i++, probePos_++) {
            float v = 0.9f * std::sin(2.0f * 3.14159265f * 3000.0f * (float)probePos_ / (float)rate_);
            data[2 * i] += v; data[2 * i + 1] += v;
        }
        if (probePos_ >= burst) probePos_ = -1;
    }
    return oboe::DataCallbackResult::Continue;
}

oboe::DataCallbackResult Engine::onIn(const float* d, int32_t n) {
    float pk = 0.f;
    for (int32_t i = 0; i < n; i++) pk = std::max(pk, std::fabs(d[i]));
    const float cur = level_.load(std::memory_order_relaxed);
    level_.store(pk > cur ? pk : cur * 0.85f + pk * 0.15f, std::memory_order_relaxed);
    if (calibrating_.load(std::memory_order_relaxed)) {
        const int64_t now = std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();
        const int64_t t0 = probeNs_.load();
        if (t0 == 0 || calHit_.load()) {
            const float nz = calNoise_.load(std::memory_order_relaxed);        // quiet period: learn the noise floor
            calNoise_.store(std::max(nz * 0.98f, pk), std::memory_order_relaxed);
        } else {
            const float thr = std::max(0.03f, calNoise_.load() * 6.f);
            for (int32_t i = 0; i < n; i++) {
                if (std::fabs(d[i]) < thr) continue;
                const int64_t cap = now - (int64_t)((double)(n - i) * 1e9 / rate_);   // when this sample was captured
                if (cap > t0) { calCaptureNs_.store(cap); calHit_.store(true); }
                break;
            }
        }
    }
    if (recRing_) {
        size_t w = recRing_->write(d, (size_t)n);
        if (w < (size_t)n) dropped_ += (int64_t)(n - w);
    }
    if (monitor_.load(std::memory_order_relaxed)) monRing_.write(d, (size_t)n);
    return oboe::DataCallbackResult::Continue;
}

void Engine::onOutError(oboe::Result r) {
    if (shuttingDown_) return;
    LOGE("output stream lost (%s); reopening", oboe::convertToText(r));
    std::lock_guard<std::mutex> g(streamMu_);
    out_.reset();
    if (!openOutput()) { outStarted_ = false; mixer_->setRunning(false); return; }
    if (outStarted_) out_->requestStart();
}

oboe::Result Engine::openInput() {
    auto open = [&](oboe::InputPreset preset) {
        oboe::AudioStreamBuilder b;
        b.setDirection(oboe::Direction::Input)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Exclusive)
            ->setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(oboe::ChannelCount::Mono)
            ->setSampleRate(rate_)
            ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
            ->setFormatConversionAllowed(true)
            ->setChannelConversionAllowed(true)
            ->setInputPreset(preset)
            ->setDataCallback(inCb_);
        return b.openStream(in_);
    };
    oboe::Result r = open(oboe::InputPreset::Unprocessed);
    if (r != oboe::Result::OK) r = open(oboe::InputPreset::Generic);
    return r;
}

bool Engine::startRecord(const std::string& path, bool monitor) {
    if (!mixer_ || recording_) return false;
    recRing_ = std::make_unique<SpscRing>((size_t)rate_ * 4);   // 4 s of headroom for the disk writer
    stopWriter_ = false; writerFailed_ = false; framesWritten_ = 0; dropped_ = 0; level_ = 0.f;
    setMonitor(monitor);

    {
        std::lock_guard<std::mutex> g(streamMu_);
        oboe::Result r = openInput();
        if (r != oboe::Result::OK) { LOGE("open input failed: %s", oboe::convertToText(r)); in_.reset(); recRing_.reset(); return false; }
    }

    // Round-trip latency: the take is heard late by (output + input) buffering, so trim that from its head.
    double ms = latencyMs_.load();
    int64_t skip = ms >= 0 ? (int64_t)(ms * rate_ / 1000.0)
                           : (int64_t)in_->getBufferSizeInFrames() + (int64_t)(out_ ? out_->getBufferSizeInFrames() : 0);
    writer_ = std::thread(&Engine::writerLoop, this, path, skip);

    mixer_->seek(0);
    mixer_->prefetch();
    mixer_->setRecording(true);
    mixer_->setRunning(true);
    recording_ = true;
    startOutput();
    oboe::Result r = in_->requestStart();
    if (r != oboe::Result::OK) { LOGE("start input: %s", oboe::convertToText(r)); stopRecord(); return false; }
    return true;
}

double Engine::stopRecord() {
    if (!recording_) return -1.0;
    mixer_->setRecording(false);
    mixer_->setRunning(false);
    mixer_->seek(0);
    {
        std::lock_guard<std::mutex> g(streamMu_);
        if (in_) { in_->requestStop(); in_->close(); in_.reset(); }
    }
    stopOutput();
    stopWriter_ = true;
    if (writer_.joinable()) writer_.join();
    recording_ = false;
    recRing_.reset();
    level_ = 0.f;
    if (dropped_ > 0) LOGE("recording dropped %lld samples", (long long)dropped_.load());
    if (writerFailed_) return -1.0;
    return (double)framesWritten_.load() / rate_;
}

namespace {
// Offline render of the live tracks to a stereo PCM16 WAV. `only` empty = the whole mix; otherwise just that track.
// A stem is padded to the full mix length (the same total the mix uses), so stems line up with the mix in a DAW.
// Uses a separate mixer, so the live transport is untouched.
double renderOffline(Mixer& live, int rate, const std::string& only, const std::string& wavPath) {
    live.resetFx();
    const auto snap = live.snapshot();
    Mixer full(rate);                                    // every track, so the total matches the mix exactly
    for (auto& t : snap) full.setTrack(t);
    const int64_t total = full.totalFrames();
    if (total <= 0) return -1.0;
    Mixer off(rate);
    size_t picked = 0;
    for (auto& t : snap) if (only.empty() || t->id == only) { off.setTrack(t); ++picked; }
    if (picked == 0) return -1.0;
    WavWriter w;
    if (!w.open(wavPath, rate, 2)) return -1.0;
    off.setRunning(true);
    std::vector<float> buf(2 * 4096);
    int64_t done = 0;
    while (done < total) {
        const int32_t n = (int32_t)std::min<int64_t>(4096, total - done);
        off.render(buf.data(), n, nullptr);
        if (!w.writeFloat(buf.data(), 2 * (size_t)n)) { w.close(); remove(wavPath.c_str()); live.resetFx(); return -1.0; }
        done += n;
    }
    w.close();
    live.resetFx();
    return (double)total / rate;
}
}  // namespace

double Engine::exportMix(const std::string& wavPath) {
    if (!mixer_) return -1.0;
    return renderOffline(*mixer_, rate_, "", wavPath);
}

double Engine::exportStem(const std::string& trackId, const std::string& wavPath) {
    if (!mixer_ || trackId.empty()) return -1.0;
    return renderOffline(*mixer_, rate_, trackId, wavPath);
}

double Engine::calibrate() {
    if (!mixer_ || recording_ || calibrating_ || mixer_->running()) return -1.0;
    {
        std::lock_guard<std::mutex> g(streamMu_);
        if (openInput() != oboe::Result::OK) { in_.reset(); return -1.0; }
    }
    auto sleepMs = [](int ms) { std::this_thread::sleep_for(std::chrono::milliseconds(ms)); };
    probeNs_ = 0; calHit_ = false; calNoise_ = 0.f;
    calibrating_ = true;
    mixer_->setMonitor(false);
    startOutput();
    if (in_->requestStart() != oboe::Result::OK) {
        calibrating_ = false;
        { std::lock_guard<std::mutex> g(streamMu_); in_->close(); in_.reset(); }
        stopOutput();
        return -1.0;
    }
    sleepMs(400);                                         // learn the room's noise floor
    std::vector<double> ms;
    for (int k = 0; k < 6; k++) {
        calHit_ = false;
        probeArmed_ = true;
        for (int w = 0; w < 120 && !calHit_.load(); w++) sleepMs(5);   // up to 600 ms for the echo
        probeArmed_ = false;
        if (calHit_.load()) {
            double v = (double)(calCaptureNs_.load() - probeNs_.load()) / 1e6;
            if (v > 0.0 && v < 500.0) ms.push_back(v);
        }
        sleepMs(300);                                     // let the click's tail die before the next one
    }
    calibrating_ = false;
    {
        std::lock_guard<std::mutex> g(streamMu_);
        if (in_) { in_->requestStop(); in_->close(); in_.reset(); }
    }
    stopOutput();
    if (ms.size() < 3) return -1.0;
    std::sort(ms.begin(), ms.end());
    double med = ms[ms.size() / 2];
    LOGI("calibrated round trip: %.1f ms from %zu clicks", med, ms.size());
    return med;
}

void Engine::writerLoop(std::string path, int64_t skip) {
    WavWriter w;
    bool ok = w.open(path, rate_, 1);
    if (!ok) writerFailed_ = true;
    std::vector<float> buf(4096);
    for (;;) {
        size_t n = recRing_->read(buf.data(), buf.size());
        if (n == 0) {
            if (stopWriter_.load()) {
                n = recRing_->read(buf.data(), buf.size());   // final drain after the stream has stopped
                if (n == 0) break;
            } else {
                std::this_thread::sleep_for(std::chrono::milliseconds(4));
                continue;
            }
        }
        size_t off = 0;
        if (skip > 0) { off = (size_t)std::min<int64_t>(skip, (int64_t)n); skip -= (int64_t)off; }
        if (ok && n > off && !w.writeFloat(buf.data() + off, n - off)) { writerFailed_ = true; ok = false; }
    }
    framesWritten_ = w.close();
}

}  // namespace onion
