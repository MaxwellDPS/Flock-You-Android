#!/usr/bin/env python3
"""Builds the bundled law-enforcement aircraft list (app/src/main/assets/le_aircraft.csv).

Dev-time only; the app never downloads anything. Input is the FAA Releasable Aircraft
Database (public domain US government data):

    https://registry.faa.gov/database/ReleasableAircraft.zip

MASTER.txt holds one current US registration per line; ACFTREF.txt maps the MFR MDL CODE to
make, model and type. Field meanings and codes come from the FAA's own description of the
files, "Aircraft Registration Master File" (https://registry.faa.gov/database/ardata.pdf):
TYPE REGISTRANT 5 = Government, TYPE AIRCRAFT 1-9/H/O as in TYPE_AIRCRAFT below.

Three kinds of entry, told apart by the last column (`rule`):

1. A rule id of RULES ("POLICE", "SHERIFF", ...): the registrant name (NAME), or one of
   OTHER NAMES(1-5) of a government registrant, matches that rule and is not excluded
   (EXCLUSIONS and the registrant-type checks in classify()).
2. SAME_ADDRESS: a government registrant (TYPE REGISTRANT 5) whose name matches no rule, at
   the registered street address and ZIP code of an aircraft of kind 1. Cities and counties
   register part of a police fleet under their own name: N883SD is "CITY OF SAN DIEGO" with
   the other name "POLICE AIR SUPPORT UNIT", N881SD and N882SD at the same address are plain
   "CITY OF SAN DIEGO". Fire, rescue and EMS names (EXCLUSIONS) are left out. This is an
   inference, and the app says so.
3. GOVERNMENT: every other aircraft of a government registrant. Not evidence of law
   enforcement (forestry, fire, universities, transport departments, the military): the app
   shows the registrant on the map and stores no detection for it.

The rules are heuristics on names. Aircraft registered to a front company are not found by
any of them (scripts/le_aircraft_community.py adds those that others have documented), and
the FAA file says nothing about aircraft registered outside the US.

Usage:
    python3 scripts/le_aircraft.py --zip ReleasableAircraft.zip --out app/src/main/assets/le_aircraft.csv
    python3 scripts/le_aircraft.py --zip ReleasableAircraft.zip --stats      # match counts, no output
    python3 -m unittest scripts/test_le_aircraft.py                          # rule tests

Normally run through `./gradlew updateLeAircraftDatabase`, which downloads the zip first.
Python standard library only.
"""

import argparse
import csv
import datetime
import hashlib
import io
import re
import sys
import zipfile
from collections import Counter

SOURCE_URL = "https://registry.faa.gov/database/ReleasableAircraft.zip"

# TYPE REGISTRANT 5 = Government (ardata.pdf, "Type Registrant")
GOVERNMENT = "5"
# 1 = Individual, 4 = Co-Owned (ardata.pdf): a person's name, so a bare SHERIFF or MARSHAL
# there is a surname ("SHERIFF CHRISTOPHER J", "HUFFMAN MARSHAL")
PERSON_TYPES = {"1", "4"}

# TYPE AIRCRAFT codes (ardata.pdf, "Type Aircraft")
TYPE_AIRCRAFT = {
    "1": "Glider",
    "2": "Balloon",
    "3": "Blimp/Dirigible",
    "4": "Fixed wing single engine",
    "5": "Fixed wing multi engine",
    "6": "Rotorcraft",
    "7": "Weight-shift-control",
    "8": "Powered Parachute",
    "9": "Gyroplane",
    "H": "Hybrid Lift",
    "O": "Other",
}

# ----------------------------------------------------------------------------------------
# Rules. Matched case-insensitively, on word boundaries, first match wins. "gov_only" rules
# are too loose for other registrant types (see the example in each comment).
# Examples are names from the FAA file of 2026-12-16.
# ----------------------------------------------------------------------------------------
RULES = [
    # (rule id, regex, gov_only)
    # "NEW YORK STATE POLICE", "DIVISION OF STATE POLICE" (other name of STATE OF NEW YORK)
    ("STATE_POLICE", r"\bSTATE POLICE\b", False),
    # "CALIFORNIA HIGHWAY PATROL", "OHIO STATE HWY PATROL AVIATION SECTION", "WASHINGTON STATE PATROL"
    # (bare PATROL is not a rule: "CIVIL AIR PATROL" alone has 590 aircraft, plus crop and
    # pipeline "AERIAL PATROL" companies)
    ("HIGHWAY_PATROL", r"\b(HIGHWAY|HWY|STATE) PATROL\b", False),
    # "GEORGIA DEPARTMENT OF PUBLIC SAFETY", "ARIZONA DEPARTMENTOF PUBLIC SAFETY",
    # "DEPT OF LAW AND PUBLIC SAFETY" (New Jersey), "DETROIT PUBLIC SAFETY HEADQUARTERS"
    # misspelt in the file: "GEORGIA DEPARTMENT OF PUBLIC SAFTEY"
    ("PUBLIC_SAFETY", r"\bPUBLIC (SAFETY|SAFTEY)\b", False),
    # "TENNESSEE DEPARTMENT OF SAFETY & HOMELAND SECURITY", "STATE OF NEW HAMPSHIRE DEPT OF SAFETY"
    # misspelt in the file: "TENNESSEE DEPT OF SAFTEY & HOMELAND SECURITY"
    ("DEPT_OF_SAFETY", r"\b(DEPARTMENT|DEPT|DIV|DIVISION) OF (SAFETY|SAFTEY)\b", False),
    # "ORANGE COUNTY SHERIFFS OFFICE"; misspellings in the file: "SHERRIFS", "SHERRIFFS",
    # "SHERRIF'S"
    # "ORANGE COUNTY SERIFFS OFFICE" (2026-12-16 file)
    ("SHERIFF", r"\bSH?ERR?IFF?'?S?\b", False),
    # "NEW CASTLE COUNTY POLICE DEPT", "CITY OF CHICAGO | DEPARTMENT OF POLICE",
    # "COMMONWEALTH OF PUERTO RICO POLICIA OF PUERTO RICO", "CHARLOTTE MECKLENBURG POLIC DEPTARTMENT"
    ("POLICE", r"\bPOLIC(E|IA)?\b", False),
    # "ALASKA WILDLIFE TROOPERS" (other name of STATE OF ALASKA)
    ("TROOPERS", r"\bTROOPERS?\b", False),
    # "ALABAMA LAW ENFORCEMENT AGENCY", "FLORIDA DEPARTMENT OF LAW ENFORCEMENT"
    # misspelt in the file: "ALABAMA LAW ENFOREMENT AGENCY"
    ("LAW_ENFORCEMENT", r"\bLAW ENFORC?EMENT\b", False),
    # "UNITED STATES CUSTOMS AND BORDER PROTECTION", "US CUSTOMS & BORDER PROTECTION"
    ("CUSTOMS_BORDER", r"\bCUSTOMS (AND|&) BORDER\b|\bU ?S CUSTOMS\b|\bBORDER PATROL\b", False),
    # "DEPARTMENT OF HOMELAND SECURITY" (CBP Air and Marine Operations is its aviation arm).
    # Only a department: "COLUMBUS OFFICE OF HOMELAND SECURITY" is emergency management
    ("HOMELAND_SECURITY", r"\b(DEPARTMENT|DEPT|DEPARMENT|DIV) OF (SAFETY (AND|&) )?HOMELAND SECURITY\b", False),
    # "U S MARSHALS SERVICE", "U S MARSHALL SERV JUSTICE & ALIEN TRANS SYS(JPATS)"
    ("US_MARSHALS", r"\bU ?S MARSHALL?S?\b|\bMARSHALL?S SERV(ICE)?\b", False),
    # "CONSTABLE" offices (Texas precincts); a person called Constable is filtered below
    ("CONSTABLE", r"\bCONSTABLES?\b", False),
    # "US DEPARTMENT OF JUSTICE" (FBI, DEA, ATF and USMS aircraft are DOJ's)
    ("DEPT_OF_JUSTICE", r"\b(DEPARTMENT|DEPT) OF JUSTICE\b", False),
    ("DRUG_ENFORCEMENT", r"\bDRUG ENFORCEMENT\b", False),
    # Federal or state bureaus of investigation (FBI, GBI, TBI)
    ("BUREAU_OF_INVESTIGATION", r"\bBUREAU OF INVESTIGATION\b", False),
    ("SECRET_SERVICE", r"\bSECRET SERVICE\b", False),
    ("IMMIGRATION_CUSTOMS", r"\bIMMIGRATION (AND|&) CUSTOMS ENFORCEMENT\b", False),
    # "LAPD AIR SUPPORT DIVISION", "COUNTY OF ORANGE - AIR SUPPORT",
    # "KOOTENAI COUNTY REGIONAL AIR SUPPORT". gov_only: "TACTICAL AIR SUPPORT INC" (16
    # aircraft) is a military contractor
    ("AIR_SUPPORT", r"\bAIR SUPPORT\b", True),
    # "METRO-NASHVILLE PD", "KY LEXINGTON FAYETTE URBAN CO PD". gov_only: "PD AERO LLC"
    ("PD_ABBREVIATION", r"\b(LAPD|NYPD|PD)\b", True),
]

# Excluded although a rule matches, for every registrant type. (regex, example from the file)
EXCLUSIONS = [
    # A Louisiana parish's governing council, not police (14 aircraft under this name)
    (r"\bPOLICE JURY\b", "CALCASIEU PARISH POLICE JURY"),
    # Fire marshal offices: fire investigation, no police aviation
    (r"\bFIRE MARSHALL?\b", "OFFICE OF LOUISIANA STATE FIRE MARSHAL"),
    # Clubs and charities named after police (none in the 2026-12-16 file; kept as a guard)
    (r"\b(ATHLETIC|BENEVOLENT|FRATERNAL)\b", "POLICE ATHLETIC LEAGUE"),
    # Fire, rescue and EMS units, also when the name has a matching word ("AIR SUPPORT",
    # "PUBLIC SAFETY"). Every PUBLIC SAFETY registrant in the 2026-12-16 file is a state or
    # county police agency; this one is a city's emergency-services drone. Applied to each
    # name on its own, so a department of "EMERGENCY SVCS & PUBLIC PROTECTION" still counts
    # through its other name "DIVISION OF STATE POLICE"
    (r"\b(FIRE|EMS|AMBULANCE|RESCUE|EMERGENCY (MEDICAL|SERVICES?|SVCS?))\b",
     "CITY OF JENKS OKLAHOMA (JENKS EMERGENCY SERVICES AIR SUPPORT UNIT)"),
]

# Words of a company, club or association. A non-government registrant whose name has one is
# not an agency: "POLICE SCIENCE INSTITUTE INC", "SUFFOLK COUNTY POLICE PILOTS ASSOC",
# "CORONA POLICE AERO SQUADRON INC", "POLICE FACILITY DESIGN GROUP PA", "MARSHAL GROUP LLC"
ORGANISATION_WORDS = (
    r"\b(INC|LLC|LLP|CORP|CORPORATION|LTD|PA|PC|PLLC|ASSOC|ASSOCIATION|CLUB|FOUNDATION|"
    r"INSTITUTE|SQUADRON|GROUP|TRUST|COMPANY|ENTERPRISES|HOLDINGS|LEASING)\b"
)

# A registrant of a person type (individual, co-owned) needs one of these to count: the
# agency was entered as a person ("AL ETOWAH CO SHERIFF DEPT"), not a person's surname
AGENCY_WORDS = (
    r"\b(DEPT|DEPARTMENT|OFFICE|OFC|DIVISION|DIV|BUREAU|AGENCY|SERVICE|COUNTY|CO|PARISH|"
    r"CITY|STATE|AVIATION)\b"
)

_RULES = [(rule_id, re.compile(rx, re.I), gov_only) for rule_id, rx, gov_only in RULES]
_EXCLUSIONS = [re.compile(rx, re.I) for rx, _ in EXCLUSIONS]
_ORGANISATION = re.compile(ORGANISATION_WORDS, re.I)
_AGENCY = re.compile(AGENCY_WORDS, re.I)


def match_name(name, type_registrant):
    """The rule id [name] matches for a registrant of [type_registrant], or None."""
    if not name:
        return None
    if any(rx.search(name) for rx in _EXCLUSIONS):
        return None
    government = type_registrant == GOVERNMENT
    if not government:
        if _ORGANISATION.search(name):
            return None
        if type_registrant in PERSON_TYPES and not _AGENCY.search(name):
            return None
    for rule_id, rx, gov_only in _RULES:
        if gov_only and not government:
            continue
        if rx.search(name):
            return rule_id
    return None


def classify(name, other_names, type_registrant):
    """(rule id, registrant shown) for a registration, or None.

    The registrant name is tried first. A government registrant's OTHER NAMES are tried
    next: states and cities often register under "STATE OF ARIZONA" with the agency as an
    other name ("ARIZONA DEPARTMENT OF PUBLIC SAFETY"). Other names of non-government
    registrants are not used (a co-owner or a "doing business as" name says nothing about
    who flies the aircraft).
    """
    name = clean(name)
    rule = match_name(name, type_registrant)
    if rule:
        return rule, name
    if type_registrant == GOVERNMENT:
        for other in other_names:
            other = clean(other)
            rule = match_name(other, type_registrant)
            if rule:
                return rule, f"{name} ({other})" if name else other
    return None


def clean(text):
    """Trimmed, single spaces, no commas or quotes (the asset is split on commas)."""
    return re.sub(r"\s+", " ", (text or "").replace(",", " ").replace('"', " ")).strip()


def read_csv(zf, member):
    with zf.open(member) as raw:
        text = io.TextIOWrapper(raw, encoding="utf-8-sig", errors="replace", newline="")
        reader = csv.reader(text)
        header = [h.strip() for h in next(reader)]
        for row in reader:
            if len(row) >= len(header) - 1:
                yield dict(zip(header, row))


SAME_ADDRESS = "SAME_ADDRESS"
GOVERNMENT_RULE = "GOVERNMENT"
# Rule ids that are not evidence of law enforcement on their own
NOT_LAW_ENFORCEMENT = {GOVERNMENT_RULE}


def address_key(row):
    """(street without spaces and punctuation, 5-digit ZIP) of a registration, or None."""
    street = re.sub(r"[^A-Z0-9]", "", (row.get("STREET") or "").upper())
    zip_code = (row.get("ZIP CODE") or "").strip()[:5]
    # A post-office box is shared by unrelated registrants
    if len(street) < 6 or not zip_code or street.startswith("POBOX"):
        return None
    return street, zip_code


def excluded(names):
    return any(rx.search(name) for name in names if name for rx in _EXCLUSIONS)


def build(zip_path):
    """(entries, counts) from the FAA zip."""
    with zipfile.ZipFile(zip_path) as zf:
        models = {}
        for row in read_csv(zf, "ACFTREF.txt"):
            models[row["CODE"].strip()] = (clean(row["MFR"]), clean(row["MODEL"]))
        entries = []
        counts = Counter()
        seen = set()
        agency_addresses = set()
        government_rest = []

        def add(row, icao, rule, registrant):
            seen.add(icao)
            mfr, model = models.get(row["MFR MDL CODE"].strip(), ("", ""))
            entries.append({
                "icao": icao,
                "n_number": "N" + row["N-NUMBER"].strip(),
                "registrant": registrant,
                "make_model": clean(f"{mfr} {model}"),
                "aircraft_type": TYPE_AIRCRAFT.get(row["TYPE AIRCRAFT"].strip(), ""),
                "rule": rule,
            })
            counts[rule] += 1

        for row in read_csv(zf, "MASTER.txt"):
            icao = row.get("MODE S CODE HEX", "").strip().upper()
            if not re.fullmatch(r"[0-9A-F]{6}", icao) or icao in seen:
                continue
            type_registrant = row["TYPE REGISTRANT"].strip()
            others = [row.get(f"OTHER NAMES({k})", "") for k in range(1, 6)]
            hit = classify(row["NAME"], others, type_registrant)
            if hit:
                add(row, icao, hit[0], hit[1])
                key = address_key(row)
                if key:
                    agency_addresses.add(key)
            elif type_registrant == GOVERNMENT:
                government_rest.append((row, icao, others))
        # Second pass: the other aircraft of government registrants
        for row, icao, others in government_rest:
            if icao in seen:
                continue
            name = clean(row["NAME"])
            if not name:
                continue
            names = [name] + [clean(o) for o in others]
            if address_key(row) in agency_addresses and not excluded(names):
                add(row, icao, SAME_ADDRESS, name)
            else:
                add(row, icao, GOVERNMENT_RULE, name)
    entries.sort(key=lambda e: e["icao"])
    return entries, counts


def exclusion_report(zip_path):
    """Names a rule would match but an exclusion or a type check drops, with counts."""
    dropped = Counter()
    with zipfile.ZipFile(zip_path) as zf:
        for row in read_csv(zf, "MASTER.txt"):
            name = clean(row["NAME"])
            type_registrant = row["TYPE REGISTRANT"].strip()
            if any(rx.search(name) for _, rx, _ in _RULES) and not match_name(name, type_registrant):
                dropped[(type_registrant, name)] += 1
    return dropped


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def write_asset(entries, out_path, zip_sha256, downloaded):
    with open(out_path, "w", encoding="utf-8", newline="\n") as f:
        f.write("# US government aircraft: law-enforcement agencies by registrant name, their fleet by address, and the rest.\n")
        f.write(f"# source: {SOURCE_URL}\n")
        f.write(f"# downloaded: {downloaded}\n")
        f.write(f"# sha256: {zip_sha256}\n")
        f.write(f"# entries: {len(entries)}\n")
        le = sum(1 for e in entries if e["rule"] not in NOT_LAW_ENFORCEMENT)
        f.write(f"# law_enforcement: {le}\n")
        f.write("# generator: scripts/le_aircraft.py (rules and exclusions are listed there)\n")
        f.write("# rule = a name rule (law-enforcement agency), SAME_ADDRESS (government registrant at the\n")
        f.write("# registered address of such an aircraft: an inference) or GOVERNMENT (any other government\n")
        f.write("# registrant: shown, never a detection). US registrations only; front companies are not here.\n")
        f.write("icao,n_number,registrant,make_model,aircraft_type,rule\n")
        for e in entries:
            f.write(",".join(e[k] for k in ("icao", "n_number", "registrant", "make_model", "aircraft_type", "rule")))
            f.write("\n")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--zip", required=True, help="ReleasableAircraft.zip as downloaded from the FAA")
    parser.add_argument("--out", help="asset to write (app/src/main/assets/le_aircraft.csv)")
    parser.add_argument("--downloaded", default=datetime.date.today().isoformat(),
                        help="download date written to the header (default: today)")
    parser.add_argument("--stats", action="store_true", help="print match counts and exclusions")
    parser.add_argument("--min-entries", type=int, default=500,
                        help="fail below this many entries (a truncated or changed file)")
    args = parser.parse_args(argv)

    entries, counts = build(args.zip)
    if args.stats or not args.out:
        for rule_id in [r[0] for r in RULES] + [SAME_ADDRESS, GOVERNMENT_RULE]:
            print(f"{rule_id:24} {counts[rule_id]}")
        print(f"{'total':24} {len(entries)}")
        print("\nDropped by exclusions or registrant type (type, count, name):")
        for (t, name), n in exclusion_report(args.zip).most_common(60):
            print(f"  {t} {n:4} {name}")
    if args.out:
        if len(entries) < args.min_entries:
            print(f"only {len(entries)} entries (expected >= {args.min_entries}); asset left unchanged",
                  file=sys.stderr)
            return 1
        write_asset(entries, args.out, sha256(args.zip), args.downloaded)
        print(f"wrote {args.out}: {len(entries)} aircraft")
    return 0


if __name__ == "__main__":
    sys.exit(main())
