"""
Builds and drives the host harness for the Sub-GHz listener sources.

The harness (host/subghz_host_harness.c) is compiled with the system C
compiler from the firmware's own files, so the tests exercise the code that
runs on the Flipper, not a Python copy of it. Tests are skipped when no
compiler is available.
"""

import shutil
import subprocess
import tempfile
from pathlib import Path

import pytest

UNIT_DIR = Path(__file__).parent
APP_DIR = UNIT_DIR.parent.parent
SOURCES = [
    UNIT_DIR / "host" / "subghz_host_harness.c",
    APP_DIR / "scanners" / "subghz" / "subghz_activity_stats.c",
    APP_DIR / "scanners" / "subghz" / "subghz_profiles.c",
    APP_DIR / "scanners" / "subghz" / "protocols" / "flock_subghz_presets.c",
]

_binary = None
_build_dir = None


def harness_binary() -> Path:
    """Compile the harness once per test run."""
    global _binary, _build_dir
    if _binary is not None:
        return _binary
    compiler = shutil.which("cc") or shutil.which("gcc") or shutil.which("clang")
    if compiler is None:
        pytest.skip("no C compiler on this host")
    _build_dir = tempfile.TemporaryDirectory(prefix="flock_subghz_host_")
    out = Path(_build_dir.name) / "subghz_host_harness"
    cmd = [
        compiler, "-std=c11", "-Wall", "-Wextra", "-Werror", "-O1",
        "-I", str(UNIT_DIR / "host" / "stubs"),
        "-o", str(out),
    ] + [str(s) for s in SOURCES]
    result = subprocess.run(cmd, capture_output=True, text=True)
    assert result.returncode == 0, f"host build failed:\n{result.stderr}"
    _binary = out
    return out


def run(commands):
    """Send command lines to the harness; return its output lines, split into fields."""
    result = subprocess.run(
        [str(harness_binary())],
        input="\n".join(commands) + "\n",
        capture_output=True, text=True, timeout=30,
    )
    assert result.returncode == 0, f"harness failed ({result.returncode}): {result.stderr}"
    return [line.split() for line in result.stdout.splitlines()]
