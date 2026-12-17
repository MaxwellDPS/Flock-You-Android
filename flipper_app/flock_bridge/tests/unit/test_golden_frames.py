"""
Golden Sub-GHz frames: the real serializers (protocol/proto_serialize.c, plain C without any
Furi dependency) compiled with the host compiler together with test_golden_frames.c, which
compares their output byte for byte with the golden file the app's Kotlin parser is tested
against (app/src/test/resources/flipper/subghz_golden_frames.txt, SubGhzGoldenFramesTest).
No Flipper and no Python packages are needed.

To regenerate the golden file after a deliberate wire change, run the compiled program with
--write (see the header of the golden file).
"""

import os
import shutil
import subprocess
from pathlib import Path

import pytest

APP_DIR = Path(__file__).resolve().parents[2]
REPO_DIR = APP_DIR.parents[1]
PROTOCOL = APP_DIR / "protocol"
GOLDEN = REPO_DIR / "app" / "src" / "test" / "resources" / "flipper" / "subghz_golden_frames.txt"
SOURCES = [
    Path(__file__).with_suffix(".c"),
    PROTOCOL / "proto_serialize.c",
]


def test_golden_frames(tmp_path):
    compiler = os.environ.get("CC") or shutil.which("cc") or shutil.which("gcc")
    if not compiler:
        pytest.skip("no C compiler on this host")
    assert GOLDEN.is_file(), f"golden file missing: {GOLDEN}"

    binary = tmp_path / "test_golden_frames"
    build = subprocess.run(
        [compiler, "-std=c11", "-O1", "-Wall", "-Wextra", "-Werror",
         f"-I{PROTOCOL}", "-o", str(binary)] + [str(s) for s in SOURCES],
        capture_output=True, text=True,
    )
    assert build.returncode == 0, build.stdout + build.stderr

    run = subprocess.run([str(binary), str(GOLDEN)], capture_output=True, text=True, timeout=60)
    assert run.returncode == 0, run.stdout + run.stderr
    assert "0 failures" in run.stdout
