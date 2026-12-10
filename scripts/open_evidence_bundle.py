#!/usr/bin/env python3
"""Open and verify a Flock-You evidence bundle (.fyeb) without the app.

Needs Python 3.8+ and the "cryptography" package:

    python3 -m pip install cryptography
    python3 open_evidence_bundle.py bundle.fyeb            # asks for the passphrase
    python3 open_evidence_bundle.py bundle.fyeb -o outdir  # choose where to unpack
    python3 open_evidence_bundle.py bundle.fyeb --info     # show the header only

It works offline and sends nothing anywhere. The format is described in
docs/EVIDENCE_BUNDLE_FORMAT.md; in short (integers big-endian):

    0   4  magic "FYEB"
    4   1  format version (1)
    5   1  KDF id (1 = PBKDF2-HMAC-SHA256)
    6   4  PBKDF2 iteration count
    10 16  salt
    26 12  AES-GCM nonce
    38  n  AES-256-GCM ciphertext of a ZIP archive, followed by the 16-byte tag

    key = PBKDF2-HMAC-SHA256(passphrase as UTF-8, salt, iterations, 32 bytes)
    the 38 header bytes are the GCM associated data

The ZIP holds manifest.json, listing every other member with its size and SHA-256.
"""

import argparse
import getpass
import hashlib
import io
import json
import os
import re
import struct
import sys
import zipfile

MAGIC = b"FYEB"
HEADER_LENGTH = 38
TAG_LENGTH = 16
MIN_ITERATIONS = 100_000
MAX_ITERATIONS = 10_000_000
MAX_TOTAL_BYTES = 128 * 1024 * 1024
MAX_MEMBERS = 64
SAFE_NAME = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,99}$")


class BundleError(Exception):
    pass


def parse_header(data):
    if len(data) < len(MAGIC) or data[:4] != MAGIC:
        raise BundleError("not a Flock-You evidence bundle (wrong magic)")
    if len(data) < HEADER_LENGTH + TAG_LENGTH:
        raise BundleError("file is incomplete")
    version, kdf, iterations = struct.unpack(">BBI", data[4:10])
    if version != 1 or kdf != 1:
        raise BundleError("unsupported format version %d / KDF %d" % (version, kdf))
    if not MIN_ITERATIONS <= iterations <= MAX_ITERATIONS:
        raise BundleError("header is damaged or was altered (iteration count %d)" % iterations)
    return {"version": version, "kdf": kdf, "iterations": iterations, "salt": data[10:26], "nonce": data[26:38]}


def decrypt(data, passphrase):
    """Return the ZIP bytes. Raises BundleError on a wrong passphrase or a modified file."""
    try:
        from cryptography.exceptions import InvalidTag
        from cryptography.hazmat.primitives import hashes
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM
        from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC
    except ImportError:
        raise BundleError('the "cryptography" package is missing: python3 -m pip install cryptography')

    header = parse_header(data)
    kdf = PBKDF2HMAC(algorithm=hashes.SHA256(), length=32, salt=header["salt"], iterations=header["iterations"])
    key = kdf.derive(passphrase.encode("utf-8"))
    try:
        return AESGCM(key).decrypt(header["nonce"], data[HEADER_LENGTH:], data[:HEADER_LENGTH])
    except InvalidTag:
        raise BundleError("wrong passphrase, or the file was modified or damaged")


def read_members(zip_bytes):
    members = {}
    total = 0
    try:
        with zipfile.ZipFile(io.BytesIO(zip_bytes)) as archive:
            infos = archive.infolist()
            if len(infos) > MAX_MEMBERS:
                raise BundleError("bundle has too many members")
            for info in infos:
                if not SAFE_NAME.match(info.filename) or info.filename in members:
                    raise BundleError("unsafe or duplicate member name in bundle: %r" % info.filename)
                total += info.file_size
                if total > MAX_TOTAL_BYTES:
                    raise BundleError("bundle is too large")
                members[info.filename] = archive.read(info)
    except zipfile.BadZipFile:
        raise BundleError("decrypted content is not a ZIP archive")
    return members


def verify(members):
    """Return (manifest, [(name, status)]). status is OK, HASH_MISMATCH, MISSING or NOT_IN_MANIFEST."""
    if "manifest.json" not in members:
        raise BundleError("bundle has no manifest.json")
    try:
        manifest = json.loads(members["manifest.json"].decode("utf-8"))
        listed = [(m["name"], int(m["size"]), m["sha256"].lower()) for m in manifest["members"]]
    except (ValueError, KeyError, TypeError, AttributeError):
        raise BundleError("manifest.json is damaged")
    if manifest.get("format") != "flockyou-evidence-bundle":
        raise BundleError("manifest.json is not a Flock-You evidence bundle manifest")

    results = []
    for name, size, sha256 in listed:
        content = members.get(name)
        if content is None:
            results.append((name, "MISSING"))
        elif len(content) != size or hashlib.sha256(content).hexdigest() != sha256:
            results.append((name, "HASH_MISMATCH"))
        else:
            results.append((name, "OK"))
    known = {name for name, _, _ in listed}
    for name in members:
        if name != "manifest.json" and name not in known:
            results.append((name, "NOT_IN_MANIFEST"))
    return manifest, results


def main(argv=None):
    parser = argparse.ArgumentParser(description="Open and verify a Flock-You evidence bundle (.fyeb).")
    parser.add_argument("bundle", help="path to the .fyeb file")
    parser.add_argument("-o", "--output", help="directory to unpack into (default: <bundle name>_contents)")
    parser.add_argument("--info", action="store_true", help="print the header and exit; no passphrase needed")
    parser.add_argument("--verify-only", action="store_true", help="decrypt and verify but write nothing")
    args = parser.parse_args(argv)

    try:
        with open(args.bundle, "rb") as handle:
            data = handle.read()
        header = parse_header(data)
        if args.info:
            print("Flock-You evidence bundle, format version %d" % header["version"])
            print("KDF: PBKDF2-HMAC-SHA256, %d iterations" % header["iterations"])
            print("Salt: %s" % header["salt"].hex())
            print("Encrypted payload: %d bytes" % (len(data) - HEADER_LENGTH - TAG_LENGTH))
            print("SHA-256 of the whole file: %s" % hashlib.sha256(data).hexdigest())
            return 0

        passphrase = os.environ.get("FYEB_PASSPHRASE") or getpass.getpass("Passphrase: ")
        members = read_members(decrypt(data, passphrase))
        manifest, results = verify(members)
    except BundleError as error:
        print("Error: %s" % error, file=sys.stderr)
        return 2
    except OSError as error:
        print("Error: %s" % error, file=sys.stderr)
        return 2

    print("Decrypted. The file is authentic: it is exactly what was encrypted with this passphrase.")
    print("Bundle created (UTC): %s" % manifest.get("createdUtc", "unknown"))
    intact = True
    for name, status in results:
        print("  %-16s %s" % (status, name))
        intact = intact and status == "OK"
    print("All members match the manifest." if intact else "WARNING: the content does not match the manifest.")

    if not args.verify_only:
        output = args.output or (os.path.splitext(args.bundle)[0] + "_contents")
        os.makedirs(output, exist_ok=True)
        for name, content in members.items():
            # Names were checked against SAFE_NAME, so they cannot leave the output directory.
            with open(os.path.join(output, name), "wb") as handle:
                handle.write(content)
        print("Unpacked %d files to %s (open report.html in a browser; start with README.txt)" % (len(members), output))
    return 0 if intact else 1


if __name__ == "__main__":
    sys.exit(main())
