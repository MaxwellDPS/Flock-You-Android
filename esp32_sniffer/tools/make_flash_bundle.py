#!/usr/bin/env python3
"""Packs built sniffer firmware into the bundle the Android app flashes from.

For every built PlatformIO environment under <build dir> it copies the bootloader, the
partition table and the application, and writes manifest.json with each file's flash
offset, size and MD5. The app (scanner/esp/flash/EspFirmwareBundle.kt) reads that manifest
from assets/esp_firmware and writes the files through the chip's ROM bootloader.

Nothing here is typed in by hand: flash offsets come from the flasher_args.json that the
ESP-IDF build writes, the flash size from the bootloader's image header, the version from
main/sniffer.h, and the chip a file is for is checked against the chip id in its header.

Usage: make_flash_bundle.py --build-dir esp32_sniffer/.pio/build --out <dir> [--commit SHA]
                            [--require esp32c5,esp32c6,...]
"""
import argparse
import hashlib
import json
import re
import shutil
import struct
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent

# flasher_args.json section -> (file PlatformIO writes, name shown to the user)
PARTS = (
    ("bootloader", "bootloader.bin", "bootloader"),
    ("partition-table", "partitions.bin", "partition table"),
    ("app", "firmware.bin", "application"),
)

# esp_image_header_t: magic 0xE9; byte 3 high nibble is the flash size (0 = 1 MB, doubling);
# u16 chip id at byte 12. Chip ids: ESP-IDF esp_chip_id_t (esp_app_format.h).
IMAGE_MAGIC = 0xE9
# The app writes the images as built, without esptool's flash size detection, so the size in
# the header must not exceed the smallest flash the firmware is meant to run on.
MAX_FLASH_SIZE = 4 * 1024 * 1024
CHIP_IDS = {"esp32": 0, "esp32c3": 5, "esp32s3": 9, "esp32c6": 13, "esp32c5": 23}


def firmware_version() -> str:
    text = (HERE.parent / "main" / "sniffer.h").read_text()
    found = re.search(r'#define\s+SNIFFER_FW_VERSION\s+"([^"]+)"', text)
    if not found:
        sys.exit("SNIFFER_FW_VERSION not found in main/sniffer.h")
    return found.group(1)


def pack_target(env_dir: Path, out: Path) -> dict:
    target = env_dir.name
    if target not in CHIP_IDS:
        sys.exit(f"{target}: not a chip the app knows; add it to EspChip.kt and CHIP_IDS first")
    args = json.loads((env_dir / "flasher_args.json").read_text())
    if args["extra_esptool_args"]["chip"] != target:
        sys.exit(f"{target}: built for {args['extra_esptool_args']['chip']}")
    parts = []
    flash_size = None
    (out / target).mkdir(parents=True, exist_ok=True)
    for section, file_name, shown in PARTS:
        if args[section].get("encrypted", "false") != "false":
            sys.exit(f"{target}: {section} is built for flash encryption; the app writes plain images only")
        data = (env_dir / file_name).read_bytes()
        if data[0] == IMAGE_MAGIC:
            chip_id = struct.unpack_from("<H", data, 12)[0]
            if chip_id != CHIP_IDS[target]:
                sys.exit(f"{target}: {file_name} carries chip id {chip_id}, expected {CHIP_IDS[target]}")
            if section == "bootloader":
                flash_size = (1024 * 1024) << (data[3] >> 4)
        elif section != "partition-table":
            sys.exit(f"{target}: {file_name} is not an ESP image")
        shutil.copyfile(env_dir / file_name, out / target / file_name)
        parts.append({
            "name": shown,
            "offset": int(args[section]["offset"], 16),
            "file": f"{target}/{file_name}",
            "size": len(data),
            "md5": hashlib.md5(data).hexdigest(),
        })
    parts.sort(key=lambda p: p["offset"])
    for a, b in zip(parts, parts[1:]):
        if a["offset"] + a["size"] > b["offset"]:
            sys.exit(f"{target}: {a['name']} runs into {b['name']}")
    if flash_size is None or parts[-1]["offset"] + parts[-1]["size"] > flash_size:
        sys.exit(f"{target}: the images do not fit the flash size in the bootloader header")
    if flash_size > MAX_FLASH_SIZE:
        sys.exit(f"{target}: built for {flash_size >> 20} MB flash; boards with {MAX_FLASH_SIZE >> 20} MB "
                 "could not start it (see board_upload.flash_size in platformio.ini)")
    return {"target": target, "flashSize": flash_size, "parts": parts}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--build-dir", type=Path, default=HERE.parent / ".pio" / "build")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--commit", default="")
    parser.add_argument("--require", default="", help="comma-separated targets that must be present")
    options = parser.parse_args()

    env_dirs = sorted(d for d in options.build_dir.iterdir() if (d / "flasher_args.json").is_file())
    missing = [t for t in options.require.split(",") if t and t not in [d.name for d in env_dirs]]
    if missing or not env_dirs:
        sys.exit(f"no built firmware for: {', '.join(missing) or 'any target'} (in {options.build_dir})")

    if options.out.exists():
        shutil.rmtree(options.out)
    options.out.mkdir(parents=True)
    manifest = {
        "format": 1,
        "firmware": "flock-sniffer",
        "version": firmware_version(),
        "sourceCommit": options.commit,
        "targets": [pack_target(d, options.out) for d in env_dirs],
    }
    (options.out / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    total = sum(p["size"] for t in manifest["targets"] for p in t["parts"])
    print(f"Firmware {manifest['version']} for {', '.join(t['target'] for t in manifest['targets'])}: "
          f"{total // 1024} KiB in {options.out}")


if __name__ == "__main__":
    main()
