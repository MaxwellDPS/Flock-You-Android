import ctypes
import os
from pathlib import Path
import subprocess


def test_background_wifi_policy_and_arm_truth_table(tmp_path):
    root = Path(__file__).parents[2]
    source = tmp_path / 'wifi_policy.c'
    library = tmp_path / 'wifi_policy.dylib'
    source.write_text(
        '#include "helpers/probe_wifi_policy.h"\n'
        'int active_allowed(int policy, int armed) {\n'
        '    return flock_probe_background_wifi_active_allowed(policy != 0, armed != 0) ? 1 : 0;\n'
        '}\n'
    )
    subprocess.run([
        os.environ.get('CC', 'cc'), '-std=c11', '-shared', '-fPIC', '-Wall', '-Wextra', '-Werror',
        f'-I{root}', str(source), '-o', str(library)
    ], check=True)
    lib = ctypes.CDLL(str(library))
    lib.active_allowed.argtypes = [ctypes.c_int, ctypes.c_int]
    lib.active_allowed.restype = ctypes.c_int
    assert lib.active_allowed(0, 0) == 0
    assert lib.active_allowed(0, 1) == 0
    assert lib.active_allowed(1, 0) == 0
    assert lib.active_allowed(1, 1) == 1
    assert lib.active_allowed(0, 1) == 0  # arm expiry forces passive despite the saved ON policy
