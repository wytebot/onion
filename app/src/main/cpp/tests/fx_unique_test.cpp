// Host test: no two effects or presets may sound alike.
// g++ -O2 -std=c++17 -I.. fx_unique_test.cpp ../fx.cpp -o fx_unique && ./fx_unique
//
// Every (effect, preset) is rendered at the amount the app starts it at (PRESET_AMOUNT in data/Effects.kt) through two stereo test
// signals (a vocal+drum bed, and a phrased vocal with gaps and a noise floor, which is what gates and noise beds need to show up).
// Each render is reduced to a feature vector (mid and side band energies, level envelope, level, and the same for the processed-minus-dry
// residual). Pairwise distance is the RMS difference of those features, in dB-like units.
//   FAIL  any two items, in the same effect or in different ones, closer than kMinStart
//   FAIL  two presets of one effect closer than kMinSweep at any of the sweep amounts (a preset must not collapse onto another when the slider moves)
// The old audit only compared renders sample by sample (1e-5), which a limiter that differed by 0.1 dB passed. This one is a perceptual proxy.
#include "fx.h"
#include <algorithm>
#include <cmath>
#include <complex>
#include <cstdio>
#include <map>
#include <string>
#include <vector>
using namespace onion;
static const std::map<std::string,int> kAmt = {
  {"New York punch", 55},
  {"Heavy parallel", 75},
  {"Smooth glue", 35},
  {"Surf twang", 50},
  {"Dub tank", 65},
  {"Short spring", 30},
  {"Classic wah", 55},
  {"Quack", 70},
  {"Gentle swell", 35},
  {"Punchy attack", 60},
  {"Tight decay", 45},
  {"Soft attack", 35},
  {"Air lift", 40},
  {"Presence boost", 55},
  {"Crisp edge", 70},
  {"Gentle", 25},
  {"Vocal", 45},
  {"Rap punch", 68},
  {"Vocal leveler", 72},
  {"Heavy", 82},
  {"Right to left", 60},
  {"8th note bounce", 55},
  {"Resonant buzz", 72},
  {"Slinky", 38},
  {"Coin drop", 48},
  {"Stereo width", 58},
  {"Large hall", 72},
  {"Small club", 30},
  {"Long and narrow", 55},
  {"Cathedral", 90},
  {"Medium room", 42},
  {"Warmth", 32},
  {"Deep bass", 78},
  {"Bass lift", 55},
  {"Subtle double", 25},
  {"Wide chorus", 72},
  {"Thick vocal", 55},
  {"Room noise", 45},
  {"Strong gate", 80},
  {"Down 5 semitones", 18},
  {"Down 1 octave", 0},
  {"Up 5 semitones", 82},
  {"Up 1 octave", 100},
  {"Mid-range scoop", 62},
  {"Brightness", 70},
  {"Low and high boost", 68},
  {"Vocal clarity", 58},
  {"Telephone", 60},
  {"Parametric", 50},
  {"Soft S control", 32},
  {"Strong S control", 72},
  {"Air control", 45},
  {"Warm tape", 28},
  {"Tube colour", 48},
  {"Vintage drive", 72},
  {"Transparent peak", 35},
  {"Loudness catch", 65},
  {"Firm ceiling", 85},
  {"Natural width", 35},
  {"Wide vocal", 72},
  {"Narrow centre", 12},
  {"Vocal rumble cut", 28},
  {"Plosive cleanup", 80},
  {"Thin radio", 100},
  {"Natural", 50},
  {"Classic sweep", 42},
  {"Jet plane", 78},
  {"Subtle width", 25},
  {"Warm phase", 35},
  {"Deep sweep", 80},
  {"Vintage swirl", 58},
  {"Soft pulse", 28},
  {"Vintage tremolo", 52},
  {"Hard chop", 88},
  {"Slapback", 30},
  {"Quarter note", 55},
  {"Sixteenth note", 50},
  {"Dotted quarter", 58},
  {"Ping-pong", 68},
  {"Triplet bounce", 74},
  {"Lo-fi grit", 35},
  {"Arcade 8-bit", 60},
  {"Crunch", 80},
  {"Smooth sweep", 40},
  {"Fast flutter", 55},
  {"Hard ping", 70},
  {"Robot voice", 55},
  {"Metallic bell", 45},
  {"Slow tremor", 35},
  {"Warm cassette", 30},
  {"Worn VHS", 55},
  {"Warped cassette", 75},
  {"Dusty record", 30},
  {"Heavy crackle", 70},
  {"Old 78", 55},
  {"Low-pass sweep", 50},
  {"Band-pass sweep", 55},
  {"Slow tide", 40},
  {"Super high", 60},
  {"Baby voice", 75},
  {"Behind you", 75},
  {"Distant voice", 75}
};
struct E { std::string key; std::vector<std::string> presets; };
const std::vector<E> kE = {
 {"compressor",{"Vocal leveler","Gentle","Vocal","Rap punch","Heavy","Massive"}},
 {"eq",{"Vocal clarity","Brightness","Mid-range scoop","Low and high boost","Deep & clear","Telephone","Behind you"}},
 {"echo",{"Right to left","8th note bounce","Resonant buzz","Slinky","Coin drop","Slapback","Dotted quarter","Ping-pong","Triplet bounce","Quarter note","Sixteenth note"}},
 {"reverb",{"Stereo width","Large hall","Small club","Long and narrow","Cathedral","Medium room"}},
 {"bass",{"Warmth","Deep bass","Bass lift","Massive deep"}},
 {"chorus",{"Subtle double","Wide chorus","Thick vocal"}},
 {"gate",{"Gentle","Room noise","Strong gate"}},
 {"deesser",{"Soft S control","Strong S control","Air control"}},
 {"saturation",{"Warm tape","Tube colour","Vintage drive"}},
 {"limiter",{"Transparent peak","Loudness catch","Firm ceiling"}},
 {"stereo",{"Natural width","Wide vocal","Narrow centre"}},
 {"highpass",{"Vocal rumble cut","Plosive cleanup","Thin radio"}},
 {"flanger",{"Classic sweep","Jet plane","Subtle width"}},
 {"phaser",{"Warm phase","Deep sweep","Vintage swirl"}},
 {"tremolo",{"Soft pulse","Vintage tremolo","Hard chop"}},
 {"bitcrusher",{"Lo-fi grit","Arcade 8-bit","Crunch"}},
 {"autopan",{"Smooth sweep","Fast flutter","Hard ping"}},
 {"ringRobot",{"Robot voice"}},{"ringBell",{"Metallic bell"}},{"ringTremor",{"Slow tremor"}},
 {"lofitape",{"Warm cassette","Worn VHS","Warped cassette"}},
 {"vinyl",{"Dusty record","Heavy crackle","Old 78"}},
 {"sweepLow",{"Low-pass sweep"}},{"sweepBand",{"Band-pass sweep"}},{"sweepTide",{"Slow tide"}},
 {"voiceHigh",{"Super high"}},{"voiceBaby",{"Baby voice"}},{"voiceBehind",{"Distant voice"}},
 {"exciter",{"Air lift","Presence boost","Crisp edge"}},
 {"transient",{"Punchy attack","Tight decay","Soft attack"}},
 {"autowah",{"Classic wah","Quack","Gentle swell"}},
 {"spring",{"Surf twang","Dub tank","Short spring"}},
 {"parallel",{"New York punch","Heavy parallel","Smooth glue"}},
 {"vocalDepth",{"Vocal depth","Smooth lead","Forward and warm"}},
};
const int R=48000, N=R*4;
std::vector<float> sig(){ // vocal-ish harmonic + drum-ish bursts + noise, stereo
  std::vector<float> x(2*N); unsigned s=1;
  for(int i=0;i<N;i++){ double t=(double)i/R; double env=0.5+0.5*std::sin(2*M_PI*2.5*t);
    double f=180+40*std::sin(2*M_PI*0.7*t), v=0; for(int h=1;h<=14;h++) v+=std::sin(2*M_PI*f*h*t)/std::pow(h,0.8);
    s=s*1664525u+1013904223u; double n=((s>>8)/16777216.0-0.5);
    double kick = std::fmod(t,0.5)<0.12 ? std::sin(2*M_PI*(55+120*std::exp(-30*std::fmod(t,0.5)))*std::fmod(t,0.5))*std::exp(-14*std::fmod(t,0.5)) : 0;
    double hat = std::fmod(t+0.25,0.5)<0.03 ? n*0.5 : 0;
    float l=(float)(0.25*env*v+0.6*kick+hat+0.01*n), r=(float)(0.22*env*v+0.6*kick+0.8*hat+0.01*n);
    x[2*i]=l; x[2*i+1]=r; }
  return x; }
std::vector<float> sig2(){ // phrased vocal with hiss floor and real gaps
  std::vector<float> x(2*N); unsigned s=7;
  for(int i=0;i<N;i++){ double t=(double)i/R; double ph=std::fmod(t,1.0); double env= ph<0.55 ? std::sin(M_PI*ph/0.55) : 0;
    double v=0; for(int h=1;h<=12;h++) v+=std::sin(2*M_PI*(220+30*std::sin(2*M_PI*5*t))*h*t)/h;
    s=s*1664525u+1013904223u; double n=((s>>8)/16777216.0-0.5)*0.02;
    double sib = (ph>0.5&&ph<0.6)? n*8:0;
    x[2*i]=(float)(0.4*env*v+n+sib); x[2*i+1]=(float)(0.36*env*v+n*0.9+sib*0.8);} return x; }
std::vector<float> render(const std::string&k,const std::string&p,float amt,const std::vector<float>&in){
  FxChain c(R); c.set(k,true,amt,-1,p); auto o=in; for(int pos=0;pos<N;pos+=480) c.process(o.data()+2*pos,std::min(480,N-pos)); return o; }
// features: 24 log band energies (mid), 24 (side), envelope in 40 slices (normalised), plus level
std::vector<double> featOne(const std::vector<float>&y){
  const int F=2048; std::vector<double> bands(24,0), sbands(24,0); int frames=0;
  std::vector<double> env(40,0);
  for(int i=0;i<N;i++){ double m=0.5*(y[2*i]+y[2*i+1]); env[std::min(39,i*40/N)]+=m*m; }
  for(int st=R; st+F<N; st+=F*4){ frames++;
    for(int b=0;b<24;b++){ double f0=60*std::pow(2.0,b*0.27), w=2*M_PI*f0/R; std::complex<double> a=0,c=0;
      for(int n=0;n<F;n++){ double win=0.5-0.5*std::cos(2*M_PI*n/F); double m=0.5*(y[2*(st+n)]+y[2*(st+n)+1]), sd=0.5*(y[2*(st+n)]-y[2*(st+n)+1]);
        std::complex<double> ph=std::polar(1.0,-w*n); a+=win*m*ph; c+=win*sd*ph; }
      bands[b]+=std::norm(a); sbands[b]+=std::norm(c); } }
  std::vector<double> v; double tot=0; for(int b=0;b<24;b++) tot+=bands[b]+sbands[b]; tot+=1e-20;
  for(int b=0;b<24;b++) v.push_back(10*std::log10(bands[b]/tot+1e-9));
  for(int b=0;b<24;b++) v.push_back(10*std::log10(sbands[b]/tot+1e-9));
  double et=0; for(double e:env) et+=e; et+=1e-20; for(double e:env) v.push_back(10*std::log10(e/et*40+1e-6)*2);
  double rms=0; for(float s:y) rms+=(double)s*s; rms=10*std::log10(rms/y.size()+1e-12); v.push_back(rms*2);
  return v; }
std::vector<double> feat2(const std::vector<float>&y,const std::vector<float>&in){
  auto a=featOne(y); std::vector<float> r(y.size()); double ei=0,er=0; for(size_t i=0;i<y.size();i++){ r[i]=y[i]-in[i]; ei+=(double)in[i]*in[i]; er+=(double)r[i]*r[i]; }
  auto b=featOne(r); a.insert(a.end(),b.begin(),b.end()); a.push_back(10*std::log10((er+1e-12)/(ei+1e-12))*2); return a; }

int main() {
    const double kMinStart = 2.0, kMinSweep = 1.0;
    const auto in = sig(), in2 = sig2();
    int fails = 0;
    auto feats = [&](const std::string& k, const std::string& p, float a) {
        auto f = feat2(render(k, p, a, in), in); auto g = feat2(render(k, p, a, in2), in2); f.insert(f.end(), g.begin(), g.end()); return f; };
    auto dist = [](const std::vector<double>& x, const std::vector<double>& y) { double d = 0; for (size_t i = 0; i < x.size(); i++) { const double q = x[i] - y[i]; d += q * q; } return std::sqrt(d / x.size()); };

    // A. every item at its starting amount, against every other item
    struct Item { std::string name; std::vector<double> f; }; std::vector<Item> items;
    for (auto& e : kE) for (auto& p : e.presets) { if (!fxSupported(e.key)) continue; items.push_back({e.key + "/" + p, feats(e.key, p, kAmt.count(p) ? (float)kAmt.at(p) : 50.f)}); }
    double worst = 1e9; std::string wa, wb;
    for (size_t a = 0; a < items.size(); a++) for (size_t b = a + 1; b < items.size(); b++) {
        const double d = dist(items[a].f, items[b].f);
        if (d < worst) { worst = d; wa = items[a].name; wb = items[b].name; }
        if (d < kMinStart) { std::printf("FAIL  too alike (%.2f < %.1f): %s  ~  %s\n", d, kMinStart, items[a].name.c_str(), items[b].name.c_str()); fails++; }
    }
    std::printf("A. %zu effect/preset items compared pairwise at their starting amounts: closest pair %.2f (%s ~ %s), limit %.1f\n", items.size(), worst, wa.c_str(), wb.c_str(), kMinStart);

    // B. presets of one effect stay apart across the slider
    double worstB = 1e9; std::string wn;
    for (float a : {25.f, 60.f, 95.f}) for (auto& e : kE) {
        if (e.presets.size() < 2 || !fxSupported(e.key)) continue;
        std::vector<std::vector<double>> f; for (auto& p : e.presets) f.push_back(feats(e.key, p, a));
        for (size_t i = 0; i < f.size(); i++) for (size_t j = i + 1; j < f.size(); j++) {
            const double d = dist(f[i], f[j]);
            if (d < worstB) { worstB = d; wn = e.key + ": " + e.presets[i] + " ~ " + e.presets[j] + " @" + std::to_string((int)a); }
            if (d < kMinSweep) { std::printf("FAIL  presets collapse at amount %d (%.2f < %.1f): %s: %s ~ %s\n", (int)a, d, kMinSweep, e.key.c_str(), e.presets[i].c_str(), e.presets[j].c_str()); fails++; }
        }
    }
    std::printf("B. same-effect presets at amounts 25/60/95: closest pair %.2f (%s), limit %.1f\n", worstB, wn.c_str(), kMinSweep);
    if (fails) { std::printf("%d FAIL\n", fails); return 1; }
    std::printf("PASS fx unique: no two effects or presets sound alike\n");
    return 0;
}
