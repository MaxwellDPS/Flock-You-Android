---
paths:
  - "app/src/main/java/com/flockyou/export/**"
  - "app/src/main/java/com/flockyou/capture/**"
  - "app/src/main/java/com/flockyou/data/cameras/**"
  - "app/src/main/java/com/flockyou/data/sigpack/**"
  - "app/src/main/java/com/flockyou/ui/screens/EvidenceBundle*.kt"
  - "app/src/main/java/com/flockyou/ui/screens/RouteSweep*.kt"
  - "app/src/main/java/com/flockyou/ui/screens/DetectionShareExport.kt"
  - "scripts/open_evidence_bundle.py"
  - "scripts/sigpack.py"
---

# Exports and imports

- **Large text never goes in an Intent or the clipboard**: share it as a file (`export/DebugExportShare.kt`, FileProvider `cacheDir/exports/`). Megabytes of `EXTRA_TEXT` throw `TransactionTooLargeException`.
- **An export that grows with the history is written as a stream**: never as one `String`, JSON tree or `ByteArray` (a 17,700-detection evidence bundle died on a 75 MB `StringBuilder` in a 256 MB heap). Write rows into the sink (`EvidenceBundleContent.writeDetectionsJson` / `writeTimelineCsv`, `SweepReportRenderer.writeHtml`, `EvidenceBundle.write` / `inspect`) and hand `ExportManager.writeTo(uri) { out -> }` / `shareIntent(name, mime) { out -> }` a function, not bytes. The platform AES-GCM cipher is no stream on Android (Conscrypt keeps every `update()` in memory until `doFinal()`, so `CipherOutputStream` does not help): the bundle is encrypted and opened through `export/evidence/GcmStreams.kt` (`EvidenceContainer.encryptTo` / `open`), which writes the same bytes and is tested against the platform cipher. A new field of a detection record goes into `EvidenceBundleContent.writeDetectionFields`. A bundle has no plaintext copy on disk; `cacheDir/export-work/` holds only the encrypted file picked for "Open and verify" and is cleared by `ExportShareFiles.wipe(cacheDir)`.
- **No network in imports and exports**: known-camera datasets, signature packs, publisher keys and captures come from user-picked files (SAF); exports go to a SAF document or the share sheet. Every export writer takes detections already passed through `ExportRedaction`, which also scrubs positions held outside `latitude`/`longitude` (Remote ID and aircraft snapshots, dataset camera ids): extend it when a detector starts storing a position in a text field.
