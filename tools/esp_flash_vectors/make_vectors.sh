#!/bin/sh
# Records what esptool sends when it writes three small images through the ROM loader
# (no stub, no compression), as test vectors for EspRomFlasherVectorTest.
#
# Usage: make_vectors.sh <python with esptool installed> <output directory>
set -eu
PY="$1"; OUT="$2"; HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
# The same bytes EspRomFlasherVectorTest.pattern() makes
"$PY" - "$WORK" <<'PYEOF'
import sys
for name, size, seed in (("a.bin", 2500, 7), ("b.bin", 3072, 11), ("c.bin", 5001, 13)):
    open(f"{sys.argv[1]}/{name}", "wb").write(bytes((i * 31 + seed) & 0xFF for i in range(size)))
PYEOF
for CHIP in "esp32c5 23" "esp32c3 5" "esp32 esp32"; do
  # shellcheck disable=SC2086  # two words: target name and chip id
  set -- $CHIP
  "$PY" "$HERE/fake_rom.py" 4599 "$2" "$OUT/esptool_$1.trace" &
  SERVER=$!
  sleep 1
  "$PY" -m esptool --chip "$1" --port socket://127.0.0.1:4599 --no-stub \
    --before no-reset --after no-reset write-flash --no-compress --flash-size 4MB \
    0x2000 "$WORK/a.bin" 0x8000 "$WORK/b.bin" 0x10000 "$WORK/c.bin"
  kill $SERVER 2>/dev/null || true
  wait $SERVER 2>/dev/null || true
done
"$PY" -m esptool version | tail -1 > "$OUT/esptool_version.txt"
