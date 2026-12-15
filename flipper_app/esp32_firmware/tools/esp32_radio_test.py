#!/usr/bin/env python3
"""Bench test for the Flock ESP32 firmware over USB serial (no Flipper needed).

Speaks the external-radio protocol of flock_bridge/helpers/external_radio.h:
    [0xAA][LEN_H][LEN_L][CMD][PAYLOAD...][XOR of LEN_H, LEN_L, CMD, PAYLOAD]

Both flock_multiboard.ino and flock_wifi_scanner.ino accept this protocol on
their USB serial port as well as on the Flipper UART (flock_esp32_common.h).

Usage:
    python3 esp32_radio_test.py /dev/cu.usbmodemXXXX
    python3 esp32_radio_test.py /dev/ttyACM0 --show-networks --active

By default the board only transmits what a normal WiFi scan transmits (the
driver's probe requests). --active adds the two commands that transmit on
request: one wildcard WiFi probe request (CMD_WIFI_PROBE) and one active BLE
scan burst (scan requests to nearby advertisers).

Requires pyserial. Exit code 0 = all checks passed.
"""

import argparse
import struct
import sys
import time

import serial

START = 0xAA

CMD_PING, CMD_GET_INFO, CMD_RESET = 0x01, 0x02, 0x03
CMD_WIFI_SCAN_START, CMD_WIFI_SCAN_STOP, CMD_WIFI_SET_CHANNEL = 0x10, 0x11, 0x12
CMD_WIFI_DEAUTH, CMD_WIFI_PROBE = 0x14, 0x15
CMD_SUBGHZ_SET_FREQ, CMD_SUBGHZ_RX_START, CMD_SUBGHZ_RX_STOP = 0x20, 0x22, 0x23
CMD_SUBGHZ_GET_RSSI = 0x26
CMD_BLE_SCAN_START, CMD_BLE_SCAN_STOP = 0x30, 0x31
CMD_NRF24_SNIFF_START, CMD_NRF24_SNIFF_STOP = 0x40, 0x41
CMD_NRF24_SET_CHANNEL, CMD_NRF24_SET_ADDRESS, CMD_NRF24_CONFIG = 0x42, 0x43, 0x45

RESP_ACK, RESP_NACK, RESP_INFO = 0x01, 0x02, 0x03
RESP_WIFI_NETWORK, RESP_WIFI_SCAN_DONE = 0x10, 0x11
RESP_WIFI_PROBE, RESP_WIFI_DEAUTH = 0x12, 0x13
RESP_SUBGHZ_SIGNAL, RESP_SUBGHZ_RSSI = 0x20, 0x21
RESP_BLE_DEVICE, RESP_BLE_SCAN_DONE = 0x30, 0x31
RESP_NRF24_PACKET = 0x40

# Unsolicited records: never the reply to a command
STREAM = (RESP_WIFI_NETWORK, RESP_WIFI_SCAN_DONE, RESP_WIFI_PROBE, RESP_WIFI_DEAUTH,
          RESP_SUBGHZ_SIGNAL, RESP_BLE_DEVICE, RESP_BLE_SCAN_DONE, RESP_NRF24_PACKET)

CAP_WIFI_SCAN, CAP_WIFI_MONITOR = 1 << 0, 1 << 1
CAP_SUBGHZ_RX = 1 << 4
CAP_BLE_SCAN = 1 << 6
CAP_NRF24_SNIFF = 1 << 8
CAP_WIFI_5GHZ = 1 << 12

NACK_UNSUPPORTED, NACK_INVALID_PARAM, NACK_BUSY = 1, 2, 3
NACK_RATE_LIMITED, NACK_NO_HARDWARE, NACK_FAILED = 4, 5, 6
NACK_NAMES = {0: "unspecified", 1: "unsupported", 2: "invalid param", 3: "busy",
              4: "rate limited", 5: "no hardware", 6: "failed"}

PROTOCOL_VERSION = 1

# ExtRadioInfo / ExtWifiNetwork / ExtWifiProbe / ExtWifiDeauth in
# external_radio.h (packed, little-endian)
INFO_FMT = "<BBBB16sI"
NET_FMT = "<33s6sbBBBH"
PROBE_FMT = "<6s33sbBI"
DEAUTH_FMT = "<6s6sBbI"
assert struct.calcsize(INFO_FMT) == 24
assert struct.calcsize(NET_FMT) == 45
assert struct.calcsize(PROBE_FMT) == 45
assert struct.calcsize(DEAUTH_FMT) == 18

SECURITY = {0: "Open", 1: "WEP", 2: "WPA", 3: "WPA2", 4: "WPA3",
            5: "WPA2-Ent", 6: "WPA3-Ent", 255: "Unknown"}


def frame(cmd, payload=b""):
    body = struct.pack(">HB", len(payload), cmd) + payload
    crc = 0
    for b in body:
        crc ^= b
    return bytes([START]) + body + bytes([crc])


def is_ack(f, cmd):
    return f is not None and f[0] == RESP_ACK and f[1] == bytes([cmd])


def is_nack(f, cmd, reason):
    return f is not None and f[0] == RESP_NACK and f[1] == bytes([cmd, reason])


def describe(f):
    if f is None:
        return "no reply"
    cmd, payload = f
    if cmd == RESP_ACK:
        return f"ACK {payload.hex()}"
    if cmd == RESP_NACK:
        reason = NACK_NAMES.get(payload[1], "?") if len(payload) > 1 else "no reason"
        return f"NACK {payload.hex()} ({reason})"
    return f"0x{cmd:02X} {payload[:8].hex()}"


class Link:
    def __init__(self, port):
        self.port = port
        self.ser = None
        self.buf = bytearray()
        self.stream = []  # unsolicited records seen while waiting for replies
        self.open()

    def open(self):
        s = serial.Serial()
        s.port = self.port
        s.baudrate = 115200
        s.timeout = 0.05
        s.dtr = False  # do not reset the chip through the USB-JTAG bridge
        s.rts = False
        s.open()
        self.ser = s
        self.buf = bytearray()

    def close(self):
        try:
            self.ser.close()
        except Exception:
            pass

    def send(self, cmd, payload=b""):
        self.ser.write(frame(cmd, payload))
        self.ser.flush()

    def send_raw(self, data):
        self.ser.write(data)
        self.ser.flush()

    def _parse_one(self):
        """Pop one valid frame from the buffer, skipping anything else."""
        while True:
            i = self.buf.find(bytes([START]))
            if i < 0:
                self.buf.clear()
                return None
            del self.buf[:i]
            if len(self.buf) < 5:
                return None
            length = (self.buf[1] << 8) | self.buf[2]
            if length > 512:
                del self.buf[0]
                continue
            if len(self.buf) < 5 + length:
                return None
            crc = 0
            for b in self.buf[1:4 + length]:
                crc ^= b
            if crc != self.buf[4 + length]:
                del self.buf[0]
                continue
            cmd = self.buf[3]
            payload = bytes(self.buf[4:4 + length])
            del self.buf[:5 + length]
            return cmd, payload

    def recv(self, timeout):
        """Next frame as (cmd, payload), or None on timeout."""
        end = time.monotonic() + timeout
        while True:
            f = self._parse_one()
            if f:
                return f
            if time.monotonic() >= end:
                return None
            self.buf += self.ser.read(4096)

    def drain(self, quiet=0.3, limit=5.0):
        """Discard input until the line is quiet. Returns False when it never went quiet
        within `limit` seconds (a board that keeps streaming would hold this forever)."""
        start = time.monotonic()
        end = start + quiet
        went_quiet = True
        while time.monotonic() < end:
            if self.ser.read(4096):
                if time.monotonic() - start >= limit:
                    went_quiet = False
                    break
                end = time.monotonic() + quiet
        self.buf.clear()
        return went_quiet

    def reply(self, timeout=2.0):
        """Next frame that is a reply (not a scan / monitor record)."""
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            f = self.recv(end - time.monotonic())
            if f is None:
                continue
            if f[0] in STREAM:
                self.stream.append(f)
                continue
            return f
        return None

    def request(self, cmd, payload=b"", timeout=2.0):
        self.send(cmd, payload)
        return self.reply(timeout)

    def collect(self, seconds, until=None):
        """Gather unsolicited records for a while, or until one of type `until`."""
        out, self.stream = self.stream, []
        if until is not None and any(f[0] == until for f in out):
            return out
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            f = self.recv(end - time.monotonic())
            if f is None:
                continue
            out.append(f)
            if until is not None and f[0] == until:
                break
        return out

    def sync(self, timeout=10.0):
        """Ping until the firmware answers (it may still be booting)."""
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            self.send(CMD_PING)
            f = self.recv(0.5)
            if f and f[0] == RESP_ACK:
                self.drain(0.6)  # swallow ACKs for the other pings
                self.stream = []
                return True
        return False


class Results:
    def __init__(self):
        self.failed = 0
        self.passed = 0

    def check(self, name, ok, detail=""):
        if ok:
            self.passed += 1
        else:
            self.failed += 1
        print(f"  [{'PASS' if ok else 'FAIL'}] {name}" + (f"  ({detail})" if detail else ""))
        return ok


def parse_networks(frames):
    nets, bad = [], 0
    for cmd, payload in frames:
        if cmd != RESP_WIFI_NETWORK:
            continue
        if len(payload) != struct.calcsize(NET_FMT):
            bad += 1
            continue
        ssid, bssid, rssi, ch, sec, hidden, count = struct.unpack(NET_FMT, payload)
        nets.append({
            "ssid": ssid.split(b"\0")[0].decode("utf-8", "replace"),
            "bssid": ":".join(f"{b:02X}" for b in bssid),
            "rssi": rssi, "channel": ch, "security": sec,
            "hidden": hidden, "frames": count,
        })
    return nets, bad


SCAN_STATUS = {1: "scan did not start", 2: "driver reported the scan failed", 3: "scan timed out"}


def scan_done(frames):
    """A completed scan: SCAN_DONE with status 0 (or no status byte, older firmware)."""
    return any(cmd == RESP_WIFI_SCAN_DONE and (len(p) == 0 or p[0] == 0) for cmd, p in frames)


def scan_failures(frames):
    """Status bytes of SCAN_DONE records that report a failed scan."""
    return [p[0] for cmd, p in frames if cmd == RESP_WIFI_SCAN_DONE and len(p) >= 1 and p[0] != 0]


def scan_params(mode=1, channel=0, detect_hidden=True, probes=False, deauths=False,
                rssi_threshold=-90):
    # [mode][monitor channel 0=hop][dwell ms BE][hidden][probes][deauths][rssi int8]
    return struct.pack(">BBHBBBb", mode, channel, 100, int(detect_hidden), int(probes),
                       int(deauths), rssi_threshold)


def check_ad_structures(data):
    """AD structures: [len][type][len-1 bytes]... A zero length ends the data."""
    pos = 0
    while pos < len(data):
        n = data[pos]
        if n == 0:
            return True
        if pos + 1 + n > len(data):
            return False
        pos += 1 + n
    return True


def parse_ble(frames):
    """Returns (devices, malformed, done_payload)."""
    devs, bad, done = [], 0, None
    for cmd, payload in frames:
        if cmd == RESP_BLE_SCAN_DONE:
            done = payload
        if cmd != RESP_BLE_DEVICE:
            continue
        if len(payload) < 10:
            bad += 1
            continue
        n = (payload[8] << 8) | payload[9]
        if n > 31 or len(payload) != 10 + n:
            bad += 1
            continue
        devs.append({
            "addr": ":".join(f"{b:02X}" for b in payload[0:6]),
            "type": payload[6],
            "rssi": struct.unpack("b", payload[7:8])[0],
            "data": payload[10:],
        })
    return devs, bad, done


def ble_burst(link, r, label, payload=b"", expect_active=False):
    f = link.request(CMD_BLE_SCAN_START, payload)
    if not r.check(f"{label}: scan start -> ACK", is_ack(f, CMD_BLE_SCAN_START), describe(f)):
        return
    t0 = time.monotonic()
    frames = link.collect(12, until=RESP_BLE_SCAN_DONE)
    took = time.monotonic() - t0
    devs, bad, done = parse_ble(frames)
    r.check(f"{label}: burst ends by itself after ~8 s", done is not None and 6.5 <= took <= 10.5,
            f"{took:.1f} s")
    r.check(f"{label}: device records are well formed", bad == 0, f"{bad} malformed")
    r.check(f"{label}: at least one advertiser heard", len(devs) > 0,
            f"{len(devs)} records, {len({d['addr'] for d in devs})} addresses")
    r.check(f"{label}: address types are 0 / 1", all(d["type"] in (0, 1) for d in devs))
    r.check(f"{label}: RSSI plausible (-110..0 dBm or 127)",
            all(-110 <= d["rssi"] <= 0 or d["rssi"] == 127 for d in devs))
    r.check(f"{label}: advertising data parses as AD structures",
            all(check_ad_structures(d["data"]) for d in devs))
    if done is not None and r.check(f"{label}: SCAN_DONE payload is 5 bytes", len(done) == 5):
        sent, dropped, flags = struct.unpack(">HHB", done)
        r.check(f"{label}: SCAN_DONE count matches records received", sent == len(devs),
                f"firmware sent {sent}, received {len(devs)}, {dropped} not sent")
        r.check(f"{label}: active flag is {int(expect_active)}", (flags & 1) == int(expect_active))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("port")
    ap.add_argument("--skip-reset", action="store_true", help="do not test CMD_RESET")
    ap.add_argument("--show-networks", action="store_true", help="print every network found")
    ap.add_argument("--active", action="store_true",
                    help="also test the commands that transmit on request (see above)")
    args = ap.parse_args()

    r = Results()
    link = Link(args.port)

    print("System")
    if not r.check("firmware answers PING over USB", link.sync()):
        print("No response. Is the Flock firmware flashed and the port right?")
        return 1

    f = link.request(CMD_PING)
    r.check("PING -> ACK carrying the command ID", is_ack(f, CMD_PING), describe(f))

    f = link.request(CMD_GET_INFO)
    caps = 0
    rtype = 0
    if r.check("GET_INFO -> INFO (24 bytes)", f is not None and f[0] == RESP_INFO and len(f[1]) == 24,
               describe(f)):
        rtype, vmaj, vmin, vpat, name, capword = struct.unpack(INFO_FMT, f[1])
        name = name.split(b"\0")[0].decode("ascii", "replace")
        caps, proto = capword & 0x00FFFFFF, capword >> 24
        print(f"         type={rtype} name={name!r} version={vmaj}.{vmin}.{vpat} "
              f"caps=0x{caps:06X} protocol={proto}")
        r.check("radio type is ESP32 (1) or multi-board (10)", rtype in (1, 10), f"type={rtype}")
        r.check(f"protocol version is {PROTOCOL_VERSION}", proto == PROTOCOL_VERSION, f"{proto}")
        r.check("capabilities include WiFi scan + monitor",
                caps & (CAP_WIFI_SCAN | CAP_WIFI_MONITOR) == (CAP_WIFI_SCAN | CAP_WIFI_MONITOR))
    has_cc1101 = bool(caps & CAP_SUBGHZ_RX)
    has_nrf24 = bool(caps & CAP_NRF24_SNIFF)
    has_ble = bool(caps & CAP_BLE_SCAN)
    multiboard = rtype == 10
    print(f"         BLE: {'yes' if has_ble else 'no'}, CC1101: {'present' if has_cc1101 else 'absent'}, "
          f"nRF24: {'present' if has_nrf24 else 'absent'}")

    print("Framing")
    bad = bytearray(frame(CMD_PING))
    bad[-1] ^= 0xFF
    link.send_raw(bytes(bad))
    r.check("frame with bad checksum is dropped", link.reply(0.7) is None)
    link.send_raw(bytes([START, 0xFF, 0xFF, CMD_PING]))  # length 65535 > max
    r.check("oversized length is dropped", link.reply(0.7) is None)
    link.send_raw(b"\x00garbage\xff\x55" + frame(CMD_PING))
    r.check("resyncs after garbage", is_ack(link.reply(1.5), CMD_PING))
    link.send_raw(frame(CMD_PING)[:3])  # frame cut short
    time.sleep(0.6)                     # > RX_FRAME_TIMEOUT_MS (250 ms)
    r.check("partial frame times out, next frame is parsed", is_ack(link.request(CMD_PING), CMD_PING))
    f = link.request(0x7F)
    r.check("unknown command -> NACK unsupported", is_nack(f, 0x7F, NACK_UNSUPPORTED), describe(f))
    f = link.request(CMD_WIFI_DEAUTH, b"\xff" * 12)
    r.check("WIFI_DEAUTH -> NACK unsupported (never transmits deauth)",
            is_nack(f, CMD_WIFI_DEAUTH, NACK_UNSUPPORTED), describe(f))
    f = link.request(CMD_PING, b"\xAA" * 64)
    r.check("PING with 64-byte 0xAA payload -> ACK", is_ack(f, CMD_PING), describe(f))
    link.send_raw(frame(CMD_PING) * 20)
    acks = 0
    while True:
        f = link.reply(0.7)
        if not f:
            break
        acks += is_ack(f, CMD_PING)
    r.check("20 back-to-back PINGs -> 20 ACKs", acks == 20, f"{acks} ACKs")

    if multiboard:
        print("Sub-GHz / nRF24")
        if has_cc1101:
            f = link.request(CMD_SUBGHZ_SET_FREQ, struct.pack(">I", 433920000))
            r.check("CC1101 set 433.92 MHz -> ACK", is_ack(f, CMD_SUBGHZ_SET_FREQ), describe(f))
            f = link.request(CMD_SUBGHZ_RX_START)
            r.check("CC1101 RX start -> ACK", is_ack(f, CMD_SUBGHZ_RX_START), describe(f))
            f = link.request(CMD_SUBGHZ_GET_RSSI)
            ok = f is not None and f[0] == RESP_SUBGHZ_RSSI and len(f[1]) == 1
            rssi = struct.unpack("b", f[1])[0] if ok else None
            r.check("CC1101 RSSI in -130..0 dBm", ok and -130 <= rssi <= 0, f"{rssi} dBm")
            f = link.request(CMD_SUBGHZ_RX_STOP)
            r.check("CC1101 RX stop -> ACK", is_ack(f, CMD_SUBGHZ_RX_STOP), describe(f))
        else:
            for name, cmd, payload in (("set freq", CMD_SUBGHZ_SET_FREQ, struct.pack(">I", 433920000)),
                                       ("RX start", CMD_SUBGHZ_RX_START, b""),
                                       ("get RSSI", CMD_SUBGHZ_GET_RSSI, b"")):
                f = link.request(cmd, payload)
                r.check(f"CC1101 absent: {name} -> NACK no hardware",
                        is_nack(f, cmd, NACK_NO_HARDWARE), describe(f))
        if has_nrf24:
            f = link.request(CMD_NRF24_CONFIG, bytes([76, 0xE7, 0xE7, 0xE7, 0xE7, 0xE7]))
            r.check("nRF24 config -> ACK", is_ack(f, CMD_NRF24_CONFIG), describe(f))
            f = link.request(CMD_NRF24_SNIFF_START)
            r.check("nRF24 sniff start -> ACK", is_ack(f, CMD_NRF24_SNIFF_START), describe(f))
            f = link.request(CMD_NRF24_SNIFF_STOP)
            r.check("nRF24 sniff stop -> ACK", is_ack(f, CMD_NRF24_SNIFF_STOP), describe(f))
        else:
            for name, cmd, payload in (("sniff start", CMD_NRF24_SNIFF_START, b""),
                                       ("set channel", CMD_NRF24_SET_CHANNEL, b"\x4c"),
                                       ("set address", CMD_NRF24_SET_ADDRESS, b"\xe7" * 5)):
                f = link.request(cmd, payload)
                r.check(f"nRF24 absent: {name} -> NACK no hardware",
                        is_nack(f, cmd, NACK_NO_HARDWARE), describe(f))

    print("WiFi scan")
    f = link.request(CMD_WIFI_SET_CHANNEL, b"\x06")
    r.check("monitor channel 6 -> ACK", is_ack(f, CMD_WIFI_SET_CHANNEL), describe(f))
    f = link.request(CMD_WIFI_SET_CHANNEL, b"\x0e")
    r.check("monitor channel 14 -> NACK invalid param",
            is_nack(f, CMD_WIFI_SET_CHANNEL, NACK_INVALID_PARAM), describe(f))
    f = link.request(CMD_WIFI_SET_CHANNEL, b"\xc8")
    r.check("monitor channel 200 -> NACK invalid param",
            is_nack(f, CMD_WIFI_SET_CHANNEL, NACK_INVALID_PARAM), describe(f))
    f = link.request(CMD_WIFI_SET_CHANNEL, b"\x00")
    r.check("monitor channel 0 (hop) -> ACK", is_ack(f, CMD_WIFI_SET_CHANNEL), describe(f))

    link.stream = []
    t0 = time.monotonic()
    f = link.request(CMD_WIFI_SCAN_START, scan_params(probes=True, deauths=True))
    r.check("scan start -> ACK", is_ack(f, CMD_WIFI_SCAN_START), describe(f))
    # The scan runs in the background: commands sent while it is in progress
    # must be answered within the Flipper's 1 s command timeout.
    time.sleep(1.0)
    tp = time.monotonic()
    f = link.request(CMD_PING, timeout=1.0)
    r.check("PING answered during a running scan (< 1 s)", is_ack(f, CMD_PING),
            f"{time.monotonic() - tp:.2f} s" if f else describe(f))
    f = link.request(CMD_GET_INFO, timeout=1.0)
    r.check("GET_INFO answered during a running scan", f is not None and f[0] == RESP_INFO)
    frames = link.collect(40, until=RESP_WIFI_SCAN_DONE)
    t_first = time.monotonic() - t0
    nets = []
    dual_band = False
    if r.check("first scan completes (SCAN_DONE)", scan_done(frames), f"{t_first:.1f} s"):
        nets, badn = parse_networks(frames)
        r.check("network records are 45 bytes", badn == 0, f"{badn} malformed")
        r.check("at least one network found", len(nets) > 0, f"{len(nets)} networks")
        b24 = [n for n in nets if 1 <= n["channel"] <= 14]
        b5 = [n for n in nets if 36 <= n["channel"] <= 177]
        dual_band = len(b5) > 0 or bool(caps & CAP_WIFI_5GHZ)
        if b5:
            r.check("5 GHz networks found -> capability WIFI_5GHZ is set", bool(caps & CAP_WIFI_5GHZ),
                    f"caps=0x{caps:06X}")
        print(f"         {len(b24)} on 2.4 GHz, {len(b5)} on 5 GHz, "
              f"{sum(n['hidden'] for n in nets)} hidden")
        r.check("channels are valid", len(b24) + len(b5) == len(nets),
                str(sorted({n['channel'] for n in nets})))
        r.check("RSSI values are plausible (-100..-10 dBm)", all(-100 <= n["rssi"] <= -10 for n in nets))
        r.check("BSSIDs are not all-zero", all(n["bssid"] != "00:00:00:00:00:00" for n in nets))
        r.check("hidden flag matches empty SSID", all(bool(n["hidden"]) == (n["ssid"] == "") for n in nets))
        r.check("security values are known protocol codes", all(n["security"] in SECURITY for n in nets),
                str(sorted({n['security'] for n in nets})))
        if args.show_networks:
            for n in sorted(nets, key=lambda n: -n["rssi"]):
                print(f"         {n['rssi']:4d} dBm ch {n['channel']:3d} {SECURITY.get(n['security'], '?'):9s} "
                      f"{n['bssid']} {n['ssid'] or '<hidden>'}")

    else:
        # No SCAN_DONE: every later WiFi check would wait out its own timeout (minutes in
        # all) and fail for the same reason. Say what was seen and move on.
        heard = sorted({c for c, _ in frames})
        print("         no completed SCAN_DONE; record types received meanwhile: "
              + (", ".join(f"0x{c:02X}" for c in heard) if heard else "none"))
        failed = scan_failures(frames)
        if failed:
            print("         the firmware reported failed scans: "
                  + ", ".join(SCAN_STATUS.get(s, f"status {s}") for s in failed))
        else:
            print("         no failure status either: firmware without the SCAN_DONE status")
            print("         byte, or the board stopped answering")
    first_scan_ok = scan_done(frames)

    # The Flipper sends SCAN_START once and expects repeated scans. Between
    # scans the firmware monitors for probe requests and deauth frames.
    t1 = time.monotonic()
    frames = link.collect(50, until=RESP_WIFI_SCAN_DONE) if first_scan_ok else []
    nets2, _ = parse_networks(frames)
    r.check("scan repeats without a new command", scan_done(frames) and len(nets2) > 0,
            f"second result after {time.monotonic() - t1:.1f} s" if first_scan_ok else "skipped: first scan did not complete")
    probes = [p for c, p in frames if c == RESP_WIFI_PROBE]
    deauths = [p for c, p in frames if c == RESP_WIFI_DEAUTH]
    print(f"         monitor between scans: {len(probes)} probe requests, {len(deauths)} deauth records")
    r.check("probe-request records are 45 bytes", all(len(p) == 45 for p in probes))
    r.check("deauth records are 18 bytes", all(len(p) == 18 for p in deauths))
    # Hopping covers 2.4 GHz 1-13 and, on a dual-band chip, WIFI_MON_5G_HOP
    hop = set(range(1, 14)) | ({36, 40, 44, 48, 149, 153, 157, 161, 165} if dual_band else set())
    r.check("probe-request channels are on the hop list while hopping",
            all(struct.unpack(PROBE_FMT, p)[3] in hop for p in probes if len(p) == 45),
            str(sorted({struct.unpack(PROBE_FMT, p)[3] for p in probes if len(p) == 45})))

    f = link.request(CMD_WIFI_SCAN_STOP)
    r.check("scan stop -> ACK", is_ack(f, CMD_WIFI_SCAN_STOP), describe(f))
    r.check("line goes quiet after scan stop", link.drain(0.5))
    link.stream = []
    r.check("no scan / monitor traffic for 9 s after stop", link.recv(9) is None)

    if nets:
        strongest = max(n["rssi"] for n in nets)
        thr = max(strongest - 15, -90)
        f = link.request(CMD_WIFI_SCAN_START, scan_params(rssi_threshold=thr))
        frames = link.collect(40, until=RESP_WIFI_SCAN_DONE)
        got, _ = parse_networks(frames)
        ok = is_ack(f, CMD_WIFI_SCAN_START) and scan_done(frames) and all(n["rssi"] >= thr for n in got)
        r.check(f"RSSI threshold {thr} dBm is honoured", ok, f"{len(got)} networks")
        f = link.request(CMD_WIFI_SCAN_STOP)
        r.check("scan stop -> ACK", is_ack(f, CMD_WIFI_SCAN_STOP), describe(f))
        link.drain(0.5)
        link.stream = []

        f = link.request(CMD_WIFI_SCAN_START, scan_params(mode=0, detect_hidden=False))
        frames = link.collect(60, until=RESP_WIFI_SCAN_DONE)
        got, _ = parse_networks(frames)
        r.check("passive scan (mode 0, no hidden) returns networks",
                is_ack(f, CMD_WIFI_SCAN_START) and scan_done(frames) and len(got) > 0,
                f"{len(got)} networks")
        f = link.request(CMD_WIFI_SCAN_STOP)
        r.check("scan stop -> ACK", is_ack(f, CMD_WIFI_SCAN_STOP), describe(f))
        link.drain(0.5)
        link.stream = []

    print("WiFi monitor on a fixed channel")
    f = link.request(CMD_WIFI_SET_CHANNEL, b"\x24")
    if dual_band:
        r.check("monitor channel 36 -> ACK (dual-band board)", is_ack(f, CMD_WIFI_SET_CHANNEL), describe(f))
    else:
        r.check("monitor channel 36 -> ACK, or NACK invalid param on a 2.4 GHz board",
                is_ack(f, CMD_WIFI_SET_CHANNEL) or is_nack(f, CMD_WIFI_SET_CHANNEL, NACK_INVALID_PARAM),
                describe(f))
    mon_ch = 36 if is_ack(f, CMD_WIFI_SET_CHANNEL) else 6
    if dual_band:
        f = link.request(CMD_WIFI_SET_CHANNEL, bytes([37]))
        r.check("monitor channel 37 (not a 5 GHz channel) -> NACK invalid param",
                is_nack(f, CMD_WIFI_SET_CHANNEL, NACK_INVALID_PARAM), describe(f))
    f = link.request(CMD_WIFI_SCAN_START, scan_params(mode=2, channel=mon_ch))
    r.check(f"monitor mode on channel {mon_ch} -> ACK", is_ack(f, CMD_WIFI_SCAN_START), describe(f))
    frames = link.collect(40 if first_scan_ok else 5, until=RESP_WIFI_SCAN_DONE)
    frames += link.collect(4.5)  # the monitor runs in the gap after a scan
    probes = [struct.unpack(PROBE_FMT, p) for c, p in frames if c == RESP_WIFI_PROBE and len(p) == 45]
    chans = sorted({p[3] for p in probes})
    print(f"         {len(probes)} probe requests heard, channels {chans}")
    # A receiver also hears strong frames from the neighbouring channel
    r.check(f"probe requests come from channel {mon_ch} (or its neighbours)",
            all(abs(c - mon_ch) <= 4 for c in chans), str(chans))
    f = link.request(CMD_WIFI_PROBE, bytes([33]) + b"x" * 33)
    r.check("WIFI_PROBE with a 33-byte SSID -> NACK invalid param",
            is_nack(f, CMD_WIFI_PROBE, NACK_INVALID_PARAM), describe(f))
    f = link.request(CMD_WIFI_PROBE, bytes([8]) + b"abc")
    r.check("WIFI_PROBE with a truncated SSID -> NACK invalid param",
            is_nack(f, CMD_WIFI_PROBE, NACK_INVALID_PARAM), describe(f))
    if args.active:
        # Deterministic: a scan is running (restarted 1 s ago; a scan takes 3-12 s), so
        # the firmware must stop it to transmit and answer within the Flipper's 1 s wait.
        link.request(CMD_WIFI_SCAN_START, scan_params(mode=2, channel=mon_ch))
        time.sleep(1.0)
        f = link.request(CMD_WIFI_PROBE, b"\x00", timeout=1.0)
        r.check("WIFI_PROBE wildcard during a running scan -> ACK within 1 s (one probe request sent)",
                is_ack(f, CMD_WIFI_PROBE), describe(f))
    f = link.request(CMD_WIFI_SCAN_STOP)
    r.check("scan stop -> ACK", is_ack(f, CMD_WIFI_SCAN_STOP), describe(f))
    f = link.request(CMD_WIFI_SET_CHANNEL, b"\x00")
    r.check("monitor channel back to hop -> ACK", is_ack(f, CMD_WIFI_SET_CHANNEL), describe(f))
    link.drain(0.5)
    link.stream = []

    print("BLE scan")
    if has_ble:
        f = link.request(CMD_BLE_SCAN_START, b"\x02")
        r.check("scan start with mode 2 -> NACK invalid param",
                is_nack(f, CMD_BLE_SCAN_START, NACK_INVALID_PARAM), describe(f))
        ble_burst(link, r, "passive")
        r.check("no BLE traffic after the burst", link.recv(3) is None)

        f = link.request(CMD_BLE_SCAN_START)
        r.check("second burst -> ACK", is_ack(f, CMD_BLE_SCAN_START), describe(f))
        time.sleep(2)
        f = link.request(CMD_BLE_SCAN_STOP)
        r.check("scan stop mid-burst -> ACK", is_ack(f, CMD_BLE_SCAN_STOP), describe(f))
        link.drain(0.5)
        link.stream = []
        r.check("no records and no SCAN_DONE after stop", link.recv(8) is None)

        # WiFi and BLE share the radio: both must still deliver
        f = link.request(CMD_WIFI_SCAN_START, scan_params())
        r.check("WiFi scan start (with BLE to follow) -> ACK", is_ack(f, CMD_WIFI_SCAN_START), describe(f))
        f = link.request(CMD_BLE_SCAN_START)
        r.check("BLE burst during a WiFi scan -> ACK", is_ack(f, CMD_BLE_SCAN_START), describe(f))
        frames = link.collect(45 if first_scan_ok else 5, until=RESP_WIFI_SCAN_DONE)
        frames += link.collect(10, until=RESP_BLE_SCAN_DONE)
        got, _ = parse_networks(frames)
        devs, badb, done = parse_ble(frames)
        r.check("WiFi scan completes alongside BLE", scan_done(frames) and len(got) > 0,
                f"{len(got)} networks")
        r.check("BLE burst completes alongside WiFi", done is not None and badb == 0 and len(devs) > 0,
                f"{len(devs)} records")
        f = link.request(CMD_WIFI_SCAN_STOP)
        r.check("scan stop -> ACK", is_ack(f, CMD_WIFI_SCAN_STOP), describe(f))
        link.request(CMD_BLE_SCAN_STOP)
        link.drain(0.5)
        link.stream = []

        if args.active:
            ble_burst(link, r, "active", b"\x01", expect_active=True)
            f = link.request(CMD_BLE_SCAN_STOP)
            r.check("scan stop (closes the active window) -> ACK", is_ack(f, CMD_BLE_SCAN_STOP), describe(f))
    else:
        f = link.request(CMD_BLE_SCAN_START)
        r.check("no BLE capability: scan start -> NACK no hardware",
                is_nack(f, CMD_BLE_SCAN_START, NACK_NO_HARDWARE), describe(f))

    if not args.skip_reset:
        print("Reset")
        f = link.request(CMD_RESET)
        r.check("RESET -> ACK", is_ack(f, CMD_RESET), describe(f))
        link.close()
        back = False
        end = time.monotonic() + 20
        while time.monotonic() < end and not back:
            time.sleep(1.0)
            try:
                link.open()
                back = link.sync(5)
            except (serial.SerialException, OSError):
                link.close()
        r.check("firmware answers again after reset", back)
        if back:
            f = link.request(CMD_GET_INFO)
            r.check("GET_INFO after reset", f is not None and f[0] == RESP_INFO)

    link.close()
    print(f"\n{r.passed} passed, {r.failed} failed")
    return 0 if r.failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
