#!/bin/bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source-path=SCRIPTDIR
source "${SCRIPT_DIR}/common.sh"

# Targets: the target-files package is what sign.sh signs, and otatools-package provides
# the signing tools release.sh needs. Some devices also need e.g. vendorbootimage /
# vendorkernelbootimage listed explicitly (see the GrapheneOS build docs); add them here.
BUILD_TARGETS="${BUILD_TARGETS:-target-files-package otatools-package}"

echo "=== Building GrapheneOS ==="
echo "Device: ${DEVICE}"
echo "Build type: ${BUILD_TYPE}"
echo "Lunch target: ${LUNCH_TARGET}"
echo "Targets: ${BUILD_TARGETS}"
# BUILD_JOBS: empty or unset means all cores
BUILD_JOBS="${BUILD_JOBS:-$(nproc)}"
echo "Parallel jobs: ${BUILD_JOBS}"

setup_build_env

# Apply OEM customizations
if [ -f "${SCRIPT_DIR}/oem-setup.sh" ]; then
    echo "Applying OEM customizations..."
    "${SCRIPT_DIR}/oem-setup.sh"
fi

# Build (m comes from envsetup.sh and reads unset variables too)
echo "Starting build..."
set +u
# shellcheck disable=SC2086 # BUILD_TARGETS is a space-separated list of make goals
time m -j"${BUILD_JOBS}" ${BUILD_TARGETS}
set -u

echo "=== Build complete ==="
TARGET_FILES="$(find_target_files)"
if [ -z "${TARGET_FILES}" ]; then
    echo "ERROR: no target-files zip found under out/target/product/${DEVICE}"
    exit 1
fi
echo "Target files: ${TARGET_FILES}"
ls -la "out/target/product/${DEVICE}"/*.img 2>/dev/null || true
