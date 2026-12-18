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


class TierTest(unittest.TestCase):
    """SAME_ADDRESS and GOVERNMENT entries, and the community list's checks."""

    @staticmethod
    def row(n, type_registrant, name, hex_code, street="", zip_code="", other1="", type_aircraft="6"):
        fields = [n, "1", "1234567", "", "", type_registrant, name, street, "", "", "", zip_code, "", "",
                  "US", "", "", "", type_aircraft, "1", "V", "", "", "", other1, "", "", "", "", "",
                  "", "", "", hex_code, ""]
        return ",".join(fields)

    def zip_with(self, tmp, rows):
        path = os.path.join(tmp, "ReleasableAircraft.zip")
        with zipfile.ZipFile(path, "w") as zf:
            zf.writestr("MASTER.txt", BuildTest.MASTER_HEADER + "\r\n" + "\r\n".join(rows) + "\r\n")
            zf.writestr("ACFTREF.txt", "CODE,MFR,MODEL,\r\n1234567,AIRBUS,AS350B3,\r\n")
        return path

    def test_government_aircraft_at_a_police_address(self):
        rows = [
            self.row("883SD", "5", "CITY OF SAN DIEGO", "AC2A8E", "4141 KEARNY VILLA RD", "92123-1234", "POLICE AIR SUPPORT UNIT"),
            self.row("881SD", "5", "CITY OF SAN DIEGO", "AC2320", "4141 Kearny Villa Rd.", "92123"),
            # Same address, a fire unit: only a government aircraft
            self.row("281SD", "5", "CITY OF SAN DIEGO FIRE RESCUE", "A2D346", "4141 KEARNY VILLA RD", "92123"),
            # Another address
            self.row("12", "5", "STATE OF OHIO DEPARTMENT OF TRANSPORTATION", "A00012", "2829 W DUBLIN GRANVILLE RD", "43235"),
            # A company at the police address (an airport tenant) is not taken
            self.row("13", "3", "HANGAR TENANT INC", "A00013", "4141 KEARNY VILLA RD", "92123"),
            # A post-office box says nothing
            self.row("14", "5", "COUNTY SHERIFFS OFFICE", "A00014", "PO BOX 1", "10001"),
            self.row("15", "5", "COUNTY ROAD DEPARTMENT", "A00015", "P.O. BOX 1", "10001"),
        ]
        with tempfile.TemporaryDirectory() as tmp:
            entries, counts = le.build(self.zip_with(tmp, rows))
        rules = {e["n_number"]: e["rule"] for e in entries}
        self.assertEqual("POLICE", rules["N883SD"])
        self.assertEqual(le.SAME_ADDRESS, rules["N881SD"])
        self.assertEqual(le.GOVERNMENT_RULE, rules["N281SD"])
        self.assertEqual(le.GOVERNMENT_RULE, rules["N12"])
        self.assertNotIn("N13", rules)
        self.assertEqual("SHERIFF", rules["N14"])
        self.assertEqual(le.GOVERNMENT_RULE, rules["N15"])
        self.assertEqual(1, counts[le.SAME_ADDRESS])

    def test_misspellings_added_from_the_2026_12_16_file(self):
        for name in ("ORANGE COUNTY SERIFFS OFFICE", "GEORGIA DEPARTMENT OF PUBLIC SAFTEY",
                     "TENNESSEE DEPT OF SAFTEY & HOMELAND SECURITY", "ALABAMA LAW ENFOREMENT AGENCY"):
            self.assertIsNotNone(le.classify(name, [], GOV), name)

    def test_community_rows(self):
        import le_aircraft_community as community
        header = "$ICAO,$Registration,$Operator,$Type,$ICAO Type,#CMPG,$Tag 1,$#Tag 2,$#Tag 3,Category,$#Link"
        lines = [
            # Police abroad: kept as listed
            "3C0001,D-HVBA,German Federal Police,Eurocopter EC135,EC35,Pol,Police Squad,Bundespolizei,Copper Chopper,Police Forces,",
            # US police, still a government registrant: kept, type from the FAA file
            "A00013,N13,Houston Police Department,MD 500E,H500,Pol,Police Squad,The Cops,Copper Chopper,Police Forces,",
            # US police, sold to a company since: dropped
            "A00016,N206NY,New York Police Dept,Bell 206,B06,Pol,Police Squad,The Cops,Copper Chopper,Police Forces,",
            # US police, deregistered: dropped
            "A00017,N707SD,San Diego Police Dept,AS350,AS50,Pol,Police Squad,The Cops,Copper Chopper,Police Forces,",
            # Front company, still registered to it: kept
            "A00018,N18,Obr Leasing (DOJ),Cessna 182,C182,Gov,Spy,Watching,You,Oxcart,",
            # Front company row whose registration moved on: dropped
            "A00019,N19,Kqm Aviation (DOJ),Cessna 182,C182,Gov,Spy,Watching,You,Oxcart,",
            # Military and an airline are not taken
            "AE0001,00-0001,Department of Homeland Security,UH-60,H60,Mil,a,b,c,USAF,",
            "A00020,N20,Air Wisconsin,CRJ-200,CRJ2,Civ,a,b,c,Papers Please,",
            # A parish council
            "A00021,N21,Calcasieu Parish Police Jury,Bell 206,B06,Pol,a,b,c,Police Forces,",
        ]
        faa_rows = [
            self.row("13", "5", "CITY OF HOUSTON", "A00013"),
            self.row("206NY", "7", "HORNET INTERNATIONAL LLC", "A00016"),
            self.row("18", "3", "OBR LEASING INC", "A00018", type_aircraft="4"),
            self.row("19", "3", "SOMEONE ELSE AVIATION INC", "A00019"),
            self.row("21", "5", "CALCASIEU PARISH POLICE JURY", "A00021"),
        ]
        with tempfile.TemporaryDirectory() as tmp:
            csv_path = os.path.join(tmp, "plane-alert-db.csv")
            with open(csv_path, "w", encoding="utf-8") as f:
                f.write(header + "\n" + "\n".join(lines) + "\n")
            entries, counts, dropped = community.build(csv_path, self.zip_with(tmp, faa_rows))
            out = os.path.join(tmp, "community.csv")
            community.write_asset(entries, out, "0" * 64, "2026-12-17")
            with open(out, encoding="utf-8") as f:
                text = f.read()
        by_icao = {e["icao"]: e for e in entries}
        self.assertEqual({"3C0001", "A00013", "A00018"}, set(by_icao))
        self.assertEqual(community.POLICE, by_icao["A00013"]["rule"])
        self.assertEqual("Rotorcraft", by_icao["A00013"]["aircraft_type"])
        self.assertEqual("Rotorcraft", by_icao["3C0001"]["aircraft_type"])
        self.assertEqual(community.FEDERAL, by_icao["A00018"]["rule"])
        self.assertEqual("Fixed wing single engine", by_icao["A00018"]["aircraft_type"])
        self.assertEqual(1, dropped["deregistered"])
        self.assertEqual(2, dropped["registered to someone else now"])
        self.assertIn("# license: Open Database License (ODbL) 1.0", text)
        self.assertTrue(all(len(line.split(",")) == 6 for line in text.splitlines() if not line.startswith("#")))
