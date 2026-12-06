// Pico Pin Tester firmware (arduino-pico).
// Lets the Pico Pin Tester app drive and read any GPIO over USB serial, one text line per command.
// Pins are GP numbers (the GPxx labels printed on the board), never the physical pad numbers.
//
// Commands (case does not matter, "19" and "GP19" both work). Every reply is one line, "OK ..." or "ERR ...".
//   INFO            -> OK PINTEST fw=<version> chip=RP2040 pins=0-22,25-29
//   HIGH <pin>      -> output, drive 3.3 V          -> OK GP19 HIGH
//   LOW <pin>       -> output, drive 0 V            -> OK GP19 LOW
//   TOGGLE <pin>    -> output, flip the level       -> OK GP19 HIGH|LOW
//   PULSE <pin> <ms>-> flip the level for 1..10000 ms, then flip back (does not block) -> OK GP19 PULSE <ms>
//   IN <pin>        -> input, no pull (pin is off)   -> OK GP19 IN
//   UP <pin>        -> input with pull-up            -> OK GP19 UP
//   DOWN <pin>      -> input with pull-down          -> OK GP19 DOWN
//   READ <pin>      -> level on the pin              -> OK GP19 1|0
//   STATE           -> OK STATE <30 chars, GP0..GP29>: H/L = output high/low, 1/0 = input level, - = not usable
//   OFF             -> every pin back to input, no pull -> OK OFF
//   BOOTSEL         -> OK BOOTSEL, then reboots into the USB boot drive (for flashing other firmware)
// GP23 and GP24 are wired to the Pico's power circuit (supply mode, USB sense), so they are refused.
//
// The code is in pintester_main.cpp (a plain C++ file, so the Arduino build does not need to generate prototypes).
