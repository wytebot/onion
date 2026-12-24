// Host test: every control the FX page sends must do something, and no two may sound alike.
// g++ -O2 -std=c++17 -I.. fx_config_unique_test.cpp ../fx.cpp -o fx_config_unique && ./fx_config_unique
//
// fx_unique_test.cpp checks the effect presets at their starting amounts. This one checks what the user actually taps:
// every FX chip and Pro card, with the effect levels and mixes the app sends (see FxCatalog.kt and PHONE_PRO_CARDS),
// and each level is mapped to the native amount the way OboeAudioEngine.fxArgs does it.
//   FAIL  DEAD      a configuration leaves the signal unchanged (residual below -45 dB on either test signal)
//   FAIL  ALIKE     two configurations closer than 2.0 on the same perceptual features as fx_unique_test
//   FAIL  DEAD TOP  a configuration sounds the same at slider 80 and 100 (the top of the slider must still do something)
// Pitch shifts and pitch correction are baked offline (vocal.cpp), not in FxChain, so they are not covered here.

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
  {"Telephone", 75},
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
 {"echo",{"Right to left","8th note bounce","Resonant buzz","Slinky","Coin drop","Slapback","Dotted quarter","Ping-pong","Triplet bounce"}},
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

struct Eff{ std::string key, preset; int raw; int mix; };
struct Cfg{ std::string label; std::vector<Eff> effs; };
static const std::vector<Cfg> kCfg = {
  {"Bass & Punch card",{{"bass","Warmth",50,-1},{"transient","Punchy attack",40,-1}}},
  {"Bass card",{{"bass","Warmth",40,-1}}},
  {"Make Vocals Full",{{"bass","Chest body",30,-1},{"saturation","Tube colour",24,30},{"compressor","Vocal",45,-1}}},
  {"Punch card",{{"transient","Punchy attack",55,-1}}},
  {"Warm Bass",{{"bass","Warmth",90,-1}}},
  {"Sub Bass",{{"bass","Deep bass",80,-1}}},
  {"Deep Thump",{{"bass","Deep bass",80,-1},{"transient","Punchy attack",50,-1}}},
  {"Warm Punch",{{"bass","Warmth",55,-1},{"transient","Soft attack",40,-1}}},
  {"Club Slam",{{"bass","Massive deep",90,-1},{"transient","Tight decay",70,-1}}},
  {"Tight Low End",{{"bass","Bass lift",60,-1},{"transient","Tight decay",55,-1}}},
  {"Tight Punch",{{"transient","Tight decay",82,-1},{"bass","Warmth",72,-1},{"saturation","Warm tape",48,-1}}},
  {"Soft Punch",{{"transient","Soft attack",68,-1},{"bass","Warmth",78,-1},{"saturation","Warm tape",52,-1}}},
  {"Baby Voice",{{"voiceBaby","Baby voice",75,-1}}},
  {"Super High",{{"voiceHigh","Super high",60,-1}}},
  {"Small club",{{"reverb","Small club",30,-1}}},
  {"Medium room",{{"reverb","Medium room",42,-1}}},
  {"Long and narrow",{{"reverb","Long and narrow",55,-1}}},
  {"Large hall",{{"reverb","Large hall",72,-1}}},
  {"Cathedral",{{"reverb","Cathedral",90,-1}}},
  {"Spring Reverb",{{"spring","Short spring",30,-1}}},
  {"Subtle Air",{{"reverb","Stereo width",20,12}}},
  {"Stereo Width",{{"reverb","Stereo width",55,28}}},
  {"Big Stage",{{"reverb","Large hall",55,24}}},
  {"Dreamy Wash",{{"reverb","Cathedral",80,40}}},
  {"Beat Sync 1/4",{{"echo","Quarter note",55,-1}}},
  {"Beat Sync 1/8",{{"echo","8th note bounce",55,-1}}},
  {"Beat Sync Dotted 1/8",{{"echo","Right to left",60,-1}}},
  {"Beat Sync 1/16",{{"echo","Sixteenth note",50,-1}}},
  {"Beat Sync Triplet",{{"echo","Triplet bounce",74,-1}}},
  {"Beat Sync Ping-Pong",{{"echo","Ping-pong",68,-1}}},
  {"Slapback",{{"echo","Slapback",30,-1}}},
  {"Dotted Quarter",{{"echo","Dotted quarter",58,-1}}},
  {"Triplet Bounce",{{"echo","Triplet bounce",90,55}}},
  {"Right to Left",{{"echo","Right to left",90,55}}},
  {"Slinky",{{"echo","Slinky",45,40}}},
  {"Coin Drop",{{"echo","Coin drop",45,38}}},
  {"Long Tail",{{"echo","Dotted quarter",90,55}}},
  {"Panning (Rate 5)",{{"autopan","Rate 5",50,-1}}},
  {"Slow Sweep",{{"autopan","Smooth sweep",100,-1}}},
  {"Fast Flutter",{{"autopan","Fast flutter",100,-1}}},
  {"Telephone",{{"eq","Telephone",60,-1}}},
  {"Light Phone",{{"eq","Telephone",10,-1}}},
  {"Old Phone",{{"eq","Telephone",30,-1}}},
  {"Tiny Handset",{{"eq","Telephone",100,-1}}},
  {"Moderate Compression",{{"compressor","Vocal",45,-1}}},
  {"Gentle Compression",{{"compressor","Gentle",30,-1}}},
  {"Rap Punch Compression",{{"compressor","Rap punch",65,-1}}},
  {"Clarity EQ",{{"eq","Vocal clarity",58,-1}}},
  {"Bright EQ",{{"eq","Brightness",50,-1}}},
  {"Deep & Clear EQ",{{"eq","Deep & clear",50,-1}}}
};
// Same conversion as OboeAudioEngine.fxArgs: what the controls say is what the DSP gets.
static float nativeAmt(const std::string&,int raw){ return (float)raw; }
static float nativeMix(const std::string& k,int m){
  if(m>=0) return (float)m;   // unset: the value the FX page shows (SHOWN_MIX)
  if(k=="bass") return 75; if(k=="saturation") return 22; if(k=="chorus") return 28; if(k=="echo") return 35; if(k=="reverb") return 14; if(k=="stereo") return 45; if(k=="spring") return 25;
  return -1; }
static std::vector<float> renderCfg(const Cfg& c,const std::vector<float>& in){
  FxChain ch(R); for(auto&e:c.effs) ch.set(e.key,true,nativeAmt(e.key,e.raw),nativeMix(e.key,e.mix),e.preset);
  auto o=in; for(int pos=0;pos<N;pos+=480) ch.process(o.data()+2*pos,std::min(480,N-pos)); return o; }
static double resDb(const std::vector<float>& y,const std::vector<float>& x){
  double ex=0,er=0; for(size_t i=0;i<x.size();i++){ ex+=(double)x[i]*x[i]; double r=y[i]-x[i]; er+=r*r; }
  return 10*std::log10((er+1e-20)/(ex+1e-20)); }
int main(){
  const auto in=sig(), in2=sig2();
  const double kDead=-45.0, kMinStart=2.0;
  int dead=0, weak=0, close=0;
  std::vector<std::vector<double>> F; std::vector<std::string> names;
  for(auto& c:kCfg){
    auto y=renderCfg(c,in), y2=renderCfg(c,in2);
    double r1=resDb(y,in), r2=resDb(y2,in2);
    names.push_back(c.label);
    if(std::max(r1,r2)<kDead){ std::printf("DEAD  %-24s residual %.1f / %.1f dB vs dry\n",c.label.c_str(),r1,r2); dead++; }
    else if(std::max(r1,r2)<-30){ std::printf("WEAK  %-24s residual %.1f / %.1f dB vs dry\n",c.label.c_str(),r1,r2); weak++; }
    auto f=feat2(y,in); auto g=feat2(y2,in2); f.insert(f.end(),g.begin(),g.end()); F.push_back(f);
  }
  // C. the top of the slider must still change the sound: each config at 80 vs 100 (same preset, every effect)
  int deadTop=0;
  for(auto& c:kCfg){ Cfg lo=c, hi=c; for(auto&e:lo.effs) e.raw=80; for(auto&e:hi.effs) e.raw=100;
    auto a=renderCfg(lo,in), b=renderCfg(hi,in); double d=0; for(size_t i=0;i<a.size();i++){ double q=a[i]-b[i]; d+=q*q; }
    double rel=10*std::log10((d+1e-20)/(1e-20+[&]{double e=0; for(float v:a) e+=(double)v*v; return e;}()));
    if(rel<-40){ std::printf("DEAD TOP  %-24s no change between slider 80 and 100 (%.1f dB)\n",c.label.c_str(),rel); deadTop++; } }
  std::printf("\nPairs closer than %.1f:\n",kMinStart);
  double worst=1e9; std::string wa,wb;
  for(size_t a=0;a<F.size();a++) for(size_t b=a+1;b<F.size();b++){
    double d=0; for(size_t i=0;i<F[a].size();i++){ double q=F[a][i]-F[b][i]; d+=q*q; } d=std::sqrt(d/F[a].size());
    if(d<worst){worst=d; wa=names[a]; wb=names[b];}
    if(d<kMinStart){ std::printf("  %5.2f  %s  ~  %s\n",d,names[a].c_str(),names[b].c_str()); close++; }
  }
  std::printf("\n%zu configs: %d dead, %d weak, %d close pairs, closest %.2f (%s ~ %s)\n",kCfg.size(),dead,weak,close,worst,wa.c_str(),wb.c_str());
  std::printf("%d configs with a dead slider top\n",deadTop);
  return (dead||close||deadTop)?1:0;
}
