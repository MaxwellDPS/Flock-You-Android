# Signature packs

A signature pack is a file that adds detection patterns to Flock-You without an app update
and without any network access. You get the file however you like (USB, SD card, a message),
pick it in **Settings > Protection > Detection rules > Packs > Import pack** (or search
Settings for "Signature packs"), and the app checks it before anything is used.

- Packs only **add** patterns. A pack has no way to disable, replace or re-score a built-in
  pattern, change a threshold, or touch settings. Pack entries are consulted only for WiFi
  networks and BLE advertisements that no built-in signature (and no custom rule of yours)
  already matched.
- The app never downloads packs or keys and never opens a pack's `sourceUrl`.
- Pack files live in app-private storage (`files/sigpacks/`), their state in the
  `signature_packs` DataStore. Both are erased by the emergency wipe.

## Trust model

Packs are signed with **ECDSA P-256 / SHA-256**. (Ed25519 was the first choice, but Android
only ships it from API 33 and the app supports API 26; P-256 needs no extra library.)

No publisher key is built into the app. You decide whom to trust:

1. The publisher gives you their public key (`*.pub.pem`, or its text) and, through a
   different channel, its fingerprint.
2. **Trusted publisher keys > Import key file / Paste key**. The app shows the key's SHA-256
   fingerprint before you confirm; compare it with the publisher's. (A key shared as a QR code
   can be scanned with any QR reader and pasted.)
3. A pack whose signature matches a trusted key is shown as **Verified** with the key's name.

| Pack | Import | Label | Limits |
|------|--------|-------|--------|
| Signed by a trusted key | one tap | Verified | none |
| Not signed, or signed by a key you have not trusted | only after an explicit warning and a checkbox | Unverified | threat score capped at 89 (HIGH); never CRITICAL |
| Claims a trusted key but the signature does not match | refused | - | - |

Verification is not remembered: every time the pack store changes, both app processes
re-read, re-validate and re-verify every pack file against the current trusted keys. If you
remove a key, its packs become unverified and stop matching until you accept them as
unverified. The `author` field is whatever the pack says; only the key name is checked.

The user's own pattern/category toggles still apply to pack detections (e.g. a pack entry
mapped to `FLOCK_SAFETY_CAMERA` is silent while the Flock Safety category is switched off).

## File format

A `.sigpack` file is a JSON envelope:

```json
{
  "format": "flockyou-sigpack",
  "formatVersion": 1,
  "payload": "<base64 of the pack JSON, UTF-8>",
  "signature": {
    "algorithm": "ECDSA-P256-SHA256",
    "keyId": "<SHA-256 of the signer's public key (DER SubjectPublicKeyInfo), 64 hex digits>",
    "value": "<base64 of the DER-encoded ECDSA signature>"
  }
}
```

- The signature covers the bytes `flockyou-sigpack/1\n` followed by the decoded payload
  bytes, exactly as embedded. No JSON canonicalisation is involved.
- `signature` may be omitted (unsigned pack). `keyId` may be empty; then every trusted key is
  tried, and if none matches the pack is treated as signed by an unknown key (unverified),
  not refused.
- `formatVersion` must be exactly `1`. A signature with an `algorithm` other than
  `ECDSA-P256-SHA256` is treated as invalid (the pack is refused). `signature.value` is at
  most 256 bytes.
- A bare pack JSON (the payload on its own, i.e. the build script's source file) is also
  accepted and is always unsigned.

### Pack JSON (payload)

| Field | Required | Rules |
|-------|----------|-------|
| `id` | yes | 3-64 chars of `a-z 0-9 . _ -`, starting with a letter or digit. Importing a pack with an installed id replaces it (the dialog says so, and flags a downgrade). |
| `name` | yes | 1-80 chars |
| `version` | yes | integer 1-1000000 |
| `author` | yes | 1-80 chars (informational, not authenticated) |
| `created` | yes | date `YYYY-MM-DD` |
| `minAppVersion` | no (1) | lowest app `versionCode` that may load the pack; a pack needing a newer app is refused |
| `description` | no | up to 1000 chars |
| `entries` | yes | 1-500 entries, at most 200 of them regexes, plus up to 5000 `icao_address` entries counted apart. An entry with the same type and pattern as an earlier one is ignored and reported as a warning at import |
| `surveillance` | no (false) | `true` marks the pack's aircraft addresses as a list of surveillance aircraft (see "Aircraft watch lists"). Refused in a pack without `icao_address` entries |

### Entry

| Field | Required | Rules |
|-------|----------|-------|
| `type` | yes | `ssid_regex`, `ble_name_regex`, `mac_oui`, `ble_service_uuid`, `ble_company_id`, `icao_address` |
| `pattern` | yes | see below |
| `deviceType` | yes | a `DeviceType` enum name (`data/model/Detection.kt`), e.g. `FLOCK_SAFETY_CAMERA`. A name this app version does not know is mapped to `UNKNOWN_SURVEILLANCE` and reported as a warning at import, so a pack written for a newer app still detects. |
| `threatScore` | no | integer 0-100 |
| `threatLevel` | no | `CRITICAL` (90-100), `HIGH` (70-89), `MEDIUM` (50-69), `LOW` (30-49), `INFO` (0-29). With both fields the score must lie in the level's band; with only a level the score is 95 / 80 / 60 / 40 / 15; with neither it is 50. |
| `name` | no | up to 80 chars; defaults to the pattern |
| `description` | no | up to 500 chars |
| `sourceUrl` | no | `https://` or `http://`, up to 300 chars; displayed as text only |

Patterns:

| Type | Pattern | Matched against |
|------|---------|-----------------|
| `ssid_regex` | Java regex, max 200 chars | WiFi SSID (first 256 chars), `find` semantics: anchor with `^`/`$` |
| `ble_name_regex` | Java regex, max 200 chars | BLE advertised name |
| `mac_oui` | 3 to 6 hex octets, `AA:BB:CC` | BSSID and BLE address prefix |
| `ble_service_uuid` | full UUID, or 4 hex digits for a 16-bit UUID | advertised service UUIDs |
| `ble_company_id` | 16-bit Bluetooth company identifier, 1 to 4 hex digits with an optional `0x`, e.g. `0x1234` (placeholder) | company IDs of the advertisement's manufacturer data |
| `icao_address` | 24-bit aircraft address, exactly six hex digits, e.g. `ABC123` (placeholder); `000000` and `FFFFFF` are refused | aircraft heard by the ADS-B receiver (see "Aircraft watch lists") |

Regexes go through the same checks as custom rules (`RuleRegexSafety`): must compile, no
backreferences, no repeated group that contains a repeat or `|` (catastrophic backtracking),
and matching runs with a step budget. Packs additionally refuse a regex that matches an empty
name or practically any name (`.*`, `.+`, `\S`).

Take OUIs from the IEEE registry and company IDs / 16-bit UUIDs from the Bluetooth SIG
assigned numbers. A `ble_company_id` on its own matches every product of that company, so
prefer it for vendors that only make the equipment you mean.

### Aircraft watch lists

A pack with `icao_address` entries is an aircraft watch list for the ADS-B receiver
(docs/ADSB_RECEIVER.md, phase 4). It is imported, verified, switched and removed like any
pack; Settings > Aircraft receiver > Watch lists shows the packs that hold aircraft addresses.

- An `icao_address` entry has no `threatScore` or `threatLevel` (both are refused): the level
  comes from the pack's `surveillance` mark. On a list marked `"surveillance": true` a heard
  aircraft is rated High; on any other list Medium; on any list and circling over the user, or
  flying the speed-enforcement pattern near the user, High. Never Critical: ADS-B is
  unauthenticated, so any transmitter can send a listed address. An unverified list is capped
  below Critical like every unverified pack.
- `deviceType` may be left out; when given it must be `SURVEILLANCE_AIRCRAFT`. That device
  type is refused on every other entry type.
- Addresses are matched case-insensitively and stored upper-case. The scanner's WiFi /
  Bluetooth matcher ignores these entries. Across all active lists at most 20000 addresses
  are used (verified lists first).
- Keep entries short (`{"type":"icao_address","pattern":"ABC123"}`) for a large list: the
  512 KiB file limit applies to the base64 envelope.
- Separate from these lists, the app carries a built-in list of aircraft registered to US
  law-enforcement agencies (`assets/le_aircraft.csv`, generated from the FAA registry; see
  docs/ADSB_RECEIVER.md, "Law-enforcement registry"). It is not a pack, has its own switch
  (`AIRCRAFT_LE_REGISTRY`), and a watch-list match and a registry match are rated separately
  (the higher one names the detection).

### Validation

A pack is validated completely before it is stored or matched: any invalid entry, unknown
entry type, or exceeded limit rejects the **whole** pack, so a signature always stands for
exactly the patterns that run. Limits: file 512 KiB; 20 installed packs; 32 trusted keys
(key text up to 4096 characters, P-256 only); across all active
packs at most 2000 entries and 500 regexes are compiled (verified packs first; the rest are
left out). A stored file that stops validating is listed as unreadable and never loaded.

Detections cite their origin in `matchedPatterns`:
`[SIGNATURE_PACK] <pack name> v<version> (verified|unverified): <entry name>: <pattern>`.
Company-ID matches are recorded with the detection method "Manufacturer OUI" (there is no
dedicated method); the citation names the company ID.

## Building and signing a pack

`scripts/sigpack.py` needs Python 3 and the `openssl` command line tool; it never uses the network.

```bash
scripts/sigpack.py keygen publisher          # publisher.key.pem (keep offline), publisher.pub.pem, prints the fingerprint
scripts/sigpack.py build docs/examples/example-pack.json --key publisher.key.pem -o example.sigpack
scripts/sigpack.py verify example.sigpack --pub publisher.pub.pem
scripts/sigpack.py fingerprint publisher.pub.pem
scripts/sigpack.py build docs/examples/example-pack.json --unsigned -o example.sigpack
```

`docs/examples/example-pack.json` shows every field. Its devices are fictional and its
identifiers are placeholders; it is not bundled with or loaded by the app.

The same with plain openssl:

```bash
openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out publisher.key.pem
openssl pkey -in publisher.key.pem -pubout -out publisher.pub.pem
openssl pkey -pubin -in publisher.pub.pem -outform DER | openssl dgst -sha256      # fingerprint / keyId
{ printf 'flockyou-sigpack/1\n'; cat payload.json; } > message.bin
openssl dgst -sha256 -sign publisher.key.pem message.bin | base64                   # signature.value
base64 < payload.json                                                               # payload
```
