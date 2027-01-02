#include "engine_synth.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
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
    static constexpr double PC = 2.0 / DOF;     // pressure = PC * E / V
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
    // Divisions cost 20-odd cycles each on the small cores in head units, so everything below shares as few as it can.
    /** (1 + 0.2 e)^3.5 - 1, the pressure rise of a flow brought to rest, where e is its squared Mach number. */
    static inline double rise(double e) {
        const double x = 0.5 * (HCR - 1) * e;
        if (x < 0.25) return x * (3.5 + x * (4.375 + x * (2.1875 + x * (0.2734375 + x * (-0.02734375 + x * 0.0068359375)))));
        const double y = 1 + x, y3 = y * y * y; return std::sqrt(y3 * y3 * y) - 1;
    }
    inline void limitVelocity() {
        const double m = mass(), lim = HCR * PC * E * m;              // mom^2 at the speed of sound
        if (mom * mom > lim && lim > 0) { const double v = mom / m, c = lim / (m * m); mom *= std::sqrt(c / (v * v)); E += 0.5 * m * (v * v - c); }
    }
    inline void updateVelocity(double dt, double beta) {
        if (mom == 0) return;
        const double m = mass(), q = 1 / (m * E), iM = q * E, m0 = mom * mom;
        const double push = E * PC / len * rise(m0 * q * (1 / (HCR * PC))) * dt * beta;
        mom -= mom > 0 ? push : -push;
        E -= 0.5 * iM * (mom * mom - m0);
        if (E < 1e-9) E = 1e-9;
    }
};

/** Moves gas from a to b (or back) through an opening. Returns moles moved a -> b. */
inline double flow(Gas& a, Gas& b, double k, double dt, double areaA, double areaB) {
    if (k <= 0) return 0;
    // 1/n, 1/V and 1/E of both sides from a single division
    constexpr double PC = Gas::PC;
    const double p1_ = a.n * a.V, p2_ = a.E * b.n, p3_ = b.V * b.E, all = 1 / (p1_ * p2_ * p3_);
    const double i1 = all * p2_ * p3_, i2 = all * p1_ * p3_, i3 = all * p1_ * p2_;
    const double iNa = i1 * a.V, iVa = i1 * a.n, iEa = i2 * b.n, iNb = i2 * a.E, iVb = i3 * b.E, iEb = i3 * b.V;
    constexpr double IM = 1 / MAIR, MC = 1 / (HCR * PC);
    double pa = a.E * PC * iVa, pb = b.E * PC * iVb;
    if (a.mom > 0) pa += pa * Gas::rise(a.mom * a.mom * iNa * IM * iEa * MC);
    if (b.mom < 0) pb += pb * Gas::rise(b.mom * b.mom * iNb * IM * iEb * MC);
    const bool ab = pa > pb;
    Gas& src = ab ? a : b; Gas& dst = ab ? b : a;
    const double dir = ab ? 1 : -1, p0 = ab ? pa : pb, p1 = ab ? pb : pa, aS = ab ? areaA : areaB, aD = ab ? areaB : areaA;
    const double iNs = ab ? iNa : iNb, iNd = ab ? iNb : iNa, iEs = ab ? iEa : iEb, iRT = src.n * iEs * (1 / PC);      // 1 / (R T)
    double rate;
    if (p1 <= CHOKE_LIMIT * p0) rate = p0 * CHOKE_RATE * std::sqrt(iRT);
    else { const double r = p1 / p0, s = powInvHcr(r); rate = p0 * std::sqrt(std::max((2 * HCR / (HCR - 1)) * s * (s - r), 0.0) * iRT); }
    double f = dt * k * rate;
    // never move more than it takes to even out the two pressures, so small volumes stay stable
    const double per = src.E * iNs * PC * (iVa + iVb);
    if (f * per > p0 - p1) f = (p0 - p1) / per;
    f = std::min(f, 0.9 * src.n);
    if (!(f > 0)) return 0;
    const double frac = f * iNs, ke0 = (src.mom * src.mom * iNs + dst.mom * dst.mom * iNd) * (0.5 * IM);
    const double e = src.E * frac, fv = frac * src.V, fm = MAIR * f, nn = dst.n + f, ns = src.n - f, j = 1 / (nn * ns), iD = j * ns, iS = j * nn;
    dst.fuel = (dst.fuel * dst.n + f * src.fuel) * iD;
    dst.inert = (dst.inert * dst.n + f * src.inert) * iD;
    dst.o2 = (dst.o2 * dst.n + f * src.o2) * iD;
    dst.E += e; dst.n = nn;
    src.E -= e; src.n = ns;
    const double dp = src.mom * frac;
    src.mom -= dp; dst.mom += dp;
    const double iMs = iS * IM, iMd = iD * IM;
    dst.E -= 0.5 * (src.mom * src.mom * iMs + dst.mom * dst.mom * iMd) - ke0;
    // the moving slug pushes both volumes along, no faster than sound
    const double c2S = HCR * PC * src.E * iMs, c2D = HCR * PC * dst.E * iMd, g = fv / (dt * aD * aS);
    double uD = g * aS, uS = g * aD;
    if (uD * uD > c2D) uD = std::sqrt(std::max(c2D, 0.0));
    if (uS * uS > c2S) uS = std::sqrt(std::max(c2S, 0.0));
    const double mS0 = src.mom * src.mom, mD0 = dst.mom * dst.mom;
    dst.mom += uD * dir * fm; src.mom += uS * dir * fm;
    src.E -= 0.5 * iMs * (src.mom * src.mom - mS0);
    dst.E -= 0.5 * iMd * (dst.mom * dst.mom - mD0);
    if (src.E < 1e-9) src.E = 1e-9;
    if (dst.E < 1e-9) dst.E = 1e-9;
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
    void peak(double fc, double q, double db, double fs) {   // keeps its state, so gains can move while playing
        const double A = std::pow(10, db / 40), w = 2 * PI * fc / fs, al = std::sin(w) / (2 * q), a0 = 1 + al / A;
        b0 = (1 + al * A) / a0; b1 = -2 * std::cos(w) / a0; b2 = (1 - al * A) / a0; a1 = b1; a2 = (1 - al / A) / a0;
    }
    void shelfHi(double fc, double db, double fs) {
        const double A = std::pow(10, db / 40), w = 2 * PI * fc / fs, cw = std::cos(w), s = std::sin(w) / 2 * std::sqrt(2.0), sA = 2 * std::sqrt(A) * s;
        const double a0 = (A + 1) - (A - 1) * cw + sA;
        b0 = A * ((A + 1) + (A - 1) * cw + sA) / a0; b1 = -2 * A * ((A - 1) + (A + 1) * cw) / a0; b2 = A * ((A + 1) + (A - 1) * cw - sA) / a0;
        a1 = 2 * ((A - 1) - (A + 1) * cw) / a0; a2 = ((A + 1) - (A - 1) * cw - sA) / a0;
    }
    inline double f(double x) { const double y = b0 * x + z1; z1 = b1 * x - a1 * y + z2; z2 = b2 * x - a2 * y; return y; }
};

/** The same filter on two channels at once. */
typedef double Two __attribute__((vector_size(16)));
struct Biquad2 {
    Two z1{}, z2{};
    inline void run(const Biquad& c, Two* x, int n) {
        const Two b0{c.b0, c.b0}, b1{c.b1, c.b1}, b2{c.b2, c.b2}, a1{c.a1, c.a1}, a2{c.a2, c.a2}; Two u = z1, v = z2;
        for (int i = 0; i < n; ++i) { const Two q = x[i], y = b0 * q + u; u = b1 * q - a1 * y + v; v = b2 * q - a2 * y; x[i] = y; }
        z1 = u; z2 = v;
    }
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

constexpr int kEq = 12;
const double EQ_HZ[kEq] = {50, 80, 125, 200, 315, 500, 800, 1250, 2000, 3150, 5000, 8000};

/** Reflections inside the pipe and bodywork, generated: a few early bounces, then noise that darkens as it dies. */
std::shared_ptr<IrSpectrum> makeRing(uint32_t seed, double ms) {
    Rng r; r.s = seed * 2654435761u + 12345u; for (int i = 0; i < 8; ++i) r.next();
    const int n = std::min(8192, (int)(ms * 5.5e-3 * kRate) + 256);
    std::vector<double> h(n, 0.0); double lp = 0, en = 0;
    for (int i = 0; i < n; ++i) {
        const double t = i / (double)kRate, k = 0.75 * std::exp(-t / 0.012) + 0.10;
        lp += (r.bi() - lp) * k;
        h[i] = lp * std::exp(-t * 1000 / ms) * std::min(1.0, t / 0.0012) * (i > n - 256 ? (n - i) / 256.0 : 1.0);
    }
    for (int j = 0; j < 7; ++j) { const int at = (int)(kRate * (0.0006 + 0.009 * r.uni())); if (at < n) h[at] += r.bi() * 2.2 * std::exp(-at / (0.005 * kRate)); }
    for (double v : h) en += v * v;
    const double g = 1 / std::sqrt(en);
    auto sp = std::make_shared<IrSpectrum>();
    sp->parts = (n + kBlock - 1) / kBlock; sp->re.assign(sp->parts * Fft::N, 0); sp->im.assign(sp->parts * Fft::N, 0);
    for (int p = 0; p < sp->parts; ++p) {
        float* re = &sp->re[p * Fft::N];
        for (int i = 0; i < kBlock && p * kBlock + i < n; ++i) re[i] = (float)(h[p * kBlock + i] * g);
        fft.run(re, &sp->im[p * Fft::N], false);
    }
    return sp;
}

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
            const float *__restrict ar = &xr[q * N], *__restrict ai = &xi[q * N], *__restrict hr = &ir->re[p * N], *__restrict hi = &ir->im[p * N]; float *__restrict zr = yr, *__restrict zi = yi;
            for (int i = 0; i < N / 2; ++i) { zr[i] += ar[i] * hr[i] - ai[i] * hi[i]; zi[i] += ar[i] * hi[i] + ai[i] * hr[i]; }
            { const int i = N / 2; zr[i] += ar[i] * hr[i] - ai[i] * hi[i]; zi[i] += ar[i] * hi[i] + ai[i] * hr[i]; }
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
    /** Position shared by lines that were pushed in step. */
    struct Spot { int i; float f; };
    inline Spot spot(double d) const { d = clampv(d, 1.0, (double)N - 3); const int q = (int)d; return {w - q - 1, (float)(1 - (d - q))}; }
    inline double at(Spot p) const { return b[p.i & (N - 1)] * (1 - p.f) + b[(p.i + 1) & (N - 1)] * p.f; }
    inline double at(double d) const {
        d = clampv(d, 1.0, (double)N - 3); const int q = (int)d; const double f = 1 - (d - q); const int i = w - q - 1;
        return b[i & (N - 1)] * (1 - f) + b[(i + 1) & (N - 1)] * f;
    }
};

struct Row { double vol; float tor, in, ex, in2, ex2, pad; };

struct CylState {
    Gas run, cyl;
    double phase0 = 0, lastPhase = 0;
    bool lit = false;
    double tx = 0, ty = 0, lastV = 0, speed = 0, eff = 1, gf = 0, go = 0;
    double prevInK = 0, prevExK = 0;
    double ind = 0;
    double U = 0, Up = 0, Un = 0, U1 = 0;                      // volume flow out of the port, m3/s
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
    Biquad gritLp;
    float in[kBlock], dry[kBlock], res[kBlock];
    struct Pop {
        double t = 0, wait = 0, len = 0, amp = 0, decay = 0, lpK = 1, lp = 0, boom = 0, hz = 80;
        // running versions of the sines and decays, so a pop costs a handful of multiplications per sample
        double pc = 1, ps = 0, dpc = 1, dps = 0, bc = 1, bs = 0, dbc = 1, dbs = 0, en = 1, ken = 1, et = -0.35, ket = 1, eb = 1, keb = 1;
        void arm(double dt) { const double a = PI * dt / len, b = 2 * PI * hz * dt; dpc = std::cos(a); dps = std::sin(a); dbc = std::cos(b); dbs = std::sin(b); ken = std::exp(-dt / decay); ket = std::exp(-dt / (len * 2)); keb = std::exp(-dt / 0.030); }
    } pops[12];
};

/** Stereo limiter that sees peaks coming, so it turns down smoothly instead of clipping. */
struct Limiter {
    static constexpr int N = 72;                // 1.5 ms of warning
    float l[N] = {}, r[N] = {}, need[N]; double box[N], sum = N, rel = 1; int at = 0;
    Limiter() { for (int i = 0; i < N; ++i) need[i] = box[i] = 1; }
    void run(double& L, double& R, double top) {
        const double pk = std::max(std::fabs(L), std::fabs(R)), want = pk > top ? top / pk : 1.0;
        rel = want < rel ? want : rel + (want - rel) * 0.00042;      // lets go over about 50 ms
        need[at] = (float)rel; float m = 1; for (int i = 0; i < N; ++i) m = need[i] < m ? need[i] : m;
        sum += m - box[at]; box[at] = m;
        const float oL = l[at], oR = r[at]; l[at] = (float)L; r[at] = (float)R; at = (at + 1) % N;
        const double g = std::min(1.0, sum / N); L = oL * g; R = oR * g;
    }
};

}  // namespace

// =========================================================================================== impl
struct Synth::Impl {
    Synth* s;
    double eqNow[kEq] = {};
    Biquad2 eq2[kEq], ord2[3], pEq2[kEq];
    std::atomic<int> want{0};
    int cur = -1;
    const Spec* sp = nullptr;
    std::vector<CylState> cy;
    ExState ex[2];
    int nEx = 1;
    double area = 0, runA = 0, kRunner = 0;
    double yP = 0, yM = 0, yC = 0;              // pipe areas: primary, mid, chamber
    std::vector<double> volT, inT, exT, inT2, exT2, torT; std::vector<Row> rows;
    double cHot = 600, cPipe = 550, iHot = 80, Zp = 1, lpK = 1, loss = 0.3, adv = 20, indHeld = 0, rnNow = 0;
    double vt = 0;                              // VTEC blend
    double theta = 0;                           // crank angle, deg in 0..720
    double drA = 0, drB = 0;
    double rpmS = 0, dRpm = 0, thrS = 0, loadS = 0, popS = 0, mixS = 0.7, indS = 0.6, volS = 0;
    double spool = 0, bovAmp = 0, bovT = 0, peakLoad = 0, liftT = 9, lastThr = 0;
    bool full = true;                           // gas at every sample; every other one only when the processor can't keep up
    double opening = 0.06, lev = 1, tqNow = 0, limT = 0, torqueAvg = 0, Tex = 800;
    double brapQ[2] = {0.6, 0.6};
    Rng rng;
    // burble, pops and bangs run through an exhaust of their own, so no other slider touches them
    ExState px[2]; double popHold = 0; Biquad pCab[4], pBoost, pHp[2], pAir[2];
    Limiter lim; Biquad subCut[2][2], reach[2][3]; double loudS = 0, xS = 0;
    Biquad popEq[kEq];
    Biquad uBass[2], uGrowl[2], uRasp[2], uInt;
    Biquad inB1, inB2, inHp, bovB, turbB, mech1, mech2, cabL[2], cabR[2], outHp[2], tone[2], airLp[2], cabBoost;
    double phT1 = 0, phT2 = 0, phB = 0, phG = 0, phF = 0, phS = 0, squeeze = 0, starter = 0, wob = 0, mechEnv = 0;
    double env = 0, fade = 1; int fadeDir = 0;
    double bangIn = 0, sinceBang = 9, lastRpm = 0, slope = 0, gurgle = 0.5, firePh = 0; bool limWas = false, armed = false;
    double popHeat = 0;                         // unburnt fuel sitting in the exhaust
    float blockL[kBlock], blockR[kBlock]; int have = 0;
    unsigned tick = 0;
    double Pm = ATM * 0.4, flap = 0, outN = 1, indRef = 1, calP = 0, calI = 0;
    static constexpr int POP_SPEC = 12;         // MY K20's pipes carry the pops for every car
    const double popN = 1.0 / CALIB[12].pulse;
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
        rows.resize(TAB + 2); for (int i = 0; i <= TAB + 1; ++i) { const int k = i > TAB ? 1 : i; rows[i] = {volT[k], (float)torT[k], (float)inT[k], (float)exT[k], (float)inT2[k], (float)exT2[k], 0}; }
        indHeld = 0;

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
            ex[i].conv.set(makeRing(index * 2 + i + 1, e.ring));
            tone[i].shelfHi(2500, e.bright, kRate); airLp[i].low(e.air, 0.6, kRate);
            cabL[i].low(1500, 0.6, kRate); cabR[i].low(1500, 0.6, kRate); outHp[i].high(28, 0.7, kRate);
        }
        const Spec& q = specs()[POP_SPEC];
        for (int i = 0; i < 2; ++i) {
            px[i] = ExState(); px[i].nlp.set(3200, kRate); px[i].hiss.high(250, 0.7, kRate); px[i].conv.set(makeRing(POP_SPEC * 2 + i + 1, q.ring));
            pAir[i].low(q.air, 0.6, kRate); pHp[i].high(28, 0.7, kRate); pCab[i * 2].low(1500, 0.6, kRate); pCab[i * 2 + 1].low(1500, 0.6, kRate);
        }
        for (auto& c : subCut) { c[0].high(42, 0.54, kRate); c[1].high(42, 1.31, kRate); }
        for (int b = 0; b < kEq; ++b) { popEq[b].peak(EQ_HZ[b], 2.1, q.eqL[b], kRate); pEq2[b] = Biquad2(); eq2[b] = Biquad2(); }
        for (auto& o : ord2) o = Biquad2();
        for (auto& x : ex) x.gritLp.low(170, 0.6, kRate);
        pBoost.band(95, 0.9, kRate); popHold = 0;
        inB1.band(e.airbox, e.airboxQ, kRate); inB2.band(343.0 / (4 * (e.inRunLen + 0.1)), 2.0, kRate); inHp.high(60, 0.7, kRate);
        bovB.band(e.fx ? 2300 : 3200, e.fx ? 0.7 : 0.8, kRate); turbB.band(5200, 1.2, kRate);
        mech1.band(2600, 2.5, kRate); mech2.band(5200, 3, kRate); cabBoost.band(95, 0.9, kRate);
        spool = 0; bovAmp = 0; popHeat = 0; bangIn = 0; sinceBang = 9; limWas = false; armed = false; slope = 0; lastRpm = ownRpm(); env = 0; torqueAvg = 0; vt = 0; Tex = 800; for (double& q : eqNow) q = 0; calP = 0; calI = 0;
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
        double eff = (mixF * rnd + (1 - mixF)) * (1 - std::min(0.8, e.vary * (0.4 + 1.2 * fxv(Synth::ROUGH))) * rng.uni()) * c.att;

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

    /** Everything that happens inside the cylinders and intake runners during dt. */
    void gasStep(double dt, int sub, double rpmT, bool spark, bool cut, double over) {
        const Spec& e = *sp;
        // crank: follows the car, with the small unevenness each firing stroke really causes
        torqueAvg += (tqNow - torqueAvg) * std::min(1.0, dt * std::max(4.0, rpmT / 60));
        const double J = 0.16 + 0.03 * cy.size() / 4;
        dRpm += (tqNow - torqueAvg) / J * dt * (30 / PI) * 0.8;
        dRpm *= 1 - std::min(0.5, dt * 14);
        dRpm = clampv(dRpm, -0.06 * rpmT - 5, 0.06 * rpmT + 5);
        if (full) { drA += (rng.bi() - drA) * 0.0016; drB += (drA - drB) * 0.004; } else { drA += (rng.bi() - drA) * 0.00226; drB += (drA - drB) * 0.008; }     // slow, uneven breathing of the crank speed, about 10 Hz
        const double rn = std::max(0.0, (rpmT + dRpm) * (1 + e.drift * 2 * fxv(Synth::ROUGH) * clampv(drB * 95, -3.0, 3.0))), h = dt / sub, dTh = rn * 6.0 * h;
        rnNow = rn; if ((tick & 15) == 1) adv = e.advLow + (e.advHigh - e.advLow) * clampv(rpmT / (e.redline * 0.55), 0.0, 1.0);
        const double at = 720 - adv, wall = PI * e.bore * 1e-3 / area, iDt = 1 / dt, toU = R * Tex / ATM * iDt;
        cHot = 20.05 * std::sqrt(Tex); cPipe = cHot * 0.905538513813741668; iHot = kRate / cHot;   // sqrt(0.82)
        Zp = ATM * MAIR / (R * Tex) * cHot / yP;
        double indFlow = 0, tq = 0;
        Gas pl; pl.n = 1e3; pl.V = pl.n * R * 310 / Pm; pl.E = 310 * 0.5 * DOF * pl.n * R; pl.len = 1;
        pl.fuel = over > 0.9 ? 0.0 : 1.0 / 41; pl.o2 = (1 - pl.fuel) * 0.25; pl.inert = (1 - pl.fuel) * 0.75;
        Gas port; port.n = 1e3; port.len = 1;

        for (auto& c : cy) { c.Up = c.U; c.U = 0; }
        for (int k = 0; k < sub; ++k) {
            theta += dTh; if (theta >= 720) theta -= 720;
            for (size_t i = 0; i < cy.size(); ++i) {
                CylState& c = cy[i];
                double ph = theta - c.phase0; if (ph < 0) ph += 720;
                const double tx = ph * (TAB / 720.0); const int ti = (int)tx; const double tf = tx - ti; const Row &r0 = rows[ti], &r1 = rows[ti + 1];
                const double V = r0.vol + (r1.vol - r0.vol) * tf;
                // pressure work and heat into the walls, from one division
                const double j = 1 / (c.cyl.V * c.cyl.n), P0 = c.cyl.E * Gas::PC * j * c.cyl.n;
                c.cyl.E = std::max(1e-9, c.cyl.E - P0 * (V - c.cyl.V));
                c.cyl.E += (363.15 - c.cyl.E * (Gas::PC / R) * j * c.cyl.V) * (V * wall + 2 * area) * 100 * h;
                c.cyl.V = V;
                if (k == 0) tq += (P0 - ATM) * (r0.tor + (r1.tor - r0.tor) * tf);
                if (c.lastPhase < at && ph >= at && !c.lit && spark) {
                    if (cut) popHeat = std::min(1.0, popHeat + 0.02);
                    else if (over > 0 && rng.uni() < over * (1 - 0.16 * e.pops * (0.4 + popS))) popHeat = std::min(1.0, popHeat + 0.004);
                    else ignite(c, i, rn);
                }
                c.lastPhase = ph > 719.99 ? 0 : ph;

                double kI = r0.in + (r1.in - r0.in) * tf, kE = r0.ex + (r1.ex - r0.ex) * tf;
                if (vt > 0) { kI += (r0.in2 + (r1.in2 - r0.in2) * tf - kI) * vt; kE += (r0.ex2 + (r1.ex2 - r0.ex2) * tf - kE) * vt; }
                if (kI > 0 || (((full ? tick : tick >> 1) + i) & 1)) {       // runner gas moves slowly while its valve is shut: half rate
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
                    port.n = 1e3; port.V = port.n * R * 750 / c.portP; port.E = 750 * 0.5 * DOF * port.n * R; port.mom = 0;
                    port.fuel = 0; port.o2 = 0; port.inert = 1;
                    const double Tc = c.cyl.T(), f = flow(c.cyl, port, kE, h, area, yP);
                    c.cyl.limitVelocity();
                    c.U += f * toU;                      // volume flow in the pipe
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
        tqNow = tq; indHeld = indFlow * iDt;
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

        ++tick;
        if ((tick & 1) && full == (s->fluidSteps.load() == 0 && e.redline < 12000)) { full = !full; for (auto& c : cy) c.Up = c.U; }
        if (full) { gasStep(dt, sub, rpmT, spark, cut, over); for (auto& c : cy) c.Un = c.U; }
        else { if (tick & 1) gasStep(dt * 2, sub, rpmT, spark, cut, over); for (auto& c : cy) c.Un = (tick & 1) ? 0.5 * (c.Up + c.U) : c.U; }
        const double indFlow = indHeld * dt, rn = rnNow;

        // ---- headers: each port launches a wave, the collector scatters what arrives
        double sumP[2] = {0, 0}; int cnt[2] = {0, 0};
        // quiet running leaves the exhaust valves shut and the pulses soft; load and revs open it up
        if ((tick & 15) == 1) { lpK = 1 - std::exp(-2 * PI * (e.softLp + (e.pulseLp - e.softLp) * flap) * dt); loss = e.muffLoss + (0.7 - e.muffLoss) * (1 - flap) * e.valved; }
        for (size_t i = 0; i < cy.size(); ++i) {
            CylState& c = cy[i];
            const double d = c.len * iHot; const Line::Spot p = c.bwd.spot(d); const double back = c.bwd.at(p) * 0.88;
            c.U1 += (c.Un - c.U1) * 0.6;
            const double out = back * 0.92 + Zp * c.U1;
            c.portP = ATM + clampv(back + out, -0.55 * ATM, 3.0 * ATM);
            // a tall wave travels faster than a small one, so its front steepens on the way
            const double v0 = c.fwd.at(p);
            const double sh = d * e.steep * 0.857 * clampv(v0 * (1 / ATM), -0.3, 0.9);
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
            x.lpP += (j1[b] - x.lpP) * lpK; x.lpP2 += (x.lpP - x.lpP2) * lpK;
            const double v0 = x.f1.at(d1);
            arr[b] = x.f1.at(std::max(1.0, d1 - d1 * e.steep * 0.7 * clampv(v0 / ATM, -0.25, 0.5))) * 0.98;
            x.f1.push(x.lpP2);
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

    /** The effects exhaust: collector pipe, chamber and tail, fed only by things lighting off inside it. */
    void popPipe(double dt, double* rad) {
        const Spec& e = specs()[POP_SPEC];
        const double c0 = 20.05 * std::sqrt(800.0 * 0.82), am = PI * e.midD * e.midD / 4 * 1e-6, ac = am * e.muff;
        const double d1 = e.midLen / c0 * kRate, d2 = e.muffLen / (c0 * 0.93) * kRate, d3 = e.tail / (c0 * 0.9) * kRate, loss = e.muffLoss;
        const double lpK = 1 - std::exp(-2 * PI * (e.softLp + (e.pulseLp - e.softLp) * flap) * dt);
        double arr[2];
        for (int b = 0; b < 2; ++b) {
            ExState& x = px[b];
            const double ret = x.b1.at(d1) * 0.90;
            double pop = 0;
            for (auto& q : x.pops) if (q.amp > 0) {      // fuel lighting off in the pipe
                if (q.wait > 0) { q.wait -= dt; continue; }
                q.t += dt;
                double c = q.pc * q.dpc - q.ps * q.dps; q.ps = q.ps * q.dpc + q.pc * q.dps; q.pc = c;
                c = q.bc * q.dbc - q.bs * q.dbs; q.bs = q.bs * q.dbc + q.bc * q.dbs; q.bc = c;
                q.en *= q.ken; q.eb *= q.keb;
                double p = q.ps; if (q.t >= q.len) { p = q.et; q.et *= q.ket; }
                const double raw = p + rng.bi() * q.en * 0.55;
                q.lp += (raw - q.lp) * q.lpK;
                pop += q.amp * (q.lp + q.boom * q.bs * q.eb);
                if (q.t > q.len * 8 + q.decay * 6 + (q.boom > 0.15 ? 0.12 : 0.02)) q.amp = 0;
            }
            x.lpP += (ret - x.lpP) * lpK; x.lpP2 += (x.lpP - x.lpP2) * lpK;
            const double v0 = x.f1.at(d1);
            arr[b] = x.f1.at(std::max(1.0, d1 - d1 * e.steep * 0.7 * clampv(v0 / ATM, -0.25, 0.5))) * 0.98;
            x.f1.push(x.lpP2 + pop);
        }
        const double m = 0.5 * (arr[0] + arr[1]);
        for (int b = 0; b < 2; ++b) {
            ExState& x = px[b]; arr[b] += (m - arr[b]) * e.cross;
            const double back2 = x.b2.at(d2), pA = 2 * (am * arr[b] + ac * back2) / (am + ac);
            x.b1.push(pA - arr[b]);
            x.lpM += (x.f2.at(d2) - x.lpM) * (1 - 0.85 * loss);
            const double f2 = x.lpM * (1 - 0.35 * loss), back3 = x.b3.at(d3);
            x.f2.push(pA - back2);
            const double pB = 2 * (ac * f2 + am * back3) / (am + ac);
            x.b2.push((pB - f2) * (1 - 0.25 * loss));
            x.nz = x.nlp.f(rng.bi());
            const double dj = d3 + e.jitter * (1.0 + x.nz * 2.2) * (0.3 + 0.7 * flap), v0 = x.f3.at(d3);
            const double f3 = x.f3.at(std::max(1.0, dj - d3 * e.steep * 0.6 * clampv(v0 / ATM, -0.2, 0.4)));
            x.f3.push(pB - back3);
            x.lpR += (f3 - x.lpR) * 0.42;
            const double refl = -e.reflect * x.lpR; x.b3.push(refl);
            const double U = (f3 - refl) / ATM;
            rad[b] = (U - x.lastU) * 9.0 + U * e.body * 9.0 + x.hiss.f(x.nz) * e.breath * 1.6 * std::fabs(U);
            x.lastU = U;
        }
    }

    /** One ignition in the pipe, after a short wait. Every one gets its own length, tone and side. */
    void ignitePipe(double amp, double wait, double len, double decay, double fc, double boom) {
        ExState& x = px[rng.next() & 1]; popHold = std::max(popHold, wait + len * 8 + decay * 6 + 0.7);
        ExState::Pop* q = &x.pops[0];
        for (auto& c : x.pops) { if (c.amp <= 0) { q = &c; break; } if (c.t > q->t) q = &c; }
        *q = ExState::Pop(); q->wait = wait; q->len = len; q->amp = ATM * amp; q->decay = decay;
        q->lpK = 1 - std::exp(-2 * PI * fc / kRate); q->boom = boom; q->hz = 62 + 50 * rng.uni(); q->arm(1.0 / kRate);
    }
    /** A crackle: fuel rarely burns in one go, so it stutters. */
    void firePop(double strength) {
        const int n = 1 + (int)(rng.uni() * rng.uni() * 4.4); double w = 0;
        for (int i = 0; i < n; ++i) {
            ignitePipe(strength * std::pow(10.0, -0.75 * rng.uni()) * (i ? 0.7 : 1.0), w, 0.0004 + 0.0011 * rng.uni(), 0.004 + 0.016 * rng.uni(), 700 + 5200 * rng.uni() * rng.uni(), 0.06);
            w += 0.004 + 0.016 * rng.uni();
        }
    }
    /** The big ones: a full charge going off, with a low thump and a ragged tail. */
    void fireBang(double strength) {
        ignitePipe(strength * (1.3 + 0.8 * rng.uni()), 0, 0.0008 + 0.0009 * rng.uni(), 0.022 + 0.026 * rng.uni(), 2200 + 3800 * rng.uni(), 0.30);
        double w = 0.012; const int n = 1 + (int)(rng.uni() * 3);
        for (int i = 0; i < n; ++i) { w += 0.010 + 0.030 * rng.uni(); ignitePipe(strength * (0.25 + 0.45 * rng.uni()), w, 0.0005 + 0.0010 * rng.uni(), 0.008 + 0.018 * rng.uni(), 900 + 3200 * rng.uni(), 0.08); }
    }

    float fxv(Synth::Fx i) const { return s->fx[i].load(std::memory_order_relaxed); }

    /** Revs as the driver sees them on his own tach, whatever engine is playing. */
    double ownS = -1;
    double ownRpm() {
        const double o = s->ownRpm.load();
        if (o < 0) return ownS = 780 + (rpmS - sp->idle) / (sp->redline - sp->idle) * 7220;
        return ownS = ownS < 0 ? o : ownS + (o - ownS) * 0.4;
    }

    /** Burble, crackles and bangs, each with the driver's own settings. */
    void fxLogic(double bt, double rn, double dThr) {
        const double rk = ownRpm(), slopeNow = (rk - lastRpm) / bt; lastRpm = rk;
        slope += (slopeNow - slope) * std::min(1.0, bt / 0.045);
        // revs dropping like a stone means the clutch is in: that's a shift or a free rev, not engine braking
        const bool clutch = slope < -3200;
        const bool may = clutch ? fxv(Synth::ON_SHIFT) > 0.5f : fxv(Synth::ON_DECEL) > 0.5f;
        const bool mayP = clutch ? fxv(Synth::P_SHIFT) > 0.5f : fxv(Synth::P_DECEL) > 0.5f;
        const bool lifted = thrS < 0.06 && liftT > 0.05;
        if (thrS > 0.14) { armed = true; }

        // ---- burble: the mixture keeps lighting late, so it gurgles along with the firing order
        const double B = fxv(Synth::BURBLE);
        if (B > 0.01 && armed && lifted) {
            const double secs = fxv(Synth::B_SECS), ag = fxv(Synth::B_AGGRO), tone = fxv(Synth::B_TONE), from = fxv(Synth::B_RPM);
            const double tail = secs > 5.9 ? 1.0 : clampv((secs - liftT) / (0.45 * secs), 0.0, 1.0), up = clampv((rk - from) / 350.0, 0.0, 1.0);
            if (tail <= 0) armed = false;
            gurgle += (rng.uni() - gurgle) * std::min(1.0, bt * 26);
            if (may && tail * up > 0) for (firePh += rk / 30.0 * bt; firePh >= 1; firePh -= 1) {
                const double p = (0.16 + 0.66 * ag) * std::sqrt(tail) * up * clampv((gurgle - 0.18) * 2.3, 0.15, 1.0);
                if (rng.uni() > p) continue;
                const double r = rng.uni(), sharp = clampv(tone + 0.25 * (rng.uni() - 0.5), 0.0, 1.0);
                ignitePipe(B * 1.6 * (0.10 + 0.34 * r * r + 0.10 * ag) * (0.55 + 0.45 * tail), bt * rng.uni(), 0.0024 - 0.0017 * sharp + 0.0005 * rng.uni(),
                           0.010 - 0.005 * sharp + 0.006 * rng.uni(), 480 + 4200 * sharp * sharp + 500 * rng.uni(), 0.10 * (1 - sharp));
            }
        } else if (thrS > 0.06) firePh = 0;

        // ---- pops and bangs
        const double P = fxv(Synth::POPS), size = fxv(Synth::P_BANG), often = 0.25 + 1.9 * fxv(Synth::P_RATE);
        const double above = clampv((rk - fxv(Synth::P_RPM)) / 300.0, 0.0, 1.0);
        if (bangIn > 0 && (bangIn -= bt) <= 0) fireBang((0.35 + 0.75 * size) * (0.35 + 0.65 * P));
        if (P > 0.01) {
            const bool any = fxv(Synth::P_SHIFT) > 0.5f || fxv(Synth::P_DECEL) > 0.5f;
            if (any && size > 0.01 && above > 0 && dThr < -4.0 && peakLoad > 0.42 && sinceBang > 0.45 && rng.uni() < 0.2 + 0.7 * size) { bangIn = 0.035 + 0.07 * rng.uni(); sinceBang = 0; }
            if (lifted && mayP && above > 0 && peakLoad > 0.10) {
                const double hot = std::exp(-liftT / 1.3);
                if (rng.uni() < often * (0.3 + peakLoad) * hot * above * 15.0 * bt) {
                    if (peakLoad > 0.5 && rng.uni() < 0.14 * size) fireBang((0.30 + 0.65 * size) * (0.35 + 0.65 * P)); else firePop((0.15 + 0.85 * P) * (0.5 + 0.8 * peakLoad));
                }
            }
            if (limT > 0 && !limWas && fxv(Synth::ON_LIMIT) > 0.5f) { if (size > 0.01) fireBang((0.35 + 0.55 * size) * (0.35 + 0.65 * P)); else firePop(0.3 + 0.5 * P); }
        }
        limWas = limT > 0; sinceBang += bt;
        if (thrS > 0.06 && liftT <= 0) peakLoad *= std::exp(-bt / 2.5); else if (liftT > 2.5) peakLoad = 0;
    }

    void block() {
        const int w = want.load();
        if (w != cur && fadeDir == 0) fadeDir = -1;
        if (cur < 0) { build(w); fadeDir = 0; fade = 0; fadeDir = 1; }
        const Spec& e = *sp;
        const double dtA = 1.0 / kRate;

        const double rT = s->rpm.load(), tT = clampv<double>(s->throttle.load(), 0, 1), lT = clampv<double>(s->load.load(), 0, 1);
        float indSig[kBlock];
        const int sub = std::max(1, s->fluidSteps.load());
        popS = fxv(Synth::POPS);
        popHold -= kBlock * dtA; const bool popsOn = popHold > 0;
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
            if (popsOn) { double pr[2]; popPipe(dtA, pr); for (int k = 0; k < 2; ++k) { ExState& x = px[k]; x.dc += (pr[k] - x.dc) * 0.0015; x.in[i] = (float)pAir[k].f((pr[k] - x.dc) * popN); } }
            if (e.fx) {                                  // no engine to simulate, but the limiter still bangs
                if (rpmS >= e.limiter * 0.992 && limT <= -0.055) limT = 0.06;
                limT -= dtA; indSig[i] = 0; continue;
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
        if (popsOn) {
            const Spec& q = specs()[POP_SPEC]; Two tw[kBlock];
            for (int k = 0; k < 2; ++k) { px[k].conv.process(px[k].in, px[k].res); for (int i = 0; i < kBlock; ++i) tw[i][k] = px[k].in[i] * (1 - q.wet) + px[k].res[i] * q.wet; }
            for (int b = 0; b < kEq; ++b) pEq2[b].run(popEq[b], tw, kBlock);
            for (int k = 0; k < 2; ++k) for (int i = 0; i < kBlock; ++i) px[k].res[i] = (float)tw[i][k];
        }
        const int nX = e.fx ? 0 : nEx;
        for (int k = 0; k < nX; ++k) {
            ExState& x = ex[k]; x.conv.process(x.in, x.res);
            for (int i = 0; i < kBlock; ++i) x.res[i] = (float)(x.in[i] * (1 - e.wet) + x.res[i] * e.wet);
        }
        // balance of the firing note itself: follows the revs, so it works at every rpm
        const double move = clampv((rpmS / e.redline - 0.16) / 0.30, 0.0, 1.0), f1 = clampv(rpmS / 120.0 * cy.size(), 20.0, 6000.0);
        const double oDb[3] = {e.ordH * move, e.ord1 * move, e.ord2 * move}, oMul[3] = {0.5, 1, 2}, oQ[3] = {1.2, 2.2, 2.6};
        if (nX) {
            Two tw[kBlock]; for (int i = 0; i < kBlock; ++i) tw[i] = Two{ex[0].res[i], nX > 1 ? ex[1].res[i] : 0.0};
            Biquad q;
            for (int o = 0; o < 3; ++o) { q.peak(f1 * oMul[o], oQ[o], oDb[o], kRate); ord2[o].run(q, tw, kBlock); }
            const double gr = 13.0 * (e.grit * 2 * fxv(Synth::ROUGH) + 0.35 * std::max(0.0, fxv(Synth::ROUGH) - 0.5)) * (0.25 + 0.75 * move);
            for (int i = 0; i < kBlock; ++i) tw[i] *= Two{std::max(0.0, 1 + gr * ex[0].gritLp.f(rng.bi())), nX > 1 ? std::max(0.0, 1 + gr * ex[1].gritLp.f(rng.bi())) : 1.0};
            // the car's own tone, blending from quiet running to on the gas
            for (int b = 0; b < kEq; ++b) {
                const double db = e.eqQ[b] + (e.eqL[b] - e.eqQ[b]) * clampv(flap * 1.15, 0.0, 1.0) + e.eqH[b] * clampv((rpmS / e.redline - 0.32) / 0.34, 0.0, 1.0) * clampv(flap * 1.4 - 0.4, 0.0, 1.0);
                if (std::fabs(db) < 0.05 && std::fabs(eqNow[b]) < 0.05) continue;
                eqNow[b] = db; q.peak(EQ_HZ[b], 2.1, db, kRate); eq2[b].run(q, tw, kBlock);
            }
            for (int i = 0; i < kBlock; ++i) { ex[0].res[i] = (float)tw[i][0]; if (nX > 1) ex[1].res[i] = (float)tw[i][1]; }
        }

        // ------------------------------------------------------------------ slow logic, once per block (5 ms)
        const double bt = kBlock * dtA, rn = clampv(rpmS / e.redline, 0.0, 1.2);
        vt += ((e.vtec && rpmS > e.vtecRpm && loadS > 0.35 ? 1.0 : 0.0) - vt) * std::min(1.0, bt / 0.018);
        if (thrS > 0.5) peakLoad = std::max(peakLoad, thrS * rn);
        const double dThr = (thrS - lastThr) / bt; lastThr = thrS;
        liftT = thrS < 0.08 ? liftT + bt : 0;
        const double lvT = fxv(Synth::TURBO), lvB = fxv(Synth::BOV), lvS = fxv(Synth::BLOWER), lvG = fxv(Synth::GEAR);
        const bool boosted = e.turbo || lvT > 0.01 || lvB > 0.01;
        if (!boosted) { spool = 0; bovAmp = 0; }
        if (boosted) {
            const double tgt = clampv(std::pow(std::max(0.0, loadS * 1.25 - 0.2), 0.8) * std::pow(clampv(rn * 1.35, 0.0, 1.0), 0.9), 0.0, 1.0);
            const double lag = (0.45 + 1.5 * fxv(Synth::T_SIZE)) / (e.fx ? 1.0 : 1.2);     // small and quick .. big and lazy
            const double tau = (tgt > spool ? 0.28 + 0.5 * (1 - rn) : 0.75) * lag;
            spool += (tgt - spool) * std::min(1.0, bt / tau);
            if (dThr < -3.0 && spool > 0.3 && bovAmp < 0.05) { bovAmp = spool; bovT = 0; spool *= 0.8; }
        }
        s->turboSpin.store((float)spool);
        fxLogic(bt, rn, dThr);

        // starter motor: on while the engine is being spun without spark
        const bool spin = !e.fx && s->ignition.load() == 0 && rpmS > 90 && rpmS < 480 && rT > 90;
        double comp = 0; for (auto& c : cy) comp = std::max(comp, c.cyl.P() / ATM);

        // ------------------------------------------------------------------ mix
        const double loudIn = s->loud.load(), loudT = std::min(loudIn, 1.0), outT = clampv(loudIn - 1, 0.0, 1.0);      // above 1: outdoors, everything for reach
        xS += (outT - xS) * 0.05;
        for (int k = 0; k < 2; ++k) { reach[k][0].peak(55, 0.8, -7 * xS, kRate); reach[k][1].peak(700, 0.5, 3 * xS, kRate); reach[k][2].peak(2300, 0.6, 6 * xS, kRate); }
        const double mixT = s->mix.load(), indT = s->induction.load(), volT_ = s->volume.load();
        const double warm = s->temp.load();
        // a level slider: off .. the real car at half way .. well past it at the top
        auto lvl = [](double v, double topDb) { return v <= 0.5 ? 2 * v : std::pow(10, (v - 0.5) * topDb / 10); };
        const double gWh = e.fx ? lvT * 2.6 : lvl(lvT, 14), gBv = e.fx ? lvB * 2.2 : lvl(lvB, 10), gBl = e.fx ? lvS * 1.7 : lvl(lvS, 12);
        const double wHz = 1.28 - 0.55 * fxv(Synth::T_SIZE), sHz = 0.6 + 0.8 * fxv(Synth::S_PITCH);
        const double blow = e.blower > 0 ? e.blower : 1.0, blowOrd = e.blowerOrder > 0 ? e.blowerOrder : 9.44;
        const double gear = e.fx ? 2.4 * lvG : e.whine > 0 ? (lvG <= 0.5 ? e.whine * 2 * lvG : e.whine * std::pow(3.5 / e.whine, 2 * lvG - 1)) : 1.1 * lvl(lvG, 9), gearOrd = e.whineOrder > 0 ? e.whineOrder : 6.3;
        const int bovType = fxv(Synth::FLUTTER) > 0.5f ? 2 : 1;
        const double gE = lvl(fxv(Synth::EXH), 6), gI = lvl(fxv(Synth::INTAKE), 20), gV = lvl(fxv(Synth::VALVES), 14), gSt = lvl(fxv(Synth::STARTER), 8);
        const double dBass = 24 * (fxv(Synth::BASS) - 0.5), dGrowl = 20 * (fxv(Synth::GROWL) - 0.5), raspU = fxv(Synth::RASP) - 0.5, dRasp = raspU * (raspU > 0 ? 40 : 26);
        for (int k = 0; k < 2; ++k) { uBass[k].peak(85, 0.55, dBass, kRate); uGrowl[k].peak(430, 0.7, dGrowl, kRate); uRasp[k].shelfHi(1050, dRasp, kRate); }
        uInt.shelfHi(700, 22 * (fxv(Synth::I_TONE) - 0.5), kRate);
        for (int i = 0; i < kBlock; ++i) {
            mixS += (mixT - mixS) * 0.001; indS += (indT - indS) * 0.001; volS += (volT_ - volS) * 0.001;
            const double e0 = e.fx ? 0 : ex[0].res[i], e1 = nEx > 1 ? ex[1].res[i] : e0;
            double L = nEx > 1 ? 0.78 * e0 + 0.36 * e1 : e0 * 0.8, Rr = nEx > 1 ? 0.36 * e0 + 0.78 * e1 : e0 * 0.8;
            if (!e.fx) { L = uRasp[0].f(uGrowl[0].f(uBass[0].f(L))); Rr = uRasp[1].f(uGrowl[1].f(uBass[1].f(Rr))); }
            // induction: throttle open = loud, breathing through the airbox resonance
            const double q = inHp.f(indSig[i]);
            if ((i & 15) == 0) opening = 0.06 + 0.94 * std::pow(thrS, 1.4);
            double ind = (inB1.f(q) * 1.6 + inB2.f(q) * 0.9 + q * 0.12) * (1 + 0.5 * rng.bi()) * opening * e.intake * (1 + 0.9 * vt) * indRef;
            ind = uInt.f(ind);
            // mechanical: valve seats, chains
            const double tick = rng.bi() * mechEnv; mechEnv *= 0.994;
            double sta = 0;
            double mec = (mech1.f(tick) + 0.7 * mech2.f(tick)) * e.mech * mechRef * (0.35 + 0.65 * rn) * (1.25 - 0.25 * warm);
            double x = 0;
            wob += (rng.bi() - wob) * 0.0008;
            if (boosted) {
                const double hz = (e.fx ? (1300 + 5900 * std::pow(spool, 0.9)) * wHz : (1800 + 9200 * std::pow(spool, 0.8)) * wHz / 1.005) * (1 + 0.02 * wob * 20);
                phT1 += hz * dtA; phT1 -= std::floor(phT1); phT2 += hz * 1.503 * dtA; phT2 -= std::floor(phT2);
                const double a = spool * spool * (0.3 + 0.7 * loadS);
                if (a * gWh > 1e-4) x += (std::sin(2 * PI * phT1) * 0.5 + std::sin(2 * PI * phT2) * 0.18 + turbB.f(rng.bi()) * (e.fx ? 0.8 : 1.1)) * a * turbRef * (e.turbo == 3 ? 0.45 : 1.0) * gWh;
                if (bovAmp > 0.001) {
                    bovT += dtA; double g = bovAmp * std::exp(-bovT / (e.fx ? (bovType == 2 ? 0.34 : 0.26) : bovType == 2 ? 0.30 : 0.22)) * std::min(1.0, bovT / (e.fx ? 0.016 : 0.006));
                    if (bovType == 2) { const double fz = 26 * std::exp(-bovT * 1.6) + 8; phF += fz * dtA; const double m = 0.5 + 0.5 * std::cos(2 * PI * phF); g *= e.fx ? 0.10 + 1.25 * std::pow(m, 1.5) : 0.12 + 1.1 * m * m; }
                    x += bovB.f(rng.bi()) * g * turbRef * (e.turbo == 3 ? 1.6 : 4.2) * gBv;
                    if (bovT > 1.4) bovAmp = 0;
                }
            }
            starter += ((spin ? 1.0 : 0.0) - starter) * (spin ? 0.0015 : 0.0006);
            if (starter > 0.002) {                       // ring gear whine that labours on every compression stroke
                squeeze += (clampv((comp - 2.0) / 6.0, 0.0, 1.0) - squeeze) * 0.002;
                phS += (330 + rpmS * 1.1) * (1 - 0.16 * squeeze) * dtA; phS -= std::floor(phS);
                const double w = std::sin(2 * PI * phS) + 0.55 * std::sin(4 * PI * phS + 1) + 0.4 * std::sin(6 * PI * phS) + 0.22 * std::sin(10 * PI * phS) + 0.5 * mech1.f(rng.bi());
                sta = w * starter * (0.6 + 0.6 * squeeze) * 0.016;
            }
            if (gBl > 0.001) {
                phB += rpmS / 60 * blowOrd * sHz * dtA * (1 + wob * 0.12); phB -= std::floor(phB);
                const double a = blow * (e.fx ? 0.04 + 0.96 * loadS : 0.18 + 0.82 * loadS) * std::pow(rn, 1.3) * gBl;
                x += (std::sin(2 * PI * phB) + 0.42 * std::sin(4 * PI * phB + 0.6) + 0.22 * std::sin(6 * PI * phB)) * a * turbRef * 1.5;
            }
            if (gear > 0.001) {
                phG += rpmS / 60 * gearOrd * dtA; phG -= std::floor(phG);
                x += (std::sin(2 * PI * phG) + 0.3 * std::sin(4 * PI * phG)) * gear * std::pow(rn, 1.5) * turbRef;
            }
            // cabin <-> tailpipe
            const double far = mixS, near = 1 - far;
            const double cL = cabL[1].f(cabL[0].f(L)), cR = cabR[1].f(cabR[0].f(Rr));
            const double low = cabBoost.f(0.5 * (L + Rr));
            const double ig = ind * indS * (0.55 + 0.9 * near), mg = mec * (0.25 + 0.9 * near), sg = sta * (0.25 + 0.9 * near), xg = e.fx ? x * 1.3 : x * indS * 1.4 * (0.6 + 0.6 * near);
            L = L * (0.25 + 0.75 * far) + (cL * 0.55 + low * 0.5) * near;
            Rr = Rr * (0.25 + 0.75 * far) + (cR * 0.55 + low * 0.5) * near;

            // gentle levelling: keeps idle audible without flattening the pull. It listens to the car as it really is,
            // so turning one sound up or down never drags the others with it
            const double pk = std::max(std::fabs(L + ig + mg + sg), std::fabs(Rr + ig + mg + sg));
            env += (pk - env) * (pk > env ? 0.004 : 0.00008);
            if ((i & 3) == 0) lev = e.fx ? 1.5 : std::pow(std::max(env, 0.006) / 0.5, -0.45);
            const double g = lev;   // effects keep their full punch
            const double rest = ig * gI + mg * gV + sg * gSt + xg;
            L = tone[0].f(outHp[0].f(L * gE + rest)) * g; Rr = tone[1].f(outHp[1].f(Rr * gE + rest)) * g;
            if (popsOn) {
                const double p0 = px[0].res[i], p1 = px[1].res[i], pL = 0.78 * p0 + 0.36 * p1, pR = 0.36 * p0 + 0.78 * p1;
                const double qL = pCab[1].f(pCab[0].f(pL)), qR = pCab[3].f(pCab[2].f(pR)), ql = pBoost.f(0.5 * (pL + pR));
                L += 1.5 * pHp[0].f(pL * (0.25 + 0.75 * far) + (qL * 0.55 + ql * 0.5) * near);
                Rr += 1.5 * pHp[1].f(pR * (0.25 + 0.75 * far) + (qR * 0.55 + ql * 0.5) * near);
            }
            if (fadeDir) { fade = clampv(fade + fadeDir * dtA / (fadeDir < 0 ? 0.06 : 0.18), 0.0, 1.0); if (fadeDir > 0 && fade >= 1) fadeDir = 0; }
            auto sat = [](double v) { return std::fabs(v) < 0.02 ? v : v / std::cbrt(1 + std::fabs(v * v * v)); };   // clean until loud, then soft
            loudS += (loudT - loudS) * 0.0005;
            if (loudS > 0.001) {
                // quiet running comes up the most, a flat-out pull sits right under the ceiling
                const double push = 0.8 * (1 + loudS * 2.6) * (1 + 0.7 * xS);
                L = subCut[0][1].f(subCut[0][0].f(L)) * push * fade; Rr = subCut[1][1].f(subCut[1][0].f(Rr)) * push * fade;
                if (xS > 0.001) { L = reach[0][2].f(reach[0][1].f(reach[0][0].f(L))); Rr = reach[1][2].f(reach[1][1].f(reach[1][0].f(Rr))); }
                L = 1.35 * sat(L / 1.35); Rr = 1.35 * sat(Rr / 1.35);
                lim.run(L, Rr, 0.97); L *= volS; Rr *= volS;
            } else { L = sat(L * volS * 0.8 * fade) * 0.98; Rr = sat(Rr * volS * 0.8 * fade) * 0.98; }
            blockL[i] = (float)L; blockR[i] = (float)Rr;
        }
        float m = 0; for (int i = 0; i < kBlock; ++i) m = std::max(m, std::fabs(blockL[i]));
        s->outLevel.store(m); s->calPulse.store((float)(std::sqrt(calP) / outN)); s->calInd.store((float)std::sqrt(calI)); s->shownRpm.store((float)rpmS);
        if (fadeDir < 0 && fade <= 0) { build(w); fadeDir = 1; }
        for (auto& c : cy) if (!(c.cyl.E > 0) || !(c.run.E > 0) || !std::isfinite(c.U) || !std::isfinite(ex[0].lastU)) { build(cur); fade = 0; fadeDir = 1; break; }
        have = kBlock;
    }

};

Synth::Synth() : d(new Impl(this)) { float v[FX_COUNT]; defaults(0, v); for (int i = 0; i < FX_COUNT; ++i) fx[i] = v[i]; }
Synth::~Synth() { delete d; }
void Synth::defaults(int i, float* v) {
    const Spec& e = specs()[clampv(i, 0, (int)specs().size() - 1)];
    for (int k = 0; k < FX_COUNT; ++k) v[k] = 0.5f;
    v[TURBO] = e.turbo ? 0.5f : 0; v[BOV] = e.fx ? 0.7f : e.turbo ? 0.5f : 0; v[BLOWER] = !e.fx && e.blower > 0 ? 0.5f : 0; v[GEAR] = e.whine > 0 ? 0.5f : 0;
    v[FLUTTER] = e.fx || e.turbo == 2; v[BURBLE] = e.fx ? 0.6f : 0; v[POPS] = e.fx ? 0.7f : 0.45f;
    v[B_RPM] = 2500; v[B_SECS] = 2.5f; v[B_TONE] = 0.35f; v[P_RPM] = 3500; v[P_BANG] = e.fx ? 0.6f : 0.3f;
    v[ON_DECEL] = v[ON_SHIFT] = v[ON_LIMIT] = v[P_DECEL] = v[P_SHIFT] = 1;
}
void Synth::setEngine(int i) { d->want.store(clampv(i, 0, (int)specs().size() - 1)); }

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
