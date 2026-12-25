# Self-update (sideload and OEM builds)

`com.flockyou.update` lets the app update itself from Settings > App updates. The two builds share
the code and differ in where they look. System builds do not have it.

| | Sideload | OEM |
|---|---|---|
| Source | GitHub releases of `URL_GITHUB_REPO` | `<URL_APP_UPDATES>/<package>/<device>.json` |
| Signed with | the permanent release key | the phone's platform key |
| Switched on by | always | `OEM_FEATURE_SELF_UPDATE_ENABLED` |

Nothing is fetched until the user presses "Check for updates" or turns on "Update automatically".
That switch is **off by default**; when on, the app checks once a day while charging on an
unmetered network.

## Sideload builds

1. The release workflows sign the APK and attach `update-sideload.json`, written by
   `scripts/ci-update-feed.sh`, to the release.
2. A check reads the release list (`api.github.com/repos/<owner>/<repo>/releases`, no token; the
   "latest" address skips pre-releases, which is what this repository publishes). It then reads the
   update files of releases newer than the installed version, newest first, at most five.
3. A release is offered only if its file says `"signing": "permanent"`, its versionCode is higher
   than the installed one, and size and SHA-256 agree with what GitHub reports for the APK.
4. If its certificate is not the installed copy's, the page says that version must be installed by
   hand and that uninstalling erases the data. Nothing is downloaded.
5. Otherwise the APK is downloaded to the cache; size, SHA-256, package name, version and signing
   certificate are checked, and only then does Android's installer get it.

```json
{
  "package": "com.flockyou",
  "flavor": "sideload",
  "versionCode": 16299,
  "versionName": "0.1.62",
  "signing": "permanent",
  "certSha256": "...",
  "apk": {"url": "https://github.com/...", "size": 66000000, "sha256": "..."}
}
```

`signing` is `one-off` when the repository has no signing secrets. Such a release can never be an
update: its key is thrown away. **Updates therefore start working with the first two releases signed
with the permanent key.** A copy from a one-off release must be replaced by hand once. Setting up
the key: [CONTRIBUTING.md](../CONTRIBUTING.md#setting-up-release-signing).

### What Android asks

- The user must allow "Install unknown apps" for Flock-You once. The page asks for it. If an
  automatic check finds a version before that, a notification says so and nothing is downloaded.
- Android may ask to confirm an update. The app shows the prompt, or a notification when it is in
  the background. Android 8 to 11 always asks. Android 12 and later may skip the prompt under its
  own rules (among others, when the app was last installed by itself); the app cannot promise that.

### What GitHub can see

The IP address (a Tor exit's with Tor routing on), the time, and which files are fetched, so also
that someone uses this app and which version they download. The app sends no identifier, no phone
model, no installed version and no detection data; the User-Agent is the plain word `okhttp`.

GitHub allows 60 anonymous requests an hour per IP address. Behind Tor or a shared address that can
be used up by others; the page then says to try again later.

## OEM builds

The OEM build is signed with the phone's platform key and lives in the OS image, so no app store
can update it. This lets it update itself without an OS build.

1. `./chaos app publish FlockYou --apk <oem apk>` in the ChaOS repository signs the APK once per
   phone model (each has its own platform key) and uploads it with a feed file.
2. A check reads that file.
3. The app streams the APK and its v4 signature (`.idsig`) into a `PackageInstaller` session,
   checking size and SHA-256, and commits it. Android may ask the user to confirm.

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

The server sees the IP address and phone model.

GrapheneOS-based images refuse updates of system apps without fs-verity; the `.idsig` provides it.

A version that needs a **new privileged permission** still needs an OS build: the allowlist is in
the image. `app publish` refuses such an APK.

## Both

- After an update Android restarts the app (`MY_PACKAGE_REPLACED`), which starts scanning again if
  it was on.
- The update files are not signed. Android is the gate: it installs an update only if it has the
  installed app's signer and is not older. Whoever controls the server can withhold an update, not
  forge one.
- Requests are https only, a redirect to http is not followed, and they follow the Tor setting.
- An automatic run offers each version once. A version that was refused or dismissed, or that was
  found before installs were allowed, is installed from the App updates page.
