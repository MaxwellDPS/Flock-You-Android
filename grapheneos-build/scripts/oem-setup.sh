#!/bin/bash
set -euo pipefail

# OEM Setup Script - Integrates Flock-You app into GrapheneOS build
# This script is called during the build process
#
# UNTESTED EXAMPLE (see ../README.md). It installs the app as a privileged,
# platform-signed import with its allowlists. It does not set up Shannon modem
# diagnostics or the WiFi monitor daemon; both need changes in the device's vendor tree.
#
# Optional: OEM_IMAGE_BRANDING=true also changes PRODUCT_BRAND / PRODUCT_MODEL of the
# WHOLE image (see below). Off by default.

DEVICE="${DEVICE:-husky}"
OEM_APP_DIR="/src/vendor/flockyou"
PREBUILT_APK="/oem-apps/flock-you.apk"

echo "=== Setting up Flock-You OEM Integration ==="

# Integration files (Android.bp, privileged-permission allowlist, default grants,
# sysconfig) are maintained in the app repo under system/. Use those instead of
# inline copies: an inline allowlist drifts from the manifest, and on a user build
# any signature|privileged permission the manifest requests but the allowlist omits
# stops the device from booting.
FLOCKYOU_SRC="${FLOCKYOU_SRC:-/flockyou-src}"
SYSTEM_FILES_DIR=""
for candidate in "/oem-apps/flockyou-system" "${FLOCKYOU_SRC}/system"; do
    if [ -f "${candidate}/Android.bp" ] && [ -f "${candidate}/privapp-permissions-flockyou.xml" ]; then
        SYSTEM_FILES_DIR="${candidate}"
        break
    fi
done

if [ -z "${SYSTEM_FILES_DIR}" ]; then
    echo "ERROR: Flock-You integration files not found."
    echo "Looked in /oem-apps/flockyou-system and ${FLOCKYOU_SRC}/system"
    echo "Run /scripts/build-oem-apk.sh first, or mount the Flock-You source at ${FLOCKYOU_SRC}"
    exit 1
fi

if [ ! -f "${PREBUILT_APK}" ]; then
    echo "ERROR: Prebuilt APK not found at ${PREBUILT_APK}"
    echo "Run /scripts/build-oem-apk.sh first"
    exit 1
fi

# Create vendor directory. Remove the layout older versions of this script generated
# (apps/FlockYou with a second "FlockYou" module, an unused soong_namespace, and an
# unwired custom SELinux domain) so it cannot collide with the files installed below.
mkdir -p "${OEM_APP_DIR}"
rm -rf "${OEM_APP_DIR}/apps" "${OEM_APP_DIR}/overlay"
rm -f "${OEM_APP_DIR}/sepolicy/flockyou.te" \
      "${OEM_APP_DIR}/sepolicy/file_contexts" \
      "${OEM_APP_DIR}/sepolicy/seapp_contexts" \
      "${OEM_APP_DIR}/sepolicy/Android.bp"

echo "Using integration files from: ${SYSTEM_FILES_DIR}"
echo "Using prebuilt APK: ${PREBUILT_APK}"

# Android.bp from system/ defines FlockYou with certificate: "platform" (so the ROM
# build signs it with the platform key and the app runs in OEM mode), privileged,
# system_ext, plus the three prebuilt_etc modules it requires.
cp "${SYSTEM_FILES_DIR}/Android.bp" "${OEM_APP_DIR}/Android.bp"
cp "${SYSTEM_FILES_DIR}/privapp-permissions-flockyou.xml" "${OEM_APP_DIR}/"
cp "${SYSTEM_FILES_DIR}/default-permissions-flockyou.xml" "${OEM_APP_DIR}/"
cp "${SYSTEM_FILES_DIR}/sysconfig-flockyou.xml" "${OEM_APP_DIR}/"
cp "${PREBUILT_APK}" "${OEM_APP_DIR}/FlockYou.apk"

# Create device makefile fragment
cat > "${OEM_APP_DIR}/flockyou.mk" << 'EOF'
# Flock-You OEM Integration

# Include the app in the build. The permission allowlist, default grants and
# sysconfig are `required` modules of FlockYou (see Android.bp) and are installed
# with it; do not also PRODUCT_COPY_FILES them (duplicate install rule).
PRODUCT_PACKAGES += \
    FlockYou
EOF

# No system properties are set: the app reads none (earlier versions of this script wrote
# ro.flockyou.enabled, ro.flockyou.version and persist.flockyou.auto_scan, which nothing
# used).
#
# Image branding is opt-in. PRODUCT_BRAND / PRODUCT_MODEL are the identity of the whole
# device image (Build.BRAND / Build.MODEL for every app), not of this app, so the default
# leaves them alone.
if [ "${OEM_IMAGE_BRANDING:-false}" = "true" ]; then
    cat >> "${OEM_APP_DIR}/flockyou.mk" << 'BRANDING'

# OEM_IMAGE_BRANDING=true: changes the identity of the WHOLE image, not only the app.
PRODUCT_BRAND := FlockYou
PRODUCT_MODEL := $(PRODUCT_MODEL) Security Edition
BRANDING
    echo "OEM_IMAGE_BRANDING=true: PRODUCT_BRAND / PRODUCT_MODEL overridden for the whole image"
fi

# SELinux: a platform-signed priv-app runs in the stock platform_app domain, which
# is what the app expects, so no policy is generated here. (Older versions of this
# script wrote a custom flockyou_app domain that was never added to
# BOARD_SEPOLICY_DIRS; it had no effect and is removed above.)
#
# The Shannon modem-diagnostic policy is copied for reference only. It is NOT wired
# into the build and cannot be: the node has to be relabelled in the DEVICE's vendor
# file_contexts, the vendor modem services need matching rules generated from that
# device's policy, and the node's mode is set in the vendor ueventd.rc. Without those
# the app reports "Access denied" for modem diagnostics. See oem/SHANNON_INTEGRATION.md.
SHANNON_POLICY_DIR=""
for candidate in "${SYSTEM_FILES_DIR}/sepolicy" "${FLOCKYOU_SRC}/oem/sepolicy"; do
    if [ -d "${candidate}" ]; then
        SHANNON_POLICY_DIR="${candidate}"
        break
    fi
done
if [ -n "${SHANNON_POLICY_DIR}" ]; then
    mkdir -p "${OEM_APP_DIR}/sepolicy-optional"
    cp "${SHANNON_POLICY_DIR}"/*.te "${OEM_APP_DIR}/sepolicy-optional/" 2>/dev/null || true
    echo "Optional Shannon sepolicy copied to ${OEM_APP_DIR}/sepolicy-optional (not enabled)"
fi
rmdir "${OEM_APP_DIR}/sepolicy" 2>/dev/null || true

# Map device codenames to their device tree directories
get_device_dir() {
    local device="$1"
    case "${device}" in
        husky|shiba)
            echo "shusky"  # Pixel 8/8 Pro share shusky
            ;;
        felix)
            echo "felix"   # Pixel Fold
            ;;
        tangorpro)
            echo "tangorpro"  # Pixel Tablet
            ;;
        lynx)
            echo "lynx"    # Pixel 7a
            ;;
        cheetah|panther)
            echo "pantah"  # Pixel 7/7 Pro share pantah
            ;;
        bluejay)
            echo "bluejay" # Pixel 6a
            ;;
        oriole|raven)
            echo "raviole" # Pixel 6/6 Pro share raviole
            ;;
        *)
            echo "${device}"
            ;;
    esac
}

DEVICE_DIR=$(get_device_dir "${DEVICE}")

# Try multiple possible locations for device makefile
DEVICE_MK_LOCATIONS=(
    "/src/device/google/${DEVICE_DIR}/device.mk"
    "/src/device/google/${DEVICE}/device.mk"
    "/src/device/google/${DEVICE_DIR}/${DEVICE}.mk"
)

DEVICE_MK=""
for mk_path in "${DEVICE_MK_LOCATIONS[@]}"; do
    if [ -f "${mk_path}" ]; then
        DEVICE_MK="${mk_path}"
        break
    fi
done

if [ -n "${DEVICE_MK}" ]; then
    if ! grep -q "flockyou.mk" "${DEVICE_MK}"; then
        echo "" >> "${DEVICE_MK}"
        echo "# Flock-You OEM Integration" >> "${DEVICE_MK}"
        echo "\$(call inherit-product-if-exists, vendor/flockyou/flockyou.mk)" >> "${DEVICE_MK}"
        echo "Injected Flock-You into device makefile: ${DEVICE_MK}"
    else
        echo "Flock-You already in device makefile"
    fi
else
    echo "WARNING: Device makefile not found for ${DEVICE}"
    echo "Searched locations:"
    for mk_path in "${DEVICE_MK_LOCATIONS[@]}"; do
        echo "  - ${mk_path}"
    done
    echo ""
    echo "You may need to manually include vendor/flockyou/flockyou.mk"
    echo "Or add to build/make/target/product/base_system.mk"
fi

echo "=== OEM Integration Complete ==="
echo "Files created in ${OEM_APP_DIR}:"
find "${OEM_APP_DIR}" -type f
