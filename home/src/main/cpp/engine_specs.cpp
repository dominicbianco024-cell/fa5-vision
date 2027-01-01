// The engines. Geometry, firing order and redlines are the real ones; header lengths, cams and pipe
// sizes are realistic values chosen for each engine's character.
#include "engine_synth.h"

namespace fa5 {
namespace {
// Cylinders in firing order, evenly spaced. side = which bank's exhaust, extra = extra header length (m).
std::vector<Cyl> order(std::vector<int> side, std::vector<double> extra, std::vector<double> att = {}) {
    std::vector<Cyl> v; const size_t n = side.size();
    for (size_t i = 0; i < n; ++i) v.push_back({720.0 * i / n, side[i], extra[i % extra.size()], att.empty() ? 1.0 : att[i % att.size()]});
    return v;
}

std::vector<Spec> make() {
    std::vector<Spec> v;
    {   // RB26DETT: 1-5-3-6-2-4, front three and rear three on their own turbo, joined into one pipe
        Spec s; s.id = "rb26"; s.cyl = order({0, 1, 0, 1, 0, 1}, {0.10, 0.12, 0.14, 0.13, 0.11, 0.10}, {1, .96, .98, 1, .95, .97});
        s.bore = 86; s.stroke = 73.7; s.rod = 121.5; s.cr = 8.5; s.idle = 900; s.redline = 8000; s.limiter = 8300;
        s.cam = {236, 236, 390, 1.0, 113, 113}; s.inRunLen = 0.14; s.inRunD = 45;
        s.primLen = 0.141; s.primD = 38; s.midLen = 2.34; s.midD = 76; s.cross = 0.9; s.muff = 4.83; s.muffLen = 0.575; s.muffLoss = 0.25; s.tail = 0.733;
        s.steep = 0.192; s.pulseLp = 3800; s.boost = 1.0; s.turbo = 2; s.ir = 2; s.wet = 0.375; s.intake = 0.9; s.airbox = 190; s.pops = 0.8; s.reflect = 0.603; s.body = 0.031;
        v.push_back(s);
    }
    {   // 2JZ-GTE: 1-5-3-6-2-4, one big turbo
        Spec s; s.id = "2jz"; s.cyl = order({0, 0, 0, 0, 0, 0}, {0.13, 0.10, 0.08, 0.12, 0.10, 0.09}, {1, .95, .98, 1, .96, .97});
        s.bore = 86; s.stroke = 86; s.rod = 142; s.cr = 8.5; s.idle = 800; s.redline = 7400; s.limiter = 7700;
        s.cam = {232, 236, 400, 1.0, 112, 112}; s.inRunLen = 0.34; s.inRunD = 48;
        s.primLen = 0.293; s.primD = 41; s.midLen = 3.81; s.midD = 89; s.muff = 2.39; s.muffLen = 0.503; s.muffLoss = 0.25; s.tail = 0.623;
        s.steep = 0.241; s.pulseLp = 3000; s.boost = 1.2; s.turbo = 1; s.ir = 2; s.wet = 0.215; s.intake = 0.6; s.airbox = 150; s.pops = 0.8; s.reflect = 0.54; s.body = 0.05;
        v.push_back(s);
    }
    {   // EJ257: flat four, 1-3-2-4, unequal-length headers are the rumble
        Spec s; s.id = "ej257"; s.cyl = order({0, 0, 0, 0}, {0.05, 0.08, 0.62, 0.70}, {1, .98, 1.02, .95});
        s.bore = 99.5; s.stroke = 79; s.rod = 130.6; s.cr = 8.2; s.idle = 800; s.redline = 6700; s.limiter = 7000;
        s.cam = {232, 236, 390, 1.4, 114, 114}; s.inRunLen = 0.30; s.inRunD = 44;
        s.primLen = 0.35; s.primD = 41; s.midLen = 2.4; s.midD = 76; s.muff = 2.4; s.muffLen = 0.45; s.muffLoss = 0.2; s.tail = 0.6;
        s.steep = 0.34; s.pulseLp = 3200; s.vary = 0.16; s.boost = 1.1; s.turbo = 3; s.ir = 4; s.wet = 0.35; s.intake = 0.6; s.airbox = 140; s.pops = 0.75; s.lope = 0.12;
        v.push_back(s);
    }
    {   // 13B, bridge-ported: each rotor fires once per shaft turn through a port that snaps open
        Spec s; s.id = "13b"; s.cyl = order({0, 1, 0, 1}, {0.10, 0.16}, {1, .96});
        s.bore = 95; s.stroke = 92.3; s.rod = 150; s.cr = 9.0; s.idle = 1000; s.redline = 8500; s.limiter = 8900;
        s.cam = {270, 296, 450, 0.30, 108, 116}; s.headFlow = 1.35; s.inRunLen = 0.22; s.inRunD = 50;
        s.primLen = 0.288; s.primD = 48; s.midLen = 1.58; s.midD = 76; s.cross = 0.85; s.muff = 1.76; s.muffLen = 0.323; s.muffLoss = 0.1; s.tail = 0.403;
        s.steep = 0.64; s.pulseLp = 6500; s.vary = 0.22; s.advHigh = 24; s.boost = 0.8; s.turbo = 1; s.ir = 2; s.wet = 0.237; s.breath = 0.55;
        s.intake = 0.7; s.airbox = 170; s.mech = 0.35; s.pops = 1.0; s.lope = 0; s.brap = 0.95; s.reflect = 0.703; s.body = 0.027;
        v.push_back(s);
    }
    {   // F20C: 1-3-4-2, VTEC, 9,000 rpm
        Spec s; s.id = "f20c"; s.cyl = order({0, 0, 0, 0}, {0.05, 0.07, 0.03, 0.09}, {1, .97, .99, .95});
        s.bore = 87; s.stroke = 84; s.rod = 153; s.cr = 11.5; s.idle = 850; s.redline = 9000; s.limiter = 9300;
        s.cam = {212, 204, 350, 1.0, 114, 114}; s.vtec = true; s.vtecRpm = 6000; s.cam2 = {252, 244, 470, 0.55, 110, 110};
        s.inRunLen = 0.20; s.inRunD = 44; s.primLen = 0.612; s.primD = 41; s.midLen = 2.49; s.midD = 60; s.muff = 3.47; s.muffLen = 0.25; s.muffLoss = 0.2; s.tail = 0.614;
        s.steep = 0.486; s.advHigh = 38; s.ir = 2; s.wet = 0.337; s.intake = 1.1; s.airbox = 210; s.mech = 0.9; s.pops = 0.55;
        s.breath = 0.30; s.reflect = 0.658; s.body = 0.05;
        v.push_back(s);
    }
    {   // 6.2 supercharged cross-plane V8: 1-8-4-3-6-5-7-2, odd cylinders on the left
        Spec s; s.id = "hellcat"; s.cyl = order({0, 1, 1, 0, 1, 0, 0, 1}, {0.28, 0.03, 0.20, 0.20, 0.11, 0.11, 0.03, 0.28}, {1, .96, 1, .98, 1, .95, 1, .97});
        s.bore = 103.9; s.stroke = 90.9; s.rod = 157.5; s.cr = 9.5; s.idle = 750; s.redline = 6200; s.limiter = 6400;
        s.cam = {224, 240, 560, 1.0, 118, 121}; s.headFlow = 1.35; s.inRunLen = 0.24; s.inRunD = 56;
        s.primLen = 0.495; s.primD = 47; s.midLen = 2.6; s.midD = 70; s.cross = 0.30; s.muff = 2.1; s.muffLen = 0.656; s.muffLoss = 0.2; s.tail = 0.842;
        s.steep = 0.395; s.pulseLp = 6000; s.vary = 0.16; s.advHigh = 28; s.boost = 0.8; s.blower = 1.0; s.blowerOrder = 9.44; s.ir = 4; s.wet = 0.327;
        s.intake = 0.6; s.airbox = 120; s.pops = 0.85; s.lope = 0.15; s.reflect = 0.554; s.body = 0.059;
        v.push_back(s);
    }
    {   // Cammed LS3, long tubes: 1-8-7-2-6-5-4-3
        Spec s; s.id = "ls"; s.cyl = order({0, 1, 0, 1, 1, 0, 1, 0}, {0.12, 0.02, 0.04, 0.12, 0.06, 0.08, 0.10, 0.09}, {1, .96, 1, .98, 1, .95, 1, .97});
        s.bore = 103.25; s.stroke = 92; s.rod = 154.9; s.cr = 10.9; s.idle = 850; s.redline = 6800; s.limiter = 7000;
        s.cam = {239, 254, 620, 1.0, 110, 112}; s.headFlow = 1.35; s.inRunLen = 0.25; s.inRunD = 56;
        s.primLen = 0.80; s.primD = 47; s.midLen = 2.0; s.midD = 76; s.cross = 0.25; s.muff = 2.2; s.muffLen = 0.45; s.muffLoss = 0.12; s.tail = 0.9;
        s.steep = 0.43; s.vary = 0.18; s.advHigh = 32; s.ir = 4; s.wet = 0.3; s.intake = 0.7; s.airbox = 125; s.mech = 0.8; s.pops = 0.9; s.lope = 0.85;
        v.push_back(s);
    }
    {   // F136: flat-plane crank, banks take turns every 90 degrees
        Spec s; s.id = "f136"; s.cyl = order({0, 1, 0, 1, 0, 1, 0, 1}, {0.02, 0.01, 0.03, 0.07, 0.05, 0.0, 0.01, 0.05}, {1, .97, .99, .95});
        s.bore = 94; s.stroke = 81; s.rod = 140; s.cr = 12.5; s.idle = 1000; s.redline = 9000; s.limiter = 9200;
        s.cam = {236, 236, 500, 0.9, 112, 112}; s.headFlow = 1.15; s.inRunLen = 0.20; s.inRunD = 50;
        s.primLen = 0.503; s.primD = 45; s.midLen = 1.31; s.midD = 65; s.cross = 0.10; s.muff = 2.79; s.muffLen = 0.269; s.muffLoss = 0.12; s.tail = 0.488;
        s.steep = 0.296; s.advHigh = 38; s.ir = 2; s.wet = 0.213; s.intake = 0.9; s.airbox = 230; s.pops = 0.8;
        s.breath = 0.30; s.reflect = 0.552; s.body = 0.049;
        v.push_back(s);
    }
    {   // 1LR-GUE: 72-degree V10
        Spec s; s.id = "lfa"; s.cyl = order({0, 1, 0, 1, 0, 1, 0, 1, 0, 1}, {0.05, 0.05, 0.04, 0.01, 0.03, 0.03, 0.02, 0.02, 0.01, 0.04}, {1, .99, 1, .985, .995});
        s.bore = 88; s.stroke = 79; s.rod = 130; s.cr = 12.0; s.idle = 950; s.redline = 9000; s.limiter = 9500;
        s.cam = {240, 236, 480, 0.9, 110, 110}; s.headFlow = 1.1; s.inRunLen = 0.12; s.inRunD = 47;
        s.primLen = 0.612; s.primD = 43; s.midLen = 1.83; s.midD = 65; s.cross = 0.9; s.muff = 2.16; s.muffLen = 0.509; s.muffLoss = 0.06; s.tail = 0.418;
        s.steep = 0.37; s.pulseLp = 6000; s.vary = 0.07; s.advHigh = 40; s.ir = 2; s.wet = 0.165; s.bright = 1.5; s.intake = 1.3; s.airbox = 270; s.airboxQ = 1.7; s.pops = 0.6;
        s.breath = 0.30; s.reflect = 0.737; s.body = 0.061;
        v.push_back(s);
    }
    {   // 4.0 flat six: 1-6-2-4-3-5, one header per side
        Spec s; s.id = "gt3"; s.cyl = order({0, 1, 0, 1, 0, 1}, {0.04, 0.06, 0.06, 0.05, 0.05, 0.03}, {1, .97, .98, 1, .96, .98});
        s.bore = 102; s.stroke = 81.5; s.rod = 140; s.cr = 13.3; s.idle = 900; s.redline = 9000; s.limiter = 9200;
        s.cam = {246, 240, 520, 0.9, 110, 110}; s.headFlow = 1.25; s.inRunLen = 0.16; s.inRunD = 54;
        s.primLen = 0.587; s.primD = 47; s.midLen = 0.509; s.midD = 65; s.cross = 0.55; s.muff = 2.76; s.muffLen = 0.294; s.muffLoss = 0.12; s.tail = 0.222;
        s.steep = 0.441; s.vary = 0.09; s.advHigh = 38; s.ir = 2; s.wet = 0.164; s.bright = 0.5; s.whine = 0.03; s.whineOrder = 6.3; s.intake = 1.2; s.airbox = 240; s.airboxQ = 1.6; s.mech = 1.2; s.pops = 0.6;
        s.breath = 0.30; s.reflect = 0.85; s.body = 0.051;
        v.push_back(s);
    }
    {   // 6.5 V12: 1-12-4-9-2-11-6-7-3-10-5-8
        Spec s; s.id = "v12"; s.cyl = order({0, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1}, {0.06, 0.01, 0.02, 0.04, 0.04, 0.06, 0.01, 0.05, 0.05, 0.02, 0.03, 0.03}, {1, .97, .99, .96, .98, 1, .97});
        s.bore = 95; s.stroke = 76.4; s.rod = 137; s.cr = 11.8; s.idle = 900; s.redline = 8350; s.limiter = 8600;
        s.cam = {238, 238, 500, 0.9, 112, 112}; s.headFlow = 1.2; s.inRunLen = 0.20; s.inRunD = 50;
        s.primLen = 0.807; s.primD = 44; s.midLen = 1.14; s.midD = 70; s.cross = 0.6; s.muff = 1.07; s.muffLen = 0.396; s.muffLoss = 0.08; s.tail = 0.32;
        s.steep = 0.478; s.vary = 0.09; s.advHigh = 36; s.ir = 2; s.wet = 0.152; s.bright = 0.5; s.intake = 1.0; s.airbox = 210; s.pops = 1.0;
        s.breath = 0.30; s.reflect = 0.694; s.body = 0.056;
        v.push_back(s);
    }
    {   // 3.0 V10 grand prix engine, 19,000 rpm, open stubs
        Spec s; s.id = "f1"; s.cyl = order({0, 1, 0, 1, 0, 1, 0, 1, 0, 1}, {0.03, 0.02, 0.02, 0.04, 0.04, 0.01, 0.01, 0.03, 0.03, 0.02}, {1, .97, .99, .96, .98});
        s.bore = 97; s.stroke = 40.6; s.rod = 102; s.cr = 13; s.idle = 4200; s.redline = 19000; s.limiter = 19300;
        s.cam = {292, 292, 560, 0.7, 104, 104}; s.headFlow = 1.7; s.inRunLen = 0.08; s.inRunD = 54;
        s.primLen = 0.305; s.primD = 50; s.midLen = 0.35; s.midD = 72; s.cross = 0; s.muff = 1.1; s.muffLen = 0.076; s.muffLoss = 0; s.tail = 0.353;
        s.steep = 0.493; s.body = 0.092; s.air = 4800; s.pulseLp = 16000; s.turb = 4.0; s.vary = 0.07; s.advLow = 22; s.advHigh = 50; s.ir = 3; s.wet = 0.263; s.bright = 2; s.breath = 0.28;
        s.whine = 0.05; s.whineOrder = 4.7; s.intake = 1.2; s.airbox = 420; s.airboxQ = 1.6; s.mech = 0.8; s.pops = 0.9; s.reflect = 0.849;
        v.push_back(s);
    }
    return v;
}
}  // namespace

const std::vector<Spec>& specs() { static const std::vector<Spec> v = make(); return v; }
}  // namespace fa5
