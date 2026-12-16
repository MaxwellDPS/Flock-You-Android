# Active probes PR1: protocol, policy, availability, and WiFi safety

PR1 adds transport and authorization plumbing for red-team field operations. It does **not** claim that every probe in the catalog is implemented. The normative wire contract is [ACTIVE_PROBES_PROTOCOL.md](ACTIVE_PROBES_PROTOCOL.md); the probe baseline is [active-probes-inventory.md](active-probes-inventory.md).

## Correlated runs and older peers

- The outer frame remains `VERSION=1`. New requests are `PROBE_REQUEST=0x23`, `PROBE_CHUNK=0x24`, and `PROBE_CANCEL=0x25`; responses are `PROBE_RESULT=0x43` and `PROBE_OBSERVATION=0x44`. Legacy types `0x0E..0x18`, `ProbeDone=0x42`, and global `Error=0xFF` remain supported.
- The app chooses v2 only when a current status tail advertises schema 1 and the inner probe's implemented bit. Otherwise the currently sendable probes retain their legacy requests and timeout. Operation IDs are random, nonzero `u32` values scoped to one transport generation; they are not UUIDs and are not persisted. Transport switches/disconnects invalidate them. Room run UUIDs arrive in PR2.
- Reassembly is one operation at a time, at most 2048 parameter bytes and 16 chunks, with a 2 s inter-chunk limit and 5 s assembly limit. Every new message has an exact payload length. The worker bounds execution to 9 s and the app bounds its whole v2 wait to 16 s. No plugin/TLV system is introduced.
- Legacy runs do not emit v2 events. A correlated accepted/terminal pair replaces `ProbeDone` only for an envelope run. `ACCEPTED` means accepted by the worker, not transmitted or observed. `COMPLETED` means the old handler's positive path finished; neither says that a target responded. Observations are capped at 32 and 4096 data bytes per run. Unknown types remain bounded raw data.
- Arbitrary firmware `Error` frames settle an app operation only when exactly one overall outstanding operation exists and it is legacy. Correlated results require generation, operation ID, schema, and inner type to match. Disconnect immediately marks local work interrupted; late results never settle a new generation.
- Firmware sends accepted before starting execution, immediately for one-chunk requests that fit the worker. One executing and one queued operation is the hard bound; more work is refused busy. Cancellation can target an assembly, queued work or running work. An unknown/already-terminal cancel is acknowledged as cancelled with `not running`, which is not proof of transmission.

## Capabilities and availability

New firmware appends 19 bytes to the existing 23-byte status payload. The implemented-probe mask describes the worker's routes, not rows in the catalog and not guaranteed add-on hardware. External capabilities are the exact `EXT_RADIO_CAP_*` bits from `helpers/external_radio.h`. The tail also reports the external protocol version and the five-minute arm lease remaining in milliseconds. It is firmware uptime state, not wall-clock time.

Rows stay visible with a grey run control and a reason. Known absences are different from missing reports:

- disconnected Flipper: disconnected;
- no status or a 23-byte old response: capability/arm state not yet reported or older firmware, capabilities unknown;
- implemented bit clear: this firmware does not route the probe;
- a connected external radio's required bit clear: that capability is unavailable;
- catalog-only or missing app inputs: no runnable app path, even if firmware has a handler;
- WiFi Presence Check: run from a WiFi detection on an OEM monitor-daemon image;
- explicitly reported disarm: probes are disarmed, with the firmware still checking at send time.

Missing status never means “radio unsupported.” Status snapshots describe the last report and do not extend the arm lease. Cancellation is shown only for v2 runs. Capability support does not create an input UI for probes PR1 did not implement.

## One authorization decision

`active_probe_settings` remains `multiProcessPreferencesDataStore`. The catalog gate and WiFi-presence `ActiveConfirmGate` use the same pure decision for master/category switches, note, positive timestamp, 24 h expiry, five-minute future-clock slack, hash, consent, and geofence.

- `probeConsentConfigured=false` keeps legacy global authorization behavior. An explicitly configured set restricts transmission to its members; configured plus empty means none. Grant, revoke-to-empty, and Select All/Select None are atomic persisted writes. Clear resets the selection and configured marker.
- `authorizationTokenHash` is exactly lowercase SHA-256 of UTF-8 `"$note:$timestamp"`. A nonblank malformed/mismatching value fails closed with an integrity reason. Legacy blank hashes are backfilled once atomically. This is **local integrity**, not an external authority, digital signature, client identity or proof-of-authorization token. No network is used.
- One optional bounding box is allowed. Four nulls mean none; partial values are invalid, not no-fence. Coordinates must be finite and in range. Saved latitude is sorted; each longitude is normalized to `[-180,180)`. Longitude order is preserved, so `lonMin > lonMax` crosses the antimeridian and tests `lon >= lonMin || lon <= lonMax`. Equal longitudes select one meridian. Bounds are inclusive. Invalid/out-of-range fixes and fixes older than two minutes fail closed.
- Both map and no-map flavors keep all four coordinate inputs. Map preview uses the existing `PrivateMapGate`, tile source, privacy notice and Tor behavior. A no-map build never requires map code to supply a current location. Initial tap and confirmation both re-evaluate the decision.

The active-probe UI is an editor for authorization, not an assurance that RF use is legal everywhere. Operators must still have system/owner permission and comply with local spectrum rules.

## Routine external WiFi transmit policy

Flock Bridge now has a visible **Background WiFi active TX** setting, default OFF, persisted as an appended v3 radio-settings field. v2 files retain their old prefix and get OFF.

The effective routine scan mode is:

```
active = background_wifi_active_policy && flock_bridge_probes_armed(app)
mode   = active ? WifiScanModeActive : WifiScanModePassive
```

Policy off + armed is passive; policy on + disarmed is passive; only both are active. The scheduler re-evaluates every source-check tick and the running scanner notices the change within its 100 ms loop. Initial, retry and reconfiguration starts all carry the current mode in the existing eight-byte payload. An expired lease therefore returns a running radio to passive instead of waiting for an app restart. The legacy zero-length WiFi scan request still means “active allowed,” not “force active,” and still needs the arm.

This setting controls the **external Flock Bridge WiFi radio**. It does not disable Android's native WiFi scans, BLE scheduling or passive BLE restoration. Honey-Potter also still requires the arm. There is no claim that every WiFi transmission in the physical world is caused by this app or that phone-native scans require a Flipper arm.

## Verification and readiness wording

PR1 verification is compile/unit-test-level unless a run is separately recorded. The pre-change probe baseline had clean GCC result **9803 checks**; ASan was stopped after **more than nine minutes** during macOS initialization. Neither result is hardware verification.

PR1 has no bench/on-target evidence recorded in the repository yet. Say **implemented and unit-tested, bench-pending**, not “verified,” “field ready,” “caused a response,” or “works on all radios.” New observations remain operation-tagged or weak time-window evidence as flagged, never automatic causal proof. Hardware constraints are in [ACTIVE_PROBES_HARDWARE.md](ACTIVE_PROBES_HARDWARE.md).

PR2 retains responsibility for Room `ProbeRun`/`ProbeObservation` persistence, the final coordinator/executor split, and richer per-probe observations. The five input-requiring handlers and two catalog-only transmitting probes were not silently declared newly runnable in PR1.

See [ACTIVE_PROBES_RUN_MODEL.md](ACTIVE_PROBES_RUN_MODEL.md) for the normative PR2 lifecycle/persistence contract, [ACTIVE_PROBES_PROTOCOL.md](ACTIVE_PROBES_PROTOCOL.md) for Tire Kicker schema 2 and its peer matrix, and [ACTIVE_PROBES_PR2.md](ACTIVE_PROBES_PR2.md) for implemented scope and actual verification. PR2 stores the run UUID and generation-scoped wire operation ID as run data, but still never reconstructs PR1 tracker state or retransmits after process recovery.
