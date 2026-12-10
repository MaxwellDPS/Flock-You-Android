#!/bin/bash
set -euo pipefail

# Build the Flock-You APK from source and prepare for OEM integration

FLOCKYOU_SRC="${FLOCKYOU_SRC:-/flockyou-src}"
OUTPUT_DIR="${OUTPUT_DIR:-/oem-apps}"
BUILD_DIR="${BUILD_DIR:-/tmp/flockyou-build}"

echo "=== Building Flock-You APK for OEM Integration ==="
echo "Source: ${FLOCKYOU_SRC}"
echo "Build dir: ${BUILD_DIR}"
echo "Output: ${OUTPUT_DIR}"

if [ ! -d "${FLOCKYOU_SRC}" ]; then
    echo "ERROR: Flock-You source not found at ${FLOCKYOU_SRC}"
    echo "Mount the source directory when running the container"
    exit 1
fi

# Source is mounted read-only, so copy to a writable location
echo "Copying source to build directory..."
rm -rf "${BUILD_DIR}"
mkdir -p "${BUILD_DIR}"
# Do not copy the host's build outputs or machine-local files: a stale APK or allowlist from
# a host build must never be picked up instead of the fresh output, and local.properties
# (host SDK path, possibly secrets) does not belong in the container.
tar -C "${FLOCKYOU_SRC}" \
    --exclude=./app/build --exclude=./build --exclude=./.gradle \
    --exclude=./local.properties --exclude=./keystore.properties \
    -cf - . | tar -C "${BUILD_DIR}" -xf -

cd "${BUILD_DIR}"

# Check for gradlew
if [ ! -f "./gradlew" ]; then
    echo "ERROR: gradlew not found in source directory"
    exit 1
fi

chmod +x ./gradlew

# Ensure Android SDK is available (may need to be installed separately)
if [ -z "${ANDROID_HOME:-}" ] && [ -z "${ANDROID_SDK_ROOT:-}" ]; then
    echo "WARNING: ANDROID_HOME/ANDROID_SDK_ROOT not set"
    echo "Checking for SDK in common locations..."

    for sdk_path in /opt/android-sdk /usr/lib/android-sdk "${HOME}/Android/Sdk"; do
        if [ -d "${sdk_path}" ]; then
            export ANDROID_HOME="${sdk_path}"
            export ANDROID_SDK_ROOT="${sdk_path}"
            echo "Found SDK at: ${sdk_path}"
            break
        fi
    done

    if [ -z "${ANDROID_HOME:-}" ]; then
        echo "ERROR: Android SDK not found"
        echo "Install SDK or set ANDROID_HOME environment variable"
        exit 1
    fi
fi

# Build the OEM flavor only. `assembleRelease` would build every flavor, and the
# sideload/system APKs must never be the one embedded in the ROM.
echo "Building OEM release APK..."
GRADLE_EXTRA_ARGS=()
if [ -n "${OEM_PACKAGE_NAME:-}" ]; then
    GRADLE_EXTRA_ARGS+=("-POEM_PACKAGE_NAME=${OEM_PACKAGE_NAME}")
fi
./gradlew assembleOemRelease generateOemSystemFiles \
    "${GRADLE_EXTRA_ARGS[@]+"${GRADLE_EXTRA_ARGS[@]}"}" \
    -Porg.gradle.parallel=true \
    -Porg.gradle.workers.max=32 \
    -Porg.gradle.caching=true \
    --no-daemon \
    --stacktrace

# Find and copy the APK. With product flavors the output is
# app/build/outputs/apk/<flavor>/<buildType>/. The oem flavor has no Gradle signingConfig, so
# the file is app-oem-release-unsigned.apk (the ROM build signs it with the platform key).
# The build dir starts without app/build, so whatever is here was produced by this build.
APK_DIR="app/build/outputs/apk/oem/release"
APK_PATH=""
if [ -f "${APK_DIR}/app-oem-release-unsigned.apk" ]; then
    APK_PATH="${APK_DIR}/app-oem-release-unsigned.apk"
elif [ -f "${APK_DIR}/app-oem-release.apk" ]; then
    APK_PATH="${APK_DIR}/app-oem-release.apk"
fi

if [ -z "${APK_PATH}" ]; then
    echo "ERROR: APK not found after build"
    echo "Build output structure:"
    find . -name "*.apk" -type f 2>/dev/null || echo "No APK files found"
    exit 1
fi

mkdir -p "${OUTPUT_DIR}"
cp "${APK_PATH}" "${OUTPUT_DIR}/flock-you.apk"

# Ship the integration files next to the APK so oem-setup.sh uses the same
# allowlist / default grants / sysconfig the app repo maintains (single source of truth).
# Use the files generateOemSystemFiles rendered for the package name this APK was built
# with; the static system/*.xml name com.flockyou and are wrong for a custom OEM_PACKAGE_NAME.
GEN_DIR="app/build/generated/oem"
shopt -s nullglob
privapp=("${GEN_DIR}"/privapp-permissions-*.xml)
defperms=("${GEN_DIR}"/default-permissions-*.xml)
sysconfig=("${GEN_DIR}"/sysconfig-*.xml)
shopt -u nullglob
if [ "${#privapp[@]}" -ne 1 ] || [ "${#defperms[@]}" -ne 1 ] || [ "${#sysconfig[@]}" -ne 1 ]; then
    echo "ERROR: expected exactly one generated privapp/default-permissions/sysconfig XML in ${GEN_DIR}"
    ls -la "${GEN_DIR}" 2>/dev/null || true
    exit 1
fi
mkdir -p "${OUTPUT_DIR}/flockyou-system"
cp system/Android.bp "${OUTPUT_DIR}/flockyou-system/"
cp "${privapp[0]}" "${OUTPUT_DIR}/flockyou-system/privapp-permissions-flockyou.xml"
cp "${defperms[0]}" "${OUTPUT_DIR}/flockyou-system/default-permissions-flockyou.xml"
cp "${sysconfig[0]}" "${OUTPUT_DIR}/flockyou-system/sysconfig-flockyou.xml"
mkdir -p "${OUTPUT_DIR}/flockyou-system/sepolicy"
cp oem/sepolicy/*.te "${OUTPUT_DIR}/flockyou-system/sepolicy/" 2>/dev/null || true

# Cleanup build directory to save space
echo "Cleaning up build directory..."
rm -rf "${BUILD_DIR}"

echo "=== APK Build Complete ==="
echo "APK: ${OUTPUT_DIR}/flock-you.apk"
ls -la "${OUTPUT_DIR}/flock-you.apk"
