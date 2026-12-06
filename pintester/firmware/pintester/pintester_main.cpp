// Pico Pin Tester firmware. The command list is in pintester.ino.
#include <Arduino.h>

#if __has_include("version.h")
#include "version.h"  // written by the GitHub build: #define FW_VERSION "1.0.N"
#endif
#ifndef FW_VERSION
#define FW_VERSION "dev"
#endif

static const int NPINS = 30;
static bool isOut[NPINS];
static bool level[NPINS];
static unsigned long pulseEnd[NPINS];
static bool pulsing[NPINS];
static char line[64];
static int len = 0;

static bool usable(int p) { return p >= 0 && p < NPINS && p != 23 && p != 24; }

static void reply(const String &s) { Serial.print(s); Serial.print("\n"); }
static String gp(int p) { return String("GP") + p; }

static void setInput(int p, int mode) {
  pulsing[p] = false;
  pinMode(p, mode);
  isOut[p] = false;
}

static void drive(int p, bool v) {
  // Set the level before switching to output so the pin never glitches to the other level.
  digitalWrite(p, v ? HIGH : LOW);
  if (!isOut[p]) pinMode(p, OUTPUT);
  digitalWrite(p, v ? HIGH : LOW);
  isOut[p] = true;
  level[p] = v;
}

static void allOff() {
  for (int p = 0; p < NPINS; p++)
    if (usable(p)) setInput(p, INPUT);
}

// Reads a pin number from "19" or "GP19". Returns -1 if missing or not a number.
static int parsePin(char *tok) {
  if (!tok) return -1;
  if ((tok[0] == 'G' || tok[0] == 'g') && (tok[1] == 'P' || tok[1] == 'p')) tok += 2;
  if (!*tok) return -1;
  for (char *c = tok; *c; c++)
    if (*c < '0' || *c > '9') return -1;
  return atoi(tok);
}

static void handle(char *cmdline) {
  char *cmd = strtok(cmdline, " \t");
  if (!cmd) return;
  for (char *c = cmd; *c; c++) *c = toupper(*c);
  String c(cmd);

  if (c == "INFO") return reply("OK PINTEST fw=" FW_VERSION " chip=RP2040 pins=0-22,25-29");
  if (c == "OFF") { allOff(); return reply("OK OFF"); }
  if (c == "STATE") {
    String s = "OK STATE ";
    for (int p = 0; p < NPINS; p++) {
      if (!usable(p)) s += '-';
      else if (isOut[p]) s += level[p] ? 'H' : 'L';
      else s += digitalRead(p) ? '1' : '0';
    }
    return reply(s);
  }
  if (c == "BOOTSEL") {
    reply("OK BOOTSEL");
    Serial.flush();
    delay(200);
    rp2040.rebootToBootloader();
    return;
  }

  bool known = c == "HIGH" || c == "LOW" || c == "TOGGLE" || c == "PULSE" || c == "IN" || c == "UP" || c == "DOWN" || c == "READ";
  if (!known) return reply("ERR unknown command " + c);
  int p = parsePin(strtok(nullptr, " \t"));
  if (p < 0) return reply("ERR " + c + " needs a pin, like " + c + " GP19");
  if (!usable(p)) return reply("ERR " + gp(p) + " can't be used");

  if (c == "HIGH" || c == "LOW") {
    pulsing[p] = false;
    drive(p, c == "HIGH");
    return reply("OK " + gp(p) + " " + c);
  }
  if (c == "TOGGLE") {
    pulsing[p] = false;
    drive(p, isOut[p] ? !level[p] : true);
    return reply("OK " + gp(p) + (level[p] ? " HIGH" : " LOW"));
  }
  if (c == "PULSE") {
    char *t = strtok(nullptr, " \t");
    long ms = t ? atol(t) : 0;
    if (ms < 1 || ms > 10000) return reply("ERR PULSE needs a time from 1 to 10000 ms");
    if (pulsing[p]) drive(p, !level[p]);  // finish the pulse already running first
    drive(p, isOut[p] ? !level[p] : true);
    pulsing[p] = true;
    pulseEnd[p] = millis() + ms;
    return reply("OK " + gp(p) + " PULSE " + ms);
  }
  if (c == "IN") { setInput(p, INPUT); return reply("OK " + gp(p) + " IN"); }
  if (c == "UP") { setInput(p, INPUT_PULLUP); return reply("OK " + gp(p) + " UP"); }
  if (c == "DOWN") { setInput(p, INPUT_PULLDOWN); return reply("OK " + gp(p) + " DOWN"); }
  // READ
  return reply("OK " + gp(p) + " " + (digitalRead(p) ? "1" : "0"));
}

void setup() {
  Serial.begin(115200);
  allOff();
}

void loop() {
  unsigned long now = millis();
  for (int p = 0; p < NPINS; p++)
    if (pulsing[p] && (long)(now - pulseEnd[p]) >= 0) {
      pulsing[p] = false;
      drive(p, !level[p]);
    }

  while (Serial.available()) {
    int ch = Serial.read();
    if (ch == '\r' || ch == '\n') {
      line[len] = 0;
      if (len) handle(line);
      len = 0;
    } else if (len < (int)sizeof(line) - 1) {
      line[len++] = (char)ch;
    }
  }
}
