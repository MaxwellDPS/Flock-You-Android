#!/bin/bash
# CI helper for signing release APKs before they are published (used by
# .github/workflows/release-on-tag.yml and the create_release jobs in android-ci.yml).
#
#   ci-release-signing.sh mode
#       Decides the signing mode from KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS and
#       KEY_PASSWORD (repository secrets passed in as env):
#         all four set  -> mode=keystore  (keystore decoded to $RUNNER_TEMP/release-keystore.jks)
#         none set      -> mode=ephemeral (one-off self-signed key; releases NOT upgradable)
#         some set      -> error (partial configuration is a mistake)
#       Writes mode=<...> to $GITHUB_OUTPUT.
#
#   ci-release-signing.sh sign <mode> <flavor>
#       Makes sure app/build/outputs/apk/<flavor>/release/app-<flavor>-release.apk exists and
#       is signed: keeps a Gradle-signed APK (keystore mode, sideload/system), otherwise signs
#       the unsigned output with apksigner - with the release keystore (passwords from
#       FLOCKYOU_RELEASE_STORE_PASSWORD / FLOCKYOU_RELEASE_KEY_PASSWORD, alias from
#       FLOCKYOU_RELEASE_KEY_ALIAS) or with a freshly generated one-off key in $RUNNER_TEMP.
#       Passwords are passed via env:, never on a command line. Runs apksigner verify and
#       writes cert_sha256=<signing certificate SHA-256> to $GITHUB_OUTPUT.
#       An unsigned APK is never left behind.
set -euo pipefail

: "${RUNNER_TEMP:?RUNNER_TEMP must be set}"
GITHUB_OUTPUT="${GITHUB_OUTPUT:-/dev/null}"
KEYSTORE_FILE="${RUNNER_TEMP}/release-keystore.jks"

cmd_mode() {
    local set_count=0 missing=() name
    for name in KEYSTORE_BASE64 KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD; do
        if [ -n "${!name:-}" ]; then
            set_count=$((set_count + 1))
        else
            missing+=("${name}")
        fi
    done
    if [ "${set_count}" -eq 4 ]; then
        printf '%s' "${KEYSTORE_BASE64}" | base64 -d > "${KEYSTORE_FILE}"
        chmod 600 "${KEYSTORE_FILE}"
        echo "Signing mode: keystore (long-lived release key)"
        echo "mode=keystore" >> "${GITHUB_OUTPUT}"
    elif [ "${set_count}" -eq 0 ]; then
        echo "::warning title=One-off signing key::No release keystore secrets are configured (KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD). This release is signed with a one-off key generated for this run: it cannot be installed over a previous release, and later releases cannot be installed over it, without uninstalling (which erases the app's data)."
        echo "mode=ephemeral" >> "${GITHUB_OUTPUT}"
    else
        echo "::error title=Incomplete signing configuration::Some release keystore secrets are set but these are missing: ${missing[*]}. Set all four (KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD) or none."
        exit 1
    fi
}

apksigner_bin() {
    local dir
    dir="$(ls -d "${ANDROID_HOME:?ANDROID_HOME must be set}"/build-tools/*/ 2>/dev/null | sort -V | tail -1)"
    if [ -z "${dir}" ] || [ ! -x "${dir}apksigner" ]; then
        echo "::error::apksigner not found under ${ANDROID_HOME}/build-tools" >&2
        exit 1
    fi
    echo "${dir}apksigner"
}

cmd_sign() {
    local mode="$1" flavor="$2"
    local out="app/build/outputs/apk/${flavor}/release"
    local signed="${out}/app-${flavor}-release.apk"
    local unsigned="${out}/app-${flavor}-release-unsigned.apk"
    local apksigner
    apksigner="$(apksigner_bin)"

    case "${mode}" in
        keystore)
            if [ -f "${unsigned}" ]; then
                # oem flavor (never Gradle-signed), or a build without the signing env.
                : "${FLOCKYOU_RELEASE_STORE_PASSWORD:?}" "${FLOCKYOU_RELEASE_KEY_PASSWORD:?}" "${FLOCKYOU_RELEASE_KEY_ALIAS:?}"
                "${apksigner}" sign \
                    --ks "${KEYSTORE_FILE}" \
                    --ks-pass env:FLOCKYOU_RELEASE_STORE_PASSWORD \
                    --ks-key-alias "${FLOCKYOU_RELEASE_KEY_ALIAS}" \
                    --key-pass env:FLOCKYOU_RELEASE_KEY_PASSWORD \
                    --v4-signing-enabled false \
                --out "${signed}" \
                    "${unsigned}"
                rm -f "${unsigned}"
            elif [ ! -f "${signed}" ]; then
                echo "::error::No release APK found in ${out}"
                exit 1
            fi
            ;;
        ephemeral)
            if [ ! -f "${unsigned}" ]; then
                echo "::error::Expected an unsigned APK at ${unsigned}"
                exit 1
            fi
            local ks="${RUNNER_TEMP}/one-off-signing.p12"
            rm -f "${ks}"
            # Random password for this run only, exported for keytool/apksigner env: lookups.
            CI_ONE_OFF_KEY_PASS="$(openssl rand -hex 32)"
            export CI_ONE_OFF_KEY_PASS
            echo "::add-mask::${CI_ONE_OFF_KEY_PASS}"
            keytool -genkeypair -noprompt \
                -keystore "${ks}" -storetype PKCS12 \
                -storepass:env CI_ONE_OFF_KEY_PASS -keypass:env CI_ONE_OFF_KEY_PASS \
                -alias one-off -keyalg RSA -keysize 3072 -validity 10000 \
                -dname "CN=Flock You one-off CI key (${GITHUB_RUN_ID:-local}), O=FlockYou"
            "${apksigner}" sign \
                --ks "${ks}" \
                --ks-pass env:CI_ONE_OFF_KEY_PASS \
                --ks-key-alias one-off \
                --key-pass env:CI_ONE_OFF_KEY_PASS \
                --v4-signing-enabled false \
                --out "${signed}" \
                "${unsigned}"
            rm -f "${unsigned}" "${ks}"
            unset CI_ONE_OFF_KEY_PASS
            ;;
        *)
            echo "::error::Unknown signing mode '${mode}'"
            exit 1
            ;;
    esac

    if ls "${out}"/*-unsigned.apk >/dev/null 2>&1; then
        echo "::error::An unsigned APK is still present in ${out}; refusing to continue."
        exit 1
    fi
    local certs sha
    certs="$("${apksigner}" verify --print-certs "${signed}")"
    echo "${certs}"
    sha="$(printf '%s\n' "${certs}" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | head -1)"
    if [ -z "${sha}" ]; then
        echo "::error::Could not read the signing certificate digest of ${signed}"
        exit 1
    fi
    echo "Signing certificate SHA-256: ${sha}"
    echo "cert_sha256=${sha}" >> "${GITHUB_OUTPUT}"
}

case "${1:-}" in
    mode) cmd_mode ;;
    sign) cmd_sign "${2:?mode}" "${3:?flavor}" ;;
    *) echo "Usage: $0 mode | sign <keystore|ephemeral> <flavor>"; exit 1 ;;
esac
