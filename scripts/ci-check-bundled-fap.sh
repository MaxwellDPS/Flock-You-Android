#!/usr/bin/env bash
# Fails unless the Flipper app in the APK assets is the one just built from this commit.
#
# app/src/main/assets/flipper/flock_bridge.fap is what the app copies to a Flipper on
# request. It is not committed; a copy left over from an earlier build can be older than
# flipper_app/flock_bridge, and a release must never package that. Run after a Gradle build that had ufbt available (SKIP_FLIPPER_BUILD unset
# or false), which rebuilds the FAP and copies it into the assets.
#
# Usage: ci-check-bundled-fap.sh [dir-with-built-apks]
# With a directory, every *.apk under it must contain that same file.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
asset="$root/app/src/main/assets/flipper/flock_bridge.fap"
built="$root/app/build/flipper/flock_bridge.fap"

[ -f "$built" ] || { echo "No FAP was built ($built missing): ufbt did not run" >&2; exit 1; }
[ -f "$asset" ] || { echo "No FAP in the APK assets ($asset missing)" >&2; exit 1; }
cmp -s "$built" "$asset" || { echo "The FAP in the APK assets is not the one built from this commit" >&2; exit 1; }

# The transmit gate must be in it: its refusal text is in the binary's strings.
if ! LC_ALL=C grep -a -q "Active probes not armed" "$asset"; then
    echo "The bundled FAP does not contain the active-probe arming gate" >&2
    exit 1
fi

# The ESP32 sketches the app carries must match the source too.
for f in "$root"/flipper_app/esp32_firmware/*.ino; do
    cmp -s "$f" "$root/app/src/main/assets/flipper/esp32/$(basename "$f")" || {
        echo "assets/flipper/esp32/$(basename "$f") differs from flipper_app/esp32_firmware" >&2
        exit 1
    }
done
if [ $# -ge 1 ] && [ -d "$1" ]; then
    while IFS= read -r apk; do
        unzip -p "$apk" assets/flipper/flock_bridge.fap 2>/dev/null | cmp -s - "$built" || {
            echo "$apk does not contain the FAP built from this commit" >&2
            exit 1
        }
        echo "OK: $apk"
    done < <(find "$1" -name '*.apk')
fi
echo "Bundled Flipper app matches this commit ($(wc -c < "$asset") bytes)"
