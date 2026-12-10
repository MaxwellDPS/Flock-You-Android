#!/bin/bash
# Shared settings for build.sh and sign.sh (sourced, not executed).
#
# One place for the lunch combo, the source tree and the key directory, so the build and
# the signing step always agree.

DEVICE="${DEVICE:-husky}"
BUILD_TYPE="${BUILD_TYPE:-user}"
SRC_DIR="${SRC_DIR:-/src}"
# Signing keys: docker-compose mounts ./keys at /keys; keys for a device live in
# ${KEYS_DIR}/${DEVICE}. Nothing else should look for keys anywhere else.
KEYS_DIR="${KEYS_DIR:-/keys}"
# shellcheck disable=SC2034 # used by the scripts that source this file
DEVICE_KEYS_DIR="${KEYS_DIR}/${DEVICE}"

# Lunch combo. Current GrapheneOS releases use <device>-<release>-<variant> with the "cur"
# release config (e.g. husky-cur-user). Override LUNCH_TARGET for other trees, e.g.
#   LUNCH_TARGET=aosp_husky-trunk_staging-user   (plain AOSP)
#   LUNCH_TARGET=husky-user                       (older GrapheneOS tags)
LUNCH_TARGET="${LUNCH_TARGET:-${DEVICE}-cur-${BUILD_TYPE}}"

# envsetup.sh and lunch read unset variables, so they cannot run under `set -u`.
setup_build_env() {
    cd "${SRC_DIR}" || exit 1
    local rc=0
    set +eu
    # shellcheck disable=SC1091
    source build/envsetup.sh
    lunch "${LUNCH_TARGET}" || rc=$?
    set -eu
    if [ "${rc}" -ne 0 ]; then
        echo "ERROR: lunch ${LUNCH_TARGET} failed (set LUNCH_TARGET to override)"
        exit 1
    fi
}

# Newest target-files zip produced by `m target-files-package` for DEVICE (empty if none).
find_target_files() {
    local product_out="${SRC_DIR}/out/target/product/${DEVICE}"
    find "${product_out}" -maxdepth 4 -name '*-target_files*.zip' -type f \
        -not -path '*/signed*' -printf '%T@ %p\n' 2>/dev/null \
        | sort -n | tail -1 | cut -d' ' -f2-
}
