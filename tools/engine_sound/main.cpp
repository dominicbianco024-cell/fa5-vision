// Desktop harness: renders the simulator to WAV from an rpm/throttle trace, and measures calibration.
#include "../../home/src/main/cpp/engine_synth.h"
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
using namespace fa5;

static void overrides(Spec& s) {   // SET="steep=0.4,air=3000" tries a value without rebuilding
    const char* v = getenv("SET"); if (!v) return; std::string t = v;
    struct { const char* n; double* p; } m[] = {{"steep", &s.steep}, {"air", &s.air}, {"body", &s.body}, {"breath", &s.breath}, {"pulseLp", &s.pulseLp}, {"muff", &s.muff},
        {"muffLen", &s.muffLen}, {"muffLoss", &s.muffLoss}, {"tail", &s.tail}, {"wet", &s.wet}, {"vary", &s.vary}, {"cross", &s.cross}, {"midLen", &s.midLen}, {"primLen", &s.primLen},
        {"ordH", &s.ordH}, {"ord1", &s.ord1}, {"ord2", &s.ord2}, {"drift", &s.drift}, {"grit", &s.grit}, {"bright", &s.bright}, {"lope", &s.lope}, {"brap", &s.brap}, {"intake", &s.intake}, {"mech", &s.mech}, {"turb", &s.turb}, {"advLow", &s.advLow}, {"airbox", &s.airbox}, {"blower", &s.blower}, {"jitter", &s.jitter}, {"softLp", &s.softLp}, {"valved", &s.valved}, {"reflect", &s.reflect}, {"ring", &s.ring}, {"primD", &s.primD}, {"midD", &s.midD}};
    size_t a = 0; while (a < t.size()) { size_t b = t.find(',', a); if (b == std::string::npos) b = t.size(); std::string kv = t.substr(a, b - a); a = b + 1;
        size_t q = kv.find('='); std::string k = kv.substr(0, q); double x = atof(kv.c_str() + q + 1);
        if (k.size() > 2 && k.compare(0, 2, "eq") == 0) { int i = atoi(k.c_str() + 3); if (i >= 0 && i < 12) (k[2] == 'Q' ? s.eqQ : k[2] == 'H' ? s.eqH : s.eqL)[i] = x; } else for (auto& e : m) if (k == e.n) *e.p = x; }
}
int main(int argc, char** argv) {   // main <unused> <engine> <trace.csv: t,rpm,thr,load[,ign]> <out.f32> [pops mix induction] 
    Synth s;
    int e = atoi(argv[2]); overrides(const_cast<Spec&>(specs()[e])); s.setEngine(e);
    if (argc > 6) s.mix = atof(argv[6]); if (argc > 7) s.induction = atof(argv[7]);
    if (getenv("SUB")) s.fluidSteps = atoi(getenv("SUB"));
    s.volume = 1.0f; if (getenv("LOUD")) s.loud = atof(getenv("LOUD"));
    { float d[Synth::FX_COUNT]; Synth::defaults(e, d); d[Synth::POPS] = argc > 5 ? atof(argv[5]) : 0.6f; d[Synth::BURBLE] = 0; for (int i = 0; i < Synth::FX_COUNT; ++i) s.fx[i] = d[i]; }
    if (const char* f = getenv("FX")) for (const char* q = f; q && *q; q = strchr(q, ',') ? strchr(q, ',') + 1 : nullptr) { int i; float v; if (sscanf(q, "%d=%f", &i, &v) == 2 && i >= 0 && i < Synth::FX_COUNT) s.fx[i] = v; }   // FX="5=0.8,7=3000": Synth::Fx ids
    std::vector<std::array<double, 5>> tr; FILE* f = fopen(argv[3], "r"); char ln[256];
    while (fgets(ln, 256, f)) { std::array<double, 5> a{0, 0, 0, 0, 1}; if (sscanf(ln, "%lf,%lf,%lf,%lf,%lf", &a[0], &a[1], &a[2], &a[3], &a[4]) >= 4) tr.push_back(a); }
    fclose(f);
    FILE* o = fopen(argv[4], "wb"); float buf[512]; size_t k = 0; const double end = tr.back()[0];
    s.rpm = tr[0][1]; s.throttle = tr[0][2]; s.load = tr[0][3];
    for (int i = 0; i < 190; ++i) s.render(buf, 256);      // settle for a second
    auto t0 = std::chrono::steady_clock::now();
    for (double t = 0; t < end; t += 256.0 / kRate) {
        while (k + 2 < tr.size() && tr[k + 1][0] <= t) ++k;
        const auto &a = tr[k], &b = tr[k + 1]; const double u = (t - a[0]) / (b[0] - a[0]);
        s.rpm = a[1] + (b[1] - a[1]) * u; s.throttle = a[2] + (b[2] - a[2]) * u; s.load = a[3] + (b[3] - a[3]) * u; s.ignition = (int)a[4];
        s.render(buf, 256); fwrite(buf, 4, 512, o);
    }
    fclose(o);
    const double el = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
    fprintf(stderr, "%s %.1fs of sound in %.2fs (%.1f%% of a core)\n", specs()[e].id, end, el, 100 * el / end);
    if (getenv("CAL")) fprintf(stderr, "CAL %g %g\n", s.calPulse.load(), s.calInd.load());
}
