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

void setEq(Spec& s, std::vector<double> quiet, std::vector<double> loud, std::vector<double> high = {}) {
    for (int i = 0; i < 12; ++i) { s.eqQ[i] = quiet[i]; s.eqL[i] = loud[i]; if (!high.empty()) s.eqH[i] = high[i]; }
}

std::vector<Spec> make() {
    std::vector<Spec> v;
    {   // RB26DETT: 1-5-3-6-2-4, front three and rear three on their own turbo, joined into one pipe
        Spec s; s.id = "rb26"; s.cyl = order({0, 1, 0, 1, 0, 1}, {0.10, 0.12, 0.14, 0.13, 0.11, 0.10}, {1, .96, .98, 1, .95, .97});
        s.bore = 86; s.stroke = 73.7; s.rod = 121.5; s.cr = 8.5; s.idle = 900; s.redline = 8000; s.limiter = 8300;
        s.cam = {236, 236, 390, 1.0, 113, 113}; s.inRunLen = 0.14; s.inRunD = 45;
        s.primLen = 0.3628; s.primD = 38; s.midLen = 2.74; s.midD = 76; s.cross = 0.8382; s.muff = 2.937; s.muffLen = 0.1809; s.muffLoss = 0.02286; s.tail = 0.5576;
        s.steep = 0.1555; s.pulseLp = 1849; s.boost = 1.0; s.turbo = 2; s.wet = 0.04; s.intake = 0.4306; s.airbox = 190; s.pops = 0.8; s.reflect = 0.6415; s.body = 0.07965;
        s.softLp = 2096; s.breath = 0.3888; s.jitter = 6.452; s.vary = 0.2519; s.ring = 36.68; s.valved = 0.4683; s.mech = 0.8129; s.turb = 0.9845;
        s.ordH = 3.127; s.ord1 = -5.116; s.ord2 = -0.5933; s.drift = 0.002694; s.grit = 0.1419;
        s.ord1 = -5.116; s.ord2 = -0.5933;
        s.ord1 = -5.116; s.ord2 = -0.5933;
        s.ord1 = -5.116; s.ord2 = -0.5933;
        s.ord1 = -5.116; s.ord2 = -0.5933;
        setEq(s, {4.0, -0.1, -1.3, -7.5, -4.7, 0.2, -11.0, -6.2, -9.3, -22.2, -25.8, -25.8}, {-1.4, -6.0, -1.8, 3.5, -4.9, 0.4, 3.6, 2.7, 1.2, -0.3, -8.7, 14.0});
        v.push_back(s);
    }
    {   // 2JZ-GTE: 1-5-3-6-2-4, one big turbo
        Spec s; s.id = "2jz"; s.cyl = order({0, 0, 0, 0, 0, 0}, {0.13, 0.10, 0.08, 0.12, 0.10, 0.09}, {1, .95, .98, 1, .96, .97});
        s.bore = 86; s.stroke = 86; s.rod = 142; s.cr = 8.5; s.idle = 800; s.redline = 7400; s.limiter = 7700;
        s.cam = {232, 236, 400, 1.0, 112, 112}; s.inRunLen = 0.34; s.inRunD = 48;
        s.primLen = 0.9113; s.primD = 41; s.midLen = 3.994; s.midD = 89; s.muff = 1.09; s.muffLen = 0.4821; s.muffLoss = 0.02796; s.tail = 0.4719;
        s.steep = 0.1242; s.pulseLp = 5643; s.boost = 1.2; s.turbo = 1; s.wet = 0.1392; s.intake = 0.9739; s.airbox = 150; s.pops = 0.8; s.reflect = 0.8997; s.body = 0.107;
        s.softLp = 365.2; s.breath = 0.16; s.jitter = 3.671; s.vary = 0.2742; s.ring = 39.6; s.cross = 0.02007; s.valved = 0.4158; s.mech = 0.4541; s.turb = 1.129;
        s.ordH = 1.719; s.ord1 = -1.702; s.ord2 = 1.034; s.drift = 0.002268; s.grit = 0.1275;
        s.ord1 = -1.702;
        s.ord1 = -1.702;
        s.ord1 = -1.702;
        s.ord1 = -1.702;
        setEq(s, {0.6, 6.0, 4.2, 5.9, 3.8, 7.9, 2.5, 8.9, 8.4, -9.1, -15.8, -15.8}, {0.8, -15.9, 14.0, 6.7, -3.6, 3.1, 8.1, 2.9, 0.5, 1.7, -15.9, -3.1}, {0.0, 0.0, 0.0, 0.0, 0.0, 0.2, -0.6, 1.4, 3.0, 4.2, 12.5, 14.0});
        v.push_back(s);
    }
    {   // EJ257: flat four, 1-3-2-4, unequal-length headers are the rumble
        Spec s; s.id = "ej257"; s.cyl = order({0, 0, 0, 0}, {0.05, 0.08, 0.62, 0.70}, {1, .98, 1.02, .95});
        s.bore = 99.5; s.stroke = 79; s.rod = 130.6; s.cr = 8.2; s.idle = 800; s.redline = 6700; s.limiter = 7000;
        s.cam = {232, 236, 390, 1.4, 114, 114}; s.inRunLen = 0.30; s.inRunD = 44;
        s.primLen = 0.7543; s.primD = 41; s.midLen = 3.642; s.midD = 76; s.muff = 1.723; s.muffLen = 0.4649; s.muffLoss = 0.1836; s.tail = 0.1557;
        s.steep = 0.999; s.pulseLp = 2254; s.vary = 0.374; s.boost = 1.1; s.turbo = 3; s.wet = 0.1981; s.intake = 0.647; s.airbox = 140; s.pops = 0.75; s.lope = 0.12;
        s.reflect = 0.5429; s.softLp = 372.1; s.breath = 0.5137; s.jitter = 6.293; s.body = 0.1869; s.ring = 22.52; s.cross = 0.1467; s.valved = 0.7702; s.mech = 0.434; s.turb = 0.8539;
        s.ordH = 7.413; s.ord1 = -2.797; s.ord2 = -0.08006; s.drift = 0.002629; s.grit = 0.03769;
        s.ord1 = -2.797; s.ord2 = -0.08006;
        s.ord1 = -2.797; s.ord2 = -0.08006;
        s.ord1 = -2.797; s.ord2 = -0.08006;
        s.ord1 = -2.797; s.ord2 = -0.08006;
        setEq(s, {-10.0, 19.6, 19.6, 19.2, -2.0, 0.4, 19.6, 11.8, 2.3, -1.4, -5.9, -10.0}, {11.7, -3.6, 14.0, 9.6, 7.9, 14.0, -4.5, -2.8, -7.6, -10.4, -15.0, -15.8}, {0.0, 0.0, 0.0, 0.0, 0.0, 2.4, 7.9, 10.8, 13.9, 14.0, 14.0, 14.0});
        v.push_back(s);
    }
    {   // 13B, bridge-ported: each rotor fires once per shaft turn through a port that snaps open
        Spec s; s.id = "13b"; s.cyl = order({0, 1, 0, 1}, {0.10, 0.16}, {1, .96});
        s.bore = 95; s.stroke = 92.3; s.rod = 150; s.cr = 9.0; s.idle = 1000; s.redline = 8500; s.limiter = 8900;
        s.cam = {270, 296, 450, 0.30, 108, 116}; s.headFlow = 1.35; s.inRunLen = 0.22; s.inRunD = 50;
        s.primLen = 0.4049; s.primD = 48; s.midLen = 0.9653; s.midD = 76; s.cross = 0.4669; s.muff = 2.33; s.muffLen = 0.4317; s.muffLoss = 0.77; s.tail = 1.003;
        s.steep = 0.6127; s.pulseLp = 5770; s.vary = 0.3341; s.advHigh = 24; s.boost = 0.8; s.turbo = 1; s.wet = 0.1858; s.breath = 0.2845;
        s.intake = 0.621; s.airbox = 170; s.mech = 0.2621; s.pops = 1.0; s.lope = 0; s.brap = 0.95; s.reflect = 0.6371; s.body = 0.1102;
        s.softLp = 457; s.jitter = 5.801; s.ring = 18.67; s.valved = 0.9038; s.turb = 1.542;
        s.ordH = 3.934; s.ord1 = -5.036; s.ord2 = 0.458; s.drift = 0.003299; s.grit = 0.1995;
        s.ord1 = -5.036;
        s.ord1 = -5.036;
        s.ord1 = -5.036;
        s.ord1 = -5.036;
        setEq(s, {4.4, 6.1, 11.3, 6.8, 2.9, 12.4, 2.2, 9.6, 5.3, -10.6, -14.6, -14.6}, {-12.6, 5.3, 8.4, -9.6, 5.8, 1.3, 14.0, -1.5, -8.0, -8.0, -2.3, 7.1}, {0.0, 0.0, 0.0, 0.0, -0.0, -1.7, -2.9, 0.8, 5.7, 3.6, -1.7, -3.8});
        v.push_back(s);
    }
    {   // F20C: 1-3-4-2, VTEC, 9,000 rpm
        Spec s; s.id = "f20c"; s.cyl = order({0, 0, 0, 0}, {0.05, 0.07, 0.03, 0.09}, {1, .97, .99, .95});
        s.bore = 87; s.stroke = 84; s.rod = 153; s.cr = 11.5; s.idle = 850; s.redline = 9000; s.limiter = 9300;
        s.cam = {212, 204, 350, 1.0, 114, 114}; s.vtec = true; s.vtecRpm = 6000; s.cam2 = {252, 244, 470, 0.55, 110, 110};
        s.inRunLen = 0.20; s.inRunD = 44; s.primLen = 0.8308; s.primD = 41; s.midLen = 2.766; s.midD = 60; s.muff = 5.719; s.muffLen = 0.1252; s.muffLoss = 0.2763; s.tail = 0.5434;
        s.steep = 0.454; s.advHigh = 38; s.wet = 0.2148; s.intake = 0.5; s.airbox = 210; s.mech = 0.3304; s.pops = 0.55;
        s.breath = 0.9806; s.reflect = 0.8627; s.body = 0.01317;
        s.pulseLp = 1.194e+04; s.softLp = 824; s.jitter = 0.4102; s.vary = 0.1789; s.ring = 46.22; s.cross = 0.02476; s.valved = 0.4289; s.turb = 0.7657;
        s.pulseLp = 8586; s.ordH = 0.4931; s.ord1 = -2.904; s.ord2 = -1.855; s.drift = 0.003796; s.grit = 0.1133;
        s.ord1 = -2.904; s.ord2 = -1.855;
        s.ord1 = -2.904; s.ord2 = -1.855;
        s.ord1 = -2.904; s.ord2 = -1.855;
        s.ord1 = -2.904; s.ord2 = -1.855;
        setEq(s, {2.6, 2.9, 8.5, 3.7, 2.3, -0.6, -2.9, -3.5, -6.5, -13.2, -6.1, -11.8}, {4.4, 4.8, 10.3, 5.6, 4.1, 1.3, -1.1, -1.6, -4.7, -11.3, -4.3, -10.0}, {-1.7, -3.6, -4.0, -3.3, -0.4, -0.2, 0.2, -2.5, -2.8, -2.1, -3.5, -3.0});
        v.push_back(s);
    }
    {   // 6.2 supercharged cross-plane V8: 1-8-4-3-6-5-7-2, odd cylinders on the left
        Spec s; s.id = "hellcat"; s.cyl = order({0, 1, 1, 0, 1, 0, 0, 1}, {0.28, 0.03, 0.20, 0.20, 0.11, 0.11, 0.03, 0.28}, {1, .96, 1, .98, 1, .95, 1, .97});
        s.bore = 103.9; s.stroke = 90.9; s.rod = 157.5; s.cr = 9.5; s.idle = 750; s.redline = 6200; s.limiter = 6400;
        s.cam = {224, 240, 560, 1.0, 118, 121}; s.headFlow = 1.35; s.inRunLen = 0.24; s.inRunD = 56;
        s.primLen = 0.7958; s.primD = 47; s.midLen = 2.488; s.midD = 70; s.cross = 0.376; s.muff = 2.224; s.muffLen = 0.4589; s.muffLoss = 0.2995; s.tail = 0.6372;
        s.steep = 0.9856; s.pulseLp = 1.019e+04; s.vary = 0.2955; s.advHigh = 28; s.boost = 0.8; s.blower = 1.0; s.blowerOrder = 9.44; s.wet = 0.4158;
        s.intake = 0.5255; s.airbox = 120; s.pops = 0.85; s.lope = 0.15; s.reflect = 0.7232; s.body = 0.1548;
        s.softLp = 1313; s.breath = 0.464; s.jitter = 7.198; s.ring = 63.09; s.valved = 1.1; s.mech = 0.2577; s.turb = 0.8937;
        s.pulseLp = 9399; s.ordH = -0.1891; s.ord1 = -1.967; s.ord2 = -3.63; s.drift = 0.004022; s.grit = 0.1726;
        s.ordH = -0.1891; s.ord1 = -1.967; s.ord2 = -3.63;
        s.ordH = -0.1891; s.ord1 = -1.967; s.ord2 = -3.63;
        s.ordH = -0.1891; s.ord1 = -1.967; s.ord2 = -3.63;
        s.ordH = -0.1891; s.ord1 = -1.967; s.ord2 = -3.63;
        setEq(s, {-3.0, 21.2, 12.2, 21.2, 2.8, 1.7, 10.2, 8.5, -0.4, 1.2, -2.2, -3.0}, {8.4, -15.9, 10.1, -4.2, 14.0, 6.6, -0.8, 4.7, -1.8, -10.6, -7.9, -3.5}, {0.0, 0.0, 0.0, 0.0, -0.0, -0.7, 1.4, -0.2, 2.1, 4.9, 4.3, 4.6});
        v.push_back(s);
    }
    {   // Cammed LS3, long tubes: 1-8-7-2-6-5-4-3
        Spec s; s.id = "ls"; s.cyl = order({0, 1, 0, 1, 1, 0, 1, 0}, {0.12, 0.02, 0.04, 0.12, 0.06, 0.08, 0.10, 0.09}, {1, .96, 1, .98, 1, .95, 1, .97});
        s.bore = 103.25; s.stroke = 92; s.rod = 154.9; s.cr = 10.9; s.idle = 850; s.redline = 6800; s.limiter = 7000;
        s.cam = {239, 254, 620, 1.0, 110, 112}; s.headFlow = 1.35; s.inRunLen = 0.25; s.inRunD = 56;
        s.primLen = 0.5477; s.primD = 47; s.midLen = 2.886; s.midD = 76; s.cross = 0.06926; s.muff = 1.481; s.muffLen = 0.4364; s.muffLoss = 0.1648; s.tail = 1.236;
        s.steep = 0.9055; s.vary = 0.2547; s.advHigh = 32; s.wet = 0.3615; s.intake = 0.4702; s.airbox = 125; s.mech = 0.9826; s.pops = 0.9; s.lope = 0.85;
        s.reflect = 0.7643; s.pulseLp = 7917; s.softLp = 1563; s.breath = 0.4117; s.jitter = 3.706; s.body = 0.1977; s.ring = 37.16; s.valved = 0.5704; s.turb = 1.139;
        s.ordH = 2.56; s.ord1 = -1.93; s.ord2 = -0.8231; s.drift = 0.005094; s.grit = 0.02131;
        s.ord1 = -1.93; s.ord2 = -0.8231;
        s.ord1 = -1.93; s.ord2 = -0.8231;
        s.ord1 = -1.93; s.ord2 = -0.8231;
        s.ord1 = -1.93; s.ord2 = -0.8231;
        setEq(s, {23.8, 20.4, 4.7, 14.9, 17.1, 10.0, -3.6, -5.6, -9.6, -13.6, -16.6, -19.6}, {-15.0, -5.9, 14.0, 14.0, 13.6, 6.7, 11.2, 14.0, -15.0, -15.0, -15.0, -15.0}, {0.0, 0.0, 0.0, 0.0, 0.0, 0.8, -0.3, 3.6, 14.0, 14.0, 14.0, 14.0});
        v.push_back(s);
    }
    {   // F136: flat-plane crank, banks take turns every 90 degrees
        Spec s; s.id = "f136"; s.cyl = order({0, 1, 0, 1, 0, 1, 0, 1}, {0.02, 0.01, 0.03, 0.07, 0.05, 0.0, 0.01, 0.05}, {1, .97, .99, .95});
        s.bore = 94; s.stroke = 81; s.rod = 140; s.cr = 12.5; s.idle = 1000; s.redline = 9000; s.limiter = 9200;
        s.cam = {236, 236, 500, 0.9, 112, 112}; s.headFlow = 1.15; s.inRunLen = 0.20; s.inRunD = 50;
        s.primLen = 0.2915; s.primD = 45; s.midLen = 0.862; s.midD = 65; s.cross = 0.0378; s.muff = 2.438; s.muffLen = 0.2106; s.muffLoss = 0.05304; s.tail = 0.4592;
        s.steep = 0.3847; s.advHigh = 38; s.wet = 0.2718; s.intake = 1.044; s.airbox = 230; s.pops = 0.8;
        s.breath = 0.2254; s.reflect = 0.3437; s.body = 0.03956;
        s.pulseLp = 7073; s.softLp = 926.6; s.jitter = 5.818; s.vary = 0.1125; s.ring = 7.307; s.valved = 0.4272; s.mech = 0.4915; s.turb = 1.827;
        s.ordH = 5.695; s.ord1 = -3.446; s.ord2 = 1.273; s.drift = 0.003271; s.grit = 0.1516;
        s.ord1 = -3.446;
        s.ord1 = -3.446;
        s.ord1 = -3.446;
        s.ord1 = -3.446;
        setEq(s, {16.0, 7.9, 9.2, 3.8, 7.1, -1.9, -0.8, -0.8, -8.9, -6.5, 5.5, -5.8}, {4.0, 5.5, -2.6, -1.1, 5.9, 10.7, -1.8, -0.2, -3.6, -5.1, -1.3, -6.3});
        v.push_back(s);
    }
    {   // 1LR-GUE: 72-degree V10
        Spec s; s.id = "lfa"; s.cyl = order({0, 1, 0, 1, 0, 1, 0, 1, 0, 1}, {0.05, 0.05, 0.04, 0.01, 0.03, 0.03, 0.02, 0.02, 0.01, 0.04}, {1, .99, 1, .985, .995});
        s.bore = 88; s.stroke = 79; s.rod = 130; s.cr = 12.0; s.idle = 950; s.redline = 9000; s.limiter = 9500;
        s.cam = {240, 236, 480, 0.9, 110, 110}; s.headFlow = 1.1; s.inRunLen = 0.12; s.inRunD = 47;
        s.primLen = 1.074; s.primD = 43; s.midLen = 1.955; s.midD = 65; s.cross = 0.1468; s.muff = 1.283; s.muffLen = 0.3469; s.muffLoss = 0.06283; s.tail = 0.2879;
        s.steep = 0.09879; s.pulseLp = 5742; s.vary = 0.05139; s.advHigh = 40; s.wet = 0.3096; s.bright = 1.5; s.intake = 1.317; s.airbox = 270; s.airboxQ = 1.7; s.pops = 0.6;
        s.breath = 0.4305; s.reflect = 0.7777; s.body = 0.1681;
        s.softLp = 406.3; s.jitter = 1.478; s.ring = 9.482; s.valved = 0.8706; s.mech = 0.3435; s.turb = 0.8598;
        s.ordH = 1.923; s.ord1 = -2.251; s.ord2 = 1.754; s.drift = 0.004092; s.grit = 0.185;
        s.ord1 = -2.251;
        s.ord1 = -2.251;
        s.ord1 = -2.251;
        s.ord1 = -2.251;
        setEq(s, {-13.2, 15.4, -6.9, 5.3, 0.8, 7.3, 5.5, 3.5, 1.8, -5.3, -0.0, 5.2}, {-14.8, 13.8, -8.5, 3.7, -0.8, 5.7, 3.9, 1.9, 0.2, -6.8, -1.6, 3.6}, {0.0, 0.0, 0.0, 0.0, -0.0, -2.9, -1.7, 1.7, 3.0, 5.3, 8.3, 12.0});
        v.push_back(s);
    }
    {   // 4.0 flat six: 1-6-2-4-3-5, one header per side
        Spec s; s.id = "gt3"; s.cyl = order({0, 1, 0, 1, 0, 1}, {0.04, 0.06, 0.06, 0.05, 0.05, 0.03}, {1, .97, .98, 1, .96, .98});
        s.bore = 102; s.stroke = 81.5; s.rod = 140; s.cr = 13.3; s.idle = 900; s.redline = 9000; s.limiter = 9200;
        s.cam = {246, 240, 520, 0.9, 110, 110}; s.headFlow = 1.25; s.inRunLen = 0.16; s.inRunD = 54;
        s.primLen = 0.8467; s.primD = 47; s.midLen = 1.471; s.midD = 65; s.cross = 0.435; s.muff = 2.227; s.muffLen = 0.3575; s.muffLoss = 0.03084; s.tail = 0.2326;
        s.steep = 0.9065; s.vary = 0.06365; s.advHigh = 38; s.wet = 0.09084; s.bright = 0.5; s.whine = 0.03; s.whineOrder = 6.3; s.intake = 0.8626; s.airbox = 240; s.airboxQ = 1.6; s.mech = 0.3768; s.pops = 0.6;
        s.breath = 0.7316; s.reflect = 0.7321; s.body = 0.01303;
        s.pulseLp = 6599; s.softLp = 1906; s.jitter = 2.169; s.ring = 21.67; s.valved = 0.3132; s.turb = 1.986;
        s.ordH = 4.172; s.ord1 = -4.976; s.ord2 = -0.1907; s.drift = 0.002089; s.grit = 0.1611;
        s.ord1 = -4.976; s.ord2 = -0.1907;
        s.ord1 = -4.976; s.ord2 = -0.1907;
        s.ord1 = -4.976; s.ord2 = -0.1907;
        s.ord1 = -4.976; s.ord2 = -0.1907;
        setEq(s, {14.6, 14.6, 14.6, 12.4, 9.3, -3.0, -7.7, -6.4, -14.5, -10.4, -14.5, -5.4}, {-6.8, 9.4, -8.5, 14.0, 13.9, -4.5, 3.3, -4.2, 4.4, -6.8, -7.4, -11.5});
        v.push_back(s);
    }
    {   // 6.5 V12: 1-12-4-9-2-11-6-7-3-10-5-8
        Spec s; s.id = "v12"; s.cyl = order({0, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1}, {0.06, 0.01, 0.02, 0.04, 0.04, 0.06, 0.01, 0.05, 0.05, 0.02, 0.03, 0.03}, {1, .97, .99, .96, .98, 1, .97});
        s.bore = 95; s.stroke = 76.4; s.rod = 137; s.cr = 11.8; s.idle = 900; s.redline = 8350; s.limiter = 8600;
        s.cam = {238, 238, 500, 0.9, 112, 112}; s.headFlow = 1.2; s.inRunLen = 0.20; s.inRunD = 50;
        s.primLen = 0.8635; s.primD = 44; s.midLen = 1.319; s.midD = 70; s.cross = 0.1468; s.muff = 1.02; s.muffLen = 0.5072; s.muffLoss = 0.05435; s.tail = 0.4501;
        s.steep = 0.2543; s.vary = 0.05139; s.advHigh = 36; s.wet = 0.4908; s.bright = 0.5; s.intake = 0.4896; s.airbox = 210; s.pops = 1.0;
        s.breath = 0.4305; s.reflect = 0.7419; s.body = 0.2;
        s.pulseLp = 3013; s.softLp = 937.8; s.jitter = 1.478; s.ring = 19.25; s.valved = 1.21; s.mech = 0.2452; s.turb = 0.7315;
        s.ordH = 1.923; s.ord1 = -3.634; s.ord2 = -1.731; s.drift = 0.003; s.grit = 0.185;
        s.ord1 = -7.634; s.ord2 = -1.731;
        s.ord1 = -7.634; s.ord2 = -1.731;
        s.ord1 = -3.6; s.ord2 = -1.7;
        s.ord1 = -2.251; s.ord2 = 1.754;
        setEq(s, {-16.4, 13.6, -2.1, -5.2, -2.8, 2.7, 1.2, 1.3, 1.2, -7.5, -0.0, 8.4}, {-16.0, 14.0, -1.6, -4.8, -2.3, 3.1, 1.6, 1.7, 1.7, -7.1, 0.4, 8.8}, {0.0, 0.0, 0.0, 0.0, 0.0, 1.8, 4.1, 3.6, 4.4, 5.5, 5.3, 7.6});
        v.push_back(s);
    }
    {   // 3.0 V10 grand prix engine, 19,000 rpm, open stubs
        Spec s; s.id = "f1"; s.cyl = order({0, 1, 0, 1, 0, 1, 0, 1, 0, 1}, {0.03, 0.02, 0.02, 0.04, 0.04, 0.01, 0.01, 0.03, 0.03, 0.02}, {1, .97, .99, .96, .98});
        s.bore = 97; s.stroke = 40.6; s.rod = 102; s.cr = 13; s.idle = 4200; s.redline = 19000; s.limiter = 19300;
        s.cam = {292, 292, 560, 0.7, 104, 104}; s.headFlow = 1.7; s.inRunLen = 0.08; s.inRunD = 54;
        s.primLen = 0.1692; s.primD = 50; s.midLen = 0.3; s.midD = 72; s.cross = 0.02001; s.muff = 1.026; s.muffLen = 0.06197; s.muffLoss = 0.02299; s.tail = 0.4121;
        s.steep = 0.09467; s.body = 0.08598; s.air = 4800; s.pulseLp = 1.028e+04; s.turb = 3.75; s.vary = 0.06495; s.advLow = 22; s.advHigh = 50; s.wet = 0.1578; s.bright = 2; s.breath = 0.7351;
        s.whine = 0.05; s.whineOrder = 4.7; s.intake = 1.308; s.airbox = 420; s.airboxQ = 1.6; s.mech = 0.2716; s.pops = 0.9; s.reflect = 0.8208;
        s.softLp = 3491; s.jitter = 1.988; s.ring = 38.82; s.valved = 1.197;
        s.pulseLp = 4337; s.ordH = 4.327; s.ord1 = -6.721; s.ord2 = 0.6455; s.drift = 0.003181; s.grit = 0.1384;
        s.ord1 = -6.721;
        s.ord1 = -6.721;
        s.ord1 = -6.721;
        s.ord1 = -6.721;
        setEq(s, {-14.0, -5.0, -1.8, 12.4, -7.2, -8.3, 13.2, 6.4, 2.1, 0.3, 1.8, 8.1}, {-14.7, -5.6, -2.5, 11.7, -7.9, -8.9, 12.6, 5.7, 1.5, -0.3, 1.2, 7.5});
        v.push_back(s);
    }
    {   // MY K20: no cylinders. The real engine makes the noise; this only adds what the driver switches on.
        Spec s; s.id = "k20"; s.fx = true; s.idle = 780; s.redline = 8000; s.limiter = 8220;
        s.midLen = 1.3; s.midD = 63; s.cross = 0.35; s.muff = 1.5; s.muffLen = 0.35; s.muffLoss = 0.05; s.valved = 0; s.tail = 0.9; s.reflect = 0.6;
        s.steep = 0.6; s.air = 7000; s.body = 0.02; s.breath = 0.9; s.wet = 0.45; s.ring = 60; s.turbo = 1; s.blower = 1; s.blowerOrder = 9.44; s.intake = 0; s.mech = 0;
        setEq(s, {-5.6, 0.6, 16.0, 12.4, 7.2, 2.8, 2.0, 0.9, -3.4, -6.2, -13.7, -15.3}, {-5.6, 0.6, 16.0, 12.4, 7.2, 2.8, 2.0, 0.9, -3.4, -6.2, -13.7, -15.3});
        v.push_back(s);
    }
    return v;
}
}  // namespace

const std::vector<Spec>& specs() { static const std::vector<Spec> v = make(); return v; }
}  // namespace fa5
