#pragma once
#include <atomic>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <oboe/Oboe.h>
#include "mixer.h"
#include "latency.h"

namespace onion {

class Engine {
public:
    Engine();
    ~Engine();
    bool init();                         // opens the output stream (does not start it)
    int sampleRate() const { return rate_; }   // output rate; offline renders use it so WAV mapping matches live
    std::string info() const;
    int outputDeviceId();

    bool setTrack(const std::string& id, const std::string& path, float vol, float pan, bool mute, bool solo, int offsetMs);
    void updateTrack(const std::string& id, float vol, float pan, bool mute, bool solo, int offsetMs);
    /** Loader thread, after setTrack: measures the track's loudness and sets its constant lift toward targetDb (dBFS RMS). Returns the lift in dB. */
    float setAutoLevel(const std::string& id, float targetDb);
    void setKeyBlend(float s, int mask) { if (mixer_) mixer_->setKeyBlend(s, mask); }
    void setBalance(const std::string& id, bool on) { if (mixer_) if (auto t = mixer_->find(id)) t->balance.store(on); }
    void setStudioMic(const std::string& id, bool on) { if (mixer_) if (auto t = mixer_->find(id)) t->studio.store(on); }
    void setClipEdit(const std::string& id, int trimStartMs, int trimEndMs, int fadeInMs, int fadeOutMs);
    void setAutomation(const std::string& id, bool enabled, float start, float end);
    void removeTrack(const std::string& id);
    void setFx(const std::string& trackId, const std::string& key, bool enabled, float amount, float mixPercent, const std::string& preset);

    bool play();
    void pause();
    void stop();
    void seek(double sec);
    /** Starts a take with the transport (and the beat) at [startSec], so a take can begin at the playhead and punch in over a lane. */
    bool startRecord(const std::string& path, bool monitor, double startSec = 0.0);
    double stopRecord();                 // seconds written, or -1 on failure
    double calibrate();                  // blocking (~2 s): measured output+input round trip in ms, or -1 (needs speaker->mic path)

    double positionSec() const;
    float inputLevel() const { return level_.load(); }
    bool running();                      // also parks the output stream once playback has ended
    void setMetronome(bool on, int bpm) { if (mixer_) mixer_->setMetronome(on, bpm); }
    void setMonitor(bool on) { if (mixer_) mixer_->setMonitor(on); monitor_.store(on); }
    void setMonitorTune(float s, int mask) { if (mixer_) mixer_->setMonitorTune(s, mask); }
    void setMonitorShift(float st) { if (mixer_) mixer_->setMonitorShift(st); }
    void setMonitorVolume(float v) { if (mixer_) mixer_->setMonitorVolume(v); }
    void setSonicProfile(int profile, float strength) { if (mixer_) mixer_->setSonicProfile(profile, strength); }
    /** Live monitoring with no take running: opens the mic only to feed the headphones (through the monitor effects). Blocking: call off the main thread. */
    bool startMonitor();
    void stopMonitor();
    bool monitorActive() const { return monIdle_.load(); }
    /** Any thread. Effect settings for the live monitor chain. */
    void setMonitorFx(const std::string& key, bool enabled, float amount, float mixPercent, const std::string& preset) { if (mixer_) mixer_->setMonitorFx(key, enabled, amount, mixPercent, preset); }
    void setLatencyMs(double ms) { latencyMs_.store(ms); }  // <0 = automatic estimate
    void setRouteExtraMs(double ms) { routeExtraMs_.store(ms); }   // Bluetooth codec allowance for the active output route
    double lastTrimMs() const { return lastTrimMs_.load(); }

    // Called from Oboe threads.
    oboe::DataCallbackResult onOut(float* data, int32_t frames);
    oboe::DataCallbackResult onIn(const float* data, int32_t frames);
    void onOutError(oboe::Result r);
    void onInError(oboe::AudioStream* s, oboe::Result r);   // mic stream lost mid-take: finalise the WAV, flag it for Kotlin
    bool inputLost() const { return inputLost_.load(); }       // a take was ended by a lost input and is waiting for stopRecord()

private:
    class OutCb;
    class InCb;
    bool openOutput(bool lowLatency);    // caller holds streamMu_
    bool ensureOutputMode(bool lowLatency);   // reopens the output if its mode differs; only while the transport is stopped
    oboe::Result openInput();            // caller holds streamMu_
    double finishRecordLocked();         // caller holds recMu_ and recording_ is true
    void stopMonitorLocked();            // caller holds recMu_
    void startOutput();
    void stopOutput();
    void writerLoop(std::string path);
    void resolveTrim();                  // writer thread: measures stream latency, then publishes the head trim

    std::mutex recMu_;                   // serialises start/stop/lost-input handling (never taken on audio threads); order: recMu_ then streamMu_
    std::mutex streamMu_;
    std::shared_ptr<oboe::AudioStream> out_, in_;
    std::shared_ptr<OutCb> outCb_;
    std::shared_ptr<InCb> inCb_;
    std::unique_ptr<Mixer> mixer_;
    int rate_ = 0;
    bool outStarted_ = false;
    bool outLowLatency_ = false;         // mode the current output stream was opened in (guarded by streamMu_)

    SpscRing monRing_{1 << 16};
    std::unique_ptr<SpscRing> recRing_;
    std::thread writer_;
    std::atomic<bool> stopWriter_{false}, writerFailed_{false}, recording_{false}, monitor_{false}, monIdle_{false}, shuttingDown_{false};
    std::atomic<int64_t> framesWritten_{0}, dropped_{0};
    std::atomic<float> level_{0.f};
    std::atomic<double> latencyMs_{-1.0}, routeExtraMs_{0.0}, lastTrimMs_{0.0};
    std::atomic<int64_t> trimFrames_{0};
    std::atomic<bool> inputLost_{false};
    std::atomic<double> lostSeconds_{0.0};

    // Calibration probe (see calibrate()).
    std::atomic<bool> calibrating_{false}, probeArmed_{false}, calHit_{false};
    std::atomic<int64_t> probeNs_{0}, calCaptureNs_{0};
    std::atomic<float> calNoise_{0.f};
    int probePos_ = -1;                  // output-callback thread only
};

}  // namespace onion
