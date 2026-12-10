#!/usr/bin/env python3
"""
Check that every signature|privileged permission requested by the system and oem builds is
allowlisted in the privapp-permissions XML files.

A priv-app that requests a privileged permission missing from its privapp-permissions
allowlist makes a device with ro.control_privapp_permissions=enforce (every user build)
refuse to boot. Run this before shipping an image:

    scripts/check-privapp-allowlist.py                 # merges manifests, generates OEM files
    scripts/check-privapp-allowlist.py --no-gradle     # use what is already in app/build

What it does:
  1. Runs `./gradlew :app:processSystemDebugMainManifest :app:processOemDebugMainManifest
     generateOemSystemFiles` (debug variants: same uses-permission set as release, and no
     release build is needed). Pass extra Gradle -P options after `--`, e.g.
     `-- -POEM_PACKAGE_NAME=com.partner.app -POEM_FEATURE_SHANNON_DIAG_ENABLED=true`.
  2. Reads the merged manifests and collects every <uses-permission>.
  3. Reads the protection levels of platform permissions from the newest
     $ANDROID_HOME/platforms/android-*/android.jar with aapt2.
  4. Fails if a requested permission whose protection level has the "privileged" flag is not
     listed in system/privapp-permissions-flockyou.xml or in every generated
     app/build/generated/oem/privapp-permissions-*.xml.
Permissions the SDK platform does not know (newer than the installed android.jar, e.g.
SATELLITE_COMMUNICATION on an API 34 SDK) are reported as warnings; check them against the
target OS release (or pass --platform pointing at a newer android.jar).
"""
import argparse
import glob
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
PROTECTION_FLAG_PRIVILEGED = 0x10
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
VARIANTS = ["systemDebug", "oemDebug"]


def version_key(path):
    return [int(x) if x.isdigit() else x for x in re.split(r"[^0-9A-Za-z]+", path)]


def find_sdk_tool(sdk, pattern):
    matches = sorted(glob.glob(os.path.join(sdk, pattern)), key=version_key)
    return matches[-1] if matches else None


def platform_protection_levels(aapt2, android_jar):
    out = subprocess.run(
        [aapt2, "dump", "xmltree", android_jar, "--file", "AndroidManifest.xml"],
        check=True, capture_output=True, text=True,
    ).stdout
    levels = {}
    current = None
    for line in out.splitlines():
        stripped = line.strip()
        if stripped.startswith("E: "):
            current = {"tag": stripped.split()[1]}
        elif current is not None and current["tag"] == "permission":
            m = re.search(r':name\(0x01010003\)="([^"]+)"', stripped)
            if m:
                current["name"] = m.group(1)
            m = re.search(r":protectionLevel\(0x01010009\)=0x([0-9a-fA-F]+)", stripped)
            if m:
                current["level"] = int(m.group(1), 16)
            if "name" in current and "level" in current:
                levels[current["name"]] = current["level"]
    return levels


def merged_manifest(variant):
    candidates = glob.glob(
        os.path.join(ROOT, "app/build/intermediates/merged_manifest*", variant, "**", "AndroidManifest.xml"),
        recursive=True,
    )
    candidates = [c for c in candidates if os.path.isfile(c)]
    if not candidates:
        return None
    return max(candidates, key=os.path.getmtime)


def requested_permissions(manifest):
    root = ET.parse(manifest).getroot()
    perms = set()
    for tag in ("uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m"):
        for el in root.iter(tag):
            name = el.get(ANDROID_NS + "name")
            if name:
                perms.add(name)
    return perms


def allowlisted(xml_path):
    root = ET.parse(xml_path).getroot()
    result = {}
    for pkg in root.iter("privapp-permissions"):
        names = {p.get("name") for p in pkg.iter("permission")}
        result[pkg.get("package")] = names
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--no-gradle", action="store_true", help="do not run Gradle; use existing build outputs")
    parser.add_argument("--platform", help="path to an android.jar to read protection levels from")
    parser.add_argument("--strict", action="store_true", help="treat permissions unknown to the SDK as errors")
    parser.add_argument("gradle_args", nargs="*", help="extra Gradle arguments (after --)")
    args = parser.parse_args()

    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        sys.exit("ANDROID_HOME is not set")
    aapt2 = find_sdk_tool(sdk, "build-tools/*/aapt2")
    android_jar = args.platform or find_sdk_tool(sdk, "platforms/android-*/android.jar")
    if not aapt2 or not android_jar:
        sys.exit("aapt2 or platforms/android-*/android.jar not found under " + sdk)

    if not args.no_gradle:
        tasks = [":app:process%s%sMainManifest" % (v[0].upper(), v[1:]) for v in VARIANTS]
        cmd = [os.path.join(ROOT, "gradlew"), "--console=plain", "-q", *tasks, "generateOemSystemFiles",
               *args.gradle_args]
        print("+ " + " ".join(cmd), flush=True)
        subprocess.run(cmd, cwd=ROOT, check=True)

    levels = platform_protection_levels(aapt2, android_jar)
    print("Protection levels from %s (%d permissions)" % (android_jar, len(levels)))

    allowlists = [os.path.join(ROOT, "system/privapp-permissions-flockyou.xml")]
    allowlists += sorted(glob.glob(os.path.join(ROOT, "app/build/generated/oem/privapp-permissions-*.xml")))
    if len(allowlists) < 2:
        print("WARNING: no generated OEM allowlist in app/build/generated/oem (run generateOemSystemFiles)")

    errors = 0
    warnings = 0
    for variant in VARIANTS:
        manifest = merged_manifest(variant)
        if manifest is None:
            print("ERROR: merged manifest for %s not found; run without --no-gradle" % variant)
            errors += 1
            continue
        requested = requested_permissions(manifest)
        privileged = sorted(p for p in requested if p in levels and levels[p] & PROTECTION_FLAG_PRIVILEGED)
        unknown = sorted(p for p in requested if p.startswith("android.permission.") and p not in levels)
        print("\n%s: %d requested, %d privileged" % (variant, len(requested), len(privileged)))
        for allowlist in allowlists:
            for package, names in allowlisted(allowlist).items():
                missing = [p for p in privileged if p not in names]
                rel = os.path.relpath(allowlist, ROOT)
                if missing:
                    errors += len(missing)
                    for p in missing:
                        print("  ERROR: %s (package %s) is missing %s" % (rel, package, p))
                else:
                    print("  OK: %s (package %s) lists all privileged permissions" % (rel, package))
                not_in_sdk = [p for p in unknown if p not in names]
                for p in not_in_sdk:
                    print("  WARNING: %s is unknown to %s and not in %s; verify its protection level "
                          "on the target OS" % (p, os.path.basename(os.path.dirname(android_jar)), rel))
                    warnings += 1
        for p in unknown:
            print("  note: %s not defined in this SDK platform (newer API?)" % p)

    print("\n%d error(s), %d warning(s)" % (errors, warnings))
    if errors or (args.strict and warnings):
        sys.exit(1)


if __name__ == "__main__":
    main()
