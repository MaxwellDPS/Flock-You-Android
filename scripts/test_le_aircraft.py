"""Tests of the law-enforcement name rules in le_aircraft.py.

Run: python3 -m unittest scripts/test_le_aircraft.py   (from the repository root)

Names are taken from the FAA Releasable Aircraft Database of 2026-12-16.
"""

import os
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import le_aircraft as le  # noqa: E402

GOV = "5"
CORP = "3"
LLC = "7"
PERSON = "1"


class RuleTest(unittest.TestCase):

    def assertRule(self, expected, name, type_registrant=GOV, others=()):
        hit = le.classify(name, list(others), type_registrant)
        self.assertEqual(expected, hit[0] if hit else None, f"{name!r} (type {type_registrant})")

    def test_agencies_match(self):
        self.assertRule("STATE_POLICE", "NEW YORK STATE POLICE")
        self.assertRule("HIGHWAY_PATROL", "CALIFORNIA HIGHWAY PATROL")
        self.assertRule("HIGHWAY_PATROL", "WASHINGTON STATE PATROL")
        self.assertRule("PUBLIC_SAFETY", "TEXAS DEPARTMENT OF PUBLIC SAFETY")
        self.assertRule("DEPT_OF_SAFETY", "TENNESSEE DEPARTMENT OF SAFETY & HOMELAND SECURITY")
        self.assertRule("SHERIFF", "ORANGE COUNTY SHERIFFS OFFICE")
        self.assertRule("POLICE", "NEW CASTLE COUNTY POLICE DEPT")
        self.assertRule("LAW_ENFORCEMENT", "ALABAMA LAW ENFORCEMENT AGENCY")
        self.assertRule("CUSTOMS_BORDER", "UNITED STATES CUSTOMS AND BORDER PROTECTION")
        self.assertRule("CUSTOMS_BORDER", "US CUSTOMS & BORDER PROTECTION")
        self.assertRule("HOMELAND_SECURITY", "US DEPARTMENT OF HOMELAND SECURITY")
        self.assertRule("US_MARSHALS", "U S MARSHALS SERVICE")
        self.assertRule("DEPT_OF_JUSTICE", "U S DEPARTMENT OF JUSTICE")
        self.assertRule("AIR_SUPPORT", "LAPD AIR SUPPORT DIVISION")
        self.assertRule("PD_ABBREVIATION", "METRO-NASHVILLE PD")

    def test_misspellings_in_the_file(self):
        self.assertRule("SHERIFF", "MERCED COUNTY SHERRIFS OFFICE")
        self.assertRule("SHERIFF", "SAN DIEGO COUNTY SHERRIFFS DEPARTMENT")
        self.assertRule("SHERIFF", "WILLIAMSON COUNTY SHERRIF'S OFFICE")
        self.assertRule("POLICE", "CHARLOTTE MECKLENBURG POLIC DEPTARTMENT")
        self.assertRule("POLICE", "COMMONWEALTH OF PUERTO RICO POLICIA OF PUERTO RICO")
        self.assertRule("PUBLIC_SAFETY", "ARIZONA DEPARTMENTOF PUBLIC SAFETY")

    def test_case_and_word_boundaries(self):
        self.assertRule("POLICE", "Austin Police Dept")
        # POLICY is not POLICE
        self.assertRule(None, "CENTER FOR DISASTER RISK POLICY")
        # PD only as a word, and only for a government registrant
        self.assertRule(None, "PD AERO LLC", LLC)
        self.assertRule(None, "SPEEDWAY COUNTY", GOV)

    def test_other_names_of_a_government_registrant(self):
        hit = le.classify("STATE OF ARIZONA", ["ARIZONA DEPARTMENT OF PUBLIC SAFETY", ""], GOV)
        self.assertEqual(("PUBLIC_SAFETY", "STATE OF ARIZONA (ARIZONA DEPARTMENT OF PUBLIC SAFETY)"), hit)
        self.assertRule("SHERIFF", "COUNTY OF LOS ANGELES", others=["C/O SHERIFFS DEPT"])
        # A city in general is not an agency
        self.assertRule(None, "CITY OF HOUSTON")

    def test_other_names_of_others_are_not_used(self):
        self.assertRule(None, "ACUNA EDWARD DBA", PERSON, others=["SMITH POLICE DEPT"])

    def test_exclusions(self):
        # Louisiana parish council
        self.assertRule(None, "CALCASIEU PARISH POLICE JURY")
        self.assertRule(None, "ST BERNARD PARISH POLICE JURY")
        self.assertRule(None, "OFFICE OF LOUISIANA STATE FIRE MARSHAL")
        self.assertRule(None, "POLICE ATHLETIC LEAGUE", CORP)
        self.assertRule(None, "POLICE ATHLETIC LEAGUE", GOV)
        self.assertRule(None, "CITY OF JENKS OKLAHOMA", others=["JENKS EMERGENCY SERVICES AIR SUPPORT UNIT"])
        # Bare PATROL is not a rule
        self.assertRule(None, "CIVIL AIR PATROL", CORP)
        self.assertRule(None, "KCSI AERIAL PATROL INC", CORP)
        # Emergency management, not a department of homeland security
        self.assertRule(None, "COLUMBUS OFFICE OF HOMELAND SECURITY")

    def test_companies_and_clubs(self):
        self.assertRule(None, "POLICE SCIENCE INSTITUTE INC", CORP)
        self.assertRule(None, "SUFFOLK COUNTY POLICE PILOTS ASSOC", CORP)
        self.assertRule(None, "CORONA POLICE AERO SQUADRON INC", CORP)
        self.assertRule(None, "POLICE FACILITY DESIGN GROUP PA", CORP)
        self.assertRule(None, "TACTICAL AIR SUPPORT INC", CORP)
        self.assertRule(None, "MARSHAL GROUP LLC", LLC)

    def test_agencies_with_the_wrong_registrant_type_still_count(self):
        self.assertRule("STATE_POLICE", "OREGON STATE POLICE", CORP)
        self.assertRule("SHERIFF", "MACOMB COUNTY SHERIFFS AVIATION DIVISION", CORP)
        self.assertRule("SHERIFF", "YELLOWSTONE COUNTY SHERIFF OFFICE", LLC)
        self.assertRule("SHERIFF", "AL ETOWAH CO SHERIFF DEPT", PERSON)

    def test_surnames_are_not_agencies(self):
        self.assertRule(None, "SHERIFF CHRISTOPHER J", PERSON)
        self.assertRule(None, "CONSTABLE WILLIAM H", PERSON)
        self.assertRule(None, "HUFFMAN MARSHAL", PERSON)

    def test_clean_removes_separators(self):
        self.assertEqual("A B C", le.clean(' A,  B "C" '))


class BuildTest(unittest.TestCase):

    MASTER_HEADER = ("N-NUMBER,SERIAL NUMBER,MFR MDL CODE,ENG MFR MDL,YEAR MFR,TYPE REGISTRANT,NAME,STREET,"
                     "STREET2,CITY,STATE,ZIP CODE,REGION,COUNTY,COUNTRY,LAST ACTION DATE,CERT ISSUE DATE,"
                     "CERTIFICATION,TYPE AIRCRAFT,TYPE ENGINE,STATUS CODE,MODE S CODE,FRACT OWNER,AIR WORTH DATE,"
                     "OTHER NAMES(1),OTHER NAMES(2),OTHER NAMES(3),OTHER NAMES(4),OTHER NAMES(5),EXPIRATION DATE,"
                     "UNIQUE ID,KIT MFR, KIT MODEL,MODE S CODE HEX,")

    @staticmethod
    def master_row(n, code, type_registrant, name, type_aircraft, hex_code, other1=""):
        fields = [n.ljust(5), "1", code, "", "", type_registrant, name.ljust(50), "", "", "", "", "", "", "",
                  "US", "", "", "", type_aircraft, "1", "V", "", "", "", other1.ljust(50), "", "", "", "", "",
                  "", "", "", hex_code.ljust(10), ""]
        return ",".join(fields)

    def test_build_reads_the_faa_layout(self):
        master = "﻿" + self.MASTER_HEADER + "\r\n" + "\r\n".join([
            self.master_row("1SP", "1234567", "5", "NEW YORK STATE POLICE", "6", "A00001"),
            self.master_row("2AB", "1234567", "5", "STATE OF ARIZONA", "6", "a00002",
                            "ARIZONA DEPARTMENT OF PUBLIC SAFETY"),
            self.master_row("3CD", "1234567", "1", "SMITH JOHN", "4", "A00003"),
            # No Mode S address: not usable
            self.master_row("4EF", "1234567", "5", "TEXAS DEPARTMENT OF PUBLIC SAFETY", "6", ""),
        ]) + "\r\n"
        acftref = ("﻿CODE,MFR,MODEL,TYPE-ACFT,TYPE-ENG,AC-CAT,BUILD-CERT-IND,NO-ENG,NO-SEATS,AC-WEIGHT,"
                   "SPEED,TC-DATA-SHEET,TC-DATA-HOLDER,\r\n"
                   "1234567,BELL HELICOPTER TEXTRON CANADA,407 ,6,3 ,1,0,01,007,CLASS 1,0000, , ,\r\n")
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "ReleasableAircraft.zip")
            with zipfile.ZipFile(path, "w") as zf:
                zf.writestr("MASTER.txt", master)
                zf.writestr("ACFTREF.txt", acftref)
            entries, counts = le.build(path)
            out = os.path.join(tmp, "le.csv")
            le.write_asset(entries, out, le.sha256(path), "2026-12-17")
            with open(out, encoding="utf-8") as f:
                lines = f.read().splitlines()

        self.assertEqual(["A00001", "A00002"], [e["icao"] for e in entries])
        first = entries[0]
        self.assertEqual("N1SP", first["n_number"])
        self.assertEqual("NEW YORK STATE POLICE", first["registrant"])
        self.assertEqual("BELL HELICOPTER TEXTRON CANADA 407", first["make_model"])
        self.assertEqual("Rotorcraft", first["aircraft_type"])
        self.assertEqual("STATE OF ARIZONA (ARIZONA DEPARTMENT OF PUBLIC SAFETY)", entries[1]["registrant"])
        self.assertEqual(1, counts["STATE_POLICE"])
        self.assertIn("# downloaded: 2026-12-17", lines)
        self.assertIn("# entries: 2", lines)
        self.assertIn("icao,n_number,registrant,make_model,aircraft_type,rule", lines)
        self.assertEqual(6, len(lines[-1].split(",")))


if __name__ == "__main__":
    unittest.main()
