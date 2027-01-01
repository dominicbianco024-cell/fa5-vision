#include "engine_synth.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <memory>

namespace fa5 {
namespace {

constexpr double PI = 3.14159265358979323846;
constexpr double R = 8.31446261815324;
constexpr double ATM = 101325.0;
constexpr double MAIR = 0.02897;             // kg/mol
constexpr double INCH = 0.0254;
constexpr double DOF = 5.0;
constexpr double HCR = 1.0 + 2.0 / DOF;
constexpr double SCFM = 0.002641 * 453.59237 / 60.0;
constexpr double T25 = 298.15;

template <class T> inline T clampv(T v, T a, T b) { return v < a ? a : (v > b ? b : v); }

struct Rng {                                  // xorshift, cheap and allocation free
    uint32_t s = 0x9E3779B9u;
    inline uint32_t next() { s ^= s << 13; s ^= s >> 17; s ^= s << 5; return s; }
    inline float uni() { return (next() >> 8) * (1.0f / 16777216.0f); }
    inline float bi() { return uni() * 2.0f - 1.0f; }
};

// r^(1/1.4) on [0.5, 1], fitted once at start-up. This is the only power needed in the flow equation.
struct PowFit {
    double c[6];
    PowFit() {
        const int N = 6; double a[N][N + 1] = {};
        for (int k = 0; k < N; ++k) {          // Chebyshev nodes, solved by elimination
            const double x = 0.75 + 0.25 * std::cos(PI * (k + 0.5) / N);
            double p = 1; for (int j = 0; j < N; ++j) { a[k][j] = p; p *= x; }
            a[k][N] = std::pow(x, 1.0 / HCR);
        }
        for (int i = 0; i < N; ++i) {
            int b = i; for (int k = i + 1; k < N; ++k) if (std::fabs(a[k][i]) > std::fabs(a[b][i])) b = k;
            for (int j = 0; j <= N; ++j) std::swap(a[i][j], a[b][j]);
            for (int k = 0; k < N; ++k) if (k != i) { const double f = a[k][i] / a[i][i]; for (int j = i; j <= N; ++j) a[k][j] -= f * a[i][j]; }
        }
        for (int i = 0; i < N; ++i) c[i] = a[i][N] / a[i][i];
    }
    inline double operator()(double x) const { return c[0] + x * (c[1] + x * (c[2] + x * (c[3] + x * (c[4] + x * c[5])))); }
};
const PowFit powInvHcr;
const double CHOKE_LIMIT = std::pow(2.0 / (HCR + 1), HCR / (HCR - 1));
const double CHOKE_RATE = std::sqrt(HCR) * std::pow(2 / (HCR + 1), (HCR + 1) / (2 * (HCR - 1)));

// mol/s per unit k
inline double flowRate(double p0, double pT, double T0) {
    const double r = pT / p0;
    if (r <= CHOKE_LIMIT) return p0 * CHOKE_RATE / std::sqrt(R * T0);
    const double s = powInvHcr(r);
    const double x = (2 * HCR / (HCR - 1)) * s * (s - r);
    return p0 * std::sqrt(std::max(x, 0.0) / (R * T0));
}

double flowConstant(double target, double P, double drop, double T) {
    const double r = (P - drop) / P;
    double f = (2 * HCR) / (HCR - 1) * (1 - std::pow(r, (HCR - 1) / HCR));
    f = std::sqrt(f) * std::pow(r, 1 / HCR) * P / std::sqrt(R * T);
    return target / f;
}
const double K28 = flowConstant(SCFM, ATM, 28.0 * 3386.3886666 * 0.0734824, T25);
double k28(double cfm) { return cfm * K28; }
double kCarb(double cfm) { return flowConstant(cfm * SCFM, ATM, 1.5 * 3386.3886666, T25); }

/** A lump of gas with pressure, temperature, composition and bulk motion along a pipe. */
struct Gas {
    double n = 0, E = 0, V = 1, mom = 0;
    double fuel = 0, inert = 1, o2 = 0;       // mole fractions
    double len = 1;                            // length along the flow

    void init(double P, double vol, double T, double length) {
        V = vol; n = P * vol / (R * T); E = T * 0.5 * DOF * n * R; mom = 0; fuel = 0; inert = 1; o2 = 0; len = length;
    }
    inline double P() const { return E / (0.5 * DOF * V); }
    inline double T() const { return E / (0.5 * DOF * n * R); }
    inline double mass() const { return MAIR * n; }
    inline double c2() const { return P() * HCR * V / mass(); }
    inline double dyn(double dir) const {      // extra pressure from motion toward dir
        const double v = dir * mom / mass();
        if (v <= 0) return 0;
        const double x = 1 + 0.5 * (HCR - 1) * v * v / c2();
        const double x3 = x * x * x;
        return P() * (std::sqrt(x3 * x3 * x) - 1);
    }
    inline void setV(double nv) { E -= P() * (nv - V); V = nv; if (E < 1e-9) E = 1e-9; }
    inline void limitVelocity() {
        const double m = mass(), v = mom / m, c = c2();
        if (v * v > c && c > 0) { mom *= std::sqrt(c / (v * v)); E += 0.5 * m * (v * v - c); }
    }
    inline void updateVelocity(double dt, double beta) {
        const double m = mass(), v0 = mom / m;
        mom -= (dyn(1) - dyn(-1)) * (V / len) * dt * beta;
        const double v1 = mom / m;
        E -= 0.5 * m * (v1 * v1 - v0 * v0);
        if (E < 1e-9) E = 1e-9;
    }
};

/** Moves gas from a to b (or back) through an opening. Returns moles moved a -> b. */
inline double flow(Gas& a, Gas& b, double k, double dt, double areaA, double areaB) {
    if (k <= 0) return 0;
    const double pa = a.P() + a.dyn(1), pb = b.P() + b.dyn(-1);
    Gas *src, *dst; double dir, p0, p1, aS, aD;
    if (pa > pb) { src = &a; dst = &b; dir = 1; p0 = pa; p1 = pb; aS = areaA; aD = areaB; }
    else { src = &b; dst = &a; dir = -1; p0 = pb; p1 = pa; aS = areaB; aD = areaA; }
    double f = dt * k * flowRate(p0, p1, src->T());
    // never move more than it takes to even out the two pressures, so small volumes stay stable
    const double even = (p0 - p1) / (src->E / src->n * (2 / DOF) * (1 / src->V + 1 / dst->V));
    f = clampv(f, 0.0, std::min(0.9 * src->n, even));
    if (!(f > 0)) return 0;
    const double frac = f / src->n, mS0 = src->mass(), mD0 = dst->mass();
    const double ke0 = 0.5 * src->mom * src->mom / mS0 + 0.5 * dst->mom * dst->mom / mD0;
    const double e = src->E * frac, fv = frac * src->V, fm = frac * mS0;
    const double nn = dst->n + f;
    dst->fuel = (dst->fuel * dst->n + f * src->fuel) / nn;
    dst->inert = (dst->inert * dst->n + f * src->inert) / nn;
    dst->o2 = (dst->o2 * dst->n + f * src->o2) / nn;
    dst->E += e; dst->n = nn;
    src->E -= e; src->n -= f;
    const double dp = src->mom * frac;
    src->mom -= dp; dst->mom += dp;
    const double mS = src->mass(), mD = dst->mass();
    const double ke1 = 0.5 * src->mom * src->mom / mS + 0.5 * dst->mom * dst->mom / mD;
    dst->E -= (ke1 - ke0);
    // the moving slug pushes both volumes along
    const double cS = std::sqrt(std::max(src->c2(), 0.0)), cD = std::sqrt(std::max(dst->c2(), 0.0));
    const double vS0 = src->mom / mS, vD0 = dst->mom / mD;
    dst->mom += clampv(fv / aD / dt, 0.0, cD) * dir * fm;
    src->mom += clampv(fv / aS / dt, 0.0, cS) * dir * fm;
    const double vS1 = src->mom / mS, vD1 = dst->mom / mD;
    src->E -= 0.5 * mS * (vS1 * vS1 - vS0 * vS0);
    dst->E -= 0.5 * mD * (vD1 * vD1 - vD0 * vD0);
    if (src->E < 1e-9) src->E = 1e-9;
    if (dst->E < 1e-9) dst->E = 1e-9;
    return f * dir;
}

struct Butter4 {                               // 4-pole low pass as two biquads
    double b0[2] = {1, 1}, b1[2] = {}, b2[2] = {}, a1[2] = {}, a2[2] = {}, z1[2] = {}, z2[2] = {};
    void set(double fc, double fs) {
        const double q[2] = {0.54119610, 1.30656296};
        for (int i = 0; i < 2; ++i) {
            const double w = 2 * PI * std::min(fc, fs * 0.45) / fs, al = std::sin(w) / (2 * q[i]), cw = std::cos(w), a0 = 1 + al;
            b0[i] = (1 - cw) / 2 / a0; b1[i] = (1 - cw) / a0; b2[i] = b0[i]; a1[i] = -2 * cw / a0; a2[i] = (1 - al) / a0;
        }
    }
    inline double f(double x) {
        for (int i = 0; i < 2; ++i) { const double y = b0[i] * x + z1[i]; z1[i] = b1[i] * x - a1[i] * y + z2[i]; z2[i] = b2[i] * x - a2[i] * y; x = y; }
        return x;
    }
};

struct Biquad {
    double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1 = 0, z2 = 0;
    void band(double fc, double q, double fs) {
        const double w = 2 * PI * fc / fs, al = std::sin(w) / (2 * q), a0 = 1 + al;
        b0 = al / a0; b1 = 0; b2 = -b0; a1 = -2 * std::cos(w) / a0; a2 = (1 - al) / a0;
    }
    void low(double fc, double q, double fs) {
        const double w = 2 * PI * fc / fs, al = std::sin(w) / (2 * q), cw = std::cos(w), a0 = 1 + al;
        b0 = (1 - cw) / 2 / a0; b1 = 2 * b0; b2 = b0; a1 = -2 * cw / a0; a2 = (1 - al) / a0;
    }
    void high(double fc, double q, double fs) {
        const double w = 2 * PI * fc / fs, al = std::sin(w) / (2 * q), cw = std::cos(w), a0 = 1 + al;
        b0 = (1 + cw) / 2 / a0; b1 = -2 * b0; b2 = b0; a1 = -2 * cw / a0; a2 = (1 - al) / a0;
    }
    void shelfHi(double fc, double db, double fs) {
        const double A = std::pow(10, db / 40), w = 2 * PI * fc / fs, cw = std::cos(w), s = std::sin(w) / 2 * std::sqrt(2.0), sA = 2 * std::sqrt(A) * s;
        const double a0 = (A + 1) - (A - 1) * cw + sA;
        b0 = A * ((A + 1) + (A - 1) * cw + sA) / a0; b1 = -2 * A * ((A - 1) + (A + 1) * cw) / a0; b2 = A * ((A + 1) + (A - 1) * cw - sA) / a0;
        a1 = 2 * ((A - 1) - (A + 1) * cw) / a0; a2 = ((A + 1) - (A - 1) * cw - sA) / a0;
    }
    inline double f(double x) { const double y = b0 * x + z1; z1 = b1 * x - a1 * y + z2; z2 = b2 * x - a2 * y; return y; }
};

// ------------------------------------------------------------------------------- convolution
struct Fft {
    static constexpr int N = kBlock * 2;
    float cs[N / 2], sn[N / 2]; int rev[N];
    Fft() {
        for (int i = 0; i < N / 2; ++i) { cs[i] = (float)std::cos(2 * PI * i / N); sn[i] = (float)-std::sin(2 * PI * i / N); }
        int bits = 0; while ((1 << bits) < N) ++bits;
        for (int i = 0; i < N; ++i) { int r = 0; for (int b = 0; b < bits; ++b) if (i >> b & 1) r |= 1 << (bits - 1 - b); rev[i] = r; }
    }
    void run(float* re, float* im, bool inv) const {
        for (int i = 0; i < N; ++i) if (i < rev[i]) { std::swap(re[i], re[rev[i]]); std::swap(im[i], im[rev[i]]); }
        for (int len = 2; len <= N; len <<= 1) {
            const int h = len / 2, st = N / len;
            for (int i = 0; i < N; i += len) for (int j = 0; j < h; ++j) {
                const float wr = cs[j * st], wi = inv ? -sn[j * st] : sn[j * st];
                const int a = i + j, b = a + h;
                const float xr = re[b] * wr - im[b] * wi, xi = re[b] * wi + im[b] * wr;
                re[b] = re[a] - xr; im[b] = im[a] - xi; re[a] += xr; im[a] += xi;
            }
        }
        if (inv) { const float s = 1.0f / N; for (int i = 0; i < N; ++i) { re[i] *= s; im[i] *= s; } }
    }
};
const Fft fft;

// Measured once per engine by tools/engine_sound (calibrate): exhaust loudness, induction size.
struct Calib { double pulse, ind; };
const Calib CALIB[] = {
#include "engine_calib.inc"
};

struct IrSpectrum { int parts = 0; std::vector<float> re, im; };

struct Convolver {                             // uniform partitioned overlap-save
    std::shared_ptr<IrSpectrum> ir;
    std::vector<float> xr, xi; int pos = 0;
    float prev[kBlock] = {};
    void set(std::shared_ptr<IrSpectrum> s) { ir = s; const int n = s ? s->parts * Fft::N : 0; xr.assign(n, 0); xi.assign(n, 0); pos = 0; std::memset(prev, 0, sizeof prev); }
    void process(const float* in, float* out) {
        if (!ir || ir->parts == 0) { std::memcpy(out, in, sizeof(float) * kBlock); return; }
        const int N = Fft::N, P = ir->parts;
        float* a = &xr[pos * N]; float* b = &xi[pos * N];
        std::memcpy(a, prev, sizeof prev); std::memcpy(a + kBlock, in, sizeof prev); std::memset(b, 0, sizeof(float) * N);
        std::memcpy(prev, in, sizeof prev);
        fft.run(a, b, false);
        float yr[Fft::N] = {}, yi[Fft::N] = {};
        for (int p = 0; p < P; ++p) {
            int q = pos - p; if (q < 0) q += P;
            const float *ar = &xr[q * N], *ai = &xi[q * N], *hr = &ir->re[p * N], *hi = &ir->im[p * N];
            for (int i = 0; i <= N / 2; ++i) { yr[i] += ar[i] * hr[i] - ai[i] * hi[i]; yi[i] += ar[i] * hi[i] + ai[i] * hr[i]; }
        }
        for (int i = 1; i < N / 2; ++i) { yr[N - i] = yr[i]; yi[N - i] = -yi[i]; }
        fft.run(yr, yi, true);
        std::memcpy(out, yr + kBlock, sizeof(float) * kBlock);
        if (++pos >= P) pos = 0;
    }
};

// ------------------------------------------------------------------------------- engine state
constexpr int TAB = 2880;                      // quarter-degree tables over the 720 degree cycle

const double IN_FLOW[10] = {0, 58, 103, 156, 214, 249, 268, 280, 280, 281};   // cfm per 50 thou of lift
const double EX_FLOW[10] = {0, 37, 72, 113, 160, 196, 222, 235, 245, 246};

double portK(const double* t, double liftThou) {
    const double x = clampv(liftThou / 50.0, 0.0, 9.0); const int i = std::min((int)x, 8);
    return k28(t[i] + (t[i + 1] - t[i]) * (x - i));
}
double lobe(double off, double dur, double lift, double gamma) {
    const double E = PI * (dur / 2) / std::acos(2 * std::pow(50.0 / lift, 1 / gamma) - 1);
    if (std::fabs(off) >= E) return 0;
    return lift * std::pow(0.5 * (1 + std::cos(PI * off / E)), gamma);
}

/** Travelling pressure wave in one direction along a pipe, with a fractional, slowly changing length. */
struct Line {
    static constexpr int N = 2048;
    float b[N] = {}; int w = 0;
    inline void push(double v) { b[w & (N - 1)] = (float)v; ++w; }
    inline double at(double d) const {
        d = clampv(d, 1.0, (double)N - 3); const int q = (int)d; const double f = 1 - (d - q); const int i = w - q - 1;
        return b[i & (N - 1)] * (1 - f) + b[(i + 1) & (N - 1)] * f;
    }
};

struct CylState {
    Gas run, cyl;
    double phase0 = 0, lastPhase = 0;
    bool lit = false;
    double tx = 0, ty = 0, lastV = 0, speed = 0, eff = 1, gf = 0, go = 0;
    double prevInK = 0, prevExK = 0;
    double ind = 0;
    double U = 0, U1 = 0;                      // volume flow out of the port, m3/s
    double portP = ATM;
    Line fwd, bwd; double len = 0;             // header tube: toward / from the collector
    double att = 1, trim = 1;
};

struct ExState {
    Line f1, b1, f2, b2, f3, b3;               // collector pipe, muffler chamber, tailpipe
    double lpT = 0, lpM = 0, lpP2 = 0, lpR = 0, lastU = 0, lpP = 0;
    double dc = 0, nz = 0;
    Butter4 nlp;
    Biquad hiss;
    Convolver conv;
    float in[kBlock], dry[kBlock], res[kBlock];
    double popDecay = 0, popT = 0, popLen = 0, popAmp = 0;
};

}  // namespace

// =========================================================================================== impl
struct Synth::Impl {
    Synth* s;
    std::shared_ptr<IrSpectrum> irs[16];
    std::atomic<int> want{0};
    int cur = -1;
    const Spec* sp = nullptr;
    std::vector<CylState> cy;
    ExState ex[2];
    int nEx = 1;
    double area = 0, runA = 0, kRunner = 0;
    double yP = 0, yM = 0, yC = 0;              // pipe areas: primary, mid, chamber
    std::vector<double> volT, inT, exT, inT2, exT2, torT;
    double vt = 0;                              // VTEC blend
    double theta = 0;                           // crank angle, deg in 0..720
    double rpmS = 0, dRpm = 0, thrS = 0, loadS = 0, popS = 0, mixS = 0.7, indS = 0.6, volS = 0;
    double spool = 0, bovAmp = 0, bovT = 0, peakLoad = 0, liftT = 9, lastThr = 0;
    double limT = 0, torqueAvg = 0, Tex = 800;
    double brapQ[2] = {0.6, 0.6};
    Rng rng;
    Biquad inB1, inB2, inHp, bovB, turbB, mech1, mech2, cabL[2], cabR[2], outHp[2], tone[2], airLp[2], cabBoost;
    double phT1 = 0, phT2 = 0, phB = 0, phG = 0, phF = 0, phS = 0, squeeze = 0, starter = 0, wob = 0, mechEnv = 0;
    double env = 0, fade = 1; int fadeDir = 0;
    double popHeat = 0;                         // unburnt fuel sitting in the exhaust
    float blockL[kBlock], blockR[kBlock]; int have = 0;
    unsigned tick = 0;
    double Pm = ATM * 0.4, flap = 0, outN = 1, indRef = 1, calP = 0, calI = 0;
    static constexpr double mechRef = 0.05, turbRef = 0.055;

    explicit Impl(Synth* o) : s(o) {}

    void build(int index) {
        const Spec& e = specs()[index]; sp = &e; cur = index;
        outN = 1.0 / CALIB[index].pulse; indRef = 0.16 / CALIB[index].ind;
        area = PI * e.bore * e.bore / 4 * 1e-6;
        const double r = e.stroke / 2 * 1e-3, l = e.rod * 1e-3, vc = area * e.stroke * 1e-3 / (e.cr - 1);
        volT.resize(TAB + 1); inT.resize(TAB + 1); exT.resize(TAB + 1); inT2.resize(TAB + 1); exT2.resize(TAB + 1); torT.resize(TAB + 1);
        auto wrap = [](double x) { while (x > 360) x -= 720; while (x < -360) x += 720; return x; };
        for (int i = 0; i <= TAB; ++i) {
            const double deg = i * 720.0 / TAB, a = deg * PI / 180;
            volT[i] = vc + area * (r * (1 - std::cos(a)) + l - std::sqrt(l * l - r * r * std::sin(a) * std::sin(a)));
            auto lift = [&](const Cam& c, bool in) {
                return in ? lobe(wrap(deg - (360 + c.inCenter)), c.inDur, c.lift, c.gamma)
                          : lobe(wrap(deg - (360 - c.exCenter)), c.exDur, c.lift, c.gamma);
            };
            inT[i] = e.headFlow * portK(IN_FLOW, lift(e.cam, true));
            exT[i] = e.headFlow * portK(EX_FLOW, lift(e.cam, false));
            inT2[i] = e.vtec ? e.headFlow * portK(IN_FLOW, lift(e.cam2, true)) : inT[i];
            exT2[i] = e.vtec ? e.headFlow * portK(EX_FLOW, lift(e.cam2, false)) : exT[i];
        }
        for (int i = 0; i <= TAB; ++i) { const int a = std::max(0, i - 1), b = std::min(TAB, i + 1); torT[i] = (volT[b] - volT[a]) / ((b - a) * 720.0 / TAB * PI / 180); }

        auto circ = [](double mm) { return PI * mm * mm / 4 * 1e-6; };
        runA = circ(e.inRunD); yP = circ(e.primD); yM = circ(e.midD); yC = yM * std::max(1.0, e.muff);
        kRunner = kCarb(220 * e.headFlow);
        nEx = 1; for (auto& c : e.cyl) nEx = std::max(nEx, c.exh + 1);
        cy.assign(e.cyl.size(), CylState());
        for (size_t i = 0; i < cy.size(); ++i) {
            CylState& c = cy[i]; const Cyl& q = e.cyl[i];
            c.phase0 = q.fire; c.att = q.att; c.len = e.primLen + q.extra;
            c.run.init(ATM * 0.5, 149.6e-6 + runA * e.inRunLen, T25, e.inRunLen + 149.6e-6 / runA);
            c.cyl.init(ATM * 0.5, volT[0], T25, std::sqrt(area));
        }
        for (int i = 0; i < 2; ++i) {
            ex[i] = ExState();
            ex[i].nlp.set(3200, kRate); ex[i].hiss.high(250, 0.7, kRate);
            ex[i].conv.set(irs[e.ir]);
            tone[i].shelfHi(2500, e.bright, kRate); airLp[i].low(e.air, 0.6, kRate);
            cabL[i].low(1500, 0.6, kRate); cabR[i].low(1500, 0.6, kRate); outHp[i].high(28, 0.7, kRate);
        }
        inB1.band(e.airbox, e.airboxQ, kRate); inB2.band(343.0 / (4 * (e.inRunLen + 0.1)), 2.0, kRate); inHp.high(60, 0.7, kRate);
        bovB.band(3200, 0.8, kRate); turbB.band(5200, 1.2, kRate);
        mech1.band(2600, 2.5, kRate); mech2.band(5200, 3, kRate); cabBoost.band(95, 0.9, kRate);
        spool = 0; bovAmp = 0; popHeat = 0; env = 0; torqueAvg = 0; vt = 0; Tex = 800; calP = 0; calI = 0;
    }

    static inline double tab(const std::vector<double>& t, double deg) {
        const double x = deg * (TAB / 720.0); const int i = (int)x; return t[i] + (t[i + 1] - t[i]) * (x - i);
    }

    void ignite(CylState& c, size_t idx, double rpmNow) {
        const Spec& e = *sp;
        if (c.cyl.fuel <= 1e-6) return;
        const double er = c.cyl.o2 / c.cyl.fuel / 12.5;
        if (er < 0.5 || er > 1.9) return;
        const double dil = c.cyl.inert / (c.cyl.o2 / 0.7) - 1;
        const double piston = 2 * e.stroke * 1e-3 * rpmNow / 60, turbl = piston * 0.5;
        const double mixF = 1 - clampv(turbl / 2.0, 0.0, 1.0) * clampv(1 - dil / 10.0, 0.0, 1.0);
        const double rnd = 0.6 * (0.5 + 0.5 * rng.uni());
        double eff = (mixF * rnd + (1 - mixF)) * (1 - e.vary * rng.uni()) * c.att;

        // Uneven running near idle: big cams leave exhaust in the cylinder, rotaries alternate strong and weak.
        const double low = clampv(1.0 - (rpmNow - e.idle) / (e.idle * 1.3), 0.0, 1.0) * clampv(1.0 - loadS * 2.2, 0.0, 1.0);
        if (e.lope > 0 && low > 0) { const double u = rng.uni(); eff *= 1 - low * e.lope * (u < 0.28 ? 0.85 : 0.35 * rng.uni()); }
        if (e.brap > 0 && low > 0) {
            double& q = brapQ[sp->cyl[idx].exh];
            q = clampv(1.35 - 1.25 * q + 0.35 * (rng.uni() - 0.5), 0.02, 1.0);
            eff *= 1 - low * e.brap * (1 - q);
        }
        const double cold = 1 - s->temp.load(std::memory_order_relaxed);
        if (cold > 0 && low > 0) eff *= 1 - 0.35 * cold * low * rng.uni();
        if (eff < 0.08) { popHeat += 0.02; return; }

        c.lit = true; c.tx = c.ty = 0; c.lastV = c.cyl.V; c.eff = eff; c.gf = c.cyl.fuel; c.go = c.cyl.o2;
        const double a = 2.4 - 0.271 * std::pow(er, 3.51), b = -0.357 + 0.14 * std::pow(er, 2.77);
        const double sl = (0.305 - 0.549 * (er - 1.21) * (er - 1.21)) * std::pow(c.cyl.T() / 298.0, a) * std::pow(c.cyl.P() / ATM, b);
        const double x = clampv(turbl / std::max(sl, 0.05), 0.0, 45.0);
        const double ratio = x < 5 ? 3.0 + (7.5 - 3.0) * x / 5 : x * (1.5 + 0.5 * clampv((x - 5) / 10, 0.0, 1.0));
        c.speed = ratio * std::max(sl, 0.05) * e.turb;
        int bit = 1 << idx; s->fired.fetch_or(bit, std::memory_order_relaxed);
    }

    void burn(CylState& c, double dt) {
        const double bore2 = sp->bore * 0.5e-3, V = c.cyl.V, ty = V / area;
        const double lx = c.tx, ly = c.ty * (V / c.lastV);
        c.tx = std::min(lx + dt * c.speed, bore2); c.ty = std::min(ly + dt * c.speed, ty);
        if (lx < c.tx || ly < c.ty) {
            const double lit = c.tx * c.tx * PI * c.ty - lx * lx * PI * ly;
            const double nn = lit / V * c.cyl.n * c.eff;
            Gas& g = c.cyl;
            const double sf = g.fuel * g.n, so = g.o2 * g.n, si = g.inert * g.n, lf = c.gf * nn, lo = c.go * nn;
            const double af = std::max(0.0, std::min(std::min(sf, lf), lo * 2 / 25)), ao = std::max(0.0, std::min(std::min(so, lo), lf * 12.5));
            const double pr = (34.0 / 27.0) * (af + ao), nn2 = g.n + pr - af - ao;
            g.fuel = (sf - af) / nn2; g.o2 = (so - ao) / nn2; g.inert = (si + pr) / nn2; g.n = nn2;
            g.E += af * 0.100 * 48.1e6;
        } else c.lit = false;
        c.lastV = V;
    }

    /** One audio sample: cylinders, then every pipe. Returns induction flow; radiated sound goes to rad[]. */
    double step(double dt, int sub, double* rad) {
        const Spec& e = *sp;
        const double rpmT = std::max(0.0, rpmS);
        const bool spark = s->ignition.load(std::memory_order_relaxed) > 0;
        const double over = clampv((0.06 - thrS) / 0.05, 0.0, 1.0) * clampv((rpmT - e.idle * 1.45) / (e.idle * 0.5), 0.0, 1.0);

        // limiter: the spark drops out in bursts
        if (rpmT >= e.limiter * 0.992 && limT <= -0.055) limT = 0.06;
        limT -= dt; const bool cut = limT > 0;

        // ---- crank: follows the car, with the small unevenness each firing stroke really causes
        double tq = 0;
        for (auto& c : cy) { double ph = theta - c.phase0; if (ph < 0) ph += 720; tq += (c.cyl.P() - ATM) * tab(torT, ph); }
        torqueAvg += (tq - torqueAvg) * std::min(1.0, dt * std::max(4.0, rpmT / 60));
        const double J = 0.16 + 0.03 * cy.size() / 4;
        dRpm += (tq - torqueAvg) / J * dt * (30 / PI) * 0.8;
        dRpm *= 1 - std::min(0.5, dt * 14);
        dRpm = clampv(dRpm, -0.06 * rpmT - 5, 0.06 * rpmT + 5);
        const double rn = std::max(0.0, rpmT + dRpm), h = dt / sub, dTh = rn * 6.0 * h;
        const double adv = e.advLow + (e.advHigh - e.advLow) * clampv(rpmT / (e.redline * 0.55), 0.0, 1.0), at = 720 - adv;

        const double cHot = 20.05 * std::sqrt(Tex), cPipe = 20.05 * std::sqrt(Tex * 0.82), rho = ATM * MAIR / (R * Tex);
        const double Zp = rho * cHot / yP;
        double indFlow = 0;
        Gas pl; pl.n = 1e3; pl.V = pl.n * R * 310 / Pm; pl.E = 310 * 0.5 * DOF * pl.n * R; pl.len = 1;
        pl.fuel = over > 0.9 ? 0.0 : 1.0 / 41; pl.o2 = (1 - pl.fuel) * 0.25; pl.inert = (1 - pl.fuel) * 0.75;
        Gas port; port.n = 1e3; port.len = 1;

        for (auto& c : cy) c.U = 0;
        ++tick;
        for (int k = 0; k < sub; ++k) {
            theta += dTh; if (theta >= 720) theta -= 720;
            for (size_t i = 0; i < cy.size(); ++i) {
                CylState& c = cy[i];
                double ph = theta - c.phase0; if (ph < 0) ph += 720;
                c.cyl.setV(tab(volT, ph));
                const double hgt = c.cyl.V / area;      // heat into the walls
                c.cyl.E += (363.15 - c.cyl.T()) * (hgt * PI * e.bore * 1e-3 + 2 * area) * 100 * h;
                if (c.lastPhase < at && ph >= at && !c.lit && spark) {
                    if (cut) popHeat = std::min(1.0, popHeat + 0.02);
                    else if (over > 0 && rng.uni() < over * (1 - 0.16 * e.pops * (0.4 + popS))) popHeat = std::min(1.0, popHeat + 0.004);
                    else ignite(c, i, rn);
                }
                c.lastPhase = ph > 719.99 ? 0 : ph;

                double kI = tab(inT, ph), kE = tab(exT, ph);
                if (vt > 0) { kI += (tab(inT2, ph) - kI) * vt; kE += (tab(exT2, ph) - kE) * vt; }
                const bool runs = kI > 0 || ((tick + i) & 1);       // runner gas moves slowly while its valve is shut: half rate
                if (runs) {
                    const double hr = kI > 0 ? h : 2 * h;
                    Gas src = pl;                        // the plenum sits at the measured manifold pressure
                    c.ind = flow(src, c.run, kRunner, hr, 1.0, runA) / hr;
                    c.run.limitVelocity(); c.run.updateVelocity(hr, 0.5);
                }
                indFlow += c.ind * h;
                if (kI > 0) {
                    const double f = flow(c.run, c.cyl, kI, h, runA, area);
                    c.run.limitVelocity(); c.cyl.limitVelocity();
                    if (std::fabs(f) > 1e-9) c.lit = false;
                }
                if (kE > 0) {                            // blowdown against whatever wave is sitting at the port
                    port.V = port.n * R * 750 / c.portP; port.E = 750 * 0.5 * DOF * port.n * R; port.mom = 0;
                    port.fuel = 0; port.o2 = 0; port.inert = 1;
                    const double Tc = c.cyl.T(), f = flow(c.cyl, port, kE, h, area, yP);
                    c.cyl.limitVelocity();
                    c.U += f * R * Tex / ATM / dt;       // volume flow in the pipe
                    if (f > 0) Tex += (clampv(Tc * 0.72, 420.0, 1250.0) - Tex) * std::min(0.2, f * 4.0);
                }
                if (kI > 0 || kE > 0) c.cyl.updateVelocity(h, 0.5); else c.cyl.mom = 0;
                if (c.lit) burn(c, h);
                if (k == sub - 1) {
                    if ((c.prevInK > 0 && kI <= 0) || (c.prevExK > 0 && kE <= 0)) mechEnv += 0.5 + 0.5 * rng.uni();
                    c.prevInK = kI; c.prevExK = kE;
                }
            }
        }

        // ---- headers: each port launches a wave, the collector scatters what arrives
        double sumP[2] = {0, 0}; int cnt[2] = {0, 0};
        // quiet running leaves the exhaust valves shut and the pulses soft; load and revs open it up
        const double lpK = 1 - std::exp(-2 * PI * (e.softLp + (e.pulseLp - e.softLp) * flap) * dt);
        const double loss = e.muffLoss + (0.7 - e.muffLoss) * (1 - flap) * e.valved;
        for (size_t i = 0; i < cy.size(); ++i) {
            CylState& c = cy[i];
            const double d = c.len / cHot * kRate, back = c.bwd.at(d) * 0.88;
            c.U1 += (c.U - c.U1) * 0.6;
            const double out = back * 0.92 + Zp * c.U1;
            c.portP = ATM + clampv(back + out, -0.55 * ATM, 3.0 * ATM);
            // a tall wave travels faster than a small one, so its front steepens on the way
            const double v0 = c.fwd.at(d);
            const double sh = d * e.steep * 0.857 * clampv(v0 / ATM, -0.3, 0.9);
            c.trim = c.fwd.at(std::max(1.0, d - sh));
            c.fwd.push(out);
            const int b = sp->cyl[i].exh; sumP[b] += c.trim; ++cnt[b];
        }
        const double d1 = e.midLen / cPipe * kRate, d2 = e.muffLen / (cPipe * 0.93) * kRate, d3 = e.tail / (cPipe * 0.9) * kRate;
        double j1[2] = {0, 0}, arr[2] = {0, 0};
        for (int b = 0; b < nEx; ++b) {
            ExState& x = ex[b];
            const double ret = x.b1.at(d1) * 0.90;
            const double pj = 2 * (yP * sumP[b] + yM * ret) / (cnt[b] * yP + yM);
            j1[b] = pj - ret;
            double pop = 0;
            if (x.popAmp > 0) {                          // fuel lighting off in the pipe
                x.popT += dt;
                const double p = x.popT < x.popLen ? std::sin(PI * x.popT / x.popLen) : -0.35 * std::exp(-(x.popT - x.popLen) / (x.popLen * 2));
                pop = x.popAmp * (p + rng.bi() * std::exp(-x.popT / x.popDecay) * 0.25);
                if (x.popT > 0.25) x.popAmp = 0;
            }
            x.lpP += (j1[b] - x.lpP) * lpK; x.lpP2 += (x.lpP - x.lpP2) * lpK;
            const double v0 = x.f1.at(d1);
            arr[b] = x.f1.at(std::max(1.0, d1 - d1 * e.steep * 0.7 * clampv(v0 / ATM, -0.25, 0.5))) * 0.98;
            x.f1.push(x.lpP2 + pop);
            for (size_t i = 0; i < cy.size(); ++i) if (sp->cyl[i].exh == b) cy[i].bwd.push(pj - cy[i].trim);
        }
        if (nEx > 1 && e.cross > 0) { const double m = 0.5 * (arr[0] + arr[1]); for (int b = 0; b < 2; ++b) arr[b] += (m - arr[b]) * e.cross; }
        for (int b = 0; b < nEx; ++b) {
            ExState& x = ex[b];
            // muffler: a wide chamber between two narrower pipes, lined with packing
            const double back2 = x.b2.at(d2);
            const double pA = 2 * (yM * arr[b] + yC * back2) / (yM + yC);
            x.b1.push(pA - arr[b]);
            const double in2 = x.f2.at(d2);
            x.lpM += (in2 - x.lpM) * (1 - 0.85 * loss);
            const double f2 = x.lpM * (1 - 0.35 * loss), back3 = x.b3.at(d3);
            x.f2.push(pA - back2);
            const double pB = 2 * (yC * f2 + yM * back3) / (yM + yC);
            x.b2.push((pB - f2) * (1 - 0.25 * loss));
            x.nz = x.nlp.f(rng.bi());                   // turbulence smears the arrival of each pulse
            const double dj = d3 + e.jitter * (1.0 + x.nz * 2.2) * (0.3 + 0.7 * flap);
            const double v0 = x.f3.at(d3), f3 = x.f3.at(std::max(1.0, dj - d3 * e.steep * 0.6 * clampv(v0 / ATM, -0.2, 0.4)));
            x.f3.push(pB - back3);
            // open end: lows bounce back, highs escape
            x.lpR += (f3 - x.lpR) * 0.42;
            const double refl = -e.reflect * x.lpR;
            x.b3.push(refl);
            const double U = (f3 - refl) / ATM;          // flow leaving the pipe
            const double hiss = x.hiss.f(x.nz) * e.breath * 1.6 * std::fabs(U);
            // far away you hear the rate of change; up close and in a cabin the flow itself adds the thump
            rad[b] = (U - x.lastU) * 9.0 + U * e.body * 9.0 + hiss;
            x.lastU = U;
        }
        const double att = clampv(rn / 380.0, 0.0, 1.0);
        return indFlow / dt * att;
    }

    void firePop(double strength) {
        ExState& x = ex[nEx > 1 ? (rng.next() & 1) : 0];
        x.popT = 0; x.popLen = 0.0006 + 0.0014 * rng.uni();
        x.popAmp = ATM * strength * std::pow(10.0, -0.8 * rng.uni()); x.popDecay = 0.008 + 0.022 * rng.uni();
    }

    void block() {
        const int w = want.load();
        if (w != cur && fadeDir == 0) fadeDir = -1;
        if (cur < 0) { build(w); fadeDir = 0; fade = 0; fadeDir = 1; }
        const Spec& e = *sp;
        const double dtA = 1.0 / kRate;

        const double rT = s->rpm.load(), tT = clampv<double>(s->throttle.load(), 0, 1), lT = clampv<double>(s->load.load(), 0, 1);
        float indSig[kBlock];
        const int sub = s->fluidSteps;
        popS = s->popLevel.load();
        for (int i = 0; i < kBlock; ++i) {
            // ---- smooth the inputs at audio rate so nothing ever steps
            rpmS += (rT - rpmS) * 0.0022;
            thrS += (tT - thrS) * 0.0030;
            loadS += (lT - loadS) * 0.0022;
            if ((i & 15) == 0) {                         // manifold pressure, exhaust valve
                const double rr = clampv((rpmS - e.idle) / (e.redline - e.idle), 0.0, 1.0);
                flap += (clampv(1.25 * loadS * (0.45 + 0.55 * rr) + 0.55 * rr - 0.05, 0.0, 1.0) - flap) * 0.01;
                Pm = (0.26 + 0.74 * std::pow(clampv(loadS, 0.0, 1.0), 0.9)) * ATM;
                if (e.turbo) Pm += spool * spool * e.boost * 1e5 * clampv(loadS * 1.4 - 0.4, 0.0, 1.0);
                if (e.blower > 0) Pm += e.boost * 1e5 * clampv(loadS * 1.5 - 0.5, 0.0, 1.0) * clampv(rpmS / e.redline * 1.6, 0.0, 1.0);
            }
            double rad[2] = {0, 0};
            const double ind = step(dtA, sub, rad);
            indSig[i] = (float)ind; calI += (ind * ind - calI) * 0.0001;
            for (int k = 0; k < nEx; ++k) {
                ExState& x = ex[k];
                x.dc += (rad[k] - x.dc) * 0.0015;
                const double v = (rad[k] - x.dc) * outN;
                x.in[i] = (float)airLp[k].f(v); calP += (v * v - calP) * 0.0001;
            }
        }
        for (int k = 0; k < nEx; ++k) {
            ExState& x = ex[k]; x.conv.process(x.in, x.res);
            for (int i = 0; i < kBlock; ++i) x.res[i] = (float)(x.in[i] * (1 - e.wet) + x.res[i] * e.wet);
        }

        // ------------------------------------------------------------------ slow logic, once per block (5 ms)
        const double bt = kBlock * dtA, rn = clampv(rpmS / e.redline, 0.0, 1.2);
        vt += ((e.vtec && rpmS > e.vtecRpm && loadS > 0.35 ? 1.0 : 0.0) - vt) * std::min(1.0, bt / 0.018);
        if (thrS > 0.5) peakLoad = std::max(peakLoad, thrS * rn);
        const double dThr = (thrS - lastThr) / bt; lastThr = thrS;
        liftT = thrS < 0.08 ? liftT + bt : 0;
        if (e.turbo) {
            const double tgt = clampv(std::pow(std::max(0.0, loadS * 1.25 - 0.2), 0.8) * std::pow(clampv(rn * 1.35, 0.0, 1.0), 0.9), 0.0, 1.0);
            const double tau = tgt > spool ? 0.28 + 0.5 * (1 - rn) : 0.75;
            spool += (tgt - spool) * std::min(1.0, bt / tau);
            if (dThr < -3.0 && spool > 0.3 && bovAmp < 0.05) { bovAmp = spool; bovT = 0; spool *= 0.8; }
        }
        s->turboSpin.store((float)spool);
        // overrun pops: strongest right after lifting from a hard pull, dying away as the exhaust cools
        if (thrS < 0.06 && rpmS > e.idle * 1.5 && peakLoad > 0.15) {
            const double hot = std::exp(-liftT / 1.1) * clampv((rn - 0.22) * 2.2, 0.0, 1.0);
            const double rate = e.pops * popS * (0.35 + peakLoad) * hot * 26.0 + popHeat * 3 * popS * e.pops;
            if (liftT > 0.05 && rng.uni() < rate * bt) { firePop(0.35 + 0.75 * peakLoad); popHeat *= 0.9; }
        } else if (limT > 0 && rng.uni() < 9 * popS * e.pops * bt) firePop(0.6);
        if (thrS > 0.06 && liftT <= 0) peakLoad *= std::exp(-bt / 2.5);
        else if (liftT > 2.5) peakLoad = 0;
        popHeat *= std::exp(-bt / 2.0);

        // starter motor: on while the engine is being spun without spark
        const bool spin = s->ignition.load() == 0 && rpmS > 90 && rpmS < 480 && rT > 90;
        double comp = 0; for (auto& c : cy) comp = std::max(comp, c.cyl.P() / ATM);

        // ------------------------------------------------------------------ mix
        const double mixT = s->mix.load(), indT = s->induction.load(), volT_ = s->volume.load();
        const double warm = s->temp.load();
        for (int i = 0; i < kBlock; ++i) {
            mixS += (mixT - mixS) * 0.001; indS += (indT - indS) * 0.001; volS += (volT_ - volS) * 0.001;
            const double e0 = ex[0].res[i], e1 = nEx > 1 ? ex[1].res[i] : e0;
            double L = nEx > 1 ? 0.78 * e0 + 0.36 * e1 : e0 * 0.8, Rr = nEx > 1 ? 0.36 * e0 + 0.78 * e1 : e0 * 0.8;
            // induction: throttle open = loud, breathing through the airbox resonance
            const double q = inHp.f(indSig[i]);
            const double opening = 0.06 + 0.94 * std::pow(thrS, 1.4);
            double ind = (inB1.f(q) * 1.6 + inB2.f(q) * 0.9 + q * 0.12) * (1 + 0.5 * rng.bi()) * opening * e.intake * (1 + 0.9 * vt) * indRef;
            // mechanical: valve seats, chains
            const double tick = rng.bi() * mechEnv; mechEnv *= 0.994;
            double mec = (mech1.f(tick) + 0.7 * mech2.f(tick)) * e.mech * mechRef * (0.35 + 0.65 * rn) * (1.25 - 0.25 * warm);
            double x = 0;
            wob += (rng.bi() - wob) * 0.0008;
            if (e.turbo) {
                const double hz = 1800 + 9200 * std::pow(spool, 0.8) * (1 + 0.02 * wob * 20);
                phT1 += hz * dtA; phT1 -= std::floor(phT1); phT2 += hz * 1.503 * dtA; phT2 -= std::floor(phT2);
                const double a = spool * spool * (0.3 + 0.7 * loadS);
                x += (std::sin(2 * PI * phT1) * 0.5 + std::sin(2 * PI * phT2) * 0.18 + turbB.f(rng.bi()) * 1.1) * a * turbRef * (e.turbo == 3 ? 0.45 : 1.0);
                if (bovAmp > 0.001) {
                    bovT += dtA; double g = bovAmp * std::exp(-bovT / (e.turbo == 2 ? 0.30 : 0.22)) * std::min(1.0, bovT / 0.006);
                    if (e.turbo == 2) { const double fz = 26 * std::exp(-bovT * 1.6) + 8; phF += fz * dtA; const double m = 0.5 + 0.5 * std::cos(2 * PI * phF); g *= 0.12 + 1.1 * m * m; }
                    x += bovB.f(rng.bi()) * g * turbRef * (e.turbo == 3 ? 1.6 : 4.2);
                    if (bovT > 1.4) bovAmp = 0;
                }
            }
            starter += ((spin ? 1.0 : 0.0) - starter) * (spin ? 0.0015 : 0.0006);
            if (starter > 0.002) {                       // ring gear whine that labours on every compression stroke
                squeeze += (clampv((comp - 2.0) / 6.0, 0.0, 1.0) - squeeze) * 0.002;
                phS += (330 + rpmS * 1.1) * (1 - 0.16 * squeeze) * dtA; phS -= std::floor(phS);
                const double w = std::sin(2 * PI * phS) + 0.55 * std::sin(4 * PI * phS + 1) + 0.4 * std::sin(6 * PI * phS) + 0.22 * std::sin(10 * PI * phS) + 0.5 * mech1.f(rng.bi());
                mec += w * starter * (0.6 + 0.6 * squeeze) * 0.016;
            }
            if (e.blower > 0) {
                phB += rpmS / 60 * e.blowerOrder * dtA * (1 + wob * 0.12); phB -= std::floor(phB);
                const double a = e.blower * (0.18 + 0.82 * loadS) * std::pow(rn, 1.3);
                x += (std::sin(2 * PI * phB) + 0.42 * std::sin(4 * PI * phB + 0.6) + 0.22 * std::sin(6 * PI * phB)) * a * turbRef * 1.5;
            }
            if (e.whine > 0) {
                phG += rpmS / 60 * e.whineOrder * dtA; phG -= std::floor(phG);
                x += (std::sin(2 * PI * phG) + 0.3 * std::sin(4 * PI * phG)) * e.whine * std::pow(rn, 1.5) * turbRef;
            }
            // cabin <-> tailpipe
            const double far = mixS, near = 1 - far;
            const double cL = cabL[1].f(cabL[0].f(L)), cR = cabR[1].f(cabR[0].f(Rr));
            const double low = cabBoost.f(0.5 * (L + Rr));
            const double ig = ind * indS * (0.55 + 0.9 * near), mg = mec * (0.25 + 0.9 * near), xg = x * indS * 1.4 * (0.6 + 0.6 * near);
            L = (L * (0.25 + 0.75 * far) + (cL * 0.55 + low * 0.5) * near) + ig + mg + xg;
            Rr = (Rr * (0.25 + 0.75 * far) + (cR * 0.55 + low * 0.5) * near) + ig + mg + xg;
            L = tone[0].f(outHp[0].f(L)); Rr = tone[1].f(outHp[1].f(Rr));

            // gentle levelling: keeps idle audible without flattening the pull
            const double pk = std::max(std::fabs(L), std::fabs(Rr));
            env += (pk - env) * (pk > env ? 0.004 : 0.00008);
            const double g = std::pow(std::max(env, 0.006) / 0.5, -0.45);
            L *= g * volS * 0.8; Rr *= g * volS * 0.8;
            if (fadeDir) { fade = clampv(fade + fadeDir * dtA / (fadeDir < 0 ? 0.06 : 0.18), 0.0, 1.0); if (fadeDir > 0 && fade >= 1) fadeDir = 0; }
            L *= fade; Rr *= fade;
            auto sat = [](double v) { return v / std::pow(1 + std::pow(std::fabs(v), 3.0), 1.0 / 3); };   // clean until loud, then soft
            blockL[i] = (float)(sat(L) * 0.98); blockR[i] = (float)(sat(Rr) * 0.98);
        }
        float m = 0; for (int i = 0; i < kBlock; ++i) m = std::max(m, std::fabs(blockL[i]));
        s->outLevel.store(m); s->calPulse.store((float)(std::sqrt(calP) / outN)); s->calInd.store((float)std::sqrt(calI)); s->shownRpm.store((float)rpmS);
        if (fadeDir < 0 && fade <= 0) { build(w); fadeDir = 1; }
        for (auto& c : cy) if (!(c.cyl.E > 0) || !(c.run.E > 0) || !std::isfinite(c.U) || !std::isfinite(ex[0].lastU)) { build(cur); fade = 0; fadeDir = 1; break; }
        have = kBlock;
    }

};

Synth::Synth() : d(new Impl(this)) {}
Synth::~Synth() { delete d; }
void Synth::setEngine(int i) { d->want.store(clampv(i, 0, (int)specs().size() - 1)); }

void Synth::loadIr(int id, const int16_t* pcm, int n) {
    if (id < 0 || id >= 16) return;
    n = std::min(n, 11000);
    auto sp = std::make_shared<IrSpectrum>();
    sp->parts = (n + kBlock - 1) / kBlock; sp->re.assign(sp->parts * Fft::N, 0); sp->im.assign(sp->parts * Fft::N, 0);
    double en = 0; for (int i = 0; i < n; ++i) en += (double)pcm[i] * pcm[i];
    const float norm = (float)(1.0 / std::sqrt(std::max(en, 1.0)));
    for (int p = 0; p < sp->parts; ++p) {
        float* re = &sp->re[p * Fft::N]; float* im = &sp->im[p * Fft::N];
        for (int i = 0; i < kBlock; ++i) {
            const int j = p * kBlock + i; if (j >= n) break;
            const float fadeOut = j > n - 1500 ? (float)(n - j) / 1500.0f : 1.0f;
            re[i] = pcm[j] * norm * fadeOut;
        }
        fft.run(re, im, false);
    }
    d->irs[id] = sp;
}

void Synth::render(float* out, int frames) {
    int done = 0;
    while (done < frames) {
        if (d->have == 0) d->block();
        const int n = std::min(frames - done, d->have), at = kBlock - d->have;
        for (int i = 0; i < n; ++i) { out[2 * (done + i)] = d->blockL[at + i]; out[2 * (done + i) + 1] = d->blockR[at + i]; }
        d->have -= n; done += n;
    }
}

}  // namespace fa5
