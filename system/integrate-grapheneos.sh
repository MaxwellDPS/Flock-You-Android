#!/bin/bash
#
# Flock You - GrapheneOS Integration Helper Script
#
# This script automates the integration of Flock You into a GrapheneOS
# (or other AOSP-based ROM) build tree.
#
# Usage:
#   ./integrate-grapheneos.sh <grapheneos-source-path> [signing-mode]
#
# Arguments:
#   grapheneos-source-path  Path to GrapheneOS/AOSP source tree
#   signing-mode            "platform" (default) or "presigned"
#
# Examples:
#   ./integrate-grapheneos.sh ~/grapheneos
#   ./integrate-grapheneos.sh ~/grapheneos presigned
#

set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(dirname "$SCRIPT_DIR")"

# Colors for output
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m' # No Color

print_info() {
    echo -e "${GREEN}[INFO]${NC} $1"
}

print_warn() {
    echo -e "${YELLOW}[WARN]${NC} $1"
}

print_error() {
    echo -e "${RED}[ERROR]${NC} $1"
}

# Check arguments
if [ -z "$1" ]; then
    echo "Usage: $0 <grapheneos-source-path> [signing-mode]"
    echo ""
    echo "Arguments:"
    echo "  grapheneos-source-path  Path to GrapheneOS/AOSP source tree"
    echo "  signing-mode            'platform' (default) or 'presigned'"
    echo ""
    echo "Examples:"
    echo "  $0 ~/grapheneos"
    echo "  $0 ~/grapheneos presigned"
    exit 1
fi

AOSP_ROOT="$1"
SIGNING_MODE="${2:-platform}"
TARGET_DIR="$AOSP_ROOT/vendor/flockyou"

# Validate AOSP source tree
if [ ! -f "$AOSP_ROOT/build/envsetup.sh" ]; then
    print_error "Invalid AOSP/GrapheneOS source path: $AOSP_ROOT"
    print_error "Expected to find build/envsetup.sh"
    exit 1
fi

# Validate signing mode
if [ "$SIGNING_MODE" != "platform" ] && [ "$SIGNING_MODE" != "presigned" ]; then
    print_error "Invalid signing mode: $SIGNING_MODE"
    print_error "Valid options: 'platform' or 'presigned'"
    exit 1
fi

print_info "Flock You - GrapheneOS Integration"
print_info "==================================="
print_info "Source path: $AOSP_ROOT"
print_info "Target path: $TARGET_DIR"
print_info "Signing mode: $SIGNING_MODE"
echo ""

# Check if APK exists, if not, build it
if [ "$SIGNING_MODE" = "platform" ]; then
    APK_DIR="$PROJECT_ROOT/app/build/outputs/apk/oem/release"
    BUILD_CMD="assembleOemRelease"
else
    APK_DIR="$PROJECT_ROOT/app/build/outputs/apk/system/release"
    BUILD_CMD="assembleSystemRelease"
fi

# The oem flavor (and sideload/system without FLOCKYOU_RELEASE_* signing env vars) is built
# unsigned, so Gradle names the output app-<flavor>-release-unsigned.apk. Accept either name and
# take the most recently built one, so a stale APK from an earlier build cannot win.
find_apk() {
    local candidate newest=""
    for candidate in "$APK_DIR"/*-release.apk "$APK_DIR"/*-release-unsigned.apk; do
        [ -f "$candidate" ] || continue
        if [ -z "$newest" ] || [ "$candidate" -nt "$newest" ]; then
            newest="$candidate"
        fi
    done
    echo "$newest"
}

APK_PATH="$(find_apk)"

if [ -z "$APK_PATH" ]; then
    print_warn "APK not found in: $APK_DIR"
    print_info "Building APK with: ./gradlew $BUILD_CMD"

    cd "$PROJECT_ROOT"
    if [ -f "./gradlew" ]; then
        ./gradlew "$BUILD_CMD"
    else
        print_error "Gradle wrapper not found. Please build the APK manually:"
        print_error "  cd $PROJECT_ROOT && ./gradlew $BUILD_CMD"
        exit 1
    fi

    APK_PATH="$(find_apk)"
    if [ -z "$APK_PATH" ]; then
        print_error "Build failed or APK not found after build in: $APK_DIR"
        exit 1
    fi
fi

print_info "Using APK: $APK_PATH"

case "$APK_PATH" in
    *-unsigned.apk)
        if [ "$SIGNING_MODE" = "presigned" ]; then
            print_error "APK is unsigned, but 'presigned' mode needs an APK you have already signed."
            print_error "Sign it (apksigner) and re-run, or use 'platform' mode so the ROM build signs it."
            exit 1
        fi
        print_info "APK is unsigned; the ROM build will sign it with the platform key."
        ;;
esac
echo ""

# Custom OEM package name (oem flavor only): the static XMLs in this directory
# name com.flockyou, so use the generated ones instead.
DEFAULT_PACKAGE="com.flockyou"
PACKAGE_NAME="${OEM_PACKAGE_NAME:-}"
if [ -z "$PACKAGE_NAME" ] && [ -f "$PROJECT_ROOT/gradle.properties" ]; then
    PACKAGE_NAME="$(sed -n 's/^[[:space:]]*OEM_PACKAGE_NAME[[:space:]]*=[[:space:]]*//p' "$PROJECT_ROOT/gradle.properties" | tail -n 1 | tr -d '[:space:]')"
fi
PACKAGE_NAME="${PACKAGE_NAME:-$DEFAULT_PACKAGE}"

PRIVAPP_XML="$SCRIPT_DIR/privapp-permissions-flockyou.xml"
DEFAULT_PERMS_XML="$SCRIPT_DIR/default-permissions-flockyou.xml"
SYSCONFIG_XML="$SCRIPT_DIR/sysconfig-flockyou.xml"

if [ "$SIGNING_MODE" = "platform" ] && [ "$PACKAGE_NAME" != "$DEFAULT_PACKAGE" ]; then
    GENERATED_DIR="$PROJECT_ROOT/app/build/generated/oem"
    GENERATED_SUFFIX="${PACKAGE_NAME//./-}"
    PRIVAPP_XML="$GENERATED_DIR/privapp-permissions-$GENERATED_SUFFIX.xml"
    DEFAULT_PERMS_XML="$GENERATED_DIR/default-permissions-$GENERATED_SUFFIX.xml"
    SYSCONFIG_XML="$GENERATED_DIR/sysconfig-$GENERATED_SUFFIX.xml"
    print_info "Custom OEM package name: $PACKAGE_NAME"

    # Always regenerate: a stale allowlist that misses a privileged permission the manifest
    # now requests makes an enforcing (user build) device fail to boot. The Gradle tasks are
    # incremental on the templates and package name, so this is cheap when nothing changed.
    print_info "Generating permission files with: ./gradlew generateOemSystemFiles"
    rm -f "$PRIVAPP_XML" "$DEFAULT_PERMS_XML" "$SYSCONFIG_XML"
    (cd "$PROJECT_ROOT" && ./gradlew generateOemSystemFiles -POEM_PACKAGE_NAME="$PACKAGE_NAME")
    if [ ! -f "$PRIVAPP_XML" ] || [ ! -f "$DEFAULT_PERMS_XML" ] || [ ! -f "$SYSCONFIG_XML" ]; then
        print_error "Generated permission files not found in: $GENERATED_DIR"
        exit 1
    fi
else
    PACKAGE_NAME="$DEFAULT_PACKAGE"
fi

# Create target directory
print_info "Creating target directory..."
mkdir -p "$TARGET_DIR"

# Copy files
print_info "Copying integration files..."
# Only Android.bp is installed. Android.mk defines the same "FlockYou" module, and
# having both in one directory is a duplicate-module build error. Use Android.mk by
# hand only on legacy make-only trees (and then do not copy Android.bp).
cp "$SCRIPT_DIR/Android.bp" "$TARGET_DIR/"
rm -f "$TARGET_DIR/Android.mk"
cp "$SCRIPT_DIR/flockyou.mk" "$TARGET_DIR/"
# Android.bp references all three XML files as module sources; a missing one fails the build.
cp "$PRIVAPP_XML" "$TARGET_DIR/privapp-permissions-flockyou.xml"
cp "$DEFAULT_PERMS_XML" "$TARGET_DIR/default-permissions-flockyou.xml"
cp "$SYSCONFIG_XML" "$TARGET_DIR/sysconfig-flockyou.xml"
cp "$APK_PATH" "$TARGET_DIR/FlockYou.apk"

# Modify Android.bp for signing mode if presigned
if [ "$SIGNING_MODE" = "presigned" ]; then
    print_info "Configuring for presigned APK..."
    # Soong's android_app_import takes `presigned: true`; it has no "PRESIGNED" certificate name.
    sed -i.bak 's/^    certificate: "platform",$/    presigned: true,/' "$TARGET_DIR/Android.bp"
    rm -f "$TARGET_DIR/Android.bp.bak"
fi

print_info "Files copied successfully!"
echo ""

# Display next steps
print_info "Integration complete!"
echo ""
echo "Next steps:"
echo ""
echo "1. Add FlockYou to your device configuration. Edit your device.mk:"
echo "   ${YELLOW}PRODUCT_PACKAGES += FlockYou${NC}"
echo ""
echo "   Or include the makefile:"
echo "   ${YELLOW}\$(call inherit-product, vendor/flockyou/flockyou.mk)${NC}"
echo ""
echo "2. Build your ROM as usual:"
echo "   ${YELLOW}source build/envsetup.sh${NC}"
echo "   ${YELLOW}lunch <target>${NC}"
echo "   ${YELLOW}m${NC}"
echo ""
echo "The app will be installed to /system_ext/priv-app/FlockYou/"
echo "with privileged permissions pre-granted."
echo ""

if [ "$SIGNING_MODE" = "platform" ]; then
    print_info "Using platform signing - app will have OEM privileges"
    print_info "(IMEI/IMSI access, full modem access, etc.)"
else
    print_info "Using presigned APK - app will have System privileges"
    print_info "(No IMEI/IMSI access, limited modem access)"
fi

echo ""
print_info "Done!"
