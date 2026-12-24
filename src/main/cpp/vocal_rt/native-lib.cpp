#include <jni.h>
#include "VocalDspEngine.h"

static vocal::VocalDspEngine engine;   // called from the UI thread only

#define JNI(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_dfox_onion_vocal_AudioEngine_##name
JNI(jboolean, nativeStart)(JNIEnv*, jobject, jboolean unprocessed) { return engine.start(unprocessed); }
JNI(void, nativeStop)(JNIEnv*, jobject) { engine.shutdown(); }
JNI(void, nativeSetSmoothness)(JNIEnv*, jobject, jfloat v) { engine.setSmoothness(v); }
