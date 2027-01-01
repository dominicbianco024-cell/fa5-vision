#include <jni.h>

#include "engine_synth.h"

using fa5::Synth;
static inline Synth* S(jlong h) { return reinterpret_cast<Synth*>(h); }

extern "C" {
JNIEXPORT jlong JNICALL Java_com_fa5_home_EngineNative_create(JNIEnv*, jclass) { return reinterpret_cast<jlong>(new Synth()); }
JNIEXPORT void JNICALL Java_com_fa5_home_EngineNative_destroy(JNIEnv*, jclass, jlong h) { delete S(h); }
JNIEXPORT void JNICALL Java_com_fa5_home_EngineNative_loadIr(JNIEnv* e, jclass, jlong h, jint id, jshortArray a) {
    const jsize n = e->GetArrayLength(a);
    jshort* p = e->GetShortArrayElements(a, nullptr);
    if (!p) return;
    S(h)->loadIr(id, p, n);
    e->ReleaseShortArrayElements(a, p, JNI_ABORT);
}
JNIEXPORT void JNICALL Java_com_fa5_home_EngineNative_engine(JNIEnv*, jclass, jlong h, jint i) { S(h)->setEngine(i); }
JNIEXPORT void JNICALL Java_com_fa5_home_EngineNative_live(JNIEnv*, jclass, jlong h, jfloat rpm, jfloat thr, jfloat load, jfloat warm, jboolean ign) {
    Synth* s = S(h); s->rpm = rpm; s->throttle = thr; s->load = load; s->temp = warm; s->ignition = ign ? 1 : 0;
}
JNIEXPORT void JNICALL Java_com_fa5_home_EngineNative_mix(JNIEnv*, jclass, jlong h, jfloat vol, jfloat pops, jfloat mix, jfloat ind, jint steps) {
    Synth* s = S(h); s->volume = vol; s->popLevel = pops; s->mix = mix; s->induction = ind; s->fluidSteps = steps < 1 ? 1 : (steps > 3 ? 3 : steps);
}
JNIEXPORT void JNICALL Java_com_fa5_home_EngineNative_render(JNIEnv* e, jclass, jlong h, jfloatArray out, jint frames) {
    if (e->GetArrayLength(out) < frames * 2) return;
    jfloat* p = e->GetFloatArrayElements(out, nullptr);
    if (!p) return;
    S(h)->render(p, frames);
    e->ReleaseFloatArrayElements(out, p, 0);
}
/** [0] output level, [1] turbo 0..1; returns the cylinders that fired since the last call, one bit each. */
JNIEXPORT jint JNICALL Java_com_fa5_home_EngineNative_read(JNIEnv* e, jclass, jlong h, jfloatArray out) {
    const jfloat v[2] = {S(h)->outLevel.load(), S(h)->turboSpin.load()};
    e->SetFloatArrayRegion(out, 0, 2, v);
    return S(h)->fired.exchange(0);
}
}
