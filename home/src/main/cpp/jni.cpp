#include <jni.h>

#include <sched.h>
#include <unistd.h>

#include <algorithm>
#include <cstdio>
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
    Synth* s = S(h); s->volume = vol; s->mix = mix; s->loud = loud; s->fluidSteps = steps < 0 ? 0 : (steps > 3 ? 3 : steps);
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

/** Call on the audio thread: keeps it on the quickest cores this unit has. Returns how many that is, 0 if it can't tell. */
JNIEXPORT jint JNICALL Java_com_fa5_home_EngineNative_quickCores(JNIEnv*, jclass) {
    // numbers too small to hear are zero: some processors slow to a crawl on them
#if defined(__aarch64__)
    { uint64_t c; __asm__ volatile("mrs %0, fpcr" : "=r"(c)); c |= 1u << 24; __asm__ volatile("msr fpcr, %0" : : "r"(c)); }
#elif defined(__arm__)
    { uint32_t c; __asm__ volatile("vmrs %0, fpscr" : "=r"(c)); c |= 1u << 24; __asm__ volatile("vmsr fpscr, %0" : : "r"(c)); }
#elif defined(__SSE2__)
    __builtin_ia32_ldmxcsr(__builtin_ia32_stmxcsr() | 0x8040);
#endif
    long f[32] = {}, top = 0; const int n = (int)std::min<long>(32, sysconf(_SC_NPROCESSORS_CONF));
    for (int i = 0; i < n; ++i) { char p[96]; snprintf(p, sizeof p, "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i); if (FILE* q = fopen(p, "r")) { if (fscanf(q, "%ld", &f[i]) != 1) f[i] = 0; fclose(q); } top = std::max(top, f[i]); }
    if (top == 0) return 0;
    cpu_set_t c; CPU_ZERO(&c); int k = 0; for (int i = 0; i < n; ++i) if (f[i] >= top * 95 / 100) { CPU_SET(i, &c); ++k; }
    return k == 0 || k == n ? k : sched_setaffinity(0, sizeof c, &c) == 0 ? k : 0;
}

// ---- straight to a USB speaker. One audio thread uses these.
static std::string usbErr;
JNIEXPORT jlong JNICALL Java_com_fa5_home_EngineNative_usbOpen(JNIEnv* e, jclass, jint fd, jbyteArray desc, jboolean full) {
    usbErr.clear(); if (!desc) { usbErr = "no device description"; return 0; }
    const jsize n = e->GetArrayLength(desc); std::string d((size_t)n, '\0'); e->GetByteArrayRegion(desc, 0, n, reinterpret_cast<jbyte*>(&d[0]));
    return reinterpret_cast<jlong>(fa5::UsbOut::open(fd, reinterpret_cast<const uint8_t*>(d.data()), n, usbErr, nullptr, full));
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
