#!/bin/bash
set -euo pipefail

# YubiKey + step-ca/step-kms signing setup for GrapheneOS
# Requires: YubiKey 5 with PIV support, step-cli, step-kms-plugin

DEVICE="${DEVICE:-husky}"
KEYS_DIR="${KEYS_DIR:-/keys}"
# Certificates exported from the YubiKey go to their own directory so they never overwrite
# the certificates of software keys (generate-keys.sh) in ${KEYS_DIR}/${DEVICE}.
YUBIKEY_EXPORT_DIR="${YUBIKEY_EXPORT_DIR:-${KEYS_DIR}/${DEVICE}/yubikey}"
# The PIN is never taken from the command line or a plain environment variable: it is read
# from YUBIKEY_PIN_FILE (e.g. a Docker secret at /run/secrets/yubikey_pin) or prompted for.
YUBIKEY_PIN_FILE="${YUBIKEY_PIN_FILE:-}"
YUBIKEY_PIN=""
# PIV management key: no default. The factory default key is refused.
YUBIKEY_MGMT_KEY_FILE="${YUBIKEY_MGMT_KEY_FILE:-}"
YUBIKEY_MGMT_KEY="${YUBIKEY_MGMT_KEY:-}"
FACTORY_MGMT_KEY="010203040506070801020304050607080102030405060708"
PKCS11_LIB="${PKCS11_LIB:-/usr/lib/x86_64-linux-gnu/libykcs11.so}"
STEP_CA_URL="${STEP_CA_URL:-}"
STEP_CA_FINGERPRINT="${STEP_CA_FINGERPRINT:-}"

# PIV slot assignments for GrapheneOS keys
# 9a - Authentication (releasekey)
# 9c - Digital Signature (platform)
# 9d - Key Management (shared)
# 9e - Card Authentication (media)
# 82-95 - Retired slots for additional keys

declare -A KEY_SLOTS=(
    ["releasekey"]="9a"
    ["platform"]="9c"
    ["shared"]="9d"
    ["media"]="9e"
    ["networkstack"]="82"
    ["sdk_sandbox"]="83"
    ["bluetooth"]="84"
    ["avb"]="85"
)

echo "=== YubiKey Signing Setup for GrapheneOS ==="
echo "Device: ${DEVICE}"
echo "YubiKey export directory: ${YUBIKEY_EXPORT_DIR}"

# Check for required tools
check_dependencies() {
    echo "Checking dependencies..."

    local missing=()

    command -v step &>/dev/null || missing+=("step-cli")
    command -v ykman &>/dev/null || missing+=("yubikey-manager")
    command -v pkcs11-tool &>/dev/null || missing+=("opensc")

    if [ "${#missing[@]}" -gt 0 ]; then
        echo "ERROR: Missing required tools: ${missing[*]}"
        echo ""
        echo "Install with:"
        echo "  apt-get install -y opensc yubikey-manager"
        echo "  wget https://dl.smallstep.com/gh-release/cli/docs-cli-install/v0.25.0/step-cli_0.25.0_amd64.deb"
        echo "  dpkg -i step-cli_0.25.0_amd64.deb"
        echo "  step plugin install kms"
        exit 1
    fi

    # Check step-kms-plugin
    if ! step kms --help &>/dev/null; then
        echo "Installing step-kms-plugin..."
        step plugin install kms
    fi

    echo "All dependencies satisfied"
}

# Detect YubiKey
detect_yubikey() {
    echo "Detecting YubiKey..."

    if ! ykman info &>/dev/null; then
        echo "ERROR: No YubiKey detected"
        echo "Please insert your YubiKey and try again"
        exit 1
    fi

    echo "YubiKey detected:"
    ykman info | head -5

    # Check PIV capability
    if ! ykman piv info &>/dev/null; then
        echo "ERROR: PIV not available on this YubiKey"
        exit 1
    fi
}

# Get the PIN from YUBIKEY_PIN_FILE or an interactive prompt (never argv / plain env)
get_pin() {
    if [ -n "${YUBIKEY_PIN}" ]; then
        return 0
    fi
    if [ -n "${YUBIKEY_PIN_FILE}" ]; then
        if [ ! -r "${YUBIKEY_PIN_FILE}" ]; then
            echo "ERROR: YUBIKEY_PIN_FILE=${YUBIKEY_PIN_FILE} is not readable"
            exit 1
        fi
        IFS= read -r YUBIKEY_PIN < "${YUBIKEY_PIN_FILE}" || true
    else
        echo -n "Enter YubiKey PIV PIN: "
        IFS= read -rs YUBIKEY_PIN
        echo ""
    fi
    if [ -z "${YUBIKEY_PIN}" ]; then
        echo "ERROR: empty YubiKey PIN"
        exit 1
    fi
}

# Write the PIN to a private temp file (for tools that read a PIN file); caller removes it.
make_pin_file() {
    local f
    f="$(mktemp)"
    chmod 600 "${f}"
    printf '%s' "${YUBIKEY_PIN}" > "${f}"
    echo "${f}"
}

# Get the PIV management key and refuse the factory default
get_mgmt_key() {
    if [ -z "${YUBIKEY_MGMT_KEY}" ] && [ -n "${YUBIKEY_MGMT_KEY_FILE}" ]; then
        IFS= read -r YUBIKEY_MGMT_KEY < "${YUBIKEY_MGMT_KEY_FILE}" || true
    fi
    if [ -z "${YUBIKEY_MGMT_KEY}" ]; then
        echo -n "Enter YubiKey PIV management key (hex): "
        IFS= read -rs YUBIKEY_MGMT_KEY
        echo ""
    fi
    YUBIKEY_MGMT_KEY="$(printf '%s' "${YUBIKEY_MGMT_KEY}" | tr -d '[:space:]' | tr '[:lower:]' '[:upper:]')"
    if [ -z "${YUBIKEY_MGMT_KEY}" ]; then
        echo "ERROR: no PIV management key given"
        exit 1
    fi
    if [ "${YUBIKEY_MGMT_KEY}" = "${FACTORY_MGMT_KEY}" ]; then
        echo "ERROR: the YubiKey still uses the factory-default PIV management key."
        echo "Change it first (ykman piv access change-management-key --generate --protect)"
        echo "and pass the new key via YUBIKEY_MGMT_KEY_FILE or the prompt."
        exit 1
    fi
}

# Map a key name to its PIV slot, failing for unknown names
slot_for() {
    local key_name="$1"
    if [ -z "${KEY_SLOTS[$key_name]+x}" ]; then
        echo "ERROR: unknown key name '${key_name}' (known: ${!KEY_SLOTS[*]})" >&2
        exit 1
    fi
    echo "${KEY_SLOTS[$key_name]}"
}

# Java KeyStore alias (the certificate's CKA_LABEL as exposed by libykcs11) for a PIV slot.
# Override with APK_SIGN_KEY_ALIAS if your PKCS#11 module labels objects differently; list
# them with: keytool -list -storetype PKCS11 -keystore NONE \
#   -providerClass sun.security.pkcs11.SunPKCS11 -providerArg <pkcs11.conf>
ykcs11_alias_for_slot() {
    case "$1" in
        9a) echo "X.509 Certificate for PIV Authentication" ;;
        9c) echo "X.509 Certificate for Digital Signature" ;;
        9d) echo "X.509 Certificate for Key Management" ;;
        9e) echo "X.509 Certificate for Card Authentication" ;;
        8[2-9]|9[0-5])
            # Retired key slots 82..95 are "Retired Key 1".."Retired Key 20"
            echo "X.509 Certificate for Retired Key $(( 16#$1 - 16#82 + 1 ))" ;;
        *) echo "ERROR: no alias mapping for slot $1" >&2; exit 1 ;;
    esac
}

# Generate key in YubiKey slot
generate_yubikey_key() {
    local key_name="$1"
    local slot
    slot="$(slot_for "$key_name")"
    # APK signing keys must be RSA (RSA4096 needs YubiKey firmware 5.7+; use RSA2048 otherwise)
    local key_type="${2:-RSA4096}"
    local pub="${YUBIKEY_EXPORT_DIR}/${key_name}_pub.pem"

    echo "Generating ${key_name} in slot ${slot}..."
    if [ -e "${pub}" ]; then
        echo "  ERROR: ${pub} already exists; refusing to overwrite. Move it away first."
        exit 1
    fi

    # Check if slot already has a key
    if ykman piv keys export "${slot}" /dev/null 2>/dev/null; then
        echo "  WARNING: Slot ${slot} already has a key"
        read -r -p "  Overwrite? (y/N) " confirm
        if [ "${confirm}" != "y" ]; then
            echo "  Skipping ${key_name}"
            return 0
        fi
    fi

    # Generate key on YubiKey.
    # NOTE: ykman only accepts the management key as an argument or at its own prompt; it is
    # visible in this container's process list while ykman runs.
    ykman piv keys generate \
        --algorithm "${key_type}" \
        --pin-policy ONCE \
        --touch-policy CACHED \
        --management-key "${YUBIKEY_MGMT_KEY}" \
        "${slot}" \
        "${pub}"

    # Generate self-signed certificate. No --pin: ykman prompts for the PIN itself.
    ykman piv certificates generate \
        --subject "CN=GrapheneOS ${key_name}" \
        --valid-days 3650 \
        --management-key "${YUBIKEY_MGMT_KEY}" \
        "${slot}" \
        "${pub}"

    echo "  Generated ${key_name} in slot ${slot}"
}

# Generate key with step-ca (if configured)
generate_stepca_key() {
    local key_name="$1"
    local slot
    slot="$(slot_for "$key_name")"

    if [ -z "${STEP_CA_URL}" ]; then
        echo "step-ca not configured, using self-signed"
        generate_yubikey_key "$key_name"
        return
    fi

    echo "Generating ${key_name} with step-ca..."

    for f in "${key_name}_csr_pub.pem" "${key_name}.csr" "${key_name}.crt"; do
        if [ -e "${YUBIKEY_EXPORT_DIR}/${f}" ]; then
            echo "  ERROR: ${YUBIKEY_EXPORT_DIR}/${f} already exists; refusing to overwrite."
            exit 1
        fi
    done

    # Generate key on YubiKey (RSA: APK signing keys must be RSA)
    ykman piv keys generate \
        --algorithm RSA4096 \
        --pin-policy ONCE \
        --touch-policy CACHED \
        --management-key "${YUBIKEY_MGMT_KEY}" \
        "${slot}" \
        "${YUBIKEY_EXPORT_DIR}/${key_name}_csr_pub.pem"

    # Create CSR using step-kms; the PIN is passed through a private file (pin-source),
    # not on the command line. (Untested against hardware in this repo.)
    get_pin
    local pin_file
    pin_file="$(make_pin_file)"
    step certificate create \
        --csr \
        --kms "yubikey:pin-source=${pin_file}" \
        --key "yubikey:slot-id=${slot}" \
        "GrapheneOS ${key_name}" \
        "${YUBIKEY_EXPORT_DIR}/${key_name}.csr" || { rm -f "${pin_file}"; exit 1; }
    rm -f "${pin_file}"

    # Sign with step-ca
    step ca sign \
        --ca-url "${STEP_CA_URL}" \
        --root "${STEP_CA_FINGERPRINT}" \
        --not-after 8760h \
        "${YUBIKEY_EXPORT_DIR}/${key_name}.csr" \
        "${YUBIKEY_EXPORT_DIR}/${key_name}.crt"

    # Import certificate to YubiKey
    ykman piv certificates import \
        --management-key "${YUBIKEY_MGMT_KEY}" \
        "${slot}" \
        "${YUBIKEY_EXPORT_DIR}/${key_name}.crt"

    echo "  Generated ${key_name} with step-ca certificate"
}

# Export public key in Android signing format
export_android_pubkey() {
    local key_name="$1"
    local slot
    slot="$(slot_for "$key_name")"
    local pem="${YUBIKEY_EXPORT_DIR}/${key_name}.x509.pem"
    local der="${YUBIKEY_EXPORT_DIR}/${key_name}.x509.der"

    echo "Exporting ${key_name} public key for Android..."
    if [ -e "${pem}" ] || [ -e "${der}" ]; then
        echo "  ERROR: ${pem} or ${der} already exists; refusing to overwrite."
        exit 1
    fi

    # Export certificate (to the YubiKey export dir, never over software-key certificates)
    ykman piv certificates export "${slot}" "${pem}"

    # Convert to DER
    openssl x509 -in "${pem}" -outform DER -out "${der}"

    echo "  Exported ${key_name}.x509.pem and ${key_name}.x509.der"
}

# Create PKCS#11 configuration for Android signing
create_pkcs11_config() {
    echo "Creating PKCS#11 configuration..."

    cat > "${YUBIKEY_EXPORT_DIR}/yubikey-pkcs11.conf" << EOF
# YubiKey PKCS#11 configuration (SunPKCS11) for apksigner
name = YubiKey
library = ${PKCS11_LIB}
slot = 0
EOF

    cat > "${YUBIKEY_EXPORT_DIR}/yubikey-signing.conf" << EOF
# GrapheneOS YubiKey signing configuration
# Source this file before signing

export ANDROID_PK11_LIB="${PKCS11_LIB}"
export ANDROID_PK11_SLOT="0"

# Key slot mappings
export RELEASEKEY_SLOT="${KEY_SLOTS[releasekey]}"
export PLATFORM_SLOT="${KEY_SLOTS[platform]}"
export SHARED_SLOT="${KEY_SLOTS[shared]}"
export MEDIA_SLOT="${KEY_SLOTS[media]}"
export NETWORKSTACK_SLOT="${KEY_SLOTS[networkstack]}"
export SDK_SANDBOX_SLOT="${KEY_SLOTS[sdk_sandbox]}"
export BLUETOOTH_SLOT="${KEY_SLOTS[bluetooth]}"
export AVB_SLOT="${KEY_SLOTS[avb]}"

# step-kms URIs for each key
export RELEASEKEY_KMS="yubikey:slot-id=${KEY_SLOTS[releasekey]}"
export PLATFORM_KMS="yubikey:slot-id=${KEY_SLOTS[platform]}"
export SHARED_KMS="yubikey:slot-id=${KEY_SLOTS[shared]}"
export MEDIA_KMS="yubikey:slot-id=${KEY_SLOTS[media]}"
export NETWORKSTACK_KMS="yubikey:slot-id=${KEY_SLOTS[networkstack]}"
export SDK_SANDBOX_KMS="yubikey:slot-id=${KEY_SLOTS[sdk_sandbox]}"
export BLUETOOTH_KMS="yubikey:slot-id=${KEY_SLOTS[bluetooth]}"
export AVB_KMS="yubikey:slot-id=${KEY_SLOTS[avb]}"
EOF

    echo "Created ${YUBIKEY_EXPORT_DIR}/yubikey-signing.conf"
}

# Generate all keys
generate_all_keys() {
    mkdir -p "${YUBIKEY_EXPORT_DIR}"

    echo ""
    echo "=== Generating GrapheneOS Signing Keys on YubiKey ==="
    echo ""
    echo "This will generate keys in the following PIV slots:"
    for key in "${!KEY_SLOTS[@]}"; do
        echo "  ${key}: slot ${KEY_SLOTS[$key]}"
    done
    echo ""

    read -r -p "Continue? (y/N) " confirm
    if [ "${confirm}" != "y" ]; then
        echo "Aborted"
        exit 0
    fi

    get_mgmt_key

    # Generate APK signing keys (need RSA for Android compatibility)
    for key in releasekey platform shared media networkstack sdk_sandbox bluetooth; do
        generate_yubikey_key "$key" "RSA4096"
        export_android_pubkey "$key"
    done

    # AVB: not generated on the YubiKey. avbtool only supports RSA keys
    # (SHA256_RSA2048/4096/8192 algorithms; the previous ECCP384 key could never sign vbmeta),
    # and vbmeta signing through the YubiKey (avbtool --signing_helper) is not implemented
    # here. Use the RSA software AVB key from generate-keys.sh.
    echo ""
    echo "NOTE: AVB key not generated on the YubiKey: avbtool requires an RSA key and hardware"
    echo "      vbmeta signing is not implemented. Use generate-keys.sh for the AVB key."

    create_pkcs11_config

    echo ""
    echo "=== Key Generation Complete ==="
    echo ""
    echo "Keys stored on YubiKey and public keys exported to:"
    echo "  ${YUBIKEY_EXPORT_DIR}/"
    echo ""
    echo "IMPORTANT: The private keys NEVER leave the YubiKey!"
    echo "Back up your YubiKey's PIV management key and PIN securely."
}

# Sign APK using YubiKey
sign_apk_yubikey() {
    local input_apk="$1"
    local output_apk="$2"
    local key_name="${3:-releasekey}"
    local slot alias
    if [ -z "${input_apk}" ] || [ -z "${output_apk}" ]; then
        echo "Usage: $0 sign-apk input.apk output.apk [keyname]"
        exit 1
    fi
    slot="$(slot_for "$key_name")"
    # The alias follows the key's slot (platform -> 9c, ...), never a hard-coded 9a.
    alias="${APK_SIGN_KEY_ALIAS:-$(ykcs11_alias_for_slot "${slot}")}"
    local conf="${YUBIKEY_EXPORT_DIR}/yubikey-pkcs11.conf"
    if [ ! -f "${conf}" ]; then
        echo "ERROR: ${conf} not found (run: $0 generate)"
        exit 1
    fi

    echo "Signing APK with YubiKey key '${key_name}' (slot ${slot}, alias '${alias}')..."

    get_pin
    local pin_file
    pin_file="$(make_pin_file)"

    # Use apksigner with PKCS#11; the PIN is read from a private file, not argv.
    apksigner sign \
        --ks NONE \
        --ks-type PKCS11 \
        --ks-key-alias "${alias}" \
        --provider-class sun.security.pkcs11.SunPKCS11 \
        --provider-arg "${conf}" \
        --ks-pass "file:${pin_file}" \
        --out "${output_apk}" \
        "${input_apk}" || { rm -f "${pin_file}"; exit 1; }
    rm -f "${pin_file}"

    # Confirm the APK carries the certificate exported for the requested key's slot
    local cert="${YUBIKEY_EXPORT_DIR}/${key_name}.x509.pem"
    if [ -f "${cert}" ]; then
        local expected actual
        expected="$(openssl x509 -in "${cert}" -noout -fingerprint -sha256 \
            | sed 's/.*=//; s/://g' | tr '[:upper:]' '[:lower:]')"
        actual="$(apksigner verify --print-certs "${output_apk}" \
            | sed -n 's/.*certificate SHA-256 digest: //p' | head -1)"
        if [ "${expected}" != "${actual}" ]; then
            echo "ERROR: ${output_apk} is not signed with the ${key_name} certificate (slot ${slot})."
            rm -f "${output_apk}"
            exit 1
        fi
    else
        echo "WARNING: ${cert} not found; could not confirm which key signed the APK."
    fi

    echo "Signed: ${output_apk}"
}

# Sign with step-kms (alternative method)
sign_with_step_kms() {
    local input_file="$1"
    local output_sig="$2"
    local key_name="${3:-releasekey}"
    local slot
    slot="$(slot_for "$key_name")"

    echo "Signing with step-kms (slot ${slot})..."

    get_pin

    # Use a temporary file for PIN to avoid exposing it in process list
    local pin_file
    pin_file="$(make_pin_file)"

    # The yubikey KMS URI reads the PIN from pin-source. (Untested against hardware here.)
    step kms sign \
        --kms "yubikey:pin-source=${pin_file}" \
        --in "${input_file}" \
        --out "${output_sig}" \
        "yubikey:slot-id=${slot}" || { rm -f "${pin_file}"; exit 1; }

    rm -f "${pin_file}"

    echo "Signature: ${output_sig}"
}

# Create signing wrapper for GrapheneOS build system
create_signing_wrapper() {
    echo "Creating GrapheneOS signing wrapper..."

    local wrapper_file="${YUBIKEY_EXPORT_DIR}/sign_target_files_apks_yubikey.sh"
    mkdir -p "${YUBIKEY_EXPORT_DIR}"

    cat > "${wrapper_file}" << 'WRAPPER_OUTER'
#!/bin/bash
set -euo pipefail

# GrapheneOS target-files signing with YubiKey keys: NOT IMPLEMENTED.
#
# sign_target_files_apks.py (and signapk.jar behind it) needs every key as a .pk8 private key
# file next to its .x509.pem certificate; it has no PKCS#11 path for APK signing. Pointing it
# at a directory of certificates exported from a YubiKey either fails, or - if software keys
# from generate-keys.sh sit in the same directory - silently signs with those software keys.
# This wrapper therefore refuses to run instead of producing a misleadingly signed build.
#
# Options: sign target files with software keys (sign.sh with USE_YUBIKEY=false), or sign
# individual APKs on the YubiKey with `yubikey-setup.sh sign-apk`.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if compgen -G "${SCRIPT_DIR}/*.pk8" >/dev/null || compgen -G "${SCRIPT_DIR}/../*.pk8" >/dev/null; then
    echo "ERROR: .pk8 private key files found next to the YubiKey certificates (${SCRIPT_DIR})."
    echo "In YubiKey mode no software private keys may be present: they would be used instead"
    echo "of the YubiKey. Move them away or sign in software mode."
    exit 1
fi

echo "ERROR: hardware (YubiKey/PKCS#11) signing of target-files packages is not implemented."
echo "sign_target_files_apks.py requires .pk8 private key files. Use software keys"
echo "(USE_YUBIKEY=false /scripts/sign.sh) or sign single APKs with yubikey-setup.sh sign-apk."
exit 1
WRAPPER_OUTER

    chmod +x "${wrapper_file}"

    echo "Created signing wrapper at:"
    echo "  ${wrapper_file}"
}

# Show key info
show_key_info() {
    echo "=== YubiKey PIV Key Information ==="
    echo ""

    for key in "${!KEY_SLOTS[@]}"; do
        slot="${KEY_SLOTS[$key]}"
        echo "--- ${key} (slot ${slot}) ---"
        ykman piv certificates export "${slot}" - 2>/dev/null | \
            openssl x509 -noout -subject -dates 2>/dev/null || \
            echo "  (no certificate)"
        echo ""
    done
}

# Main
case "${1:-}" in
    generate)
        check_dependencies
        detect_yubikey
        generate_all_keys
        create_signing_wrapper
        ;;
    info)
        detect_yubikey
        show_key_info
        ;;
    sign-apk)
        check_dependencies
        detect_yubikey
        sign_apk_yubikey "${2:-}" "${3:-}" "${4:-releasekey}"
        ;;
    sign-file)
        check_dependencies
        detect_yubikey
        sign_with_step_kms "${2:-}" "${3:-}" "${4:-releasekey}"
        ;;
    wrapper)
        create_signing_wrapper
        ;;
    *)
        echo "Usage: $0 <command>"
        echo ""
        echo "Commands:"
        echo "  generate     Generate all signing keys on YubiKey"
        echo "  info         Show key information"
        echo "  sign-apk     Sign an APK (usage: sign-apk input.apk output.apk [keyname])"
        echo "  sign-file    Sign a file with step-kms (usage: sign-file input output.sig [keyname])"
        echo "  wrapper      Create GrapheneOS signing wrapper script"
        echo ""
        echo "Environment variables:"
        echo "  DEVICE              Target device (default: husky)"
        echo "  KEYS_DIR            Keys directory (default: /keys)"
        echo "  YUBIKEY_EXPORT_DIR  Where YubiKey certificates are exported (default: KEYS_DIR/DEVICE/yubikey)"
        echo "  YUBIKEY_PIN_FILE    File holding the PIV PIN (prompted if not set)"
        echo "  YUBIKEY_MGMT_KEY_FILE  File holding the PIV management key (prompted if not set;"
        echo "                      the factory default key is refused)"
        echo "  APK_SIGN_KEY_ALIAS  Override the PKCS#11 alias derived from the key's slot"
        echo "  STEP_CA_URL         step-ca server URL (optional)"
        echo "  STEP_CA_FINGERPRINT step-ca root fingerprint (optional)"
        ;;
esac
