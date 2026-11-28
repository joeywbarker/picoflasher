# Pico Flasher

Flash `.uf2` firmware onto a Raspberry Pi Pico (RP2040) or Pico 2 (RP2350) board from your Android phone over USB-C.

## Install

1. Download the **.apk** below (under *Assets*) on your phone and open it.
2. If Android asks, allow installing apps from your browser or files app.
3. Updates install over the previous version. If your current Pico Flasher came from the old "latest" download (before versioned releases), uninstall it once first: it was signed with a different key. After that, every update installs over the previous one.

## What's new

- **Flashing can't be cut off halfway.** The write runs as a foreground service with a wake lock, so the screen
  timing out or switching apps doesn't stop it. A notification shows progress.
- **Checks the board before writing.** It waits up to 5 s for the boot drive's `INFO_UF2.TXT`, reads the chip
  (RP2040 or RP2350) and refuses a file whose UF2 family is for the other chip.
- **Clean finish:** blocks are written one 512-byte sector at a time in file order, so the Pico reboots on the last one.
- **Hand-off from Pico Slot:** its *Reboot to BOOTSEL & Open Pico Flasher* button opens Pico Flasher, which then
  waits for the boot drive.

## What it does

- Flashes UF2 files to the Pico's boot drive, and can switch a running Pico into BOOTSEL for you.
- Knows 25 boards (Pico, Pico 2, XIAO, Zero, Tiny, QT Py, Feather, Pro Micro, Thing Plus, Plus, LiPo, clones) and warns before flashing a file built for a different board or chip.
- **Install MicroPython (one tap)**: downloads the latest official MicroPython for the board you picked from micropython.org and flashes it.
- **</> Code** editor: compile Arduino code to a UF2 on GitHub and flash it, or run and save MicroPython code over USB.

Not yet tested on every board. Send the app's activity log if something goes wrong.
