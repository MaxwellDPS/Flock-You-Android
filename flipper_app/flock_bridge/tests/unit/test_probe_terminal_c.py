"""How a probe operation ends (handlers/probes/runtime/probe_terminal.h).

Regression: on a disarmed Flipper every positive reply was turned into
"cancelled", also for a command that is allowed without the arm (BLE scanning
back to passive, 0x11 with active_mode = 0). On the legacy path that became an
Error frame with code 0.
"""
import ctypes
import itertools
import os
from pathlib import Path
import subprocess

import pytest

COMPLETED, CANCELLED, TIMEOUT, INTERRUPTED = 1, 3, 4, 5
ERR_NONE, ERR_BUSY, ERR_TIMEOUT = 0x00, 0x04, 0x05


@pytest.fixture(scope='module')
def lib(tmp_path_factory):
    root = Path(__file__).parents[2]
    tmp = tmp_path_factory.mktemp('probe_terminal')
    source = tmp / 'probe_terminal.c'
    library = tmp / 'probe_terminal.dylib'
    source.write_text(
        '#include "handlers/probes/runtime/probe_terminal.h"\n'
        'int terminal(int cancel, int arm_required, int armed, int deadline, int stopping) {\n'
        '    uint8_t error = 0xEE;\n'
        '    FlockProbeResult r = flock_probe_terminal_result(\n'
        '        cancel != 0, arm_required != 0, armed != 0, deadline != 0, stopping != 0, &error);\n'
        '    return ((int)r << 8) | error;\n'
        '}\n'
        'int cancelled(int cancel, int arm_required, int armed) {\n'
        '    return flock_probe_terminal_cancelled(cancel != 0, arm_required != 0, armed != 0);\n'
        '}\n'
        'int legacy_code(int result, int error, int has_detail) {\n'
        '    const char* detail = has_detail ? "given" : 0;\n'
        '    int code = flock_probe_legacy_error_code((FlockProbeResult)result, (uint8_t)error, &detail);\n'
        '    return (code << 8) | (detail ? (detail[0] == \'g\' ? 1 : 2) : 0);\n'
        '}\n'
    )
    subprocess.run([
        os.environ.get('CC', 'cc'), '-std=c11', '-shared', '-fPIC', '-Wall', '-Wextra', '-Werror',
        f'-I{root}', str(source), '-o', str(library)
    ], check=True)
    return ctypes.CDLL(str(library))


def terminal(lib, cancel=0, arm_required=0, armed=0, deadline=0, stopping=0):
    value = lib.terminal(cancel, arm_required, armed, deadline, stopping)
    return value >> 8, value & 0xFF


def test_command_allowed_without_the_arm_completes_on_a_disarmed_flipper(lib):
    # BLE back to passive: the handler never asks for the arm
    assert terminal(lib, arm_required=0, armed=0) == (COMPLETED, ERR_NONE)
    assert terminal(lib, arm_required=0, armed=1) == (COMPLETED, ERR_NONE)
    assert lib.cancelled(0, 0, 0) == 0


def test_command_that_needed_the_arm_and_lost_it_is_cancelled(lib):
    assert terminal(lib, arm_required=1, armed=0) == (CANCELLED, ERR_NONE)
    assert terminal(lib, arm_required=1, armed=1) == (COMPLETED, ERR_NONE)
    assert lib.cancelled(0, 1, 0) == 1
    assert lib.cancelled(0, 1, 1) == 0


def test_a_cancel_from_the_phone_always_cancels(lib):
    for arm_required, armed in itertools.product((0, 1), repeat=2):
        assert terminal(lib, cancel=1, arm_required=arm_required, armed=armed)[0] == CANCELLED
        assert lib.cancelled(1, arm_required, armed) == 1


def test_precedence_cancel_then_deadline_and_exit_over_both(lib):
    assert terminal(lib, armed=1, deadline=1) == (TIMEOUT, ERR_TIMEOUT)
    assert terminal(lib, cancel=1, armed=1, deadline=1) == (CANCELLED, ERR_NONE)
    for cancel, arm_required, armed, deadline in itertools.product((0, 1), repeat=4):
        assert terminal(lib, cancel, arm_required, armed, deadline, stopping=1) == (INTERRUPTED, ERR_NONE)


def test_whole_truth_table_without_exit(lib):
    for cancel, arm_required, armed, deadline in itertools.product((0, 1), repeat=4):
        expected = COMPLETED
        if cancel or (arm_required and not armed):
            expected = CANCELLED
        elif deadline:
            expected = TIMEOUT
        assert terminal(lib, cancel, arm_required, armed, deadline)[0] == expected


def test_legacy_error_frame_never_carries_code_zero(lib):
    # A code that is there is kept, with the caller's text
    assert lib.legacy_code(TIMEOUT, ERR_TIMEOUT, 1) == (ERR_TIMEOUT << 8) | 1
    assert lib.legacy_code(TIMEOUT, ERR_TIMEOUT, 0) == (ERR_TIMEOUT << 8) | 0
    # Cancelled / interrupted have no code of their own: BUSY, and a text
    for result in (CANCELLED, INTERRUPTED):
        assert lib.legacy_code(result, ERR_NONE, 0) == (ERR_BUSY << 8) | 2
        assert lib.legacy_code(result, ERR_NONE, 1) == (ERR_BUSY << 8) | 1
