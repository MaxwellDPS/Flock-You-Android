"""
Host test of the passive listeners' pure C logic (Opticom strobe detector,
inductive-loop arithmetic, nRF24 ESB frame recovery).

Compiles tests/unit/test_passive_logic.c together with the firmware sources
it tests, using the host C compiler, and runs it. No Flipper needed.
"""

import os
import shutil
import subprocess
from pathlib import Path

import pytest

APP_DIR = Path(__file__).resolve().parent.parent.parent
ESP32_DIR = APP_DIR.parent / "esp32_firmware"

SOURCES = [
    "tests/unit/test_passive_logic.c",
    "scanners/ir/ir_strobe_detect.c",
    "handlers/passive/loop_measure.c",
    "handlers/hw_arbiter.c",
]


def test_passive_logic(tmp_path):
    cc = os.environ.get("CC") or shutil.which("cc") or shutil.which("gcc") or shutil.which("clang")
    if not cc:
        pytest.skip("no host C compiler")

    binary = tmp_path / "test_passive_logic"
    build = subprocess.run(
        [cc, "-std=c11", "-Wall", "-Wextra", "-Werror", "-O1",
         "-I.", f"-I{ESP32_DIR}", *SOURCES, "-o", str(binary)],
        cwd=APP_DIR, capture_output=True, text=True)
    assert build.returncode == 0, build.stderr

    run = subprocess.run([str(binary)], capture_output=True, text=True, timeout=300)
    assert run.returncode == 0, run.stdout + run.stderr
    assert "0 failures" in run.stdout
