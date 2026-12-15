#!/usr/bin/env bash
# Builds the ESP32 sniffer firmware for every supported chip and packs it into the app's
# assets (app/src/main/assets/esp_firmware), from where the app flashes boards over USB.
#
# The bundle is not committed. Release workflows run this before the Gradle build so the
# firmware an APK carries is built from the same commit as the APK. A build without the
# bundle works too: the app then says it carries no board firmware.
#
# Needs PlatformIO Core 6.2 or newer (see esp32_sniffer/README.md). PLATFORMIO_BIN names
# the executable if it is not `pio` on the PATH.
#
# Usage: build-esp-firmware-bundle.sh
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
pio="${PLATFORMIO_BIN:-pio}"
targets="esp32c5 esp32c6 esp32s3 esp32c3 esp32"
out="$root/app/src/main/assets/esp_firmware"

env_args=()
for t in $targets; do env_args+=(-e "$t"); done
"$pio" run -d "$root/esp32_sniffer" "${env_args[@]}"

commit="$(git -C "$root" rev-parse --short=12 HEAD 2>/dev/null || true)"
if [ -n "$commit" ] && [ -n "$(git -C "$root" status --porcelain -- esp32_sniffer 2>/dev/null)" ]; then
    commit="$commit+changes"
fi
python3 "$root/esp32_sniffer/tools/make_flash_bundle.py" \
    --build-dir "$root/esp32_sniffer/.pio/build" --out "$out" \
    --commit "$commit" --require "$(echo "$targets" | tr ' ' ',')"
