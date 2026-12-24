# Self-update (OEM builds)

The OEM build is signed with the phone's platform key and lives in the OS image, so no app store
can update it. `com.flockyou.update` lets it update itself without an OS build.

1. `./chaos app publish FlockYou --apk <oem apk>` in the ChaOS repository signs the APK once per
   phone model (each has its own platform key) and uploads it with a feed file,
   `<URL_APP_UPDATES>/<package>/<device>.json`.
2. The app reads that file when the user presses "Check for updates" (Settings > App updates), or
   once a day if "Update automatically" is on (off by default; charging and unmetered network only).
3. It streams the APK and its v4 signature (`.idsig`) into a `PackageInstaller` session, checking
   size and SHA-256, and commits it. Android may ask the user to confirm.
4. Android restarts the app (`MY_PACKAGE_REPLACED`), which starts scanning again if it was on.

```json
{
  "package": "com.flockyou",
  "device": "komodo",
  "versionCode": 15899,
  "versionName": "0.1.58-oem",
  "apk":   {"url": "https://...", "size": 66000000, "sha256": "..."},
  "idsig": {"url": "https://...", "size": 500000, "sha256": "..."}
}
```

## What protects it

The feed is not signed. Android is the gate: it installs an update only if it has the installed
app's signer and is not older. Whoever controls the server can withhold an update, not forge one.
Requests are https only and follow the Tor setting. The server sees the IP address and phone model.

GrapheneOS-based images refuse updates of system apps without fs-verity; the `.idsig` provides it.

## Limits

- A version that needs a **new privileged permission** still needs an OS build: the allowlist is in
  the image. `app publish` refuses such an APK.
- An automatic run offers each version to Android once. A version that was refused or dismissed is
  installed from the App updates page.
