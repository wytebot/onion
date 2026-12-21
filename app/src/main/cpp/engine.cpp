#include "engine.h"
#include "loudness.h"
#include <android/log.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <vector>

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

class Engine::InCb : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    explicit InCb(Engine* e) : e_(e) {}
    oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* data, int32_t n) override {
        return e_->onIn(static_cast<const float*>(data), n);
    }
    // Runs on Oboe's error thread (never the audio thread): Bluetooth/USB unplug, call pre-emption, route change.
    void onErrorAfterClose(oboe::AudioStream* s, oboe::Result r) override { e_->onInError(s, r); }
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

bool Engine::openOutput(bool lowLatency) {
    oboe::AudioStreamBuilder b;
    b.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(lowLatency ? oboe::SharingMode::Exclusive : oboe::SharingMode::Shared)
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
    if (r != oboe::Result::OK && !lowLatency) {
        // Playback only: a device that refuses a shared low-latency stream still plays on the default power-saving path.
        LOGE("open shared output failed (%s); retrying with default performance mode", oboe::convertToText(r));
        out_.reset();
        b.setPerformanceMode(oboe::PerformanceMode::None);
        r = b.openStream(out_);
    }
    if (r != oboe::Result::OK) { LOGE("open output failed: %s", oboe::convertToText(r)); out_.reset(); return false; }
    if (rate_ == 0) rate_ = out_->getSampleRate();
    outLowLatency_ = lowLatency;
    int bufFrames = outputBufferFrames(lowLatency, out_->getFramesPerBurst(), out_->getSampleRate());
    // A shared stream (earpiece, many headsets, any device that refuses exclusive) is mixed by the system with other audio.
    // Two bursts is too little slack there: it underruns into clicks, which is the glitch heard on the live monitor.
    if (out_->getSharingMode() == oboe::SharingMode::Shared) bufFrames = std::max(bufFrames, std::max(out_->getFramesPerBurst() * 4, out_->getSampleRate() / 100));
    out_->setBufferSizeInFrames(bufFrames);
    LOGI("output: %d Hz, burst %d, buffer %d, %s, api %s", out_->getSampleRate(), out_->getFramesPerBurst(), out_->getBufferSizeInFrames(),
         lowLatency ? "low latency (recording)" : "playback buffer", oboe::convertToText(out_->getAudioApi()));
    return true;
}

bool Engine::ensureOutputMode(bool lowLatency) {
    std::lock_guard<std::mutex> g(streamMu_);
    if (out_ && outLowLatency_ == lowLatency) return true;
    if (out_) { out_->requestStop(); out_->close(); out_.reset(); }
    outStarted_ = false;
    if (openOutput(lowLatency)) return true;
    if (lowLatency) {
        // Some devices refuse an exclusive low-latency output while an exclusive input is open. Without a fallback
        // the callback never runs, so neither the beat nor the live monitor makes any sound.
        LOGE("exclusive low-latency output refused; falling back to shared output");
        return openOutput(false);
    }
    return false;
}

bool Engine::init() {
    outCb_ = std::make_shared<OutCb>(this);
    inCb_ = std::make_shared<InCb>(this);
    std::lock_guard<std::mutex> g(streamMu_);
    if (!openOutput(false)) return false;     // playback buffer until a recording or calibration asks for low latency
    mixer_ = std::make_unique<Mixer>(rate_);
    mixer_->startPager();                    // keeps the next seconds of every mapped track resident, off the audio thread
    return true;
}

std::string Engine::info() const {
    if (!out_) return "Oboe (no output)";
    return std::string("Oboe · ") + oboe::convertToText(out_->getAudioApi()) + " · " + std::to_string(rate_) + " Hz · burst " + std::to_string(out_->getFramesPerBurst());
}

int Engine::outputDeviceId() {
    std::lock_guard<std::mutex> g(streamMu_);
    return out_ ? out_->getDeviceId() : 0;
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
    t->volume = std::isfinite(vol) ? std::max(0.f, std::min(kTrackGainMaxLinear, vol)) : 1.f;
    t->pan = std::isfinite(pan) ? std::max(-1.f, std::min(1.f, pan)) : 0.f;
    t->mute = mute; t->solo = solo;
    t->offsetFrames = (int64_t)offsetMs * rate_ / 1000;
    mixer_->setTrack(std::move(t));
    return true;
}

float Engine::setAutoLevel(const std::string& id, float targetDb) {
    if (!mixer_) return 0.f;
    auto t = mixer_->find(id);
    if (!t || !t->data) return 0.f;
    const float g = autoLevelGain(measurePcm16(t->data, t->frames, t->channels, rate_), targetDb);
    t->autoGain.store(g, std::memory_order_relaxed);
    return 20.f * std::log10(g);
}

void Engine::updateTrack(const std::string& id, float vol, float pan, bool mute, bool solo, int offsetMs) {
    if (!mixer_) return;
    auto t = mixer_->find(id);
    if (!t) return;
    t->volume = std::isfinite(vol) ? std::max(0.f, std::min(kTrackGainMaxLinear, vol)) : 1.f;
    t->pan = std::isfinite(pan) ? std::max(-1.f, std::min(1.f, pan)) : 0.f;
    t->mute = mute; t->solo = solo;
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
    t->automationOn = enabled; t->automationStart = std::max(0.f, std::min(kFaderMaxLinear, start)); t->automationEnd = std::max(0.f, std::min(kFaderMaxLinear, end));
}

void Engine::setFx(const std::string& trackId, const std::string& key, bool enabled, float amount, float mixPercent, const std::string& preset) {
    if (!mixer_) return;
    auto t = mixer_->find(trackId);
    if (t && t->fx) { t->fx->set(key, enabled, amount, mixPercent, preset); mixer_->refreshTotal(); }
}

void Engine::removeTrack(const std::string& id) { if (mixer_) mixer_->removeTrack(id); }

void Engine::startOutput() {
    std::lock_guard<std::mutex> g(streamMu_);
    if (!out_ && !openOutput(outLowLatency_)) return;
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
    ensureOutputMode(monIdle_.load());    // after a take the stream is still low-latency; playback wants the bigger buffer (unless the live monitor needs the short one)
    mixer_->prefetch();
    mixer_->resetFx();
    mixer_->setRunning(true);
    startOutput();
    return outStarted_;
}

void Engine::pause() { if (mixer_) { mixer_->setRunning(false); if (!monIdle_.load()) stopOutput(); } }

void Engine::stop() {
    if (recording_) { stopRecord(); return; }
    if (mixer_) { mixer_->setRunning(false); mixer_->seek(0); if (!monIdle_.load()) stopOutput(); }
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
    // Instant attack, ~120 ms release measured in frames, so the meter behaves the same for any buffer size.
    const float cur = level_.load(std::memory_order_relaxed);
    const float rel = std::exp(-(float)n / ((float)rate_ * 0.12f));
    level_.store(pk > cur ? pk : cur * rel, std::memory_order_relaxed);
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
    if (!openOutput(outLowLatency_)) { outStarted_ = false; mixer_->setRunning(false); return; }
    if (outStarted_) out_->requestStart();
}

oboe::Result Engine::openInput() {
    auto open = [&](oboe::InputPreset preset, oboe::SharingMode sharing) {
        oboe::AudioStreamBuilder b;
        b.setDirection(oboe::Direction::Input)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(sharing)
            ->setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(oboe::ChannelCount::Mono)
            ->setSampleRate(rate_)
            ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
            ->setFormatConversionAllowed(true)
            ->setChannelConversionAllowed(true)
            ->setInputPreset(preset)
            ->setDataCallback(inCb_)
            ->setErrorCallback(inCb_);
        return b.openStream(in_);
    };
    oboe::Result r = open(oboe::InputPreset::Unprocessed, oboe::SharingMode::Exclusive);
    // VoiceRecognition is Android's least-processed fallback; Generic may add the phone's own gain control or noise suppression.
    if (r != oboe::Result::OK) r = open(oboe::InputPreset::VoiceRecognition, oboe::SharingMode::Exclusive);
    if (r != oboe::Result::OK) r = open(oboe::InputPreset::Generic, oboe::SharingMode::Exclusive);
    if (r != oboe::Result::OK) {
        LOGE("exclusive input refused (%s); retrying shared", oboe::convertToText(r));
        r = open(oboe::InputPreset::VoiceRecognition, oboe::SharingMode::Shared);
        if (r != oboe::Result::OK) r = open(oboe::InputPreset::Generic, oboe::SharingMode::Shared);
    }
    return r;
}

bool Engine::startRecord(const std::string& path, bool monitor, double startSec) {
    std::lock_guard<std::mutex> rg(recMu_);
    if (!mixer_ || recording_) return false;
    stopMonitorLocked();                 // the take opens its own input; monitoring continues through it
    inputLost_ = false; lostSeconds_ = 0.0;
    recRing_ = std::make_unique<SpscRing>((size_t)rate_ * 4);   // 4 s of headroom for the disk writer
    stopWriter_ = false; writerFailed_ = false; framesWritten_ = 0; dropped_ = 0; level_ = 0.f;
    setMonitor(monitor);

    {
        std::lock_guard<std::mutex> g(streamMu_);
        oboe::Result r = openInput();
        if (r != oboe::Result::OK) { LOGE("open input failed: %s", oboe::convertToText(r)); in_.reset(); recRing_.reset(); return false; }
    }

    // Recording and monitoring get the shortest buffer (exclusive stream). Done before the writer thread starts, because
    // resolveTrim() measures the output stream that is open then.
    if (!ensureOutputMode(true)) LOGE("no output stream during recording: beat and monitor will be silent");
    // Head trim is resolved on the writer thread once the streams report timestamps (see resolveTrim()).
    trimFrames_ = 0;
    writer_ = std::thread(&Engine::writerLoop, this, path);

    mixer_->seek((int64_t)(std::max(0.0, startSec) * rate_));   // the beat and the other layers play from the playhead, not from 0
    mixer_->prefetch();
    mixer_->setRecording(true);
    mixer_->setRunning(true);
    recording_ = true;
    startOutput();
    oboe::Result r = in_->requestStart();
    if (r != oboe::Result::OK) { LOGE("start input: %s", oboe::convertToText(r)); finishRecordLocked(); return false; }
    return true;
}

double Engine::finishRecordLocked() {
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

bool Engine::startMonitor() {
    std::lock_guard<std::mutex> rg(recMu_);
    if (!mixer_) return false;
    if (recording_) return true;         // a take is running: its own input already feeds the monitor
    if (monIdle_) return true;
    {
        std::lock_guard<std::mutex> g(streamMu_);
        if (in_) { in_->requestStop(); in_->close(); in_.reset(); }
        oboe::Result r = openInput();
        if (r != oboe::Result::OK) { LOGE("open input for monitor failed: %s", oboe::convertToText(r)); in_.reset(); return false; }
    }
    level_ = 0.f;
    if (!mixer_->running()) ensureOutputMode(true);   // shortest output buffer; never reopened under a running beat
    mixer_->setIdleMonitor(true);
    setMonitor(true);
    monIdle_ = true;
    startOutput();
    oboe::Result r = in_->requestStart();
    if (r != oboe::Result::OK) { LOGE("start monitor input: %s", oboe::convertToText(r)); stopMonitorLocked(); return false; }
    return true;
}

void Engine::stopMonitorLocked() {
    if (!monIdle_) return;
    monIdle_ = false;
    mixer_->setIdleMonitor(false);
    setMonitor(false);
    {
        std::lock_guard<std::mutex> g(streamMu_);
        if (in_) { in_->requestStop(); in_->close(); in_.reset(); }
    }
    level_ = 0.f;
    if (!mixer_->running()) stopOutput();
}

void Engine::stopMonitor() {
    std::lock_guard<std::mutex> g(recMu_);
    stopMonitorLocked();
}

double Engine::stopRecord() {
    std::lock_guard<std::mutex> g(recMu_);
    if (!recording_) {
        // A lost input already finalised the take; hand its length to the caller once.
        if (inputLost_.exchange(false)) return lostSeconds_.load();
        return -1.0;
    }
    return finishRecordLocked();
}

void Engine::onInError(oboe::AudioStream* s, oboe::Result r) {
    if (shuttingDown_) return;
    std::lock_guard<std::mutex> g(recMu_);
    if (!recording_) {
        if (monIdle_) {   // the mic dropped while only monitoring: switch it off cleanly; Kotlin sees monitorActive() go false
            {
                std::lock_guard<std::mutex> sg(streamMu_);
                if (in_.get() != s) return;
            }
            LOGE("input stream lost while monitoring (%s)", oboe::convertToText(r));
            stopMonitorLocked();
        }
        return;
    }
    {   // ignore a late error from a stream that has already been replaced or closed on purpose
        std::lock_guard<std::mutex> sg(streamMu_);
        if (in_.get() != s) return;
    }
    LOGE("input stream lost mid-take (%s); finalising the recording", oboe::convertToText(r));
    const double secs = finishRecordLocked();
    lostSeconds_ = secs;
    inputLost_ = true;       // recording_ is now false; Kotlin sees this flag and calls stopRecord() to collect the take
}

double Engine::calibrate() {
    if (mixer_) stopMonitor();           // the probe needs the microphone to itself
    if (!mixer_ || recording_ || calibrating_ || mixer_->running()) return -1.0;
    {
        std::lock_guard<std::mutex> g(streamMu_);
        if (openInput() != oboe::Result::OK) { in_.reset(); return -1.0; }
    }
    auto sleepMs = [](int ms) { std::this_thread::sleep_for(std::chrono::milliseconds(ms)); };
    probeNs_ = 0; calHit_ = false; calNoise_ = 0.f;
    calibrating_ = true;
    mixer_->setMonitor(false);
    ensureOutputMode(true);               // the probe measures the low-latency path a take will use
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

void Engine::resolveTrim() {
    std::shared_ptr<oboe::AudioStream> o, i;
    { std::lock_guard<std::mutex> g(streamMu_); o = out_; i = in_; }
    TrimInput t;
    t.rate = rate_;
    t.calibratedMs = latencyMs_.load();
    t.routeExtraMs = routeExtraMs_.load();
    if (o) { t.outBufferFrames = o->getBufferSizeInFrames(); t.outBurstFrames = o->getFramesPerBurst(); }
    if (i) { t.inBufferFrames = i->getBufferSizeInFrames(); t.inBurstFrames = i->getFramesPerBurst(); }
    if (t.calibratedMs < 0.0 && o && i) {
        // Timestamps only exist once both streams run; sample a few times and take the median, give up after ~500 ms.
        std::vector<double> om, im;
        const auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(500);
        while (std::chrono::steady_clock::now() < deadline && !stopWriter_.load() && (om.size() < 5 || im.size() < 5)) {
            auto ro = o->calculateLatencyMillis();
            auto ri = i->calculateLatencyMillis();
            if (ro.error() == oboe::Result::OK && plausibleLatencyMs(ro.value()) && om.size() < 5) om.push_back(ro.value());
            if (ri.error() == oboe::Result::OK && plausibleLatencyMs(ri.value()) && im.size() < 5) im.push_back(ri.value());
            std::this_thread::sleep_for(std::chrono::milliseconds(8));
        }
        auto med = [](std::vector<double>& v) { if (v.size() < 3) return -1.0; std::sort(v.begin(), v.end()); return v[v.size() / 2]; };
        t.outMeasuredMs = med(om); t.inMeasuredMs = med(im);
    }
    const TrimResult r = estimateTrim(t);
    lastTrimMs_.store(r.ms);
    trimFrames_.store(trimFrames(r.ms, rate_), std::memory_order_relaxed);
    LOGI("record trim %.1f ms (%s, route extra %.0f ms)", r.ms, r.calibrated ? "calibrated" : r.measured ? "stream timestamps" : "buffer estimate", t.routeExtraMs);
}

void Engine::writerLoop(std::string path) {
    WavWriter w;
    bool ok = w.open(path, rate_, 1);
    if (!ok) writerFailed_ = true;
    resolveTrim();
    int64_t skip = trimFrames_.load(std::memory_order_relaxed);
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
