// FA5 Home engine sound simulator.
//
// Every cylinder is simulated: piston position, valve lift, charge, flame front and blowdown. Each one
// fires a pressure wave into its own header tube; the waves travel, collide at the collector, bounce
// through the muffler and leave the tailpipe. That radiated wave, coloured by the recorded response of a
// real exhaust, is what you hear.
//
// The gas-flow and combustion equations and the exhaust recordings come from Ange Yaghi's engine-sim
// (MIT licence, see assets/engine_sound/LICENSE-engine-sim.txt). The pipe model is new, crank speed is
// imposed by the car, and induction, turbo, supercharger, overrun and limiter sounds are added.
#pragma once
#include <array>
#include <atomic>
#include <cstdint>
#include <string>
#include <vector>

namespace fa5 {

constexpr int kRate = 48000;
constexpr int kBlock = 256;

struct Cyl { double fire; int exh; double extra; double att; };   // firing angle (deg), exhaust side, extra tube (m), loudness

struct Cam { double inDur, exDur, lift, gamma, inCenter, exCenter; };   // deg @ 50 thou, thou

struct Spec {
    const char* id = "";
    std::vector<Cyl> cyl;
    double bore = 86, stroke = 86, rod = 140, cr = 10;   // mm, compression ratio
    double idle = 800, redline = 7000, limiter = 7300;   // rpm of the real engine
    Cam cam{}; bool vtec = false; double vtecRpm = 0; Cam cam2{};
    double headFlow = 1;                                  // port flow multiplier
    double inRunLen = 0.30, inRunD = 46;                  // intake runner, m / mm
    // exhaust, as pipes: port -> primary -> collector -> (crossover) -> muffler -> tail
    double primLen = 0.6, primD = 42;                     // m / mm
    double midLen = 1.4, midD = 63;
    double cross = 0;                                     // how much the two banks mix, 0..1
    double muff = 3, muffLen = 0.45, muffLoss = 0.35;     // chamber area ratio, length, packing absorption
    double reflect = 0.72;                                // how hard the open end bounces
    double tail = 0.6;                                    // m
    double steep = 0.35;                                  // how far loud pulses sharpen into shock fronts (rasp)
    double pulseLp = 9000;                                // turbines and cats round the pulses off, Hz
    double softLp = 1100, valved = 1;                     // the same at idle, and how much the exhaust closes up
    double turb = 1.25, advLow = 14, advHigh = 32;        // flame speed, ignition advance
    double vary = 0.12;                                   // cycle-to-cycle variation
    int ir = 1; double wet = 0.5;                         // exhaust response, amount
    double body = 0.045;                                  // near-field low end
    double jitter = 1.8;                                  // turbulence in the pulse timing, samples
    double breath = 0.42;                                 // turbulent flow noise riding on each pulse
    double bright = 0;                                    // dB above 2.5 kHz
    double air = 4200;                                    // top end lost between tailpipe and ear, Hz
    double boost = 0; int turbo = 0;                      // bar; 0 none, 1 vented, 2 twin with flutter, 3 recirculating
    double blower = 0, blowerOrder = 0;                   // supercharger whine
    double whine = 0, whineOrder = 0;                     // gear whine
    double intake = 0.7, airbox = 180, airboxQ = 1.4;     // induction level and resonance
    double mech = 0.7, pops = 0.7, lope = 0.05, brap = 0;
};

const std::vector<Spec>& specs();

class Synth {
public:
    Synth();
    ~Synth();
    void loadIr(int id, const int16_t* pcm, int n);   // 48 kHz mono
    void setEngine(int index);

    // live inputs, safe to call from any thread
    std::atomic<float> rpm{0};        // rpm of the simulated engine
    std::atomic<float> throttle{0};   // 0..1
    std::atomic<float> load{0};       // 0..1 manifold filling
    std::atomic<float> temp{1};       // 0 cold .. 1 warm
    std::atomic<float> volume{0.8f};
    std::atomic<float> popLevel{0.6f};
    std::atomic<float> mix{0.7f};     // 0 cabin .. 1 tailpipe
    std::atomic<float> induction{0.6f};
    std::atomic<int> ignition{1};     // 0 = key off / cranking without spark

    void render(float* stereo, int frames);

    // readouts for the screen and the tests
    std::atomic<float> outLevel{0};
    std::atomic<float> shownRpm{0};
    std::atomic<float> turboSpin{0};
    std::atomic<int> fired{0};        // bit per cylinder, set when it fires
    std::atomic<float> calPulse{0}, calInd{0};   // raw sizes, used only to calibrate

    int fluidSteps = 1;
private:
    struct Impl;
    Impl* d;
};

}  // namespace fa5
