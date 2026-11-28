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
