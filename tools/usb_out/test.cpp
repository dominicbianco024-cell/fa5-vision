// Runs the USB driver against a pretend speaker with its own clock, and checks what the speaker would play.
#include "../../home/src/main/cpp/usb_out.h"
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>
#include <cerrno>
#include <algorithm>
#ifndef USBDEVFS_GET_SPEED
#define USBDEVFS_GET_SPEED _IO(0x55, 31)
#endif
#include <cmath>
#include <cstdio>
#include <cstring>
#include <deque>
#include <string>
#include <vector>
using namespace fa5; typedef std::vector<uint8_t> V;

struct Dev {
    int speed = 3, ver = 2, sub = 2, rateSet = 0, alt = 0, fbFmt = 4, interval = 1; double clock = 48000; uint8_t mute = 1; int16_t vol = -60 * 256; std::vector<int> ranges{48000};
    double now = 0, busy = 0, fifo = 0, fifoMin = 1e9, fifoMax = -1e9, played = 0; bool started = false, gone = false, kernelBound = true, busyClaim = false; double goneAt = 1e18; int submitErr = 0, glitches = 0;
    struct Q { usbdevfs_urb* u; double end; }; std::deque<Q> out, fb; std::deque<usbdevfs_urb*> done; std::vector<float> pcm; std::string log; double lastT = 0;
    double pktT() const { return (speed >= 3 ? 125e-6 : 1e-3) * (1 << (interval - 1)); }
    void advance(double t) {
        for (;;) {
            double e = 1e18; int w = 0; if (!out.empty() && out.front().end < e) { e = out.front().end; w = 1; } if (!fb.empty() && fb.front().end < e) { e = fb.front().end; w = 2; }
            if (!w || e > t) break;
            drain(e);
            if (w == 1) { usbdevfs_urb* u = out.front().u; out.pop_front(); const uint8_t* p = (uint8_t*)u->buffer; int fr = 0;
                for (int i = 0; i < u->number_of_packets; ++i) { const int n = u->iso_frame_desc[i].length; u->iso_frame_desc[i].actual_length = n; u->iso_frame_desc[i].status = 0; for (int k = 0; k + sub * 2 <= n; k += sub * 2) { int v = sub == 2 ? (int16_t)(p[k] | p[k + 1] << 8) * 256 : (p[k + sub - 3] | p[k + sub - 2] << 8 | (int8_t)p[k + sub - 1] * 65536); pcm.push_back(v / 8388608.f); ++fr; } p += n; }
                fifo += fr; if (!started && fifo > clock * .006) started = true; u->status = 0; done.push_back(u); }
            else { usbdevfs_urb* u = fb.front().u; fb.pop_front(); uint8_t* b = (uint8_t*)u->buffer; const double v = clock / (speed >= 3 ? 8000 : 1000); const uint32_t q = (uint32_t)(v * (fbFmt == 3 ? 16384 : 65536)); for (int i = 0; i < fbFmt; ++i) b[i] = q >> (8 * i); u->iso_frame_desc[0].actual_length = fbFmt; u->iso_frame_desc[0].status = 0; u->status = 0; done.push_back(u); }
        }
        drain(t); now = t;
    }
    void drain(double t) { if (started && t > lastT) { fifo -= (t - lastT) * clock; if (fifo < 0) { ++glitches; fifo = 0; started = false; } if (t > .25) { fifoMin = std::min(fifoMin, fifo); fifoMax = std::max(fifoMax, fifo); } } lastT = std::max(lastT, t); }
} *D;
static int mctl(int, unsigned long r, void* a) {
    Dev& d = *D; if (d.now > d.goneAt) d.gone = true;
    if (d.gone) { if (r == USBDEVFS_REAPURBNDELAY) { usbdevfs_urb* u = nullptr; if (!d.out.empty()) { u = d.out.front().u; d.out.pop_front(); } else if (!d.fb.empty()) { u = d.fb.front().u; d.fb.pop_front(); } if (u) { u->status = -ESHUTDOWN; *(usbdevfs_urb**)a = u; return 0; } } return -ENODEV; }
    if (r == USBDEVFS_GET_SPEED) return d.speed;
    if (r == USBDEVFS_IOCTL) { auto* c = (usbdevfs_ioctl*)a; d.kernelBound = (unsigned)c->ioctl_code == USBDEVFS_CONNECT; return 0; }
    if (r == USBDEVFS_CLAIMINTERFACE) return d.busyClaim || d.kernelBound ? -EBUSY : 0;
    if (r == USBDEVFS_RELEASEINTERFACE) return 0;
    if (r == USBDEVFS_SETINTERFACE) { d.alt = ((usbdevfs_setinterface*)a)->altsetting; return 0; }
    if (r == USBDEVFS_CONTROL) {
        auto* c = (usbdevfs_ctrltransfer*)a; uint8_t* b = (uint8_t*)c->data; const int t = c->bRequestType, q = c->bRequest, v = c->wValue >> 8, id = c->wIndex >> 8;
        auto p16 = [&](int x) { b[0] = x; b[1] = x >> 8; return 2; }; auto p32 = [&](int k, uint32_t x) { for (int i = 0; i < 4; ++i) b[k + i] = x >> (8 * i); };
        if (t == 0x22) { d.rateSet = b[0] | b[1] << 8 | b[2] << 16; return 3; }
        if (id == 0x10) { if (t == 0x21) { d.rateSet = b[0] | b[1] << 8 | b[2] << 16; return 4; } if (q == 1) { p32(0, d.rateSet); return 4; } b[0] = d.ranges.size(); b[1] = 0; for (size_t i = 0; i < d.ranges.size(); ++i) { p32(2 + 12 * i, d.ranges[i]); p32(6 + 12 * i, d.ranges[i]); p32(10 + 12 * i, 0); } return std::min<int>(c->wLength, 2 + 12 * d.ranges.size()); }
        if (id == 0x11) { b[0] = 1; return 1; }
        if (id != 2) return -EPIPE;
        if (v == 1) { if (t == 0x21) { d.mute = b[0]; return 1; } b[0] = d.mute; return 1; }
        if (v == 2) { if (t == 0x21) { d.vol = b[0] | b[1] << 8; return 2; } if (d.ver == 2) { if (q == 2) { p16(1); b[2] = (-60 * 256) & 255; b[3] = (-60 * 256) >> 8; b[4] = b[5] = 0; b[6] = b[7] = 0; return 8; } return p16(d.vol); } return p16(q == 0x82 ? -60 * 256 : q == 0x83 ? 0 : d.vol); }
        return -EPIPE;
    }
    if (r == USBDEVFS_SUBMITURB) { auto* u = (usbdevfs_urb*)a; if (d.submitErr) return -d.submitErr; if (!d.alt) return -EINVAL; if (u->endpoint & 0x80) d.fb.push_back({u, std::max(d.now, d.fb.empty() ? 0 : d.fb.back().end) + 1e-3}); else { const double s = d.out.empty() ? d.now : d.out.back().end; d.out.push_back({u, s + d.pktT() * u->number_of_packets}); } return 0; }
    if (r == USBDEVFS_DISCARDURB) { for (auto* q : {&d.out, &d.fb}) for (size_t i = 0; i < q->size(); ++i) if ((*q)[i].u == a) { d.done.push_back((usbdevfs_urb*)a); q->erase(q->begin() + i); return 0; } return -EINVAL; }
    if (r == USBDEVFS_REAPURBNDELAY) { d.advance(d.now); if (d.done.empty()) return -EAGAIN; *(usbdevfs_urb**)a = d.done.front(); d.done.pop_front(); return 0; }
    return -ENOTTY;
}
static int mwait(int, int ms) { Dev& d = *D; double e = d.now + ms * 1e-3; if (!d.out.empty()) e = std::min(e, d.out.front().end); if (!d.fb.empty()) e = std::min(e, d.fb.front().end); const bool any = !d.out.empty() || !d.fb.empty(); d.advance(e); if (d.now > d.goneAt) return -ENODEV; return any || !d.done.empty() ? 1 : 0; }
static const UsbSys S{mctl, mwait};

static void add(V& v, std::initializer_list<int> x) { for (int i : x) v.push_back((uint8_t)i); }
static V uac1() { V v; add(v, {18,1,0,2,0,0,0,64, 1,0,1,0,0,1,0,0,0,1}); add(v, {9,2,0,0,3,1,0,0x80,50});
    add(v, {9,4,0,0,0,1,1,0,0}); add(v, {10,0x24,1,0,1,60,0,2,1,2}); add(v, {12,0x24,2,1,1,1,0,2,3,0,0,0}); add(v, {10,0x24,6,2,1,1,1,2,2,0}); add(v, {9,0x24,3,3,1,3,0,2,0});
    add(v, {12,0x24,2,4,1,2,0,1,0,0,0,0}); add(v, {9,0x24,3,5,1,1,0,4,0});
    add(v, {9,4,1,0,0,1,2,0,0}); add(v, {9,4,1,1,1,1,2,0,0}); add(v, {7,0x24,1,1,1,1,0}); add(v, {14,0x24,2,1,2,2,16,2,0x44,0xac,0,0x80,0xbb,0}); add(v, {9,5,1,9,200,0,1,0,0}); add(v, {7,0x25,1,1,0,0,0});
    add(v, {9,4,2,0,0,1,2,0,0}); add(v, {9,4,2,1,1,1,2,0,0}); add(v, {7,0x24,1,5,1,1,0}); add(v, {11,0x24,2,1,1,2,16,1,0x80,0xbb,0}); add(v, {9,5,0x82,5,100,0,1,0,0}); add(v, {7,0x25,1,1,0,0,0}); return v; }
static V uac2(int sub, int interval, int maxp, bool fb, bool selector) { V v; add(v, {18,1,0,2,0xEF,2,1,64, 1,0,1,0,0,1,0,0,0,1}); add(v, {9,2,0,0,2,1,0,0x80,50}); add(v, {8,11,0,2,1,0,0x20,0});
    add(v, {9,4,0,0,0,1,1,0x20,0}); add(v, {9,0x24,1,0,2,1,60,0,0}); add(v, {8,0x24,0x0A,0x10,3,7,0,0}); if (selector) add(v, {8,0x24,0x0B,0x11,1,0x10,3,0});
    add(v, {17,0x24,2,1,1,1,0,selector ? 0x11 : 0x10,2,3,0,0,0,0,0,0,0}); add(v, {18,0x24,6,2,1, 0x0F,0,0,0, 0,0,0,0, 0,0,0,0, 0}); add(v, {12,0x24,3,3,1,3,0,2,0x10,0,0,0});
    add(v, {9,4,1,0,0,1,2,0x20,0}); add(v, {9,4,1,1,fb ? 2 : 1,1,2,0x20,0}); add(v, {16,0x24,1,1,0,1,1,0,0,0,2,3,0,0,0,0}); add(v, {6,0x24,2,1,sub,sub * 8}); add(v, {7,5,1,fb ? 5 : 9,maxp & 255,maxp >> 8,interval}); add(v, {8,0x25,1,0,0,0,0,0}); if (fb) add(v, {7,5,0x81,0x11,4,0,4}); return v; }

static int fails = 0; static void ok(const char* n, bool b, const std::string& x = "") { printf("%-4s %s %s\n", b ? "ok" : "FAIL", n, x.c_str()); fails += !b; }
/** How cleanly a 440 Hz tone arrived: what is left after taking the tone out, dB. */
static double purity(const std::vector<float>& p, double rate, size_t from, size_t to) {
    double ss = 0, cc = 0, sc = 0, ps = 0, pc = 0; const double w = 2 * M_PI * 440 / rate; for (size_t i = from; i < to; ++i) { const double S = sin(w * i), C = cos(w * i); ss += S * S; cc += C * C; sc += S * C; ps += p[i] * S; pc += p[i] * C; }
    const double d = ss * cc - sc * sc, A = (ps * cc - pc * sc) / d, B = (pc * ss - ps * sc) / d; double e = 0, t = 0; for (size_t i = from; i < to; ++i) { const double f = A * sin(w * i) + B * cos(w * i); e += (p[i] - f) * (p[i] - f); t += f * f; }
    return 10 * log10(std::max(1e-13, e / std::max(1e-12, t))); }
static void run(const char* name, Dev dev, const V& desc, double secs, double outRate, double stallAt = -1) {
    D = &dev; std::string err; UsbOut* u = UsbOut::open(3, desc.data(), desc.size(), err, &S); if (!u) { ok(name, false, err); return; }
    float b[512]; double ph = 0; int r = 0, blocks = (int)(secs * 48000 / 256); double maxLat = 0;
    for (int k = 0; k < blocks && !r; ++k) { for (int i = 0; i < 256; ++i) { b[2 * i] = b[2 * i + 1] = 0.5f * sin(ph); ph += 2 * M_PI * 440 / 48000; } if (stallAt > 0 && k == (int)(stallAt * 187.5)) dev.advance(dev.now + 0.12); r = u->write(b, 256); double e = dev.out.empty() ? 0 : dev.out.back().end - dev.now; maxLat = std::max(maxLat, e); }
    const size_t n = dev.pcm.size(); const double real = n / std::max(1e-9, dev.now); char m[400]; const double pu = n > 20000 ? purity(dev.pcm, outRate, stallAt > 0 ? n / 2 : 2000, n - 200) : 0;
    snprintf(m, sizeof m, "| %s | arrived %.0f/s, tone error %.0f dB, queue %.0f ms, speaker buffer %.0f..%.0f frames, dropouts %d, mute %d vol %d dB rate %d", u->info().c_str(), real, pu, maxLat * 1000, dev.fifoMin, dev.fifoMax, dev.glitches, dev.mute, dev.vol / 256, dev.rateSet);
    ok(name, r == 0 && pu < -60 && dev.mute == 0 && dev.vol >= -7 * 256 && (stallAt > 0 ? dev.glitches <= 2 : dev.glitches == 0) && std::fabs(real / outRate - 1) < (stallAt > 0 ? .05 : .01), m);
    delete u; ok("   handed back to the head unit", dev.kernelBound && dev.alt == 0 && dev.out.empty() && dev.fb.empty());
}
int main() {
    { Dev d; d.speed = 2; d.ver = 1; run("USB audio 1, full speed, 16 bit", d, uac1(), 20, 48000); }
    { Dev d; d.clock = 48014; run("USB audio 2, own clock with feedback, 16 bit", d, uac2(2, 1, 64, true, false), 60, 48000); }
    { Dev d; d.clock = 47985; d.sub = 3; d.interval = 4; run("USB audio 2, 24 bit, 1 ms packets, clock selector", d, uac2(3, 4, 400, true, true), 60, 48000); }
    { Dev d; d.sub = 4; run("USB audio 2, 32 bit, follows us", d, uac2(4, 1, 64, false, false), 20, 48000); }
    { Dev d; d.clock = 44100; d.ranges = {44100}; run("44.1 kHz only", d, uac2(2, 1, 64, true, false), 20, 44100); }
    { Dev d; d.clock = 48005; run("app stalls for 120 ms", d, uac2(2, 1, 64, true, false), 20, 48000, 5); }
    { Dev d; d.goneAt = 2; D = &d; std::string e; V v = uac2(2, 1, 64, true, false); UsbOut* u = UsbOut::open(3, v.data(), v.size(), e, &S); float b[512] = {}; int r = 0, k = 0; while (!r && k++ < 5000) r = u->write(b, 256); ok("cable pulled", r == -ENODEV || r == -ESHUTDOWN, std::to_string(r)); ok("   stays stopped", u->write(b, 256) < 0); delete u; }
    { Dev d; d.busyClaim = true; D = &d; std::string e; V v = uac1(); ok("head unit won't let go", !UsbOut::open(3, v.data(), v.size(), e, &S), e); }
    { Dev d; D = &d; std::string e; V v(40, 7); ok("garbage descriptors", !UsbOut::open(3, v.data(), v.size(), e, &S), e); V w = uac2(2, 1, 64, true, false); for (size_t n = 0; n < w.size(); ++n) { Dev q; D = &q; UsbOut* u = UsbOut::open(3, w.data(), n, e, &S); delete u; } ok("cut-off descriptors", true); srand(1); for (int k = 0; k < 20000; ++k) { V x = k & 1 ? uac1() : w; for (int j = 0; j < 4; ++j) x[rand() % x.size()] = rand(); Dev q; D = &q; UsbOut* u = UsbOut::open(3, x.data(), x.size(), e, &S); if (u) { float b[512] = {}; for (int z = 0; z < 20; ++z) u->write(b, 256); } delete u; } ok("20,000 damaged descriptors", true); }
    printf(fails ? "%d FAILED\n" : "all good\n", fails); return fails;
}
