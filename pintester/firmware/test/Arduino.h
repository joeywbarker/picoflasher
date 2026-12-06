// Fake Arduino API for host_test.cpp: pins are plain arrays, Serial is a text buffer.
#pragma once
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <ctype.h>
#include <string>
#include <deque>
#include "api/String.h"
using arduino::String;
#define HIGH 1
#define LOW 0
enum { INPUT, OUTPUT, INPUT_PULLUP, INPUT_PULLDOWN };
extern int simMode[30]; extern int simOut[30]; extern int simExt[30]; // ext: -1 floating, 0/1 driven externally
extern unsigned long simMillis; extern bool simBoot;
inline void pinMode(int p, int m){ simMode[p]=m; }
inline void digitalWrite(int p, int v){ simOut[p]=v; }
inline int digitalRead(int p){ if(simMode[p]==OUTPUT) return simOut[p]; if(simExt[p]>=0) return simExt[p]; return simMode[p]==INPUT_PULLUP?1:0; }
inline unsigned long millis(){ return simMillis; }
inline void delay(unsigned long){}
struct SimSerial { std::deque<char> in; std::string out;
  void begin(long){} int available(){ return in.size(); } int read(){ char c=in.front(); in.pop_front(); return (unsigned char)c; }
  void print(const String&s){ out+=s.c_str(); } void print(const char*s){ out+=s; } void flush(){} };
extern SimSerial Serial;
struct SimRp { void rebootToBootloader(){ simBoot=true; } }; extern SimRp rp2040;
