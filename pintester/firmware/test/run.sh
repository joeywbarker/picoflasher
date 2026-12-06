#!/bin/sh
# Tests the tester firmware's command set on this computer (no Pico needed).
# Needs g++ and the arduino-pico core installed (for its String class):
#   sh pintester/firmware/test/run.sh [path to ArduinoCore-API]
set -e
here=$(cd "$(dirname "$0")" && pwd)
api=${1:-$(ls -d "$HOME"/.arduino15/packages/rp2040/hardware/rp2040/*/ArduinoCore-API | tail -1)}
g++ -std=gnu++17 -w -I"$here" -I"$api" -I"$api/api" \
  "$here/host_test.cpp" "$here/../pintester/pintester_main.cpp" "$api/api/String.cpp" "$here/itoa_impl.cpp" \
  -o /tmp/pintester_host_test
/tmp/pintester_host_test
