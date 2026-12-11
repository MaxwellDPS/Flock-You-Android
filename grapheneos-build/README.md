# GrapheneOS Build Environment for DGX Spark

> **Status: untested example.** These scripts have not produced an image that was booted,
> and no known image is built with them. The one image that ships Flock-You as an OEM app
> (ChaOS, a GrapheneOS fork for Pixel 8/9) uses its own tooling and none of the files in
> this directory or `system/integrate-grapheneos.sh`. Read the scripts as a description of
> the steps, and expect to fix them for your tree.
>
> What a working image needs, however it is built:
>
> - the OEM-flavor APK imported as a **privileged, platform-signed** app (`android_app_import`
>   with `certificate: "platform"`, `privileged: true`);
> - a **privapp-permissions** allowlist covering every signature|privileged permission in the
>   manifest (a user build does not boot otherwise) and a **default-permissions** file for the
>   runtime permissions;
> - a sysconfig entry `<allow-in-power-save package="..."/>` so the scanning service is not
>   throttled in Doze. `./gradlew generateOemSystemFiles` writes these three files for the
>   configured package name;
> - for Shannon modem diagnostics: the device-specific SELinux policy and node mode in
>   `oem/SHANNON_INTEGRATION.md` (own type for `/dev/umts_dm0`, matching rules for the vendor
>   modem services, read+write for the platform app domains, mode `0666`). Nothing here sets
>   that up; without it the app reports "Access denied" for modem diagnostics and everything
>   else works;
> - for WiFi monitor mode: the image's sniffer daemon and its socket, reachable by the
>   platform app domains (`docs/WIFI_MONITOR_DAEMON.md`). Not part of these scripts either.

Build GrapheneOS with Flock-You OEM integration on NVIDIA DGX Spark.

## Prerequisites

- An Android SDK if you run `build-oem-apk.sh` in the container: `install-deps.sh` does not
  install one. Otherwise build the OEM APK elsewhere and place it in `./oem-apps/flock-you.apk`
  with the generated integration files in `./oem-apps/flockyou-system/`
- `install-deps.sh` skips step-cli (optional, for step-ca) on hosts that are not amd64: the
  pinned package exists for amd64 only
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
install one. It does not install `ufbt` either, so the APK built here contains no Flipper
application (`flock_bridge.fap` is not tracked in the repository; see `NOTICE.md`). Set
`OEM_PACKAGE_NAME` in the container to build with a custom package name.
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

The generated `flockyou.mk` only adds `FlockYou` to `PRODUCT_PACKAGES`. It sets no system
properties (the app reads none). With `OEM_IMAGE_BRANDING=true` in `.env` it also sets
`PRODUCT_BRAND := FlockYou` and appends " Security Edition" to `PRODUCT_MODEL`; that
changes the identity of the **whole device image** (what every app sees as `Build.BRAND` /
`Build.MODEL`), not only the app, so it is off by default.

### Customizing OEM Integration

- Permissions: edit the XML files in the app repository's `system/` directory (they are the
  templates for the generated files), not `oem-setup.sh`
- Device branding: `OEM_IMAGE_BRANDING` in `.env` (see above)
- App branding and feature flags: see `app/src/oem/README.md` and `OEM_INTEGRATION.md`

## DGX Spark Optimizations

This compose is tuned for DGX Spark:

- 64 CPUs for the builder container; `build.sh` runs `m` with every core unless `BUILD_JOBS` is set
- 256GB memory limit
- 100GB ccache (`CCACHE_SIZE`)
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
Reduce parallel jobs in `.env` (and recreate the container):
```
BUILD_JOBS=32
```

### Repo sync failures
Reduce sync parallelism: set `REPO_JOBS` in `.env` (default 16) and recreate the
container, or override it for one run:
```bash
REPO_JOBS=8 /scripts/sync.sh
```

### Which `.env` values are used
`docker-compose.yml` reads `DEVICE`, `BUILD_NUMBER`, `BUILD_TYPE`, `LUNCH_TARGET`,
`BUILD_JOBS`, `REPO_JOBS`, `JAVA_HEAP`, `CCACHE_SIZE`, `OEM_IMAGE_BRANDING`,
`GRAPHENEOS_VERSION`, `GRAPHENEOS_BRANCH`, `GRAPHENEOS_SRC_PATH`, `GRAPHENEOS_OUT_PATH`,
`GRAPHENEOS_CCACHE_PATH`, `FLOCKYOU_SRC_PATH` and, for the signer service only,
`USE_YUBIKEY`, `STEP_CA_URL` and `STEP_CA_FINGERPRINT`. `BUILD_TYPE` and `LUNCH_TARGET` go
to both services, so `build.sh` and `sign.sh` use the same lunch combo. Values are read when
the container is created: recreate it (`docker compose up -d`) after changing `.env`.

### Build errors
Clean and retry:
```bash
cd /src
make clean
/scripts/build.sh
```
