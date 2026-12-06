# Pico Flasher (Android)

Flash `.uf2` firmware onto a Raspberry Pi Pico (RP2040) or Pico 2 (RP2350) from an Android phone over USB-C OTG.

## How it works

- A Pico in **BOOTSEL** mode appears as a USB drive (`RPI-RP2` or `RP2350`). Android apps can't mount USB drives,
  so the app talks to the drive directly with the USB Host API (SCSI over Bulk-Only Transport, `UsbMassStorage.kt`).
- The Pico's boot ROM flashes any 512-byte sector written to it that is a UF2 block, so the app writes the
  UF2 blocks straight to free sectors. No FAT library is needed (the boot drive is FAT16, which common Android
  FAT libraries can't write).
- **Reboot to BOOTSEL** without touching the button, if the Pico runs pico-sdk firmware with USB stdio
  (or Arduino-Pico): the app sends picotool's reset-interface request, or falls back to the "1200 baud touch"
  on the USB serial port. MicroPython and CircuitPython don't expose this; hold BOOTSEL instead.
- Before writing, it polls the drive for up to 5 s (every 250 ms) until it can read `INFO_UF2.TXT` from the
  FAT16 root directory, and checks the chip it names (RP2040 or RP2350) against the file's UF2 family ID
  (`0xe48bff56` RP2040, `0xe48bff59`/`5a`/`5b` RP2350). A file for the other chip is refused.
- Blocks go out one 512-byte sector per write, in file order, so the boot ROM gets the last block last and
  reboots into the new firmware.
- The write runs in a foreground service holding a partial wake lock, so the screen timing out or switching
  apps can't stop a flash halfway.
- Other apps can hand a board over with the `com.picoflasher.action.FLASH` intent (Pico Slot's
  **Reboot to BOOTSEL & Open Pico Flasher** does this). Pico Flasher then watches for the boot drive.

No third-party libraries. Kotlin, platform APIs only, minSdk 23 (Android 6).

## Install

On your phone, open https://github.com/joeywbarker/picoflasher/releases/latest and download `PicoFlasher.apk`, then open it (allow installs from your browser if Android asks).

## Use

1. Install the APK. Connect the Pico with a USB-C OTG cable/adapter (some phones need OTG enabled in Settings).
2. Hold **BOOTSEL** while plugging in, or tap **Reboot to BOOTSEL**. Allow USB access when Android asks.
3. Pick your board (the app auto-detects it when it can), **Choose .uf2 file**, then **Flash firmware**.
   The app checks which board the file was built for and asks before flashing a mismatched or unknown file. The Pico reboots into the new firmware when done.

## Code editor (</> Code)

Two modes:

- **Arduino → UF2 (cloud compile).** Write or paste an Arduino sketch, tap **Compile & flash**. The app saves it to
  your GitHub repo, the `Compile firmware` workflow (`.github/workflows/compile.yml`) builds it with
  [arduino-pico](https://github.com/earlephilhower/arduino-pico) for the board you picked (about a minute), and the app
  downloads the UF2 and flashes it, switching the board to BOOTSEL first when it can.
  Add `// libraries: Adafruit NeoPixel, ...` at the top of a sketch to install libraries.
  Needs a fine-grained GitHub token with **Contents** and **Actions** read/write on the repo (⚙ in the editor).
  Any repo works: copy `compile.yml` into it and set the repo in ⚙.
- **MicroPython live.** For boards running MicroPython: **Run** sends the code over USB and shows its output,
  **Save to board** stores it as `main.py` so it runs at power-up, and **Send** types a line into the running program.

**GitHub** in the editor opens or saves `.py`/`.ino` files in the repo, so the same code can be edited on the phone and on a computer.

## Build

- Android Studio: open this folder and Run.
- Command line (Android SDK installed): `./gradlew assembleRelease` → `app/build/outputs/apk/release/`.
- GitHub: push this folder to a repo; the included Actions workflow builds the APK and attaches it as an artifact.

## Files

- `MainActivity.kt` — UI, USB permission, file picker
- `PicoDevices.kt` — device detection, reboot to BOOTSEL, flashing loop
- `UsbMassStorage.kt` — minimal USB mass storage (SCSI) driver
- `Uf2File.kt` — UF2 parsing/validation and family IDs

## Pico Pin Tester

A separate app in `pintester/` for driving and reading single GPIO pins of a bare Pico. See `pintester/README.md`.
