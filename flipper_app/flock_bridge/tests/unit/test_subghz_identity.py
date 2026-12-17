"""
Host test of the decoded-transmitter identity (scanners/subghz/subghz_identity.c,
plain C without any Furi dependency): compiled with the host compiler together
with test_subghz_identity.c. No Flipper and no Python packages are needed.
"""

import os
import shutil
import subprocess
from pathlib import Path

import pytest

APP_DIR = Path(__file__).resolve().parents[2]
SUBGHZ = APP_DIR / "scanners" / "subghz"
SOURCES = [
    Path(__file__).with_suffix(".c"),
    SUBGHZ / "subghz_identity.c",
]


def test_subghz_identity(tmp_path):
    compiler = os.environ.get("CC") or shutil.which("cc") or shutil.which("gcc")
    if not compiler:
        pytest.skip("no C compiler on this host")

    binary = tmp_path / "test_subghz_identity"
    build = subprocess.run(
        [compiler, "-std=c99", "-O1", "-Wall", "-Wextra", "-Werror",
         f"-I{SUBGHZ}", "-o", str(binary)] + [str(s) for s in SOURCES],
        capture_output=True, text=True,
    )
    assert build.returncode == 0, build.stdout + build.stderr

    run = subprocess.run([str(binary)], capture_output=True, text=True, timeout=60)
    assert run.returncode == 0, run.stdout + run.stderr
    assert "0 failures" in run.stdout
