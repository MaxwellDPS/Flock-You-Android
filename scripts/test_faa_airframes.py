"""Tests of scripts/faa_airframes.py: a small registry is built and read back.

    python3 -m unittest scripts/test_faa_airframes.py
"""

import io
import os
import sys
import unittest
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import faa_airframes  # noqa: E402

MASTER_HEADER = (
    "N-NUMBER,SERIAL NUMBER,MFR MDL CODE,ENG MFR MDL,YEAR MFR,TYPE REGISTRANT,NAME,STREET,STREET2,CITY,STATE,ZIP CODE,"
    "REGION,COUNTY,COUNTRY,LAST ACTION DATE,CERT ISSUE DATE,CERTIFICATION,TYPE AIRCRAFT,TYPE ENGINE,STATUS CODE,"
    "MODE S CODE,FRACT OWNER,AIR WORTH DATE,OTHER NAMES(1),OTHER NAMES(2),OTHER NAMES(3),OTHER NAMES(4),OTHER NAMES(5),"
    "EXPIRATION DATE,UNIQUE ID,KIT MFR, KIT MODEL,MODE S CODE HEX,"
)


def master_row(n, hex_code, name="OWNER  ONE", model="1234567", engine="41514", other="", fract=" ", year="2015",
               cert="20160712", status="V ", type_aircraft="6", serial="8024  "):
    return ",".join([
        n.ljust(5), serial, model, engine, year, "5", name.ljust(50), "1 SECRET STREET", "", "CLEARWATER ", "FL",
        "33760", "7", "103", "US", "20240101", cert, "1N        ", type_aircraft, "3 ", status, "50000001", fract,
        "20150101", other, "", "", "", "", "20300101", "00000001", "", "", hex_code.ljust(10), "",
    ])


def registry(rows):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as zf:
        zf.writestr("MASTER.txt", "﻿" + MASTER_HEADER + "\n" + "\n".join(rows) + "\n")
        zf.writestr(
            "ACFTREF.txt",
            "﻿CODE,MFR,MODEL,TYPE-ACFT,TYPE-ENG,AC-CAT,BUILD-CERT-IND,NO-ENG,NO-SEATS,AC-WEIGHT,SPEED,TC-DATA-SHEET,TC-DATA-HOLDER,\n"
            "1234567,AIRBUS HELICOPTERS INC        ,AS350B2             ,6,3 ,1,0,01,007,CLASS 1,0000,,,\n",
        )
        zf.writestr(
            "ENGINE.txt",
            "﻿CODE,MFR,MODEL,TYPE,HORSEPOWER,THRUST,\n00000,NONE      ,NONE         ,0 ,00000,000000,\n"
            "41514,TURBOMECA ,ARRIEL 1D1   ,3 ,00712,000000,\n",
        )
    buffer.seek(0)
    with zipfile.ZipFile(buffer) as zf:
        return faa_airframes.build(zf, "ab" * 32, "2026-12-18")


class FaaAirframesTest(unittest.TestCase):

    def test_a_record_reads_back_as_written(self):
        data, counts = registry([master_row("1SD", "A00196", other="AIR  UNIT".ljust(50))])
        self.assertEqual(counts["entries"], 1)
        self.assertEqual(len(data), counts["bytes"])
        record = faa_airframes.lookup(data, 0xA00196)
        self.assertEqual(record["registration"], "N1SD")
        self.assertEqual(record["names"], ["OWNER ONE", "AIR UNIT"])
        self.assertEqual(record["serial"], "8024")
        self.assertEqual(record["model"], ["AIRBUS HELICOPTERS INC", "AS350B2", "1", "7", "1", "", "1", "0"])
        self.assertEqual(record["engine"], ["TURBOMECA", "ARRIEL 1D1", "712", ""])
        self.assertEqual(record["place"], ["CLEARWATER", "FL", "US"])
        self.assertEqual((record["year"], record["type_aircraft"], record["type_registrant"], record["type_engine"]),
                         (2015, "6", 5, 3))
        self.assertEqual((record["cert_issued"], record["cert_class"], record["fractional"], record["status"]),
                         ("2016-07", 1, False, "V"))

    def test_the_street_address_is_not_in_the_file(self):
        data, _ = registry([master_row("1SD", "A00196")])
        self.assertNotIn(b"SECRET", data)
        self.assertNotIn(b"33760", data)

    def test_records_are_sorted_and_strings_are_stored_once(self):
        rows = [master_row("3", "A00003"), master_row("1", "A00001"), master_row("2", "A00002", fract="Y", status="25")]
        data, counts = registry(rows)
        self.assertEqual((counts["entries"], counts["names"], counts["models"], counts["places"]), (3, 1, 1, 1))
        self.assertEqual([faa_airframes.lookup(data, icao)["registration"] for icao in (0xA00001, 0xA00002, 0xA00003)],
                         ["N1", "N2", "N3"])
        self.assertTrue(faa_airframes.lookup(data, 0xA00002)["fractional"])
        self.assertEqual(faa_airframes.lookup(data, 0xA00002)["status"], "25")
        self.assertIsNone(faa_airframes.lookup(data, 0xA00004))

    def test_missing_values_stay_missing(self):
        data, counts = registry([
            master_row("9", "A00009", name="", model="0000000", engine="00000", year="    ", cert="        ", status="  ",
                       type_aircraft=" ", serial=""),
            master_row("8", "", name="NO MODE S CODE"),
            master_row("7", "A00009", name="SECOND USE OF AN ADDRESS"),
        ])
        self.assertEqual((counts["entries"], counts["no_address"], counts["duplicate"], counts["no_name"]), (1, 1, 1, 1))
        record = faa_airframes.lookup(data, 0xA00009)
        self.assertEqual((record["names"], record["serial"], record["model"], record["engine"]), ([], "", [], []))
        self.assertEqual((record["year"], record["cert_issued"], record["status"], record["type_aircraft"]),
                         (None, None, "", "?"))


if __name__ == "__main__":
    unittest.main()
