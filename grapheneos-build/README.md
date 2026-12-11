# GrapheneOS Build Environment for DGX Spark

Build GrapheneOS with Flock-You OEM integration on NVIDIA DGX Spark.

## Prerequisites

- NVIDIA DGX Spark with Docker and nvidia-container-runtime
- ~500GB free disk space for sources + build
- 128GB+ RAM recommended

## Quick Start

```bash
# 1. Create data directories
sudo mkdir -p /data/grapheneos/{src,out,ccache}
sudo chown -R $USER:$USER /data/grapheneos

# 2. Configure environment
cp .env.example .env
# Edit .env with your device and paths

# 3. Make scripts executable
chmod +x scripts/*.sh

# 4. Start the build container
docker compose up -d

# 5. Enter the container
docker compose exec grapheneos-builder bash

# 6. Inside container - sync sources
/scripts/sync.sh

# 7. Build the Flock-You OEM APK (or provide a prebuilt one, see below)
/scripts/build-oem-apk.sh

# 8. Build GrapheneOS with OEM integration
/scripts/build.sh

# 9. Leave the builder; key generation and signing run in the separate signer service
#    (no host networking, default seccomp, no extra capabilities, keys mounted only there)
exit
docker compose exec grapheneos-signer /scripts/generate-keys.sh   # first time only; prompts for a passphrase

# 10. Sign the build
docker compose exec grapheneos-signer /scripts/sign.sh
```

`build.sh` runs `oem-setup.sh`, which stops with an error unless `./oem-apps/flock-you.apk`
exists. `build-oem-apk.sh` creates it: it copies the app source (mounted read-only at
`/flockyou-src`) to `/tmp/flockyou-build`, runs
`./gradlew assembleOemRelease generateOemSystemFiles` and writes the unsigned APK to
`./oem-apps/flock-you.apk` and the integration files (`Android.bp`, the generated
permission / sysconfig XML files, the optional sepolicy) to `./oem-apps/flockyou-system/`.
It needs an Android SDK in the container (`ANDROID_HOME` or `ANDROID_SDK_ROOT`, or one of
`/opt/android-sdk`, `/usr/lib/android-sdk`, `~/Android/Sdk`); `install-deps.sh` does not
install one. Set `OEM_PACKAGE_NAME` in the container to build with a custom package name.
To skip step 7, put an APK you built elsewhere at `./oem-apps/flock-you.apk`; the
integration files are then taken from the app source's `system/` directory.

`build.sh` and `sign.sh` share the lunch combo from `scripts/common.sh`
(`LUNCH_TARGET`, default `<device>-cur-<build type>`, e.g. `husky-cur-user`; override it for
other trees). `build.sh` builds `target-files-package otatools-package`; `sign.sh` signs that
target-files zip with the keys in `/keys/<device>` (the only key location).

## Supported Devices

| Codename | Device |
|----------|--------|
| husky | Pixel 8 Pro |
| shiba | Pixel 8 |
| felix | Pixel Fold |
| tangorpro | Pixel Tablet |
| lynx | Pixel 7a |
| cheetah | Pixel 7 Pro |
| panther | Pixel 7 |

These are the codenames `scripts/oem-setup.sh` maps to a device tree directory under
`device/google/` (it also maps `bluejay`, `oriole` and `raven`; any other codename is used
as the directory name as is). If the device makefile is not found the script prints a
warning and `vendor/flockyou/flockyou.mk` has to be included by hand.

## OEM Integration

`oem-setup.sh` installs Flock-You into `vendor/flockyou/` as a privileged, platform-signed
system app (`certificate: "platform"` in `Android.bp`, so the ROM build signs the APK) with:

- Privileged app whitelist (`privapp-permissions-flockyou.xml`)
- Pre-granted runtime permissions (`default-permissions-flockyou.xml`)
- Doze / App Standby exemption (`sysconfig-flockyou.xml`)
- An `inherit-product-if-exists` line for `vendor/flockyou/flockyou.mk` appended to the
  device makefile

No SELinux policy is installed: the app runs in the stock `platform_app` domain. The
optional Shannon modem-diagnostic policy (`oem/sepolicy/*.te`) is copied to
`vendor/flockyou/sepolicy-optional/` for reference and is not wired into the build; see
`oem/SHANNON_INTEGRATION.md`. The WiFi monitor-mode sniffer daemon
(`docs/WIFI_MONITOR_DAEMON.md`) is not part of this build either.

The generated `flockyou.mk` also sets `PRODUCT_BRAND := FlockYou`, appends
" Security Edition" to `PRODUCT_MODEL` and sets the properties `ro.flockyou.enabled`,
`ro.flockyou.version` and `persist.flockyou.auto_scan`. The brand and model change applies
to the whole device image, not only the app.

### Customizing OEM Integration

- Permissions: edit the XML files in the app repository's `system/` directory (they are the
  templates for the generated files), not `oem-setup.sh`
- Device branding and system properties: edit the `flockyou.mk` block in
  `scripts/oem-setup.sh`
- App branding and feature flags: see `app/src/oem/README.md` and `OEM_INTEGRATION.md`

## DGX Spark Optimizations

This compose is tuned for DGX Spark:

- 64 CPUs and `MAKEFLAGS=-j64` for the builder container (`build.sh` itself runs
  `m -j$(nproc)`)
- 256GB memory limit
- 100GB ccache
- 32GB tmpfs for intermediates
- GPU access for crypto operations
- Host networking for faster downloads (builder service only)

## Signing Keys

**IMPORTANT**: Keep your signing keys secure and backed up!

### Option 1: File-based Keys (Default)

Keys are stored in `./keys/{device}/`. Back them up immediately after generation.

```bash
/scripts/generate-keys.sh                  # prompts for a passphrase
KEY_PASSPHRASE_FILE=/run/flockyou-secrets/key_passphrase /scripts/generate-keys.sh
/scripts/generate-keys.sh --no-passphrase  # throwaway CI keys only
```

### Option 2: YubiKey Hardware Keys (APK signing only)

Use a YubiKey 5 for hardware-backed APK signing keys that never leave the device.

Limitations:
- Signing a whole target-files package with YubiKey keys is **not implemented**
  (`sign_target_files_apks.py` needs `.pk8` private key files); `USE_YUBIKEY=true sign.sh`
  stops with an error. Use the YubiKey to sign individual APKs.
- The AVB key cannot live on the YubiKey here: avbtool supports only RSA keys and hardware
  vbmeta signing is not implemented. Use the software AVB key from `generate-keys.sh`.
- Change the PIV management key from the factory default first; the script refuses it.
- Put the PIN in `./secrets/yubikey_pin` and the management key in
  `./secrets/yubikey_mgmt_key` (mounted read-only into the signer), or enter them when
  prompted. They are never passed on the command line or in environment variables.
- Certificates exported from the YubiKey go to `/keys/<device>/yubikey/` and never
  overwrite software-key certificates.

```bash
# Generate all keys on YubiKey
/scripts/yubikey-setup.sh generate

# View key info
/scripts/yubikey-setup.sh info

# Sign an APK manually
/scripts/yubikey-setup.sh sign-apk input.apk output.apk releasekey
```

**YubiKey PIV Slot Assignments:**
| Slot | Key |
|------|-----|
| 9a | releasekey |
| 9c | platform |
| 9d | shared |
| 9e | media |
| 82 | networkstack |
| 83 | sdk_sandbox |
| 84 | bluetooth |
| 85 | avb (reserved; not generated, see above) |

### Option 3: step-ca PKI Integration

For enterprise deployments, integrate with step-ca for centrally managed certificates:

```bash
export STEP_CA_URL=https://ca.example.com
export STEP_CA_FINGERPRINT=<fingerprint>
/scripts/yubikey-setup.sh generate
```

This issues certificates from your PKI instead of self-signed.

Lost keys = cannot push OTA updates to existing devices.

## Troubleshooting

### Out of memory during build
`build.sh` passes `-j$(nproc)` to `m`, and `MAKEFLAGS=-j64` is written in
`docker-compose.yml`; neither is read from `.env`. To reduce parallel jobs, change the
`-j` argument in `scripts/build.sh` (and `MAKEFLAGS` in `docker-compose.yml`).

### Repo sync failures
Reduce sync parallelism. `REPO_JOBS` is fixed to 16 in `docker-compose.yml` (the value in
`.env` is not passed to the container), so override it when calling the script:
```bash
REPO_JOBS=8 /scripts/sync.sh
```

### Which `.env` values are used
`docker-compose.yml` reads `DEVICE`, `BUILD_NUMBER`, `GRAPHENEOS_VERSION`,
`GRAPHENEOS_BRANCH`, `GRAPHENEOS_SRC_PATH`, `GRAPHENEOS_OUT_PATH`,
`GRAPHENEOS_CCACHE_PATH`, `FLOCKYOU_SRC_PATH` and, for the signer service only,
`BUILD_TYPE`, `LUNCH_TARGET`, `USE_YUBIKEY`, `STEP_CA_URL` and `STEP_CA_FINGERPRINT`.
`REPO_JOBS`, `JAVA_HEAP` and `CCACHE_SIZE` from `.env.example` are not read. `BUILD_TYPE`
and `LUNCH_TARGET` are not passed to the builder service: export them in the builder shell
before `/scripts/build.sh` if they differ from the defaults.

### Build errors
Clean and retry:
```bash
cd /src
make clean
/scripts/build.sh
```
