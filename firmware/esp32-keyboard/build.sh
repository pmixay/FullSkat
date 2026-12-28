#!/usr/bin/env bash
# Builds the firmware: build/fullskat-keyboard-esp32s3.bin, one image for offset 0x0.
#   arduino-cli core install esp32:esp32@4.0.0 \
#     --additional-urls https://espressif.github.io/arduino-esp32/package_esp32_index.json
#   arduino-cli lib install NimBLE-Arduino@2.6.1
set -euo pipefail
cd "$(dirname "$0")"
CLI="${ARDUINO_CLI:-arduino-cli}"
# 4 MB of flash in DIO mode, no PSRAM: every ESP32-S3 board has at least that.
FQBN="esp32:esp32:esp32s3:USBMode=default,CDCOnBoot=default,FlashMode=dio,FlashSize=4M,PSRAM=disabled,PartitionScheme=huge_app"
OUT="$PWD/build"
mkdir -p "$OUT"
"$CLI" compile --fqbn "$FQBN" --warnings default --output-dir "$OUT/parts" .
# arduino-cli pads the image to 4 MB with 0xFF; without the padding it flashes in seconds.
python3 - "$OUT/parts/esp32-keyboard.ino.merged.bin" "$OUT/fullskat-keyboard-esp32s3.bin" <<'PY'
import sys
data = open(sys.argv[1], "rb").read().rstrip(b"\xff")
open(sys.argv[2], "wb").write(data + b"\xff" * (-len(data) % 4096))
PY
ls -l "$OUT/fullskat-keyboard-esp32s3.bin"
