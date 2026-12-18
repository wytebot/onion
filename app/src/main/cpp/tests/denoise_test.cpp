// Host-side check (not part of the Android build): g++ -O2 -std=c++17 -I.. denoise_test.cpp ../denoise.cpp -o t && ./t
// Synthetic voice + white noise: expect ~20 dB gap reduction, speech level within ~1 dB, no non-finite samples.
#include "vocal.h"
#include <cmath>
#include <cstdio>
#include <random>
using namespace onion;
static double rmsRange(const std::vector<float>& x, size_t a, size_t b){double e=0;for(size_t i=a;i<b;i++)e+=x[i]*x[i];return std::sqrt(e/(b-a));}
int main(){
  const int sr=48000; const size_t n=sr*6; std::mt19937 g(1); std::normal_distribution<float> nd(0,1);
  std::vector<float> clean(n,0.f), x(n);
  for(size_t i=0;i<n;i++){ double t=(double)i/sr; double seg=fmod(t,2.0); double env= (seg>0.5&&seg<1.6)? 0.5*(1-cos(2*M_PI*(seg-0.5)/1.1)) : 0; double f0=180+20*sin(2*M_PI*3*t); double s=0; for(int h=1;h<=12;h++) s+=sin(2*M_PI*f0*h*t)/h; clean[i]=(float)(0.25*env*s);} 
  for(size_t i=0;i<n;i++) x[i]=clean[i]+0.02f*nd(g);
  Chan in={x};
  auto out=spectralDenoise(in,sr,0.7f)[0];
  double nIn=rmsRange(x,sr*0,sr*0.4), nOut=rmsRange(out,sr*0,sr*0.4);
  double sIn=rmsRange(x,sr*1.0,sr*1.4), sOut=rmsRange(out,sr*1.0,sr*1.4);
  printf("gap rms in %.5f out %.5f reduction %.1f dB\n",nIn,nOut,20*log10(nIn/nOut));
  printf("speech rms in %.4f out %.4f change %.2f dB\n",sIn,sOut,20*log10(sOut/sIn));
  double err=0,ref=0; for(size_t i=sr;i<sr*1.4;i++){double d=out[i]-clean[i];err+=d*d;ref+=clean[i]*clean[i];} printf("speech SNR vs clean: %.1f dB (noisy input %.1f dB)\n",10*log10(ref/err),[&]{double e2=0;for(size_t i=sr;i<sr*1.4;i++){double d=x[i]-clean[i];e2+=d*d;}return 10*log10(ref/e2);}());
  auto ch=autoCleanChain(in,sr,0.7f,0.6f,0.5f)[0]; double pk=0; bool bad=false; for(float v:ch){if(!std::isfinite(v))bad=true;pk=std::max(pk,(double)std::fabs(v));}
  printf("chain peak %.3f nonfinite %d speech rms %.4f gap rms %.5f\n",pk,bad,rmsRange(ch,sr*1.0,sr*1.4),rmsRange(ch,0,sr*0.4));
  float cpk=0; for(float v:clean) cpk=std::max(cpk,std::fabs(v)); float lim=cpk*0.7f; std::vector<float> c2(clean); for(auto&v:c2) v=std::max(-lim,std::min(lim,v)); printf("clean peak %.3f clipped at %.3f\n",cpk,lim); Chan cc={c2}; auto dc=declipVocal(cc,sr)[0]; double p2=0; for(float v:dc)p2=std::max(p2,(double)std::fabs(v)); double eB=0,eA=0; for(size_t i=0;i<n;i++){double a=c2[i]-clean[i],b=dc[i]-clean[i];eB+=a*a;eA+=b*b;} printf("declip peak after %.3f, error vs clean before %.5f after %.5f\n",p2,sqrt(eB/n),sqrt(eA/n));
  Chan tiny={std::vector<float>(100,0.1f)}; auto t=spectralDenoise(tiny,sr,.5f); printf("tiny ok %zu\n",t[0].size());
  Chan silent={std::vector<float>(sr*2,0.f)}; auto s2=autoCleanChain(silent,sr,.5f,.5f,.5f)[0]; bool nf=false; for(float v:s2) if(!std::isfinite(v)) nf=true; printf("silence nonfinite %d\n",nf);
}
