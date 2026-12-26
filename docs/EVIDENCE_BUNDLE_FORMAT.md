# Evidence bundle format (`.fyeb`)

An evidence bundle is a single passphrase-encrypted file holding selected detections, for handing to a lawyer, journalist or advocate. The app creates it on the phone and saves it where the user chooses; the app never uploads it. The same screen can open a bundle again and check it.

This page is the complete format, so a recipient can open a bundle without the app.

## Opening a bundle without the app

```
python3 -m pip install cryptography
python3 scripts/open_evidence_bundle.py bundle.fyeb
```

The script asks for the passphrase (or takes it from the `FYEB_PASSPHRASE` environment variable), decrypts, checks every file against the manifest, and unpacks into `bundle_contents/` (the bundle's name without its extension plus `_contents`; `-o DIR` chooses another directory). It runs offline. `--info` shows the header and the SHA-256 of the whole file without a passphrase; `--verify-only` checks without writing files.

Share the passphrase over a different channel than the file (in person, by phone, or a secure messenger), never in the same email.

## Container layout

All integers are big-endian.

| Offset | Size | Field |
|-------:|-----:|-------|
| 0 | 4 | Magic, ASCII `FYEB` |
| 4 | 1 | Format version, `1` |
| 5 | 1 | KDF id, `1` = PBKDF2-HMAC-SHA256 |
| 6 | 4 | PBKDF2 iteration count (the app writes 600,000; readers accept 100,000 to 10,000,000) |
| 10 | 16 | Salt (random per bundle) |
| 26 | 12 | AES-GCM nonce (random per bundle) |
| 38 | n | AES-256-GCM ciphertext of the ZIP archive, immediately followed by the 16-byte authentication tag |

- Key: `PBKDF2-HMAC-SHA256(passphrase encoded as UTF-8, salt, iterations)`, 32 bytes.
- Cipher: AES-256-GCM, 96-bit nonce, 128-bit tag.
- Associated data: the 38 header bytes. A change to any header field therefore fails authentication exactly like a change to the ciphertext.
- A wrong passphrase and a modified file give the same error. That is inherent to authenticated encryption.
- The app requires a passphrase of at least 12 characters when it creates a bundle. The format itself sets no minimum.
- A reader rejects a format version other than `1` or a KDF id other than `1`.

The `openssl enc` command cannot decrypt this file: it does not support AES-GCM. Any library with PBKDF2 and AES-GCM can (Python `cryptography`, Go `crypto/cipher`, Java `javax.crypto`, WebCrypto).

## Archive content

The decrypted payload is an ordinary ZIP archive with flat file names:

| File | Content |
|------|---------|
| `README.txt` | What the bundle is and how to read it |
| `metadata.json` | Creation time, app version and build type, privilege mode and what this install could observe (for example whether it saw real or randomized MAC addresses), phone model and Android version, the selection used, and the privacy choices applied (location precision, whether notes were included) |
| `detections.json` | The stored fields of each selected detection, including the raw advertisement/frame data, the user's note and the user's "confirmed threat" mark. One JSON array, oldest record first, written without line breaks (it can be tens of megabytes; `python3 -m json.tool detections.json` indents it). Every record has the same fields; a field without a value is `null`. `macAddress` holds only a hardware address: an internal row key is written as `null` |
| `timeline.csv` | First-seen and last-seen events of the selected detections in time order |
| `report.html` | Readable summary with counts, a trace of detection points and possible followers. Self-contained: no scripts, loads nothing from the network |
| `manifest.json` | Listed last. Size and SHA-256 of every other file |

A bundle exported from the active-probe run history uses the same container and manifest with other members: `README.txt`, `metadata.json`, `probe-run.json`, `probe-observations.json`, `linked-detections.json`, `report.html`, `redaction.json`.

`manifest.json`:

```json
{
  "format": "flockyou-evidence-bundle",
  "formatVersion": 1,
  "createdUtc": "2024-05-01T12:00:00Z",
  "hashAlgorithm": "SHA-256",
  "members": [
    { "name": "README.txt", "size": 1234, "sha256": "…" }
  ]
}
```

Readers (the app and the script) refuse an archive with more than 64 members, more than 128 MiB of unpacked content, a duplicate member name, or a member name that is not a plain file name (`[A-Za-z0-9][A-Za-z0-9._-]{0,99}`). A file in the archive that the manifest does not list is reported, as is a listed file that is missing or whose size or hash differs.

The app does not write a bundle that a reader would refuse: when the selected detections come to more than these limits it reports that the selection is too large, and a smaller selection has to be exported instead. If writing a bundle fails half way, what was written has no authentication tag, cannot be opened, and is removed by the app.

## What the integrity checks prove

- The GCM tag proves the encrypted file is byte-for-byte what was exported by someone who knew the passphrase. It does not prove who that was, or when.
- The manifest lets each unpacked file be checked later against the hash recorded at export (`shasum -a 256 detections.json`). To fix a point in time, record the SHA-256 of the `.fyeb` file itself somewhere independent when you receive it (`open_evidence_bundle.py --info` prints it).
- Times in the bundle come from the phone's clock and are written in UTC. The app does not verify the clock.
- Detections are produced by automated pattern matching and can be wrong. A record shows that a signal matching a pattern was received; it does not show who operated the device.

## Limits of the data

A bundle holds one record per detection: first-seen time, last-seen time, sighting count, the signal strength and position of the most recent sighting, and the position of the first one. It contains no per-sighting history and no GPS track; the sighting tables the app keeps for cells, trackers and WiFi networks are never exported. With "store location with detections" switched off in the app's privacy settings, bundles carry no coordinates at all.
