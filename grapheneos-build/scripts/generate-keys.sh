#!/bin/bash
set -euo pipefail

# Generate GrapheneOS signing keys (APK keys via make_key, AVB key via openssl).
#
# Keys are protected with a passphrase. It is prompted for (twice), or read from the file
# named by KEY_PASSPHRASE_FILE. For throwaway CI keys only, pass --no-passphrase to create
# unencrypted keys.
#
# Note: encrypted keys must be decrypted for signing (GrapheneOS script/decrypt-keys, or
# enter the passphrase when sign_target_files_apks / release.sh prompt for it).

DEVICE="${DEVICE:-husky}"
KEYS_DIR="${KEYS_DIR:-/keys}"
KEY_SIZE="${KEY_SIZE:-4096}"
KEY_PASSPHRASE_FILE="${KEY_PASSPHRASE_FILE:-}"
NO_PASSPHRASE=false

for arg in "$@"; do
    case "${arg}" in
        --no-passphrase) NO_PASSPHRASE=true ;;
        -h|--help)
            echo "Usage: $0 [--no-passphrase]"
            echo "  KEY_PASSPHRASE_FILE=<file>  read the passphrase from a file instead of prompting"
            echo "  --no-passphrase             create UNENCRYPTED keys (CI / throwaway keys only)"
            exit 0
            ;;
        *) echo "Unknown argument: ${arg}"; exit 1 ;;
    esac
done

echo "=== Generating GrapheneOS Signing Keys ==="
echo "Device: ${DEVICE}"
echo "Output: ${KEYS_DIR}/${DEVICE}"
echo "Key size: ${KEY_SIZE}"

PASSPHRASE=""
if [ "${NO_PASSPHRASE}" = "true" ]; then
    echo "WARNING: --no-passphrase given; keys will be stored UNENCRYPTED."
elif [ -n "${KEY_PASSPHRASE_FILE}" ]; then
    IFS= read -r PASSPHRASE < "${KEY_PASSPHRASE_FILE}" || true
else
    IFS= read -rs -p "Key passphrase: " PASSPHRASE; echo ""
    IFS= read -rs -p "Repeat passphrase: " PASSPHRASE2; echo ""
    if [ "${PASSPHRASE}" != "${PASSPHRASE2}" ]; then
        echo "ERROR: passphrases do not match"
        exit 1
    fi
    unset PASSPHRASE2
fi
if [ "${NO_PASSPHRASE}" != "true" ] && [ -z "${PASSPHRASE}" ]; then
    echo "ERROR: empty passphrase (use --no-passphrase to create unencrypted keys deliberately)"
    exit 1
fi

umask 077
mkdir -p "${KEYS_DIR}/${DEVICE}"
cd "${KEYS_DIR}/${DEVICE}"

# Key names required for GrapheneOS
KEYS=(
    "releasekey"
    "platform"
    "shared"
    "media"
    "networkstack"
    "sdk_sandbox"
    "bluetooth"
)

# AVB key for verified boot
AVB_KEY="avb"

echo "Generating APK signing keys..."
for key in "${KEYS[@]}"; do
    if [ ! -f "${key}.pk8" ]; then
        echo "  Generating ${key}..."
        # make_key reads the password from stdin (blank = unencrypted).
        printf '%s\n%s\n' "${PASSPHRASE}" "${PASSPHRASE}" | /src/development/tools/make_key "${key}" \
            "/CN=GrapheneOS ${key}/"
    else
        echo "  ${key} already exists, skipping"
    fi
done

echo "Generating AVB key..."
if [ ! -f "${AVB_KEY}.pem" ]; then
    # avbtool only supports RSA keys.
    tmp_key="$(mktemp "${AVB_KEY}.XXXXXX")"
    trap 'rm -f "${tmp_key}"' EXIT
    openssl genrsa -out "${tmp_key}" "${KEY_SIZE}"
    /src/external/avb/avbtool.py extract_public_key \
        --key "${tmp_key}" \
        --output "${AVB_KEY}_pubkey.bin"
    if [ "${NO_PASSPHRASE}" = "true" ]; then
        mv "${tmp_key}" "${AVB_KEY}.pem"
    else
        # Same format GrapheneOS's encrypt-keys script uses (PKCS#8, scrypt).
        printf '%s' "${PASSPHRASE}" | openssl pkcs8 -topk8 -scrypt \
            -in "${tmp_key}" -out "${AVB_KEY}.pem" -passout stdin
        rm -f "${tmp_key}"
    fi
    trap - EXIT
else
    echo "  AVB key already exists, skipping"
fi
unset PASSPHRASE

echo ""
echo "=== Keys Generated ==="
echo "IMPORTANT: Back up these keys (and the passphrase) securely!"
echo "Lost keys = cannot update your devices"
ls -la "${KEYS_DIR}/${DEVICE}/"
