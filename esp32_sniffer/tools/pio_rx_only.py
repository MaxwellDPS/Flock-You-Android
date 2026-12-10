# PlatformIO post script: after linking, run the receive-only check on the
# firmware image. A failure fails the build.
import os
import subprocess
import sys

Import("env")  # noqa: F821 (provided by PlatformIO)


def rx_only_check(source, target, env):
    elf = str(target[0])
    nm = env.subst("$CC").replace("-gcc", "-nm")
    script = os.path.join(env.subst("$PROJECT_DIR"), "tools", "check_rx_only.py")
    rc = subprocess.call([sys.executable, script, "--elf", elf, "--nm", nm])
    if rc != 0:
        env.Exit(1)


env.AddPostAction("$BUILD_DIR/${PROGNAME}.elf", rx_only_check)  # noqa: F821
