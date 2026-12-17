#!/usr/bin/env python3
"""
Build, sign and check Flock-You signature packs. Format: docs/SIGNATURE_PACKS.md.

Needs only Python 3 and the `openssl` command line tool (no Python packages). Nothing here
touches the network.

    scripts/sigpack.py keygen publisher            # publisher.key.pem (secret) + publisher.pub.pem
    scripts/sigpack.py fingerprint publisher.pub.pem
    scripts/sigpack.py build docs/examples/example-pack.json --key publisher.key.pem -o example.sigpack
    scripts/sigpack.py build docs/examples/example-pack.json --unsigned -o example.sigpack
    scripts/sigpack.py verify example.sigpack --pub publisher.pub.pem

Signature: ECDSA P-256 / SHA-256 (DER) over  b"flockyou-sigpack/1\\n" + payload,  where the
payload is the pack JSON exactly as embedded (base64) in the output file.

Keep the private key offline. Give users the .pub.pem file (or its text) and, through a
separate channel, the fingerprint printed by `keygen` / `fingerprint`.
"""
import argparse
import base64
import datetime
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile

FORMAT = "flockyou-sigpack"
FORMAT_VERSION = 1
ALGORITHM = "ECDSA-P256-SHA256"
SIGNING_PREFIX = b"flockyou-sigpack/1\n"

MAX_FILE_BYTES = 512 * 1024
MAX_ENTRIES = 500
MAX_AIRCRAFT_ENTRIES = 5000
MAX_REGEX_ENTRIES = 200
MAX_PATTERN_LENGTH = 200
ENTRY_TYPES = {"ssid_regex", "ble_name_regex", "mac_oui", "ble_service_uuid", "ble_company_id", "icao_address"}
ICAO = re.compile(r"^[0-9A-Fa-f]{6}$")
THREAT_LEVELS = {"CRITICAL": (90, 100), "HIGH": (70, 89), "MEDIUM": (50, 69), "LOW": (30, 49), "INFO": (0, 29)}
PACK_ID = re.compile(r"^[a-z0-9][a-z0-9._-]{2,63}$")
MAC_PREFIX = re.compile(r"^([0-9A-Fa-f]{2}[:-]){2,5}[0-9A-Fa-f]{2}$")
UUID = re.compile(r"^([0-9a-fA-F]{4}|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$")
COMPANY_ID = re.compile(r"^(0[xX])?[0-9A-Fa-f]{1,4}$")


def die(message):
    sys.exit("error: " + message)


def openssl(*args, data=None):
    try:
        result = subprocess.run(["openssl", *args], input=data, capture_output=True)
    except FileNotFoundError:
        die("the openssl command line tool is required")
    if result.returncode != 0:
        die("openssl %s failed: %s" % (args[0], result.stderr.decode(errors="replace").strip()))
    return result.stdout


def public_der(pub_or_key_path, private=False):
    args = ["pkey", "-in", pub_or_key_path, "-pubout", "-outform", "DER"]
    if not private:
        args.insert(1, "-pubin")
    return openssl(*args)


def fingerprint(der):
    return hashlib.sha256(der).hexdigest()


def grouped(fp):
    fp = fp.upper()
    return " ".join(fp[i:i + 4] for i in range(0, len(fp), 4))


def lint(pack):
    """The checks the app applies that can be done here. The app remains the authority
    (it also runs its ReDoS checks on every regex and knows the DeviceType names)."""
    def need(obj, field, kind, where):
        if field not in obj:
            die("%s: '%s' is missing" % (where, field))
        if not isinstance(obj[field], kind) or isinstance(obj[field], bool):
            die("%s: '%s' has the wrong type" % (where, field))
        return obj[field]

    if not isinstance(pack, dict):
        die("the source must be a JSON object")
    if not PACK_ID.match(need(pack, "id", str, "pack")):
        die("pack: id must be 3-64 characters of a-z, 0-9, '.', '_' or '-'")
    for field in ("name", "author"):
        if not 1 <= len(need(pack, field, str, "pack").strip()) <= 80:
            die("pack: %s must be 1-80 characters" % field)
    if not 1 <= need(pack, "version", int, "pack") <= 1_000_000:
        die("pack: version must be between 1 and 1000000")
    try:
        datetime.date.fromisoformat(need(pack, "created", str, "pack"))
    except ValueError:
        die("pack: created must be a date like 2026-01-31")
    if "minAppVersion" in pack and need(pack, "minAppVersion", int, "pack") < 1:
        die("pack: minAppVersion must be 1 or higher")
    entries = need(pack, "entries", list, "pack")
    aircraft = sum(1 for e in entries if isinstance(e, dict) and str(e.get("type", "")).strip().lower() == "icao_address")
    if not entries or len(entries) - aircraft > MAX_ENTRIES:
        die("pack: 1 to %d entries are allowed (aircraft addresses counted apart)" % MAX_ENTRIES)
    if aircraft > MAX_AIRCRAFT_ENTRIES:
        die("pack: no more than %d aircraft addresses are allowed" % MAX_AIRCRAFT_ENTRIES)
    if "surveillance" in pack:
        if not isinstance(pack["surveillance"], bool):
            die("pack: surveillance must be true or false")
        if pack["surveillance"] and aircraft == 0:
            die("pack: surveillance marks an aircraft list, but the pack has no icao_address entries")
    regex_count = 0
    for number, entry in enumerate(entries, 1):
        where = "entry %d" % number
        if not isinstance(entry, dict):
            die(where + ": not an object")
        kind = need(entry, "type", str, where).strip().lower()
        if kind not in ENTRY_TYPES:
            die("%s: unknown type '%s' (use %s)" % (where, kind, ", ".join(sorted(ENTRY_TYPES))))
        pattern = need(entry, "pattern", str, where).strip()
        if kind == "icao_address":
            # An aircraft address: six hex digits; its level comes from the pack's surveillance mark
            if not ICAO.match(pattern) or pattern.upper() in ("000000", "FFFFFF"):
                die(where + ": an aircraft address is six hex digits, e.g. 3C6444")
            if entry.get("deviceType", "SURVEILLANCE_AIRCRAFT") != "SURVEILLANCE_AIRCRAFT":
                die(where + ": an icao_address entry's deviceType must be SURVEILLANCE_AIRCRAFT (or left out)")
            if "threatScore" in entry or "threatLevel" in entry:
                die(where + ": an icao_address entry has no threatScore or threatLevel (the pack's surveillance mark sets the level)")
            url = entry.get("sourceUrl")
            if url is not None and not (isinstance(url, str) and re.match(r"^https?://", url) and len(url) <= 300):
                die(where + ": sourceUrl must start with https:// or http:// (max 300 characters)")
            continue
        if not pattern or len(pattern) > MAX_PATTERN_LENGTH:
            die("%s: pattern must be 1-%d characters" % (where, MAX_PATTERN_LENGTH))
        if kind.endswith("_regex"):
            regex_count += 1
            if re.search(r"\\[1-9]|\\k<", pattern):
                die(where + ": backreferences are not allowed")
        elif kind == "mac_oui" and not MAC_PREFIX.match(pattern):
            die(where + ": use 3 to 6 hex octets like AA:BB:CC")
        elif kind == "ble_service_uuid" and not UUID.match(pattern):
            die(where + ": use a full UUID or a 4-digit hex short UUID")
        elif kind == "ble_company_id" and not COMPANY_ID.match(pattern):
            die(where + ": use a 16-bit company ID like 0x004C")
        if not re.match(r"^[A-Z][A-Z0-9_]*$", need(entry, "deviceType", str, where)):
            die(where + ": deviceType must be a DeviceType enum name, e.g. UNKNOWN_SURVEILLANCE")
        score = entry.get("threatScore")
        if score is not None and (not isinstance(score, int) or isinstance(score, bool) or not 0 <= score <= 100):
            die(where + ": threatScore must be an integer from 0 to 100")
        level = entry.get("threatLevel")
        if level is not None:
            if not isinstance(level, str) or level.upper() not in THREAT_LEVELS:
                die(where + ": threatLevel must be one of " + ", ".join(THREAT_LEVELS))
            low, high = THREAT_LEVELS[level.upper()]
            if score is not None and not low <= score <= high:
                die("%s: threatScore %d is outside %s (%d-%d)" % (where, score, level.upper(), low, high))
        url = entry.get("sourceUrl")
        if url is not None and not (isinstance(url, str) and re.match(r"^https?://", url) and len(url) <= 300):
            die(where + ": sourceUrl must start with https:// or http:// (max 300 characters)")
    if regex_count > MAX_REGEX_ENTRIES:
        die("pack: no more than %d regex entries are allowed" % MAX_REGEX_ENTRIES)


def cmd_keygen(args):
    key_path = args.name + ".key.pem"
    pub_path = args.name + ".pub.pem"
    for path in (key_path, pub_path):
        if os.path.exists(path):
            die(path + " already exists")
    pem = openssl("genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256")
    fd = os.open(key_path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "wb") as out:
        out.write(pem)
    openssl("pkey", "-in", key_path, "-pubout", "-out", pub_path)
    print("private key (keep secret, offline): " + key_path)
    print("public key (give to users):         " + pub_path)
    print("fingerprint (SHA-256):              " + grouped(fingerprint(public_der(pub_path))))


def cmd_fingerprint(args):
    print(grouped(fingerprint(public_der(args.pub))))


def cmd_build(args):
    if bool(args.key) == bool(args.unsigned):
        die("give either --key <private key> or --unsigned")
    with open(args.source, "rb") as source:
        raw = source.read()
    try:
        pack = json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as error:
        die("%s is not valid JSON: %s" % (args.source, error))
    lint(pack)
    payload = json.dumps(pack, ensure_ascii=False, separators=(",", ":"), sort_keys=True).encode("utf-8")
    envelope = {"format": FORMAT, "formatVersion": FORMAT_VERSION, "payload": base64.b64encode(payload).decode("ascii")}
    if args.key:
        with tempfile.NamedTemporaryFile(delete=False) as message:
            message.write(SIGNING_PREFIX + payload)
        try:
            signature = openssl("dgst", "-sha256", "-sign", args.key, message.name)
        finally:
            os.unlink(message.name)
        key_id = fingerprint(public_der(args.key, private=True))
        envelope["signature"] = {
            "algorithm": ALGORITHM,
            "keyId": key_id,
            "value": base64.b64encode(signature).decode("ascii"),
        }
    out = json.dumps(envelope, indent=2).encode("utf-8") + b"\n"
    if len(out) > MAX_FILE_BYTES:
        die("the pack is %d bytes; the app accepts at most %d" % (len(out), MAX_FILE_BYTES))
    with open(args.output, "wb") as target:
        target.write(out)
    print("wrote %s: %s v%d, %d entries, %s" % (
        args.output, pack["id"], pack["version"], len(pack["entries"]),
        "signed by " + grouped(key_id) if args.key else "UNSIGNED"))


def cmd_verify(args):
    with open(args.pack, "rb") as source:
        envelope = json.loads(source.read().decode("utf-8"))
    if envelope.get("format") != FORMAT:
        die("not a signature pack envelope")
    payload = base64.b64decode(envelope["payload"])
    lint(json.loads(payload.decode("utf-8")))
    signature = envelope.get("signature")
    if not signature:
        die("the pack is not signed")
    if signature.get("algorithm") != ALGORITHM:
        die("unsupported signature algorithm")
    with tempfile.NamedTemporaryFile(delete=False) as message, tempfile.NamedTemporaryFile(delete=False) as sig:
        message.write(SIGNING_PREFIX + payload)
        sig.write(base64.b64decode(signature["value"]))
    try:
        result = subprocess.run(
            ["openssl", "dgst", "-sha256", "-verify", args.pub, "-signature", sig.name, message.name],
            capture_output=True)
    finally:
        os.unlink(message.name)
        os.unlink(sig.name)
    if result.returncode != 0:
        die("signature does NOT verify with " + args.pub)
    print("signature OK, key " + grouped(fingerprint(public_der(args.pub))))


def main():
    parser = argparse.ArgumentParser(description="Build and sign Flock-You signature packs (offline).")
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("keygen", help="create an ECDSA P-256 key pair")
    p.add_argument("name", help="output prefix: <name>.key.pem and <name>.pub.pem")
    p.set_defaults(run=cmd_keygen)
    p = sub.add_parser("fingerprint", help="print the fingerprint the app shows for a public key")
    p.add_argument("pub")
    p.set_defaults(run=cmd_fingerprint)
    p = sub.add_parser("build", help="turn a pack source JSON into a .sigpack file")
    p.add_argument("source")
    p.add_argument("--key", help="private key (PEM) to sign with")
    p.add_argument("--unsigned", action="store_true", help="build without a signature")
    p.add_argument("-o", "--output", required=True)
    p.set_defaults(run=cmd_build)
    p = sub.add_parser("verify", help="check a .sigpack file against a public key")
    p.add_argument("pack")
    p.add_argument("--pub", required=True)
    p.set_defaults(run=cmd_verify)
    args = parser.parse_args()
    args.run(args)


if __name__ == "__main__":
    main()
