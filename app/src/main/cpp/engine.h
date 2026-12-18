#pragma once
#include <atomic>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <oboe/Oboe.h>
#include "mixer.h"

namespace onion {

class Engine {
public:
    Engine();
    ~Engine();
    bool init();                         // opens the output stream (does not start it)
    std::string info() const;

    bool setTrack(const std::string& id, const std::string& path, float vol, float pan, bool mute, bool solo, int offsetMs);
    void updateTrack(const std::string& id, float vol, float pan, bool mute, bool solo, int offsetMs);
    void setClipEdit(const std::string& id, int trimStartMs, int trimEndMs, int fadeInMs, int fadeOutMs);
    void setAutomation(const std::string& id, bool enabled, float start, float end);
    void removeTrack(const std::string& id);
    void setFx(const std::string& trackId, const std::string& key, bool enabled, float amount, float mixPercent, const std::string& preset);

    bool play();
    void pause();
    void stop();
    void seek(double sec);
    bool startRecord(const std::string& path, bool monitor);
    double stopRecord();                 // seconds written, or -1 on failure
    double exportMix(const std::string& wavPath);   // blocking offline render of all tracks to a stereo PCM16 WAV; seconds or -1
    double exportStem(const std::string& trackId, const std::string& wavPath);   // one track alone, full mix length; seconds or -1
    double calibrate();                  // blocking (~2 s): measured output+input round trip in ms, or -1 (needs speaker->mic path)

    double positionSec() const;
    float inputLevel() const { return level_.load(); }
    bool running();                      // also parks the output stream once playback has ended
    void setMetronome(bool on, int bpm) { if (mixer_) mixer_->setMetronome(on, bpm); }
    void setMonitor(bool on) { if (mixer_) mixer_->setMonitor(on); monitor_.store(on); }
    void setLatencyMs(double ms) { latencyMs_.store(ms); }  // <0 = automatic estimate

    // Called from Oboe threads.
    oboe::DataCallbackResult onOut(float* data, int32_t frames);
    oboe::DataCallbackResult onIn(const float* data, int32_t frames);
    void onOutError(oboe::Result r);

private:
    class OutCb;
    class InCb;
    bool openOutput();
    oboe::Result openInput();            // caller holds streamMu_
    void startOutput();
    void stopOutput();
    void writerLoop(std::string path, int64_t skipFrames);

    std::mutex streamMu_;
    std::shared_ptr<oboe::AudioStream> out_, in_;
    std::shared_ptr<OutCb> outCb_;
    std::shared_ptr<InCb> inCb_;
    std::unique_ptr<Mixer> mixer_;
    int rate_ = 0;
    bool outStarted_ = false;

    SpscRing monRing_{1 << 16};
    std::unique_ptr<SpscRing> recRing_;
    std::thread writer_;
    std::atomic<bool> stopWriter_{false}, writerFailed_{false}, recording_{false}, monitor_{false}, shuttingDown_{false};
    std::atomic<int64_t> framesWritten_{0}, dropped_{0};
    std::atomic<float> level_{0.f};
    std::atomic<double> latencyMs_{-1.0};

    // Calibration probe (see calibrate()).
    std::atomic<bool> calibrating_{false}, probeArmed_{false}, calHit_{false};
    std::atomic<int64_t> probeNs_{0}, calCaptureNs_{0};
    std::atomic<float> calNoise_{0.f};
    int probePos_ = -1;                  // output-callback thread only
};

}  // namespace onion
