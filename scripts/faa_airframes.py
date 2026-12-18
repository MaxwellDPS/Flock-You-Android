#!/usr/bin/env python3
"""Builds the bundled US aircraft registry (app/src/main/assets/faa_airframes.bin).

Dev-time only; the app never downloads anything. Input is the FAA Releasable Aircraft
Database (public domain US government data):

    https://registry.faa.gov/database/ReleasableAircraft.zip

Every aircraft of MASTER.txt that has a Mode S code becomes one record: registration mark,
registrant (name and other names, city, state, country, registrant type), serial number,
year, make and model (ACFTREF.txt), engine (ENGINE.txt), type of aircraft and engine,
airworthiness class, certificate issue month and status code. The street address and ZIP
code of the registrant are left out. Fields and codes are those of the FAA's description of
the files, "Aircraft Registration Master File" (https://registry.faa.gov/database/ardata.pdf).
Owners can have their name withheld from the public file (49 U.S.C. 44114(b)); such records
come with an empty name and stay that way.

File format, version 1 (all integers big-endian), read by
app/src/main/java/com/flockyou/adsb/airframe/FaaAirframeDb.kt:

    header, 48 bytes
        0   "FYAF"
        4   u16 version (1)
        6   u16 record size (28)
        8   u32 record count
        12  u32 offset of the records
        16  u32 offset of the name pool
        20  u32 offset of the serial pool
        24  u32 offset of the model table
        28  u32 offset of the engine table
        32  u32 offset of the place table
        36  u32 offset of the meta text, 40 u32 its length ("key: value" lines, UTF-8)
        44  u32 file length
    records, sorted by address, 28 bytes each
        0   u24 Mode S address
        3   5 bytes N-number without the N, ASCII, space padded
        8   u24 offset into the name pool (0xFFFFFF: no name)
        11  u24 offset into the serial pool (0xFFFFFF: none)
        14  u16 model index, 16 u16 engine index, 18 u16 place index (0xFFFF: none)
        20  u8  year manufactured minus 1900 (0: unknown)
        21  u8  high nibble: type aircraft (index into "?123456789HO"), low nibble: type registrant
        22  u8  type engine (255: unknown)
        23  u16 certificate issue month, (year - 1900) * 12 + month (0: unknown)
        25  u8  bit 0: fractional ownership; bits 4-7: airworthiness class digit (0: none)
        26  2 bytes status code, ASCII, space padded
    name pool:   entries of u16 length + UTF-8 "NAME" or "NAME\\x1fOTHER NAME\\x1f..."
    serial pool: entries of u8 length + UTF-8
    tables (model, engine, place): u32 count, (count + 1) u32 offsets into the data that
        follows them, then UTF-8 entries with \\x1f between the fields:
        model  "MFR, MODEL, engines, seats, weight class, cruise mph, category, builder code"
        engine "MFR, MODEL, horsepower, thrust lb"
        place  "CITY, STATE, COUNTRY"

Usage:
    python3 scripts/faa_airframes.py --zip ReleasableAircraft.zip --out app/src/main/assets/faa_airframes.bin
    python3 scripts/faa_airframes.py --db app/src/main/assets/faa_airframes.bin --lookup A00015
    python3 -m unittest scripts/test_faa_airframes.py

Normally run through `./gradlew updateLeAircraftDatabase`, which downloads the zip first.
Python standard library only.
"""

import argparse
import csv
import datetime
import hashlib
import io
import struct
import sys
import zipfile

SOURCE_URL = "https://registry.faa.gov/database/ReleasableAircraft.zip"
MAGIC = b"FYAF"
VERSION = 1
RECORD_SIZE = 28
HEADER_SIZE = 48
NONE24 = 0xFFFFFF
NONE16 = 0xFFFF
SEP = "\x1f"
TYPE_AIRCRAFT_CODES = "?123456789HO"


def clean(value):
    """Field as shown: trimmed, inner runs of spaces folded, control characters removed."""
    return " ".join("".join(ch for ch in (value or "") if ch >= " " and ch != "\x7f").split())


def read_table(zf, name):
    """Rows of a comma-delimited FAA file as dicts keyed by the trimmed column names."""
    member = next((n for n in zf.namelist() if n.upper().endswith(name)), None)
    if member is None:
        raise SystemExit(f"{name} not found in the zip")
    with zf.open(member) as raw:
        reader = csv.reader(io.TextIOWrapper(raw, encoding="utf-8-sig", errors="replace"))
        header = [column.strip() for column in next(reader)]
        for row in reader:
            if len(row) < len(header) - 1:
                continue
            yield dict(zip(header, row))


def to_int(value, limit):
    try:
        number = int(clean(value))
    except ValueError:
        return 0
    return number if 0 < number <= limit else 0


class Pool:
    """Length-prefixed strings, each stored once."""

    def __init__(self, length_format, max_length):
        self.data = bytearray()
        self.offsets = {}
        self.length_format = length_format
        self.max_length = max_length

    def add(self, text):
        if not text:
            return NONE24
        known = self.offsets.get(text)
        if known is not None:
            return known
        encoded = text.encode("utf-8")[: self.max_length]
        offset = len(self.data)
        if offset >= NONE24:
            raise SystemExit("string pool over 16 MB: the record format needs a wider offset")
        self.data += struct.pack(self.length_format, len(encoded)) + encoded
        self.offsets[text] = offset
        return offset


class Table:
    """Indexed strings, each stored once, in order of first use."""

    def __init__(self):
        self.entries = []
        self.index = {}

    def add(self, text):
        if not text.replace(SEP, ""):
            return NONE16
        known = self.index.get(text)
        if known is not None:
            return known
        number = len(self.entries)
        if number >= NONE16:
            raise SystemExit("table over 65,534 entries: the record format needs a wider index")
        self.entries.append(text)
        self.index[text] = number
        return number

    def encode(self):
        data = bytearray()
        offsets = []
        for entry in self.entries:
            offsets.append(len(data))
            data += entry.encode("utf-8")
        offsets.append(len(data))
        return struct.pack(">I", len(self.entries)) + b"".join(struct.pack(">I", o) for o in offsets) + bytes(data)


def month_of(date):
    """YYYYMMDD -> (year - 1900) * 12 + month, 0 when not a plausible date."""
    date = clean(date)
    if len(date) != 8 or not date.isdigit():
        return 0
    year, month = int(date[:4]), int(date[4:6])
    if not (1900 <= year <= 2155 and 1 <= month <= 12):
        return 0
    return (year - 1900) * 12 + month


def build(zf, sha256, downloaded):
    """The file as bytes, and counts for the report."""
    models = {}
    for row in read_table(zf, "ACFTREF.TXT"):
        code = clean(row.get("CODE"))
        if code:
            models[code] = SEP.join([
                clean(row.get("MFR")), clean(row.get("MODEL")),
                str(to_int(row.get("NO-ENG"), 99) or ""), str(to_int(row.get("NO-SEATS"), 999) or ""),
                clean(row.get("AC-WEIGHT")).upper().replace("CLASS", "").strip(),
                str(to_int(row.get("SPEED"), 9999) or ""),
                clean(row.get("AC-CAT")), clean(row.get("BUILD-CERT-IND")),
            ])
    engines = {}
    for row in read_table(zf, "ENGINE.TXT"):
        code = clean(row.get("CODE"))
        mfr, model = clean(row.get("MFR")), clean(row.get("MODEL"))
        # Code 00000 is "NONE NONE": an aircraft without an engine, not an engine called NONE
        if code and (mfr, model) != ("NONE", "NONE"):
            engines[code] = SEP.join([
                mfr, model, str(to_int(row.get("HORSEPOWER"), 999999) or ""), str(to_int(row.get("THRUST"), 9999999) or ""),
            ])

    names = Pool(">H", 600)
    serials = Pool(">B", 60)
    model_table, engine_table, place_table = Table(), Table(), Table()
    records = {}
    counts = {"rows": 0, "no_address": 0, "duplicate": 0, "no_name": 0, "no_model": 0}
    for row in read_table(zf, "MASTER.TXT"):
        counts["rows"] += 1
        hex_code = clean(row.get("MODE S CODE HEX")).upper()
        try:
            icao = int(hex_code, 16) if len(hex_code) == 6 else 0
        except ValueError:
            icao = 0
        n_number = clean(row.get("N-NUMBER")).upper()
        if not icao or not n_number or len(n_number) > 5 or not n_number.isascii() or not n_number.isalnum():
            counts["no_address"] += 1
            continue
        if icao in records:
            counts["duplicate"] += 1
            continue
        name = clean(row.get("NAME"))
        others = [clean(row.get(f"OTHER NAMES({i})")) for i in range(1, 6)]
        name_text = SEP.join([name] + [o for o in others if o]) if name or any(others) else ""
        if not name_text:
            counts["no_name"] += 1
        model = models.get(clean(row.get("MFR MDL CODE")), "")
        if not model:
            counts["no_model"] += 1
        type_aircraft = TYPE_AIRCRAFT_CODES.find(clean(row.get("TYPE AIRCRAFT")).upper() or "?")
        registrant_type = to_int(row.get("TYPE REGISTRANT"), 9)
        engine_type = clean(row.get("TYPE ENGINE"))
        year = to_int(row.get("YEAR MFR"), 2155)
        certification = clean(row.get("CERTIFICATION"))
        cert_class = int(certification[0]) if certification[:1].isdigit() else 0
        fractional = clean(row.get("FRACT OWNER")).upper() == "Y"
        status = clean(row.get("STATUS CODE")).upper()[:2]
        records[icao] = struct.pack(
            ">3s5s3s3sHHHBBBHB2s",
            icao.to_bytes(3, "big"),
            n_number.ljust(5).encode("ascii"),
            names.add(name_text).to_bytes(3, "big"),
            serials.add(clean(row.get("SERIAL NUMBER"))).to_bytes(3, "big"),
            model_table.add(model),
            engine_table.add(engines.get(clean(row.get("ENG MFR MDL")), "")),
            place_table.add(SEP.join([clean(row.get("CITY")), clean(row.get("STATE")), clean(row.get("COUNTRY"))])),
            year - 1900 if 1900 < year <= 2155 else 0,
            (max(type_aircraft, 0) << 4) | registrant_type,
            int(engine_type) if engine_type.isdigit() and int(engine_type) < 255 else 255,
            month_of(row.get("CERT ISSUE DATE")),
            (cert_class << 4) | (1 if fractional else 0),
            (status if status.isascii() else "").ljust(2).encode("ascii"),
        )

    meta = "".join(f"{key}: {value}\n" for key, value in [
        ("source", SOURCE_URL),
        ("downloaded", downloaded),
        ("sha256", sha256),
        ("entries", len(records)),
        ("generator", "scripts/faa_airframes.py"),
    ]).encode("utf-8")
    body = b"".join(records[icao] for icao in sorted(records))
    sections = [body, bytes(names.data), bytes(serials.data), model_table.encode(), engine_table.encode(),
                place_table.encode(), meta]
    offsets = []
    position = HEADER_SIZE
    for section in sections:
        offsets.append(position)
        position += len(section)
    header = struct.pack(">4sHHI", MAGIC, VERSION, RECORD_SIZE, len(records)) + struct.pack(
        ">9I", *offsets, len(meta), position)
    assert len(header) == HEADER_SIZE and len(body) == RECORD_SIZE * len(records)
    counts.update(entries=len(records), names=len(names.offsets), models=len(model_table.entries),
                  engines=len(engine_table.entries), places=len(place_table.entries), bytes=position)
    return header + b"".join(sections), counts


# ----------------------------------------------------------------------------------------
# Reader: the format read back, for the tests and for spot checks (--lookup)
# ----------------------------------------------------------------------------------------

def _table_entry(data, table_offset, index):
    if index == NONE16:
        return []
    count = struct.unpack_from(">I", data, table_offset)[0]
    if index >= count:
        return []
    start, end = struct.unpack_from(">2I", data, table_offset + 4 + 4 * index)
    base = table_offset + 4 + 4 * (count + 1)
    return data[base + start:base + end].decode("utf-8").split(SEP)


def lookup(data, icao):
    """The record of [icao] as a dict, or None."""
    magic, version, record_size, count = struct.unpack_from(">4sHHI", data, 0)
    if magic != MAGIC or version != VERSION or record_size != RECORD_SIZE:
        raise ValueError("not a version 1 airframe file")
    rec_off, name_off, serial_off, model_off, engine_off, place_off, meta_off, meta_len, _ = struct.unpack_from(">9I", data, 12)
    low, high = 0, count - 1
    while low <= high:
        mid = (low + high) // 2
        at = rec_off + mid * RECORD_SIZE
        found = int.from_bytes(data[at:at + 3], "big")
        if found < icao:
            low = mid + 1
        elif found > icao:
            high = mid - 1
        else:
            (_, n_number, name, serial, model, engine, place, year, kinds, engine_type, cert_month, flags,
             status) = struct.unpack_from(">3s5s3s3sHHHBBBHB2s", data, at)
            name, serial = int.from_bytes(name, "big"), int.from_bytes(serial, "big")
            names = []
            if name != NONE24:
                length = struct.unpack_from(">H", data, name_off + name)[0]
                names = data[name_off + name + 2:name_off + name + 2 + length].decode("utf-8").split(SEP)
            serial_text = ""
            if serial != NONE24:
                length = data[serial_off + serial]
                serial_text = data[serial_off + serial + 1:serial_off + serial + 1 + length].decode("utf-8")
            return {
                "icao": f"{icao:06X}", "registration": "N" + n_number.decode("ascii").strip(), "names": names,
                "serial": serial_text, "model": _table_entry(data, model_off, model),
                "engine": _table_entry(data, engine_off, engine), "place": _table_entry(data, place_off, place),
                "year": year + 1900 if year else None, "type_aircraft": TYPE_AIRCRAFT_CODES[kinds >> 4],
                "type_registrant": kinds & 0xF, "type_engine": None if engine_type == 255 else engine_type,
                "cert_issued": f"{1900 + (cert_month - 1) // 12}-{(cert_month - 1) % 12 + 1:02d}" if cert_month else None,
                "cert_class": flags >> 4, "fractional": bool(flags & 1), "status": status.decode("ascii").strip(),
            }
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--zip", help="ReleasableAircraft.zip")
    parser.add_argument("--out", help="asset to write")
    parser.add_argument("--db", help="an existing asset, for --lookup")
    parser.add_argument("--lookup", help="print the record of this address (six hex digits)")
    args = parser.parse_args()

    if args.lookup:
        if not args.db:
            parser.error("--lookup needs --db")
        with open(args.db, "rb") as handle:
            print(lookup(handle.read(), int(args.lookup, 16)))
        return
    if not args.zip or not args.out:
        parser.error("--zip and --out are required")
    with open(args.zip, "rb") as handle:
        sha256 = hashlib.sha256(handle.read()).hexdigest()
    with zipfile.ZipFile(args.zip) as zf:
        data, counts = build(zf, sha256, datetime.date.today().isoformat())
    print("FAA airframes: " + ", ".join(f"{key} {value:,}" for key, value in counts.items()))
    # About 320,000 aircraft carry a Mode S code (December 2026): far fewer means a broken file
    if counts["entries"] < 200_000:
        sys.exit(f"only {counts['entries']} records: not writing {args.out}")
    with open(args.out, "wb") as handle:
        handle.write(data)


if __name__ == "__main__":
    main()
