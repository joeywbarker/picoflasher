# Pico Pin Tester (Android)

Separate app (own icon, `com.picoflasher.pintester`) for testing wiring on a bare Pico: tap a pin on a picture of
the board, then **HIGH**, **LOW**, **Toggle**, **Pulse**, **Off (input)**, **Pull-up** or **Pull-down**. Input
levels are read 3 times a second. **One pin at a time** (on by default) switches the last driven pin off before the
next one is driven; **Next pin ▶** steps to the next GP pin and repeats the last HIGH/LOW, for testing a display
segment by segment. Pins are named by their printed GP labels only.

**Display segment test** steps through GP11–13 and GP16–20 one at a time (OFF, then LOW on one pin) and names the
segment that should light, for the common-anode display wired to the spare Pico (display pins 1, 2, 4, 5, 6, 7, 9, 10
in that order, 3 and 8 to 3V3(OUT), 510 Ω each).

## Parts

- `firmware/pintester/` Arduino-Pico sketch. Text commands over USB serial, listed at the top of `pintester.ino`
  (`INFO`, `HIGH`/`LOW`/`TOGGLE <pin>`, `PULSE <pin> <ms>`, `IN`/`UP`/`DOWN <pin>`, `READ <pin>`, `STATE`, `OFF`, `BOOTSEL`).
  GP23 and GP24 (Pico power circuit) are refused.
- `firmware/test/` runs the firmware's command handling on a computer against fake pins: `sh pintester/firmware/test/run.sh`.
- `app/` the Android app. It carries the firmware and flashes it itself onto a Pico in BOOTSEL (`Flasher.kt`, same
  method as Pico Flasher). If a Pico runs other firmware, it asks, then switches it to BOOTSEL (1200 baud touch) and flashes.

## Build

`.github/workflows/pintester.yml` tests and compiles the firmware, puts it in the app, builds and checks the APK, and on
`main` publishes `PicoPinTester-v1.0.N.apk` and `PicoPinTester-fw-v1.0.N.uf2` on release `pintester-v1.0.N`.
The app, firmware and file names all use that one version. Signed with the same fixed key as Pico Flasher.
Locally: compile the sketch, copy the UF2 to `app/src/main/assets/pintester.uf2`, then `../gradlew -p pintester assembleRelease`.
