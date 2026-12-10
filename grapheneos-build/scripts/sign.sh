#!/bin/bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source-path=SCRIPTDIR
source "${SCRIPT_DIR}/common.sh"

USE_YUBIKEY="${USE_YUBIKEY:-false}"

echo "=== Signing GrapheneOS build ==="
echo "Device: ${DEVICE}"
echo "Lunch target: ${LUNCH_TARGET}"
echo "Keys directory: ${DEVICE_KEYS_DIR}"
echo "YubiKey signing: ${USE_YUBIKEY}"

if [ "${USE_YUBIKEY}" = "true" ]; then
    # sign_target_files_apks.py needs .pk8 private key files; there is no PKCS#11 path
    # for target-files signing here (see yubikey-setup.sh). Refuse rather than silently
    # signing with whatever software keys happen to be present.
    echo "ERROR: YubiKey signing of target-files packages is not implemented."
    echo "Sign with software keys (USE_YUBIKEY=false), or sign individual APKs with"
    echo "  /scripts/yubikey-setup.sh sign-apk input.apk output.apk <keyname>"
    exit 1
fi

if [ ! -f "${DEVICE_KEYS_DIR}/releasekey.pk8" ]; then
    echo "ERROR: Keys not found at ${DEVICE_KEYS_DIR}"
    echo "Generate keys first with: /scripts/generate-keys.sh"
    exit 1
fi

setup_build_env

TARGET_FILES="$(find_target_files)"
if [ -z "${TARGET_FILES}" ]; then
    echo "ERROR: no target-files zip under out/target/product/${DEVICE}; run /scripts/build.sh first"
    exit 1
fi
echo "Target files: ${TARGET_FILES}"

echo "Signing target files..."
RELEASE_SCRIPT=""
for candidate in script/release.sh vendor/grapheneos/script/release.sh; do
    if [ -f "${candidate}" ]; then
        RELEASE_SCRIPT="${candidate}"
        break
    fi
done

if [ -n "${RELEASE_SCRIPT}" ]; then
    # GrapheneOS release.sh reads keys from keys/<device> relative to the source tree.
    # Point that at the one key location instead of keeping a second copy.
    if [ -L keys ]; then
        if [ "$(readlink keys)" != "${KEYS_DIR}" ]; then
            echo "ERROR: ${SRC_DIR}/keys points to $(readlink keys), expected ${KEYS_DIR}"
            exit 1
        fi
    elif [ -e keys ]; then
        echo "ERROR: ${SRC_DIR}/keys exists and is not a symlink to ${KEYS_DIR}; move it away"
        exit 1
    else
        ln -s "${KEYS_DIR}" keys
    fi
    set +u
    "${RELEASE_SCRIPT}" "${DEVICE}"
    set -u
else
    echo "release.sh not found; signing with sign_target_files_apks directly"
    mkdir -p "out/release-${DEVICE}"
    python3 build/tools/releasetools/sign_target_files_apks.py \
        -o \
        -d "${DEVICE_KEYS_DIR}" \
        "${TARGET_FILES}" \
        "out/release-${DEVICE}/signed-target_files.zip"
fi

echo "=== Signing complete ==="
ls -la "out/release-${DEVICE}"*/ 2>/dev/null || true
