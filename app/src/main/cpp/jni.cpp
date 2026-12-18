#include <jni.h>
#include <string>
#include "engine.h"
#include "vocal.h"
#include "mp3.h"

using onion::Engine;

namespace {
inline Engine* E(jlong h) { return reinterpret_cast<Engine*>(h); }
std::string str(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}
}  // namespace

#define FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_dfox_onion_audio_NativeBridge_##name

FN(jlong, nCreate)(JNIEnv*, jobject) {
    auto* e = new Engine();
    if (!e->init()) { delete e; return 0; }
    return reinterpret_cast<jlong>(e);
}
FN(void, nDestroy)(JNIEnv*, jobject, jlong h) { delete E(h); }
FN(jstring, nInfo)(JNIEnv* env, jobject, jlong h) { return env->NewStringUTF(E(h)->info().c_str()); }

FN(jboolean, nSetTrack)(JNIEnv* env, jobject, jlong h, jstring id, jstring path, jfloat vol, jfloat pan, jboolean mute, jboolean solo, jint offsetMs) {
    return E(h)->setTrack(str(env, id), str(env, path), vol, pan, mute, solo, offsetMs);
}
FN(void, nUpdateTrack)(JNIEnv* env, jobject, jlong h, jstring id, jfloat vol, jfloat pan, jboolean mute, jboolean solo, jint offsetMs) {
    E(h)->updateTrack(str(env, id), vol, pan, mute, solo, offsetMs);
}
FN(void, nSetAutomation)(JNIEnv* env, jobject, jlong h, jstring id, jboolean on, jfloat start, jfloat end) { E(h)->setAutomation(str(env, id), on, start, end); }
FN(void, nSetClipEdit)(JNIEnv* env, jobject, jlong h, jstring id, jint ts, jint te, jint fi, jint fo) { E(h)->setClipEdit(str(env, id), ts, te, fi, fo); }
FN(void, nRemoveTrack)(JNIEnv* env, jobject, jlong h, jstring id) { E(h)->removeTrack(str(env, id)); }

FN(jboolean, nPlay)(JNIEnv*, jobject, jlong h) { return E(h)->play(); }
FN(void, nPause)(JNIEnv*, jobject, jlong h) { E(h)->pause(); }
FN(void, nStop)(JNIEnv*, jobject, jlong h) { E(h)->stop(); }
FN(void, nSeek)(JNIEnv*, jobject, jlong h, jfloat sec) { E(h)->seek(sec); }
FN(jboolean, nStartRecord)(JNIEnv* env, jobject, jlong h, jstring path, jboolean monitor) { return E(h)->startRecord(str(env, path), monitor); }
FN(jfloat, nStopRecord)(JNIEnv*, jobject, jlong h) { return (jfloat)E(h)->stopRecord(); }

FN(jfloat, nPosition)(JNIEnv*, jobject, jlong h) { return (jfloat)E(h)->positionSec(); }
FN(jfloat, nInputLevel)(JNIEnv*, jobject, jlong h) { return E(h)->inputLevel(); }
FN(jboolean, nIsRunning)(JNIEnv*, jobject, jlong h) { return E(h)->running(); }
FN(void, nSetMetronome)(JNIEnv*, jobject, jlong h, jboolean on, jint bpm) { E(h)->setMetronome(on, bpm); }
FN(void, nSetMonitor)(JNIEnv*, jobject, jlong h, jboolean on) { E(h)->setMonitor(on); }
FN(void, nSetLatencyMs)(JNIEnv*, jobject, jlong h, jfloat ms) { E(h)->setLatencyMs(ms); }
FN(jfloat, nCalibrate)(JNIEnv*, jobject, jlong h) { return (jfloat)E(h)->calibrate(); }
FN(jboolean, nMp3Available)(JNIEnv*, jobject) { return onion::mp3Available() ? JNI_TRUE : JNI_FALSE; }
// Blocking: encodes a 16-bit WAV render to MP3 at kbps (128/192/256/320). Returns false if the build has no encoder.
FN(jboolean, nEncodeMp3)(JNIEnv* env, jobject, jstring src, jstring dst, jint kbps) {
    return onion::encodeMp3(str(env, src), str(env, dst), (int)kbps) ? JNI_TRUE : JNI_FALSE;
}
FN(jfloat, nExportMix)(JNIEnv* env, jobject, jlong h, jstring path) { return (jfloat)E(h)->exportMix(str(env, path)); }
FN(jfloat, nExportStem)(JNIEnv* env, jobject, jlong h, jstring trackId, jstring path) { return (jfloat)E(h)->exportStem(str(env, trackId), str(env, path)); }
FN(void, nSetFx)(JNIEnv* env, jobject, jlong h, jstring id, jstring key, jboolean on, jfloat amount, jfloat mix, jstring preset) { E(h)->setFx(str(env, id), str(env, key), on, amount, mix, str(env, preset)); }

// Offline vocal tools. op: 0 polish(a=clean b=power c=width) 1 autotune(key,scale,a=strength b=retuneMs) 2 harmonize(key,scale,i1=degrees i2=octaves,fixed,a=semitones)
// 3 pitch shift(a=semitones) 4 speed+pitch(a=rate) 5 adaptive noise reduction(a=strength) 6 spectral denoise(a=strength) 7 de-clip 8 plosive+breath repair(a=amount) 9 phone-mic correction(a=amount) 10 level rider(a=amount)
// 11 Auto Clean chain in one float pass(a=denoise strength b=phone-mic amount c=loudness). Reads src, writes dst (PCM16 WAV, atomically). Blocking: call off the main thread.
FN(jboolean, nVocal)(JNIEnv* env, jobject, jstring src, jstring dst, jint op, jstring key, jstring scale, jfloat a, jfloat b, jfloat c, jint i1, jint i2, jboolean fixed) {
    using namespace onion;
    Audio in;
    if (!loadAudio(str(env, src), in) || in.ch.empty() || in.ch[0].size() < 64) return JNI_FALSE;
    Chan out;
    try {
        switch (op) {
            case 0: out = polishVocal(in.ch, in.rate, a, b, c); break;
            case 1: out = autoTune(in.ch, in.rate, str(env, key), str(env, scale), a, b); break;
            case 2: { std::vector<float> m(in.ch[0].size(), 0.f); for (auto& c : in.ch) for (size_t i = 0; i < m.size(); i++) m[i] += c[i] / (float)in.ch.size(); in.ch = {m}; }   // harmony voices are mono, like the web build
                out = harmonize(in.ch, in.rate, str(env, key), str(env, scale), i1, i2, fixed, a); break;
            case 3: out = pitchShiftChan(in.ch, in.rate, a, true); break;
            case 4: out = resampleRate(in.ch, (double)a); break;
            case 5: out = denoiseVocal(in.ch, in.rate, a); break;
            case 6: out = spectralDenoise(in.ch, in.rate, a); break;
            case 7: out = declipVocal(in.ch, in.rate); break;
            case 8: out = repairVocal(in.ch, in.rate, a); break;
            case 9: out = phoneVocal(in.ch, in.rate, a); break;
            case 10: out = steadyLevel(in.ch, in.rate, a); break;
            case 11: out = autoCleanChain(in.ch, in.rate, a, b, c); break;
            default: return JNI_FALSE;
        }
    } catch (...) { return JNI_FALSE; }
    Audio res; res.rate = in.rate; res.ch = std::move(out);
    return saveAudio(str(env, dst), res) ? JNI_TRUE : JNI_FALSE;
}
