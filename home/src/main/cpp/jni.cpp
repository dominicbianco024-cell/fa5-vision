#include <jni.h>

#include <string>

#include "engine_synth.h"
#include "usb_out.h"

using fa5::Synth;
static inline Synth* S(jlong h) { return reinterpret_cast<Synth*>(h); }

extern "C" {
JNIEXPORT jlong JNICALL Java_com_fa5_home_EngineNative_create(JNIEnv*, jclass) { return reinterpret_cast<jlong>(new Synth()); }
JNIEXPORT void JNICALL Java_com_fa5_home_EngineNative_destroy(JNIEnv*, jclass, jlong h) { delete S(h); }
JNIEXPORT void JNICALL Java_com_fa5_home_EngineNative_engine(JNIEnv*, jclass, jlong h, jint i) { S(h)->setEngine(i); }
JNIEXPORT void JNICALL Java_com_fa5_home_EngineNative_live(JNIEnv*, jclass, jlong h, jfloat rpm, jfloat own, jfloat thr, jfloat load, jfloat warm, jboolean ign) {
    Synth* s = S(h); s->rpm = rpm; s->ownRpm = own; s->throttle = thr; s->load = load; s->temp = warm; s->ignition = ign ? 1 : 0;
}
JNIEXPORT void JNICALL Java_com_fa5_home_EngineNative_mix(JNIEnv*, jclass, jlong h, jfloat vol, jfloat mix, jfloat loud, jint steps) {
    Synth* s = S(h); s->volume = vol; s->mix = mix; s->loud = loud; s->fluidSteps = steps < 1 ? 1 : (steps > 3 ? 3 : steps);
}
JNIEXPORT void JNICALL Java_com_fa5_home_EngineNative_fx(JNIEnv* e, jclass, jlong h, jfloatArray a) {   // order: Synth::Fx
    jfloat v[Synth::FX_COUNT] = {};
    const jsize n = e->GetArrayLength(a) < Synth::FX_COUNT ? e->GetArrayLength(a) : (jsize)Synth::FX_COUNT;
    e->GetFloatArrayRegion(a, 0, n, v);
    for (int i = 0; i < n; ++i) S(h)->fx[i] = v[i];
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

// ---- straight to a USB speaker. One audio thread uses these.
static std::string usbErr;
JNIEXPORT jlong JNICALL Java_com_fa5_home_EngineNative_usbOpen(JNIEnv* e, jclass, jint fd, jbyteArray desc) {
    usbErr.clear(); if (!desc) { usbErr = "no device description"; return 0; }
    const jsize n = e->GetArrayLength(desc); std::string d((size_t)n, '\0'); e->GetByteArrayRegion(desc, 0, n, reinterpret_cast<jbyte*>(&d[0]));
    return reinterpret_cast<jlong>(fa5::UsbOut::open(fd, reinterpret_cast<const uint8_t*>(d.data()), n, usbErr));
}
JNIEXPORT jint JNICALL Java_com_fa5_home_EngineNative_usbWrite(JNIEnv* e, jclass, jlong h, jfloatArray a, jint frames) {
    if (!h || e->GetArrayLength(a) < frames * 2) return -22;
    jfloat* p = e->GetFloatArrayElements(a, nullptr); if (!p) return -12;
    const int r = reinterpret_cast<fa5::UsbOut*>(h)->write(p, frames); e->ReleaseFloatArrayElements(a, p, JNI_ABORT); return r;
}
/** What is playing and how, or why opening failed when h is 0. */
JNIEXPORT jstring JNICALL Java_com_fa5_home_EngineNative_usbText(JNIEnv* e, jclass, jlong h) { return e->NewStringUTF(h ? reinterpret_cast<fa5::UsbOut*>(h)->info().c_str() : usbErr.c_str()); }
JNIEXPORT void JNICALL Java_com_fa5_home_EngineNative_usbClose(JNIEnv*, jclass, jlong h) { delete reinterpret_cast<fa5::UsbOut*>(h); }
}
