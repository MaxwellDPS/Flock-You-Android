#!/usr/bin/env python3
"""Receive-only check for the sniffer firmware.

Two checks, both fail with exit status 1:

1. Source check (always): no file under main/ or components/ may mention a
   transmit, connect, advertise or active-scan call. Run as
       python3 tools/check_rx_only.py
   It is part of `make -C test test` and of CI.

2. Link check (with --elf): the linked firmware must not contain any of the
   transmit entry points. The linker drops functions nothing refers to, so a
   symbol that is present means some code can reach it. Run by PlatformIO
   after every link (tools/pio_rx_only.py):
       python3 tools/check_rx_only.py --elf firmware.elf --nm <toolchain>-nm
"""
import argparse
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent

# Identifiers that must not appear in the firmware's own sources.
FORBIDDEN_SOURCE = [
    # WiFi: raw transmit, station/AP operation, active scanning, networking
    r"esp_wifi_80211_tx", r"esp_wifi_internal_tx", r"esp_wifi_connect", r"esp_wifi_set_config",
    r"esp_wifi_scan_start", r"WIFI_MODE_STA", r"WIFI_MODE_AP", r"WIFI_MODE_APSTA",
    r"esp_netif_", r"lwip", r"esp_now_", r"esp_wifi_action_tx", r"esp_wifi_ftm",
    # BLE: advertising, connecting, GATT, and anything but passive scanning
    r"ble_gap_adv_", r"ble_gap_ext_adv_", r"ble_gap_connect", r"ble_gap_ext_connect",
    r"ble_gattc_", r"ble_gatts_", r"ble_gap_periodic_adv_", r"\.passive\s*=\s*0",
    r"esp_ble_tx_power", r"esp_ble_gap_",
    # 802.15.4: transmit, and leaving promiscuous mode (which re-enables ACKs)
    r"esp_ieee802154_transmit", r"esp_ieee802154_set_promiscuous\(\s*false",
    r"esp_ieee802154_energy_detect",
    # CC1101: transmit strobe / TX FIFO; nRF24: TX payload commands
    r"\bCC_STX\b", r"\bCC_SFSTXON\b", r"\bCC_TXFIFO\b", r"W_TX_PAYLOAD", r"REUSE_TX_PL",
    r"W_ACK_PAYLOAD",
]

# Symbols that must not be in the linked firmware.
FORBIDDEN_SYMBOLS = [
    "esp_wifi_80211_tx",
    "esp_wifi_connect",
    "esp_wifi_scan_start",
    "esp_wifi_action_tx_req",
    "esp_now_send",
    "esp_ieee802154_transmit",
    "esp_ieee802154_transmit_at",
    "ble_gap_adv_start",
    "ble_gap_ext_adv_start",
    "ble_gap_connect",
    "ble_gap_ext_connect",
    "ble_gattc_write_flat",
    "ble_gattc_notify_custom",
]


def check_sources():
    bad = []
    pattern = re.compile("|".join(FORBIDDEN_SOURCE))
    for sub in ("main", "components"):
        for path in sorted((ROOT / sub).rglob("*")):
            if path.suffix not in (".c", ".h", ".cpp", ".S"):
                continue
            for lineno, line in enumerate(path.read_text(errors="replace").splitlines(), 1):
                m = pattern.search(line)
                if m:
                    bad.append(f"{path.relative_to(ROOT)}:{lineno}: {m.group(0)}")
    # The BLE scans must say passive = 1 wherever scan parameters are built.
    ble = (ROOT / "main" / "cap_ble.c").read_text()
    if ble.count(".passive = 1") < 3:
        bad.append("main/cap_ble.c: every scan parameter block must set .passive = 1")
    return bad


def check_elf(elf, nm):
    out = subprocess.run([nm, "--defined-only", elf], capture_output=True, text=True, check=True).stdout
    defined = {line.split()[-1] for line in out.splitlines() if line.strip()}
    return [f"{elf}: transmit entry point linked: {s}" for s in FORBIDDEN_SYMBOLS if s in defined]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--elf")
    ap.add_argument("--nm", default="nm")
    args = ap.parse_args()

    bad = check_sources()
    if args.elf:
        bad += check_elf(args.elf, args.nm)
    if bad:
        print("RECEIVE-ONLY CHECK FAILED:")
        for b in bad:
            print("  " + b)
        return 1
    print("receive-only check: ok" + (f" (sources + {pathlib.Path(args.elf).name})" if args.elf else " (sources)"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
