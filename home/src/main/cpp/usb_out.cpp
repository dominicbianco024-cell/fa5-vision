#include "usb_out.h"

#include <linux/usbdevice_fs.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <map>
#include <vector>

#ifndef USBDEVFS_GET_SPEED
#define USBDEVFS_GET_SPEED _IO('U', 31)
#endif

namespace fa5 {
namespace {

int sysCtl(int fd, unsigned long req, void* arg) { const int r = ioctl(fd, (unsigned)req, arg); return r < 0 ? -errno : r; }
int sysWait(int fd, int ms) {
    pollfd p{fd, POLLOUT, 0}; const int r = poll(&p, 1, ms);
    if (r < 0) return errno == EINTR ? 0 : -errno;
    return r == 0 ? 0 : (p.revents & (POLLERR | POLLHUP | POLLNVAL)) && !(p.revents & POLLOUT) ? -ENODEV : 1;
}
const UsbSys REAL{sysCtl, sysWait};

int u16(const uint8_t* p) { return p[0] | p[1] << 8; }
int u24(const uint8_t* p) { return p[0] | p[1] << 8 | p[2] << 16; }
uint32_t u32(const uint8_t* p) { return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24; }

/** One way the speaker offers to receive sound. */
struct Alt {
    int ifn = 0, alt = 0, ep = 0, attr = 0, maxPkt = 0, interval = 1, fbEp = 0, fbMax = 0, fbInterval = 1;
    int link = 0, ch = 0, sub = 0, bits = 0; bool pcm = false, setsRate = false;
    std::vector<int> rates; int rMin = 0, rMax = 0;
    bool has(int r) const { return rMax ? r >= rMin && r <= rMax : rates.empty() || std::find(rates.begin(), rates.end(), r) != rates.end(); }
};
struct Unit { int type = 0, term = 0, clk = 0; std::vector<int> src; const uint8_t* p = nullptr; };

constexpr int USB_STREAM = 0x0101, MAX_URB = 14, MS = 4;

}  // namespace

struct UsbOut::Impl {
    int fd = -1; const UsbSys* sys = &REAL;
    std::vector<uint8_t> raw;
    int ver = 1, acIf = -1, speed = 3, rate = 48000, clock = 0;
    std::vector<Alt> alts; std::map<int, Unit> units; std::vector<int> audioIfs, claimed;
    Alt a; double perPkt = 0, nominal = 0, acc = 0; int pps = 1000, pkts = 4, frame = 4, maxFrames = 0;
    std::string vol; bool full = false;

    struct Urb { usbdevfs_urb* u = nullptr; std::vector<uint8_t> mem, buf; bool fb = false, out = false; };
    std::vector<Urb> urbs; std::vector<Urb> fbs; std::deque<int> ready, freeList;
    int inflight = 0, limit = 8, cur = -1, fill = 0, total = 0, late = 0, lost = 0; bool rolling = false, dead = false;
    double rsPos = 0; float h[4][2] = {};

    int ctl(unsigned long r, void* p) { return sys->ctl(fd, r, p); }
    int control(int type, int req, int val, int idx, void* data, int len) {
        usbdevfs_ctrltransfer t{}; t.bRequestType = (uint8_t)type; t.bRequest = (uint8_t)req; t.wValue = (uint16_t)val; t.wIndex = (uint16_t)idx; t.wLength = (uint16_t)len; t.timeout = 400; t.data = data;
        return ctl(USBDEVFS_CONTROL, &t);
    }

    // ------------------------------------------------------------------ what is this thing
    void parse() {
        int cls = 0, sc = 0, ifn = -1, alt = 0, configs = 0; Alt c; bool stream = false;
        auto flush = [&] { if (stream && c.ep && alt > 0) alts.push_back(c); stream = false; };
        for (size_t i = 0; i + 2 <= raw.size() && raw[i] >= 2 && i + raw[i] <= raw.size(); i += raw[i]) {
            const uint8_t* p = &raw[i]; const int n = p[0], t = p[1];
            if (t == 2 && ++configs > 1) break;
            if (t == 4 && n >= 9) {
                flush(); ifn = p[2]; alt = p[3]; cls = p[5]; sc = p[6];
                if (cls == 1) {
                    if (std::find(audioIfs.begin(), audioIfs.end(), ifn) == audioIfs.end()) audioIfs.push_back(ifn);
                    if (sc == 1) { acIf = ifn; ver = p[7] == 0x20 ? 2 : p[7] == 0x30 ? 3 : 1; }
                    if (sc == 2) { c = Alt(); c.ifn = ifn; c.alt = alt; stream = true; }
                }
            } else if (cls == 1 && sc == 1 && t == 0x24 && n >= 5) {
                const int k = p[2]; Unit u; u.type = k; u.p = p; const int id = p[3];
                auto list = [&](int cnt, int from) { for (int j = 0; j < cnt && from + j < n; ++j) u.src.push_back(p[from + j]); };
                if (k == 1) continue;
                if (k == 2 && n >= 8) { u.term = u16(p + 4); u.clk = p[7]; }
                else if (k == 3 && n >= 8) { u.term = u16(p + 4); list(1, 7); }
                else if (k == 4 || k == 5 || (ver == 2 && k == 0x0B)) list(p[4], 5);
                else if (k == 6 || (ver == 2 && k == 0x0C)) list(1, 4);
                else if (ver == 2 && k == 7) list(1, 6);
                else if (k >= 7 && k <= 9 && n >= 8) list(p[6], 7);
                units[id] = u;
            } else if (stream && t == 0x24) {
                if (p[2] == 1 && ver == 1 && n >= 7) { c.link = p[3]; c.pcm = u16(p + 5) == 1; }
                if (p[2] == 1 && ver == 2 && n >= 11) { c.link = p[3]; c.pcm = p[5] == 1 && (u32(p + 6) & 1); c.ch = p[10]; }
                if (p[2] == 2 && ver == 1 && n >= 8 && p[3] == 1) {
                    c.ch = p[4]; c.sub = p[5]; c.bits = p[6];
                    if (p[7] == 0 && n >= 14) { c.rMin = u24(p + 8); c.rMax = u24(p + 11); } else for (int j = 0; j < p[7] && 8 + j * 3 + 3 <= n; ++j) c.rates.push_back(u24(p + 8 + j * 3));
                }
                if (p[2] == 2 && ver == 2 && n >= 6 && p[3] == 1) { c.sub = p[4]; c.bits = p[5]; }
            } else if (stream && t == 5 && n >= 7 && (p[3] & 3) == 1) {
                const int w = u16(p + 4), size = (w & 0x7ff) * (1 + ((w >> 11) & 3));
                if (p[2] & 0x80) { c.fbEp = p[2]; c.fbMax = size; c.fbInterval = std::max<int>(1, p[6]); }
                else { c.ep = p[2]; c.attr = p[3]; c.maxPkt = size; c.interval = std::max<int>(1, p[6]); }
            } else if (stream && t == 0x25 && n >= 4 && p[2] == 1 && ver == 1 && !c.fbEp) c.setsRate = p[3] & 1;
        }
        flush();
    }

    int clockOf(int id, int depth = 0) {
        auto it = units.find(id); if (it == units.end() || depth > 6) return 0;
        const Unit& u = it->second;
        if (u.type == 0x0A) return id;
        if (u.type == 0x0B && !u.src.empty()) { uint8_t s = 1; if (control(0xA1, 1, 0x0100, id << 8 | acIf, &s, 1) < 1 || s < 1 || s > u.src.size()) s = 1; return clockOf(u.src[s - 1], depth + 1); }
        if (u.type == 0x0C && !u.src.empty()) return clockOf(u.src[0], depth + 1);
        return 0;
    }
    /** Volume and mute controls that sit between the USB stream and the speaker. */
    bool path(int id, std::vector<int>& fu, int depth = 0) {
        auto it = units.find(id); if (it == units.end() || depth > 10) return false;
        const Unit& u = it->second; if (u.type == 2) return u.term == USB_STREAM;
        bool any = false; for (int s : u.src) any |= path(s, fu, depth + 1);
        if (any && u.type == 6 && std::find(fu.begin(), fu.end(), id) == fu.end()) fu.push_back(id);
        return any;
    }
    void openUp() {
        std::vector<int> fu; for (auto& u : units) if (u.second.type == 3 && u.second.term != USB_STREAM) path(u.first, fu);
        for (int id : fu) {
            const uint8_t* p = units[id].p; const int n = p[0], w = id << 8 | acIf, sz = ver == 2 ? 4 : std::max<int>(1, p[5]), at = ver == 2 ? 5 : 6;
            for (int c = 0; at + (c + 1) * sz <= n - 1 && c <= 8; ++c) {
                const int b = p[at + c * sz]; const bool mute = ver == 2 ? (b & 3) == 3 : b & 1, v = ver == 2 ? (b >> 2 & 3) == 3 : b & 2;
                char s[96];
                if (mute) { uint8_t m = 0; const int g = control(0xA1, ver == 2 ? 1 : 0x81, 0x0100 | c, w, &m, 1); uint8_t z = 0; control(0x21, 1, 0x0100 | c, w, &z, 1); if (g > 0 && m) vol += " was muted"; }
                if (v) {
                    int16_t lo = 0, hi = 0, now = 0; uint8_t q[8] = {}; bool ok;
                    if (ver == 2) { ok = control(0xA1, 2, 0x0200 | c, w, q, 8) >= 8; lo = (int16_t)u16(q + 2); hi = (int16_t)u16(q + 4); ok = ok && control(0xA1, 1, 0x0200 | c, w, q, 2) >= 2; now = (int16_t)u16(q); }
                    else { ok = control(0xA1, 0x82, 0x0200 | c, w, q, 2) >= 2; lo = (int16_t)u16(q); ok = ok && control(0xA1, 0x83, 0x0200 | c, w, q, 2) >= 2; hi = (int16_t)u16(q); ok = ok && control(0xA1, 0x81, 0x0200 | c, w, q, 2) >= 2; now = (int16_t)u16(q); }
                    if (!ok || hi <= lo) continue;
                    const int want = full ? hi : std::max<int>(lo, std::min<int>(hi, 0) - 6 * 256);      // close to full, with the speaker's own knob in charge
                    if (now < want) { uint8_t z[2] = {(uint8_t)(want & 255), (uint8_t)(want >> 8 & 255)}; control(0x21, 1, 0x0200 | c, w, z, 2); }
                    snprintf(s, sizeof s, " vol%d %d dB%s", c, now / 256, now < want ? " raised" : ""); vol += s;
                }
            }
        }
    }

    // ------------------------------------------------------------------ taking it over
    void kernel(int ifn, bool on) { usbdevfs_ioctl c{}; c.ifno = ifn; c.ioctl_code = on ? USBDEVFS_CONNECT : USBDEVFS_DISCONNECT; c.data = nullptr; ctl(USBDEVFS_IOCTL, &c); }
    int setAlt(int ifn, int alt) { usbdevfs_setinterface s{}; s.interface = ifn; s.altsetting = alt; return ctl(USBDEVFS_SETINTERFACE, &s); }

    bool start(std::string& err) {
        char m[160]; parse();
        if (acIf < 0 || alts.empty()) { err = "no playback stream in this USB device"; return false; }
        if (ver == 3) { err = "USB audio class 3 isn't supported"; return false; }
        speed = ctl(USBDEVFS_GET_SPEED, nullptr); if (speed < 2) speed = ver == 2 ? 3 : 2;
        for (int i : audioIfs) kernel(i, false);
        for (int i : {acIf}) { unsigned v = i; const int r = ctl(USBDEVFS_CLAIMINTERFACE, &v); if (r < 0) { snprintf(m, sizeof m, "couldn't take the speaker from the head unit (%d)", -r); err = m; return false; } claimed.push_back(i); }

        // pick the format: stereo, 48 kHz and 16 bit if it's there
        int best = -1, bestRate = 0, bestScore = -1;
        for (size_t i = 0; i < alts.size(); ++i) {
            Alt& q = alts[i]; if (!q.pcm || q.ch < 1 || q.ch > 8 || q.sub < 2 || q.sub > 4) continue;
            if (ver == 2 && q.rates.empty() && !q.rMax) {
                const int ck = units.count(q.link) ? clockOf(units[q.link].clk) : 0; uint8_t b[2 + 12 * 16] = {};
                const int got = ck ? control(0xA1, 2, 0x0100, ck << 8 | acIf, b, sizeof b) : 0;
                if (got >= 14) for (int k = 0; k < u16(b) && 2 + 12 * (k + 1) <= got; ++k) { const int lo = (int)u32(b + 2 + 12 * k), hi = (int)u32(b + 6 + 12 * k); for (int r : {44100, 48000, 88200, 96000, 176400, 192000}) if (r >= lo && r <= hi) q.rates.push_back(r); }
            }
            const int per = speed >= 3 ? 8000 >> std::min(q.interval - 1, 3) : 1000 >> std::min(q.interval - 1, 3);
            for (int r : {48000, 44100, 96000, 88200, 192000, 176400}) {
                if (!q.has(r) || (int)std::ceil((double)r / per) * q.ch * q.sub > q.maxPkt) continue;
                const int score = (q.ch == 2 ? 1000 : 0) + (r == 48000 ? 500 : r == 44100 ? 300 : 200) + (q.sub == 2 ? 30 : q.sub == 3 ? 20 : 10);
                if (score > bestScore) { bestScore = score; best = (int)i; bestRate = r; }
            }
        }
        if (best < 0) { err = "the speaker offers no format this app can send"; return false; }
        a = alts[best]; rate = bestRate;
        { unsigned v = a.ifn; const int r = ctl(USBDEVFS_CLAIMINTERFACE, &v); if (r < 0) { snprintf(m, sizeof m, "couldn't take the speaker's stream (%d)", -r); err = m; return false; } claimed.push_back(a.ifn); }

        setAlt(a.ifn, 0);
        if (ver == 2) {
            clock = units.count(a.link) ? clockOf(units[a.link].clk) : 0;
            if (clock) {
                uint8_t f[4] = {(uint8_t)rate, (uint8_t)(rate >> 8), (uint8_t)(rate >> 16), 0}; control(0x21, 1, 0x0100, clock << 8 | acIf, f, 4);
                uint8_t g[4] = {}; if (control(0xA1, 1, 0x0100, clock << 8 | acIf, g, 4) >= 4) { const int r = (int)u32(g); if (r >= 32000 && r <= 384000) rate = r; }
            }
        }
        openUp();
        const int r = setAlt(a.ifn, a.alt); if (r < 0) { snprintf(m, sizeof m, "the speaker refused the stream (%d)", -r); err = m; return false; }
        if (ver == 1 && (a.setsRate || a.rates.size() > 1 || a.rMax)) { uint8_t f[3] = {(uint8_t)rate, (uint8_t)(rate >> 8), (uint8_t)(rate >> 16)}; control(0x22, 1, 0x0100, a.ep, f, 3); }

        pps = speed >= 3 ? 8000 >> std::min(a.interval - 1, 3) : 1000 >> std::min(a.interval - 1, 3);
        pkts = std::max(1, pps * MS / 1000); frame = a.ch * a.sub; maxFrames = a.maxPkt / frame; nominal = perPkt = (double)rate / pps;
        urbs.resize(MAX_URB); for (auto& u : urbs) make(u, a.ep, pkts, a.maxPkt);
        for (int i = 0; i < MAX_URB; ++i) freeList.push_back(i);
        if (a.fbEp) { fbs.resize(3); for (auto& u : fbs) { make(u, a.fbEp, 1, std::max(4, a.fbMax)); u.fb = true; u.u->iso_frame_desc[0].length = (unsigned)std::max(3, std::min(a.fbMax, 64)); u.u->buffer_length = (int)u.u->iso_frame_desc[0].length; } }
        return true;
    }
    void make(Urb& x, int ep, int n, int maxPkt) {
        x.mem.assign(sizeof(usbdevfs_urb) + n * sizeof(usbdevfs_iso_packet_desc) + 16, 0); x.buf.assign((size_t)n * maxPkt, 0);
        x.u = reinterpret_cast<usbdevfs_urb*>(x.mem.data()); x.u->type = USBDEVFS_URB_TYPE_ISO; x.u->endpoint = (uint8_t)ep; x.u->flags = USBDEVFS_URB_ISO_ASAP; x.u->number_of_packets = n; x.u->buffer = x.buf.data(); x.u->usercontext = &x;
    }

    // ------------------------------------------------------------------ streaming
    int submit(Urb& x) { const int r = ctl(USBDEVFS_SUBMITURB, x.u); if (r >= 0) { x.out = true; if (!x.fb) ++inflight; } return r; }
    void rateFrom(const Urb& x) {                       // the speaker says how fast it is really playing
        const int n = (int)x.u->iso_frame_desc[0].actual_length; if (x.u->iso_frame_desc[0].status != 0 || n < 3) return;
        double v = n == 3 ? u24(x.buf.data()) / 16384.0 : u32(x.buf.data()) / 65536.0;
        if (v <= 0) return;
        const double want = nominal * pps / (speed >= 3 ? 8000.0 : 1000.0);
        for (int k = 0; k < 20 && v > want * 1.5; ++k) v /= 2;
        for (int k = 0; k < 20 && v < want * 0.7; ++k) v *= 2;
        const double ratio = v / want; if (ratio > 0.97 && ratio < 1.03) perPkt = nominal * ratio;
    }
    /** Collects finished transfers. Waits up to [ms] for the first one. */
    int reap(int ms) {
        int got = 0;
        for (;;) {
            usbdevfs_urb* u = nullptr; int r = ctl(USBDEVFS_REAPURBNDELAY, &u);
            if (r == -EAGAIN) { if (got || ms <= 0) return got; r = sys->wait(fd, ms); if (r < 0) return r; if (r == 0) return -ETIMEDOUT; ms = 1; continue; }
            if (r == -EINTR) continue;
            if (r < 0) return r;
            if (!u) return got;
            Urb& x = *static_cast<Urb*>(u->usercontext); x.out = false; const int st = u->status;
            if (st == -ENODEV || st == -ESHUTDOWN) { dead = true; if (!x.fb) --inflight; return -ENODEV; }
            if (x.fb) { rateFrom(x); if (!dead && rolling) submit(x); continue; }
            --inflight; for (int i = 0; i < u->number_of_packets; ++i) if (u->iso_frame_desc[i].status) ++lost;
            freeList.push_back((int)(&x - urbs.data())); ++got;
        }
    }
    void begin() {
        cur = freeList.front(); freeList.pop_front(); Urb& x = urbs[cur]; fill = total = 0; int bytes = 0;
        for (int i = 0; i < pkts; ++i) { acc += perPkt; int n = (int)acc; acc -= n; n = std::min(n, maxFrames); x.u->iso_frame_desc[i].length = (unsigned)(n * frame); x.u->iso_frame_desc[i].actual_length = 0; x.u->iso_frame_desc[i].status = 0; total += n; bytes += n * frame; }
        x.u->buffer_length = bytes; x.u->status = 0; x.u->error_count = 0; x.u->actual_length = 0;
    }
    int push() {
        ready.push_back(cur); cur = -1;
        int r = reap(0); if (r < 0 && r != -EAGAIN) return r;
        if (rolling && inflight == 0) { rolling = false; ++late; if (limit < MAX_URB - 1) ++limit; }      // ran dry: build up again with a bit more in hand
        if (!rolling && (int)ready.size() < limit - 1) return 0;
        if (!rolling) { rolling = true; for (auto& f : fbs) if (!f.out) submit(f); }
        while (!ready.empty()) { Urb& x = urbs[ready.front()]; r = submit(x); if (r < 0) return r; ready.pop_front(); }
        while (inflight >= limit || (freeList.empty() && cur < 0)) { r = reap(400); if (r < 0) return r; }
        return 0;
    }
    void put(float l, float r) {
        uint8_t* p = urbs[cur].buf.data() + (size_t)fill * frame;
        for (int c = 0; c < a.ch; ++c) {
            double v = a.ch == 1 ? 0.5 * (l + r) : c == 0 ? l : c == 1 ? r : 0.0; v = std::max(-1.0, std::min(1.0, v));
            if (a.sub == 2) { const int q = (int)std::lrint(v * 32767); p[0] = (uint8_t)q; p[1] = (uint8_t)(q >> 8); }
            else if (a.sub == 3) { const int q = (int)std::lrint(v * 8388607); p[0] = (uint8_t)q; p[1] = (uint8_t)(q >> 8); p[2] = (uint8_t)(q >> 16); }
            else { const int q = (int)std::lrint(v * 8388607); const uint32_t z = (uint32_t)q << 8; memcpy(p, &z, 4); }
            p += a.sub;
        }
        ++fill;
    }
    int one(float l, float r) { if (cur < 0) begin(); put(l, r); return fill >= total ? push() : 0; }
    int write(const float* s, int n) {
        if (dead) return -ENODEV;
        for (int i = 0; i < n; ++i) {
            int e = 0;
            if (rate == 48000) e = one(s[2 * i], s[2 * i + 1]);
            else {                                      // the speaker runs at another rate: smooth in-between values
                for (int k = 0; k < 3; ++k) { h[k][0] = h[k + 1][0]; h[k][1] = h[k + 1][1]; } h[3][0] = s[2 * i]; h[3][1] = s[2 * i + 1];
                for (; rsPos < 1; rsPos += 48000.0 / rate) {
                    float o[2]; const float t = (float)rsPos;
                    for (int c = 0; c < 2; ++c) { const float y0 = h[0][c], y1 = h[1][c], y2 = h[2][c], y3 = h[3][c], c1 = 0.5f * (y2 - y0), c2 = y0 - 2.5f * y1 + 2 * y2 - 0.5f * y3, c3 = 0.5f * (y3 - y0) + 1.5f * (y1 - y2); o[c] = ((c3 * t + c2) * t + c1) * t + y1; }
                    if ((e = one(o[0], o[1])) < 0) break;
                }
                rsPos -= 1;
            }
            if (e < 0) { if (e == -ENODEV || e == -ESHUTDOWN) dead = true; return e; }
        }
        return 0;
    }
    void stop() {
        rolling = false;
        for (auto* v : {&urbs, &fbs}) for (auto& x : *v) if (x.out) ctl(USBDEVFS_DISCARDURB, x.u);
        for (int i = 0; i < 40; ++i) {
            bool any = false; for (auto* v : {&urbs, &fbs}) for (auto& x : *v) any |= x.out;
            if (!any) break;
            usbdevfs_urb* u = nullptr; const int r = ctl(USBDEVFS_REAPURBNDELAY, &u);
            if (r >= 0 && u) { static_cast<Urb*>(u->usercontext)->out = false; i = -1; continue; }
            if (r == -ENODEV) break;
            sys->wait(fd, 20);
        }
        if (!dead && a.alt) setAlt(a.ifn, 0);
        for (int i : claimed) { unsigned v = i; ctl(USBDEVFS_RELEASEINTERFACE, &v); }
        if (!dead) { if (acIf >= 0) kernel(acIf, true); for (int i : audioIfs) if (i != acIf) kernel(i, true); }        // hand it back
    }
};

UsbOut* UsbOut::open(int fd, const uint8_t* desc, int len, std::string& err, const UsbSys* sys, bool full) {
    UsbOut* o = new UsbOut(); o->d = new Impl(); Impl& d = *o->d; d.fd = fd; d.full = full; if (sys) d.sys = sys; d.raw.assign(desc, desc + std::max(0, len));
    if (d.start(err)) return o;
    delete o; return nullptr;
}
UsbOut::~UsbOut() { if (d) { d->stop(); delete d; } }
int UsbOut::write(const float* s, int n) { return d->write(s, n); }
std::string UsbOut::info() const {
    char m[200]; snprintf(m, sizeof m, "USB audio %d, %d Hz, %d bit, %d ch, %s speed%s, gaps %d, lost %d,", d->ver, d->rate, d->a.bits, d->a.ch, d->speed >= 3 ? "high" : "full", d->a.fbEp ? ", feedback" : "", d->late, d->lost);
    return m + d->vol;
}

}  // namespace fa5
