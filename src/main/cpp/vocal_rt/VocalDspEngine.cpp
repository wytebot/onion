#include "VocalDspEngine.h"
#include <algorithm>

namespace vocal {
namespace {
float coef(float seconds) { return std::exp(-1.f / (seconds * kRate)); }
float toDb(float x) { return 20.f * std::log10(x + 1e-9f); }
float fromDb(float db) { return std::pow(10.f, db * 0.05f); }
float omega(float f) { return 6.2831853f * f / kRate; }
void set(Biquad& s, float b0, float b1, float b2, float a0, float a1, float a2) {
    s.b0 = b0 / a0; s.b1 = b1 / a0; s.b2 = b2 / a0; s.a1 = a1 / a0; s.a2 = a2 / a0;
    s.z1 = s.z2 = 0;
}
}

void Biquad::highPass(float f, float q) {
    const float c = std::cos(omega(f)), al = std::sin(omega(f)) / (2 * q);
    set(*this, (1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al);
}
void Biquad::peak(float f, float q, float db) {
    const float c = std::cos(omega(f)), al = std::sin(omega(f)) / (2 * q), A = std::pow(10.f, db / 40);
    set(*this, 1 + al * A, -2 * c, 1 - al * A, 1 + al / A, -2 * c, 1 - al / A);
}
void Biquad::highShelf(float f, float q, float db) {
    const float c = std::cos(omega(f)), A = std::pow(10.f, db / 40);
    const float s = std::sqrt(A) * std::sin(omega(f)) / q;
    set(*this, A * ((A + 1) + (A - 1) * c + s), -2 * A * ((A - 1) + (A + 1) * c),
        A * ((A + 1) + (A - 1) * c - s), (A + 1) - (A - 1) * c + s,
        2 * ((A - 1) - (A + 1) * c), (A + 1) - (A - 1) * c - s);
}

void Expander::reset() { delay_.fill(0); pos_ = 0; env_ = 0; gainDb_ = 0; }
float Expander::process(float x) {
    static const float hold = coef(0.020f), att = coef(0.010f / 2.2f), rel = coef(0.200f / 2.2f);
    env_ = std::max(std::fabs(x), env_ * hold);   // peak detector on the undelayed signal
    const float target = std::max(-24.f, std::min(0.f, toDb(env_) + 45.f));   // 2:1, max 24 dB cut
    const float k = target > gainDb_ ? att : rel;
    gainDb_ = target + k * (gainDb_ - target);
    const float y = delay_[pos_];
    delay_[pos_] = x;
    pos_ = (pos_ + 1) % (int)delay_.size();
    return y * fromDb(gainDb_);
}

void Compressor::reset() { win_.fill(0); sum_ = 0; pos_ = 0; grDb_ = 0; }
float Compressor::process(float x, float ratio, float knee) {
    static const float att = coef(0.020f), rel = coef(0.080f);
    const float sq = x * x;
    sum_ += (double)sq - (double)win_[pos_];
    win_[pos_] = sq;
    pos_ = (pos_ + 1) % (int)win_.size();
    const float rms = std::sqrt((float)std::max(sum_, 0.0) / win_.size());
    const float over = toDb(rms) + 24.f;   // threshold -24 dBFS
    const float slope = 1.f - 1.f / ratio;
    float want = 0;
    if (over >= knee / 2) want = slope * over;
    else if (over > -knee / 2) want = slope * (over + knee / 2) * (over + knee / 2) / (2 * knee);
    const float k = want > grDb_ ? att : rel;
    grDb_ = want + k * (grDb_ - want);
    return x * fromDb(3.f - grDb_);
}

void Reverb::reset() {
    static const int combLen[4] = {1687, 1601, 2053, 2251}, apLen[2] = {347, 113};
    pre_.fill(0); prePos_ = 0;
    for (int c = 0; c < 2; ++c) {
        for (int i = 0; i < 4; ++i) {
            Line& l = comb_[c][i]; l = Line{};
            l.len = combLen[i] + c * 37;
            l.g = std::pow(10.f, -3.f * l.len / (0.8f * kRate));   // RT60 = 0.8 s
        }
        for (int i = 0; i < 2; ++i) { Line& l = ap_[c][i]; l = Line{}; l.len = apLen[i] + c * 23; l.g = 0.5f; }
    }
}
void Reverb::process(float x, float& left, float& right) {
    const float d = pre_[prePos_];
    pre_[prePos_] = x;
    prePos_ = (prePos_ + 1) % (int)pre_.size();
    float out[2];
    for (int c = 0; c < 2; ++c) {
        float sum = 0;
        for (Line& l : comb_[c]) {
            const float y = l.buf[l.pos];
            l.lp = y * 0.7f + l.lp * 0.3f;   // damping
            l.buf[l.pos] = d + l.lp * l.g;
            l.pos = (l.pos + 1) % l.len;
            sum += y;
        }
        sum *= 0.25f;
        for (Line& l : ap_[c]) {
            const float y = l.buf[l.pos], v = sum + l.g * y;
            l.buf[l.pos] = v;
            l.pos = (l.pos + 1) % l.len;
            sum = y - l.g * v;
        }
        out[c] = sum;
    }
    left = out[0]; right = out[1];
}

void VocalChain::reset() {
    hp_.highPass(90, 0.7071f);
    box_.peak(300, 1.2f, -3);
    air_.highShelf(4500, 0.7071f, 2.5f);
    gate_.reset(); comp_.reset(); verb_.reset();
    macro_ = smoothnessMacro.load(std::memory_order_relaxed);
    fade_ = 0;
}
void VocalChain::process(const float* in, int inFrames, float* out, int outFrames) {
    const float target = smoothnessMacro.load(std::memory_order_relaxed);
    for (int i = 0; i < outFrames; ++i) {
        macro_ += 0.001f * (target - macro_);   // about 20 ms glide, no zipper noise
        float x = i < inFrames && std::isfinite(in[i]) ? in[i] : 0.f;
        x = air_.tick(box_.tick(gate_.process(hp_.tick(x))));
        x = comp_.process(x, 1.5f + 2.5f * macro_, 4.f + 5.f * macro_);
        float l, r;
        verb_.process(x, l, r);
        const float wet = 0.15f * macro_;
        fade_ = std::min(1.f, fade_ + 1.f / 960);   // 20 ms start fade
        const float wetOut[2] = {l, r};
        for (int c = 0; c < 2; ++c) {
            float y = (x * (1 - wet) + wetOut[c] * wet) * fade_;
            const float a = std::fabs(y);   // safety soft clip above 0.8
            if (a > 0.8f) y = std::copysign(0.8f + 0.18f * std::tanh((a - 0.8f) / 0.18f), y);
            out[2 * i + c] = y;
        }
    }
}

#ifdef __ANDROID__
bool VocalDspEngine::start(bool unprocessedSupported) {
    shutdown();
    chain_.reset();
    oboe::AudioStreamBuilder ob;
    ob.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::Float)->setFormatConversionAllowed(true)
        ->setChannelCount(2)->setChannelConversionAllowed(true)
        ->setSampleRate(kRate)
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->setFramesPerDataCallback(192)
        ->setDataCallback(this);
    if (ob.openStream(out_) != oboe::Result::OK) return false;

    auto openInput = [&](oboe::InputPreset preset) {
        oboe::AudioStreamBuilder ib(ob);
        ib.setDirection(oboe::Direction::Input)->setChannelCount(1)
            ->setDataCallback(static_cast<oboe::AudioStreamDataCallback*>(nullptr))->setFramesPerDataCallback(oboe::kUnspecified)
            ->setBufferCapacityInFrames(out_->getBufferCapacityInFrames() * 2)
            ->setInputPreset(preset);
        return ib.openStream(in_) == oboe::Result::OK;
    };
    if (!(unprocessedSupported && openInput(oboe::InputPreset::Unprocessed)) &&
        !openInput(oboe::InputPreset::VoiceRecognition)) { shutdown(); return false; }

    out_->setBufferSizeInFrames(std::max(out_->getFramesPerBurst() * 2, 384));
    setSharedInputStream(in_);
    setSharedOutputStream(out_);
    if (oboe::FullDuplexStream::start() != oboe::Result::OK) { shutdown(); return false; }
    return true;
}
void VocalDspEngine::shutdown() {
    if (out_) { out_->stop(); out_->close(); }   // callback ends before input closes
    if (in_) { in_->stop(); in_->close(); }
    out_.reset(); in_.reset();
}
void VocalDspEngine::setSmoothness(float v) {
    if (std::isfinite(v)) chain_.smoothnessMacro.store(std::clamp(v, 0.f, 1.f), std::memory_order_relaxed);
}
oboe::DataCallbackResult VocalDspEngine::onBothStreamsReady(const void* in, int inFrames,
                                                            void* out, int outFrames) {
#if defined(__aarch64__)
    uint64_t fpcr;   // flush denormals so reverb tails cannot spike the CPU
    asm volatile("mrs %0, fpcr" : "=r"(fpcr));
    asm volatile("msr fpcr, %0" : : "r"(fpcr | (1ULL << 24)));
#endif
    chain_.process(static_cast<const float*>(in), inFrames, static_cast<float*>(out), outFrames);
    return oboe::DataCallbackResult::Continue;
}
#endif
}  // namespace vocal
