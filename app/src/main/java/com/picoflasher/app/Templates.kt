package com.picoflasher.app

import android.content.Context

enum class CodeMode(val label: String, val ext: String) {
    ARDUINO("Arduino C++ · compile to UF2", "ino"),
    MICROPYTHON("MicroPython · send over USB", "py"),
}

/** A starting point for the editor. [code] is inline, or read from the app's assets at [asset]. */
data class Template(val name: String, val mode: CodeMode, val project: String, val code: String = "", val asset: String? = null) {
    fun load(context: Context): String =
        asset?.let { a -> context.assets.open(a).use { String(it.readBytes()) } } ?: code
}


object Templates {
    val all = listOf(
        Template("Blink", CodeMode.ARDUINO, "blink", """
// Blink the on-board LED.
void setup() {
  pinMode(LED_BUILTIN, OUTPUT);
}

void loop() {
  digitalWrite(LED_BUILTIN, HIGH);
  delay(250);
  digitalWrite(LED_BUILTIN, LOW);
  delay(250);
}
""".trimStart()),

        Template("LED strip light show", CodeMode.ARDUINO, "lightshow", """
// libraries: Adafruit NeoPixel
// WS2812 / NeoPixel strip light show. Wire the strip's DIN to DATA_PIN, 5V and GND.
#include <Adafruit_NeoPixel.h>

const int DATA_PIN = 2;
const int NUM_LEDS = 30;
Adafruit_NeoPixel strip(NUM_LEDS, DATA_PIN, NEO_GRB + NEO_KHZ800);

void rainbow(int rounds) {
  for (long hue = 0; hue < 65536L * rounds; hue += 512) {
    for (int i = 0; i < NUM_LEDS; i++) {
      strip.setPixelColor(i, strip.gamma32(strip.ColorHSV(hue + i * 65536L / NUM_LEDS)));
    }
    strip.show();
    delay(10);
  }
}

void chase(uint32_t color, int laps) {
  for (int lap = 0; lap < laps; lap++) {
    for (int i = 0; i < NUM_LEDS; i++) {
      strip.clear();
      for (int t = 0; t < 4; t++) strip.setPixelColor((i + NUM_LEDS - t) % NUM_LEDS, color);
      strip.show();
      delay(25);
    }
  }
}

void jackpot(int flashes) {
  for (int f = 0; f < flashes; f++) {
    strip.fill(strip.Color(255, 180, 0));
    strip.show();
    delay(120);
    strip.clear();
    strip.show();
    delay(120);
  }
}

void setup() {
  strip.begin();
  strip.setBrightness(80);
}

void loop() {
  rainbow(2);
  chase(strip.Color(255, 0, 60), 3);
  jackpot(6);
}
""".trimStart()),

        Template("Servo sweep", CodeMode.ARDUINO, "servo", """
// Hobby servo on SERVO_PIN (signal wire). Power the servo from 5V, not the 3.3V pin.
#include <Servo.h>

const int SERVO_PIN = 15;
Servo servo;

void setup() {
  servo.attach(SERVO_PIN, 500, 2500); // pulse range in microseconds
}

void loop() {
  for (int angle = 0; angle <= 180; angle += 2) {
    servo.write(angle);
    delay(15);
  }
  delay(400);
  for (int angle = 180; angle >= 0; angle -= 2) {
    servo.write(angle);
    delay(15);
  }
  delay(400);
}
""".trimStart()),

        Template("Blink", CodeMode.MICROPYTHON, "main", """
# Blink the on-board LED.
from machine import Pin
import time

try:
    led = Pin("LED", Pin.OUT)   # Pico, Pico W, Pico 2
except (TypeError, ValueError):
    led = Pin(25, Pin.OUT)      # change to your board's LED pin

while True:
    led.toggle()
    time.sleep(0.25)
""".trimStart()),

        Template("LED strip light show", CodeMode.MICROPYTHON, "main", """
# WS2812 / NeoPixel strip light show. Wire DIN to DATA_PIN, 5V and GND.
from machine import Pin
import neopixel, time

DATA_PIN = 2
NUM_LEDS = 30
np = neopixel.NeoPixel(Pin(DATA_PIN), NUM_LEDS)

def wheel(pos):
    pos %= 255
    if pos < 85:
        return (255 - pos * 3, pos * 3, 0)
    if pos < 170:
        pos -= 85
        return (0, 255 - pos * 3, pos * 3)
    pos -= 170
    return (pos * 3, 0, 255 - pos * 3)

def rainbow(rounds=2):
    for j in range(255 * rounds):
        for i in range(NUM_LEDS):
            r, g, b = wheel(i * 255 // NUM_LEDS + j)
            np[i] = (r // 3, g // 3, b // 3)
        np.write()
        time.sleep_ms(10)

def jackpot(flashes=6):
    for _ in range(flashes):
        np.fill((255, 180, 0)); np.write(); time.sleep_ms(120)
        np.fill((0, 0, 0)); np.write(); time.sleep_ms(120)

while True:
    rainbow()
    jackpot()
""".trimStart()),

        Template("Servo sweep", CodeMode.MICROPYTHON, "main", """
# Hobby servo on SERVO_PIN. Power the servo from 5V, not the 3.3V pin.
from machine import Pin, PWM
import time

SERVO_PIN = 15
servo = PWM(Pin(SERVO_PIN))
servo.freq(50)

def angle(deg):
    us = 500 + (2000 * deg) // 180          # 500-2500 microsecond pulse
    servo.duty_u16(us * 65535 // 20000)

while True:
    for a in range(0, 181, 2):
        angle(a); time.sleep_ms(15)
    time.sleep_ms(400)
    for a in range(180, -1, -2):
        angle(a); time.sleep_ms(15)
    time.sleep_ms(400)
""".trimStart()),
    )

    fun forMode(mode: CodeMode) = all.filter { it.mode == mode }
}
