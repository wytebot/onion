#include "keydetect.h"
#include "wav.h"
#include <jni.h>
#include <string>
#include "engine.h"
#include "offline.h"
#include "vocal.h"
#include "mp3.h"

using onion::Engine;
using onion::OfflineRender;

namespace {
inline Engine* E(jlong h) { return reinterpret_cast<Engine*>(h); }
inline OfflineRender* O(jlong h) { return reinterpret_cast<OfflineRender*>(h); }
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
FN(jint, nOutputDeviceId)(JNIEnv*, jobject, jlong h) { return E(h)->outputDeviceId(); }

FN(jboolean, nSetTrack)(JNIEnv* env, jobject, jlong h, jstring id, jstring path, jfloat vol, jfloat pan, jboolean mute, jboolean solo, jint offsetMs) {
    return E(h)->setTrack(str(env, id), str(env, path), vol, pan, mute, solo, offsetMs);
}
FN(jfloat, nSetAutoLevel)(JNIEnv* env, jobject, jlong h, jstring id, jfloat targetDb) { return (jfloat)E(h)->setAutoLevel(str(env, id), targetDb); }
FN(void, nSetKeyBlend)(JNIEnv*, jobject, jlong h, jfloat s, jint mask) { E(h)->setKeyBlend(s, mask); }
FN(void, nSetBalance)(JNIEnv* env, jobject, jlong h, jstring id, jboolean on) { E(h)->setBalance(str(env, id), on); }
FN(jint, nDetectKey)(JNIEnv* env, jobject, jstring path) {
    onion::MappedPcm mp;
    if (!onion::mapWavPcm16(str(env, path), 48000, mp)) return -1;
    return onion::detectKey(mp.data, mp.frames, mp.channels, 48000);
}
FN(void, nSetStudioMic)(JNIEnv* env, jobject, jlong h, jstring id, jboolean on) { E(h)->setStudioMic(str(env, id), on); }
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
FN(jboolean, nStartRecord)(JNIEnv* env, jobject, jlong h, jstring path, jboolean monitor, jfloat startSec) { return E(h)->startRecord(str(env, path), monitor, (double)startSec); }
FN(jfloat, nStopRecord)(JNIEnv*, jobject, jlong h) { return (jfloat)E(h)->stopRecord(); }

FN(jfloat, nPosition)(JNIEnv*, jobject, jlong h) { return (jfloat)E(h)->positionSec(); }
FN(jfloat, nInputLevel)(JNIEnv*, jobject, jlong h) { return E(h)->inputLevel(); }
FN(jboolean, nIsRunning)(JNIEnv*, jobject, jlong h) { return E(h)->running(); }
FN(void, nSetMetronome)(JNIEnv*, jobject, jlong h, jboolean on, jint bpm) { E(h)->setMetronome(on, bpm); }
FN(void, nSetMonitor)(JNIEnv*, jobject, jlong h, jboolean on) { E(h)->setMonitor(on); }
FN(void, nSetMonitorTune)(JNIEnv*, jobject, jlong h, jfloat s, jint mask) { E(h)->setMonitorTune(s, mask); }
FN(void, nSetMonitorShift)(JNIEnv*, jobject, jlong h, jfloat st) { E(h)->setMonitorShift(st); }
FN(void, nSetMonitorVolume)(JNIEnv*, jobject, jlong h, jfloat v) { E(h)->setMonitorVolume(v); }
FN(void, nSetSonicProfile)(JNIEnv*, jobject, jlong h, jint profile, jfloat strength) { E(h)->setSonicProfile(profile, strength); }
FN(jboolean, nStartMonitor)(JNIEnv*, jobject, jlong h) { return E(h)->startMonitor() ? JNI_TRUE : JNI_FALSE; }
FN(void, nStopMonitor)(JNIEnv*, jobject, jlong h) { E(h)->stopMonitor(); }
FN(jboolean, nMonitorActive)(JNIEnv*, jobject, jlong h) { return E(h)->monitorActive() ? JNI_TRUE : JNI_FALSE; }
FN(void, nSetMonitorFx)(JNIEnv* env, jobject, jlong h, jstring key, jboolean on, jfloat amount, jfloat mix, jstring preset) { E(h)->setMonitorFx(str(env, key), on, amount, mix, str(env, preset)); }
FN(void, nSetLatencyMs)(JNIEnv*, jobject, jlong h, jfloat ms) { E(h)->setLatencyMs(ms); }
FN(void, nSetRouteLatencyMs)(JNIEnv*, jobject, jlong h, jfloat ms) { E(h)->setRouteExtraMs(ms); }
FN(jboolean, nInputLost)(JNIEnv*, jobject, jlong h) { return E(h)->inputLost() ? JNI_TRUE : JNI_FALSE; }
FN(jfloat, nLastTrimMs)(JNIEnv*, jobject, jlong h) { return (jfloat)E(h)->lastTrimMs(); }
FN(jfloat, nCalibrate)(JNIEnv*, jobject, jlong h) { return (jfloat)E(h)->calibrate(); }
FN(jboolean, nMp3Available)(JNIEnv*, jobject) { return onion::mp3Available() ? JNI_TRUE : JNI_FALSE; }
// Blocking: encodes a 16-bit WAV render to MP3 at kbps (128/192/256/320). Returns false if the build has no encoder.
FN(jboolean, nEncodeMp3)(JNIEnv* env, jobject, jstring src, jstring dst, jint kbps) {
    return onion::encodeMp3(str(env, src), str(env, dst), (int)kbps) ? JNI_TRUE : JNI_FALSE;
}
FN(void, nSetFx)(JNIEnv* env, jobject, jlong h, jstring id, jstring key, jboolean on, jfloat amount, jfloat mix, jstring preset) { E(h)->setFx(str(env, id), str(env, key), on, amount, mix, str(env, preset)); }

// Offline vocal tools. op: 0 polish(a=clean b=power c=width) 1 autotune(key,scale,a=strength b=retuneMs) 2 harmonize(key,scale,i1=degrees i2=octaves,fixed,a=semitones)
// 3 pitch shift(a=semitones) 4 speed+pitch(a=rate) 5 adaptive noise reduction(a=strength) 6 spectral denoise(a=strength) 7 de-clip 8 plosive+breath repair(a=amount) 9 phone-mic correction(a=amount) 10 level rider(a=amount)
// 11 Auto Clean chain in one float pass(a=denoise strength b=phone-mic amount c=loudness) 12 Repair Take in one float pass(a=amount: de-clip then plosive+breath)
// 13 Auto Clean + key-aware tuning in one float pass(a,b,c as 11; key,scale; i1=tune strength 0..100, i2=retune ms). Reads src, writes dst (PCM16 WAV, atomically). Blocking: call off the main thread.
FN(jboolean, nVocal)(JNIEnv* env, jobject, jstring src, jstring dst, jint op, jstring key, jstring scale, jfloat a, jfloat b, jfloat c, jint i1, jint i2, jboolean fixed) {
    using namespace onion;
    Audio in;
    if (!loadAudio(str(env, src), in) || in.ch.empty() || in.ch[0].size() < 64) return JNI_FALSE;
    Chan out;
    vocalProgressReset();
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
            case 12: out = repairTakeChain(in.ch, in.rate, a); break;
            case 13: out = autoCleanTuned(in.ch, in.rate, a, b, c, str(env, key), str(env, scale), (float)i1, (float)i2); break;
            default: return JNI_FALSE;
        }
    } catch (const VocalCancelled&) { return JNI_FALSE; }
    catch (...) { return JNI_FALSE; }
    if (vocalCancelled()) return JNI_FALSE;   // cancelled during a stage that doesn't poll: nothing is written
    vocalReportProgress(1.f);
    Audio res; res.rate = in.rate; res.ch = std::move(out);
    return saveAudio(str(env, dst), res) ? JNI_TRUE : JNI_FALSE;
}

// Cancel (on=true) / re-arm (on=false) the running nVocal job; the denoise stages poll it. nVocalProgress: 0..1 for the running job, -1 when the stage can't say.
FN(void, nVocalCancel)(JNIEnv*, jobject, jboolean on) { onion::vocalCancel(on == JNI_TRUE); }
FN(jfloat, nVocalProgress)(JNIEnv*, jobject) { return (jfloat)onion::vocalProgress(); }

// ---- offline render context: independent of the live engine, see offline.h ----
FN(jint, nSampleRate)(JNIEnv*, jobject, jlong h) { return E(h)->sampleRate(); }
FN(void, nOfflineSetTempo)(JNIEnv*, jobject, jlong h, jint bpm) { O(h)->setTempo(bpm); }
FN(jlong, nOfflineCreate)(JNIEnv*, jobject, jint rate) { return reinterpret_cast<jlong>(new OfflineRender(rate)); }
FN(void, nOfflineDestroy)(JNIEnv*, jobject, jlong h) { delete O(h); }
FN(jboolean, nOfflineSetTrack)(JNIEnv* env, jobject, jlong h, jstring id, jstring path, jfloat vol, jfloat pan, jboolean mute, jboolean solo, jint offsetMs) {
    return O(h)->setTrack(str(env, id), str(env, path), vol, pan, mute, solo, offsetMs);
}
FN(jfloat, nOfflineSetAutoLevel)(JNIEnv* env, jobject, jlong h, jstring id, jfloat targetDb) { return (jfloat)O(h)->setAutoLevel(str(env, id), targetDb); }
FN(void, nOfflineSetKeyBlend)(JNIEnv*, jobject, jlong h, jfloat s, jint mask) { O(h)->setKeyBlend(s, mask); }
FN(void, nOfflineSetBalance)(JNIEnv* env, jobject, jlong h, jstring id, jboolean on) { O(h)->setBalance(str(env, id), on); }
FN(void, nOfflineSetStudioMic)(JNIEnv* env, jobject, jlong h, jstring id, jboolean on) { O(h)->setStudioMic(str(env, id), on); }
FN(void, nOfflineSetClipEdit)(JNIEnv* env, jobject, jlong h, jstring id, jint trimStartMs, jint trimEndMs, jint fadeInMs, jint fadeOutMs) {
    O(h)->setClipEdit(str(env, id), trimStartMs, trimEndMs, fadeInMs, fadeOutMs);
}
FN(void, nOfflineSetAutomation)(JNIEnv* env, jobject, jlong h, jstring id, jboolean enabled, jfloat start, jfloat end) {
    O(h)->setAutomation(str(env, id), enabled, start, end);
}
FN(void, nOfflineSetFx)(JNIEnv* env, jobject, jlong h, jstring id, jstring key, jboolean on, jfloat amount, jfloat mix, jstring preset) {
    O(h)->setFx(str(env, id), str(env, key), on, amount, mix, str(env, preset));
}
FN(jfloat, nOfflineRenderMix)(JNIEnv* env, jobject, jlong h, jstring path) { return (jfloat)O(h)->renderMix(str(env, path)); }
FN(jfloat, nOfflineRenderStem)(JNIEnv* env, jobject, jlong h, jstring trackId, jstring path) { return (jfloat)O(h)->renderStem(str(env, trackId), str(env, path)); }
