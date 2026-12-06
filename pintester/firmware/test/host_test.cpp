// Runs the firmware's command handling on a normal computer against fake pins (see run.sh).
#include "Arduino.h"
#include <cstdio>
#include <cassert>
int simMode[30]; int simOut[30]; int simExt[30]; unsigned long simMillis=0; bool simBoot=false;
SimSerial Serial; SimRp rp2040;
void setup(); void loop();
static int fails=0;
std::string cmd(const char* c){ Serial.out.clear(); for(const char*p=c;*p;p++) Serial.in.push_back(*p); Serial.in.push_back('\n'); loop(); std::string r=Serial.out; if(!r.empty()&&r.back()=='\n') r.pop_back(); return r; }
void expect(const char* c, const std::string& want){ std::string got=cmd(c); bool ok = want.back()=='*' ? got.rfind(want.substr(0,want.size()-1),0)==0 : got==want; printf("%s %-16s -> %s\n", ok?"PASS":"FAIL", c, got.c_str()); if(!ok){fails++; printf("     wanted %s\n", want.c_str());} }
int main(){
  for(int i=0;i<30;i++) simExt[i]=-1;
  setup();
  expect("INFO","OK PINTEST fw=dev chip=RP2040 pins=0-22,25-29");
  expect("STATE","OK STATE 00000000000000000000000--00000");
  expect("low GP19","OK GP19 LOW"); assert(simMode[19]==OUTPUT && simOut[19]==0);
  expect("HIGH 19","OK GP19 HIGH"); assert(simOut[19]==1);
  expect("TOGGLE gp19","OK GP19 LOW"); assert(simOut[19]==0);
  expect("TOGGLE GP2","OK GP2 HIGH");
  expect("STATE","OK STATE 00H0000000000000000L000--00000");
  expect("IN GP19","OK GP19 IN"); assert(simMode[19]==INPUT);
  expect("UP GP5","OK GP5 UP"); expect("READ GP5","OK GP5 1");
  simExt[5]=0; expect("READ GP5","OK GP5 0"); simExt[5]=-1;
  expect("DOWN GP6","OK GP6 DOWN"); expect("READ 6","OK GP6 0");
  // pulse from input: goes high, back low after time
  simMillis=1000; expect("PULSE GP7 500","OK GP7 PULSE 500"); assert(simOut[7]==1);
  simMillis=1499; loop(); assert(simOut[7]==1);
  simMillis=1500; loop(); assert(simOut[7]==0); printf("PASS pulse GP7 restored LOW after 500 ms\n");
  // pulse from LOW output (common-anode segment ON = LOW): pulse goes HIGH then back LOW
  expect("LOW GP8","OK GP8 LOW"); expect("PULSE GP8 100","OK GP8 PULSE 100"); assert(simOut[8]==1); simMillis+=100; loop(); assert(simOut[8]==0);
  printf("PASS pulse from LOW returns to LOW\n");
  // Millis wrap-around
  simMillis=(unsigned long)-256; expect("PULSE GP9 1000","OK GP9 PULSE 1000"); simMillis=0x100; loop(); assert(simOut[9]==1); simMillis=0x2E8; // wraps (long is 32-bit on the Pico, 64 here; same arithmetic) loop(); assert(simOut[9]==0); printf("PASS pulse across millis wrap\n");
  expect("HIGH GP23","ERR GP23 can't be used");
  expect("HIGH GP24","ERR GP24 can't be used");
  expect("HIGH GP30","ERR GP30 can't be used");
  expect("HIGH","ERR HIGH needs a pin, like HIGH GP19");
  expect("HIGH GPx","ERR HIGH needs a pin, like HIGH GP19");
  expect("PULSE GP7","ERR PULSE needs a time from 1 to 10000 ms");
  expect("PULSE GP7 20000","ERR PULSE needs a time from 1 to 10000 ms");
  expect("FOO","ERR unknown command FOO");
  expect("HIGH GP25","OK GP25 HIGH");
  expect("OFF","OK OFF"); for(int i=0;i<30;i++) if(i!=23&&i!=24) assert(simMode[i]==INPUT);
  expect("STATE","OK STATE 00000000000000000000000--00000");
  // CRLF and an overlong line
  Serial.out.clear(); for(char c: std::string("INFO\r\n")) Serial.in.push_back(c); loop(); printf("%s CRLF -> %s", Serial.out.rfind("OK PINTEST",0)==0?"PASS":"FAIL", Serial.out.c_str());
  expect("BOOTSEL","OK BOOTSEL"); assert(simBoot);
  printf(fails? "%d FAILED\n":"ALL PASSED\n", fails); return fails;
}
