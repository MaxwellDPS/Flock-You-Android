#!/usr/bin/env python3
"""Builds the community part of the law-enforcement aircraft list
(app/src/main/assets/le_aircraft_community.csv).

Dev-time only; the app never downloads anything. Input is plane-alert-db, a list of
"interesting" aircraft kept by volunteers:

    https://github.com/sdr-enthusiasts/plane-alert-db   (plane-alert-db.csv)

License: Open Database License 1.0 (ODbL), contents under the Database Contents License 1.0
(the repository's LICENSE file). The asset written here is a database derived from it and is
offered under the same ODbL; the header of the asset and assets/licenses/NOTICE.md say so.

What it adds to the FAA list of scripts/le_aircraft.py:
- police aircraft registered outside the US (the FAA file has none);
- US aircraft the FAA names do not give away: registered to a company that others have
  documented as a front of the Department of Justice (the operator column says "(DOJ)"),
  or to an agency under a name no rule matches.

Rows kept (columns of plane-alert-db.csv: $ICAO, $Registration, $Operator, $Type,
$ICAO Type, #CMPG, tags, Category):
- COMMUNITY_POLICE: #CMPG is "Pol" (the database's police group).
- COMMUNITY_FEDERAL: the operator names a US federal law-enforcement body (FEDERAL below)
  and #CMPG is not "Mil".
Airlines flying immigration charters (category "Papers Please", #CMPG "Civ") are not kept:
an airliner overhead is not surveillance of the user.

A US address (A00001-AFFFFF) belongs to its N-number, and N-numbers are reassigned, so a
US row is checked against the current FAA file when --faa-zip is given (the gradle task
always gives it):
- not in the FAA file any more: dropped (deregistered);
- an agency row whose current registrant is neither a government nor matched by a rule of
  le_aircraft.py: dropped (sold: "NEW YORK POLICE DEPT" N206NY is now a company's);
- a front-company row whose current registrant does not carry the company name: dropped.
Rows for other countries cannot be checked this way and are kept as listed.

Usage:
    python3 scripts/le_aircraft_community.py --csv plane-alert-db.csv \\
        --faa-zip ReleasableAircraft.zip --out app/src/main/assets/le_aircraft_community.csv
Python standard library only.
"""

import argparse
import csv
import datetime
import hashlib
import os
import re
import sys
import zipfile
from collections import Counter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import le_aircraft as faa  # noqa: E402

SOURCE_URL = "https://raw.githubusercontent.com/sdr-enthusiasts/plane-alert-db/main/plane-alert-db.csv"
PROJECT_URL = "https://github.com/sdr-enthusiasts/plane-alert-db"

POLICE = "COMMUNITY_POLICE"
FEDERAL = "COMMUNITY_FEDERAL"

# Operator names of US federal law enforcement as the database writes them
# ("Department of Homeland Security", "US Customs and Border Protection",
# "National Aircraft Leasing (DOJ)", "US Marshals Service", "Department of Justice")
FEDERAL_OPERATOR = re.compile(
    r"\(DOJ\)|\bDepartment of Justice\b|\bHomeland Security\b|\bCustoms and Border\b|"
    r"\bMarshals Service\b|\bFederal Bureau of Investigation\b|\bDrug Enforcement\b|"
    r"\bImmigration and Customs\b|\bSecret Service\b",
    re.I,
)
FRONT = re.compile(r"\((DOJ)\)", re.I)
US_ADDRESS = re.compile(r"A[0-9A-F]{5}")


def clean(text):
    return faa.clean(text)


def rule_of(row):
    """The rule id for a plane-alert-db row, or None."""
    group = row.get("#CMPG", "").strip()
    if group == "Pol":
        return POLICE
    if group != "Mil" and FEDERAL_OPERATOR.search(row.get("$Operator", "")):
        return FEDERAL
    return None


def current_registrations(zip_path):
    """icao -> (registrant name, other names, TYPE REGISTRANT, type text) from the FAA file."""
    out = {}
    with zipfile.ZipFile(zip_path) as zf:
        for row in faa.read_csv(zf, "MASTER.txt"):
            icao = row.get("MODE S CODE HEX", "").strip().upper()
            if re.fullmatch(r"[0-9A-F]{6}", icao):
                others = [row.get(f"OTHER NAMES({k})", "") for k in range(1, 6)]
                out[icao] = (clean(row["NAME"]), others, row["TYPE REGISTRANT"].strip(),
                             faa.TYPE_AIRCRAFT.get(row["TYPE AIRCRAFT"].strip(), ""))
    return out


def still_current(operator, registration):
    """Whether the FAA's current registration still fits the community row."""
    name, others, type_registrant, _ = registration
    if FRONT.search(operator):
        company = re.sub(r"\(.*?\)", " ", operator).upper()
        words = [w for w in re.findall(r"[A-Z0-9]+", company) if w not in ("CORP", "INC", "LLC")]
        return bool(words) and all(w in name.upper().split() for w in words[:2])
    return type_registrant == faa.GOVERNMENT or faa.classify(name, others, type_registrant) is not None


def build(csv_path, faa_zip=None):
    """(entries, counts, dropped) from plane-alert-db.csv."""
    current = current_registrations(faa_zip) if faa_zip else None
    entries, counts, dropped, seen = [], Counter(), Counter(), set()
    with open(csv_path, encoding="utf-8-sig", newline="") as f:
        for row in csv.DictReader(f):
            icao = (row.get("$ICAO") or "").strip().upper()
            if not re.fullmatch(r"[0-9A-F]{6}", icao) or icao in seen:
                continue
            rule = rule_of(row)
            if not rule:
                continue
            operator = clean(row.get("$Operator"))
            if not operator:
                continue
            if faa.excluded([operator.upper()]):
                dropped["not a police body (le_aircraft.py EXCLUSIONS)"] += 1
                continue
            aircraft_type = ""
            if current is not None and US_ADDRESS.fullmatch(icao):
                registration = current.get(icao)
                if registration is None:
                    dropped["deregistered"] += 1
                    continue
                if not still_current(operator, registration):
                    dropped["registered to someone else now"] += 1
                    continue
                aircraft_type = registration[3]
            seen.add(icao)
            entries.append({
                "icao": icao,
                "n_number": clean(row.get("$Registration")),
                "registrant": operator,
                "make_model": clean(row.get("$Type")),
                "aircraft_type": aircraft_type or aircraft_type_of(row),
                "rule": rule,
            })
            counts[rule] += 1
    entries.sort(key=lambda e: e["icao"])
    return entries, counts, dropped


# The database's own tag for a police helicopter; its type column has no category
ROTORCRAFT_TAG = re.compile(r"\b(Copper Chopper|Ghetto Bird|Helicopter)\b", re.I)


def aircraft_type_of(row):
    tags = " ".join(row.get(k, "") or "" for k in ("$Tag 1", "$#Tag 2", "$#Tag 3"))
    return "Rotorcraft" if ROTORCRAFT_TAG.search(tags) else ""


def write_asset(entries, out_path, source_sha256, downloaded):
    with open(out_path, "w", encoding="utf-8", newline="\n") as f:
        f.write("# Police and federal law-enforcement aircraft from plane-alert-db (community data).\n")
        f.write(f"# source: {SOURCE_URL}\n")
        f.write(f"# project: {PROJECT_URL}\n")
        f.write(f"# downloaded: {downloaded}\n")
        f.write(f"# sha256: {source_sha256}\n")
        f.write(f"# entries: {len(entries)}\n")
        f.write("# license: Open Database License (ODbL) 1.0, https://opendatacommons.org/licenses/odbl/1-0/\n")
        f.write("# attribution: (C) 2022-2024 SDR-Enthusiasts, Ramon F. Kolb (kx1t) and contributors\n")
        f.write("# This file is a database derived from plane-alert-db and is offered under the same ODbL.\n")
        f.write("# generator: scripts/le_aircraft_community.py (what is kept and dropped is listed there)\n")
        f.write("icao,registration,operator,make_model,aircraft_type,rule\n")
        for e in entries:
            f.write(",".join(e[k] for k in ("icao", "n_number", "registrant", "make_model", "aircraft_type", "rule")))
            f.write("\n")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--csv", required=True, help="plane-alert-db.csv as downloaded")
    parser.add_argument("--faa-zip", help="ReleasableAircraft.zip, to drop US rows that are out of date")
    parser.add_argument("--out", help="asset to write (app/src/main/assets/le_aircraft_community.csv)")
    parser.add_argument("--downloaded", default=datetime.date.today().isoformat())
    parser.add_argument("--min-entries", type=int, default=500)
    args = parser.parse_args(argv)

    entries, counts, dropped = build(args.csv, args.faa_zip)
    for rule in (POLICE, FEDERAL):
        print(f"{rule:20} {counts[rule]}")
    print(f"{'total':20} {len(entries)}")
    for reason, n in dropped.items():
        print(f"dropped, {reason}: {n}")
    if args.out:
        if len(entries) < args.min_entries:
            print(f"only {len(entries)} entries (expected >= {args.min_entries}); asset left unchanged", file=sys.stderr)
            return 1
        write_asset(entries, args.out, faa.sha256(args.csv), args.downloaded)
        print(f"wrote {args.out}: {len(entries)} aircraft")
    return 0


if __name__ == "__main__":
    sys.exit(main())
