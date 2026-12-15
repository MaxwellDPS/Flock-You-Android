#!/usr/bin/env bash
# Fails unless every APK under the given directory carries the ESP32 firmware bundle that
# scripts/build-esp-firmware-bundle.sh just built: the same manifest, and every file the
# manifest lists with the MD5 it lists.
#
# Usage: ci-check-bundled-esp-firmware.sh <dir-with-built-apks>
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
bundle="$root/app/src/main/assets/esp_firmware"
[ -f "$bundle/manifest.json" ] || { echo "No firmware bundle was built ($bundle/manifest.json missing)" >&2; exit 1; }

found=0
while IFS= read -r apk; do
    found=1
    python3 - "$apk" "$bundle/manifest.json" <<'PY'
import hashlib, json, sys, zipfile
apk, manifest_path = sys.argv[1], sys.argv[2]
built = open(manifest_path, "rb").read()
with zipfile.ZipFile(apk) as z:
    if z.read("assets/esp_firmware/manifest.json") != built:
        sys.exit(f"{apk}: firmware manifest differs from the one just built")
    for target in json.loads(built)["targets"]:
        for part in target["parts"]:
            data = z.read("assets/esp_firmware/" + part["file"])
            if len(data) != part["size"] or hashlib.md5(data).hexdigest() != part["md5"]:
                sys.exit(f"{apk}: {part['file']} does not match the manifest")
print(f"OK: {apk}")
PY
done < <(find "$1" -name '*.apk')
[ "$found" = 1 ] || { echo "No APK found under $1" >&2; exit 1; }
