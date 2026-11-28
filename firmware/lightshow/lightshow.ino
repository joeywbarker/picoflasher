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
