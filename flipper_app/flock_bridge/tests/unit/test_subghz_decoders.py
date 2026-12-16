"""
Host test of the Sub-GHz decoder logic (POCSAG, ERT SCM, weather sensors,
Honeywell 5800 alarm sensors).

The decoders are C (scanners/subghz/protocols/*_codec.c, the parts without any
Furi dependency). This compiles them with the host compiler together with
test_subghz_decoders.c and runs the result against the pulse recordings in
tests/fixtures/subghz. No Flipper and no Python packages are needed.
"""

import os
import shutil
import subprocess
from pathlib import Path

import pytest

APP_DIR = Path(__file__).resolve().parents[2]
PROTOCOLS = APP_DIR / "scanners" / "subghz" / "protocols"
SOURCES = [
    Path(__file__).with_suffix(".c"),
    PROTOCOLS / "pocsag_codec.c",
    PROTOCOLS / "ert_scm_codec.c",
    PROTOCOLS / "weather_codec.c",
    PROTOCOLS / "honeywell5800_codec.c",
]
FIXTURES = APP_DIR / "tests" / "fixtures" / "subghz"


def test_subghz_decoders(tmp_path):
    compiler = os.environ.get("CC") or shutil.which("cc") or shutil.which("gcc")
    if not compiler:
        pytest.skip("no C compiler on this host")

    binary = tmp_path / "test_subghz_decoders"
    build = subprocess.run(
        [compiler, "-std=c99", "-O1", "-Wall", "-Wextra", "-Werror",
         f"-I{PROTOCOLS}", "-o", str(binary)] + [str(s) for s in SOURCES],
        capture_output=True, text=True,
    )
    assert build.returncode == 0, build.stdout + build.stderr

    run = subprocess.run([str(binary), str(FIXTURES)], capture_output=True, text=True, timeout=300)
    assert run.returncode == 0, run.stdout + run.stderr
    assert "0 failures" in run.stdout
