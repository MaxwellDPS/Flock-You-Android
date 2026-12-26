# Active probes PR2: runs, evidence, privacy, and Tire Kicker

Status: PR2 implementation/readiness record. The normative contracts are [ACTIVE_PROBES_RUN_MODEL.md](ACTIVE_PROBES_RUN_MODEL.md) and [ACTIVE_PROBES_PROTOCOL.md](ACTIVE_PROBES_PROTOCOL.md). PR1 behavior remains in force, including legacy requests/replies, transport-generation checks, bounded writer FIFO cancellation, old-peer fallback, authorization, arm/airtime limits, and scanner parking. This slice does not declare the whole catalog complete.

No PR2 path adds a network request, cloud API, analytics event, or telemetry upload. Compilation and host/JVM tests are not hardware verification.

## 1. Implemented scope versus typed seams

| Area | PR2 behavior | Deliberately not claimed |
|---|---|---|
| Run model | Local-UUID `ProbeRun`/`ProbeObservation`, independent milestones, bounded typed payloads, terminal/stale-result rules, and process-local session memory. | Wire operation IDs are not globally unique or used as the database primary key. |
| Persistence | Additive SQLCipher Room schema 13 to 14, DAOs, multi-instance-invalidated database access, repository, and real migration/DAO instrumented coverage. | JVM fake/session tests alone are not a real SQLite migration test. |
| Execution | Small coordinator, per-`(executorKind, radioResource)` serializers, and real `ActiveProbesViewModel` to Flipper execution through typed inputs. | One global `Executing` flag does not describe all radios. |
| Flipper probes | Typed inputs for the six previously app-runnable probes: Tire Kicker, Opticom Verifier, Honey-Potter, BlueForce Handshake, Zigbee Knocker (legacy Flipper route), and Ghost Car. | Input-starved handlers and catalog-only transmitting rows are not silently made runnable. |
| Direct ESP32 | `DIRECT_ESP32`/`DIRECT_ESP32_802154` and `DirectEspProbeExecutor` are typed coordinator seams with a safe unsupported/`NOT_APPLICABLE` result. | Direct-USB active Zigbee, a second USB session, and a new direct-USB UI are later work. |
| Phone | `PHONE`/`PHONE_WIFI_MONITOR` and `PhoneProbeExecutor` are typed seams. TX must come from the real monitor/on-air path. | Writing a DataStore request is not phone WiFi TX; PR2 does not add every presence UI flow. |
| Tire Kicker | Validated LF/listen inputs, schema 1 and 2 negotiation, legacy two-byte fallback, bounded pre/output/post schedule, and honest TPMS decoder/window evidence. | Sensor-brand modulation support, guaranteed stock TPMS decoding, physical wake causality, and bench coverage are not assumed. |
| Evidence UI | Working run history and UUID-keyed detail, operator effect verdicts, and authenticated encrypted run export with sensitive-safe redaction defaults. | `COMPLETE`, `ProbeDone`, a socket write, or a valid evidence container is not proof of a target effect. |
| Privacy lifecycle | Retention, ephemeral entry, session clearing, Quick Wipe/screen-lock paths, and nuke integration cover runs and observations. | Disabling logging alone does not erase prior durable history; ephemeral entry does. |

The new coordinator's real routes are exactly Tire Kicker, Opticom Verifier, Honey-Potter, BlueForce Handshake, Zigbee Knocker through the legacy Flipper handler, and Ghost Car. Their execution/audit path is new; their underlying non-Tire radio behavior is not silently expanded. **Direct-USB Zigbee** and **phone WiFi Presence Check** are typed executor/resource seams, with the existing OEM presence flow retained rather than a claim of full coordinator/UI integration.

The input-starved **Sleep Denial**, **Replay Injector**, **MagSpoof**, **Master Key**, and **MouseJacker** paths retain their PR1 availability reasons rather than gaining empty/default commands. **Wire Tap** and **Optical Bridge** remain the catalog/capture-side scope they had before this slice; this PR does not invent their missing app executors. Passive catalog rows and unrelated probes are unchanged.

## 2. Execution and evidence semantics

### 2.1 Pending before any executor write

After confirmation, the ViewModel resolves current multi-process authorization/privacy settings and validates typed inputs before launch. A durable-required run is inserted as `PENDING` and the insert returns successfully **before the first request/chunk write**. An audit database/key/migration failure refuses the run with **audit unavailable; nothing sent**, rather than silently downgrading to memory. With `logActiveProbeUsage=false`, the same run contract uses process-local session memory. Ephemeral mode always uses memory.

Runs are addressed by random local UUID. Correlated Flipper events additionally match captured transport generation, operation ID, requested schema, and inner type. Room stores those correlation values but process recovery never reconstructs a live tracker from them. Maps and serializers are keyed by run/resource, and Tire Kicker serializes the LF/CC1101 schedule as one radio resource.

The coordinator owns creation ordering, deadlines, live identity, terminal races, and recovery. The executor owns transport/radio cleanup and protocol events. PR1's bounded FIFO writer keeps cancel behind every request chunk, and a full/failed writer terminates rather than hangs. No automatic retransmission occurs after process death.

### 2.2 Lifecycle and independent milestones

`PENDING`, `SENT`, and `LISTENING` are nonterminal. `REFUSED`, `TIMED_OUT`, `CANCELLED`, `INTERRUPTED`, and `COMPLETE` are terminal; first terminal state wins. `LISTENING` may precede request write for a baseline or follow a completion ACK during a bounded post window. Refusal can occur after output, and `NO_RESPONSE` can be a valid `COMPLETE` result.

| Stored value | What sets it | What does **not** set it |
|---|---|---|
| `writeAcceptedAtMs` | First successful local request-frame write call. | RF transmission, worker acceptance, or target response. |
| `workerAcceptedAtMs` | Matching correlated `ACCEPTED`. | Socket write or legacy `ProbeDone`. |
| `transmittedAtMs` | Executor/hardware-specific positive TX-start evidence; schema-2 Tire uses `RF_OUTPUT START`. | Socket write, `ACCEPTED`, `ProbeDone`, `COMPLETED`, or operator confirmation. |
| `completionAckAtMs` | Matching positive `COMPLETED` or legacy `ProbeDone`. | Observation, socket write, or refusal/cancel/timeout. |
| `effectObservedAtMs` | First substantive `OBSERVED` effect observation or explicit operator effect confirmation. | A diagnostic output/window/log record alone. |
| `operatorConfirmedAtMs` | First explicit operator confirmation. | Any automated transport or decoder event. |

Operator `CONFIRMED`, `REFUTED`, and `UNSET` remain independent of automated milestones. A later correction does not rewrite historical transmission/completion evidence. Milestones are first-write-wins and may remain null forever, especially on legacy paths with no explicit TX event.

Observations use `OBSERVED`, `NO_RESPONSE`, `NOT_APPLICABLE`, or `UNKNOWN`; correlation is `OPERATION_TAGGED`, weaker `TIME_WINDOW`, or `OPERATOR`. Operation-tagged means captured in the operation, not caused by it. Detection/capture IDs are nullable weak links with no fragile `Detection` FK. Ordinary detections are still independently stored, correlation does not inflate threat score, and ordinary deletion does not invalidate a run observation.

Each run stores at most 32 observations and 4096 aggregate source payload bytes, with bounded JSON, SHA-256 dedupe keys, transactional accounting, stale-terminal checks, and an explicit dropped flag. Unknown wire types remain bounded raw/unknown evidence rather than success.

### 2.3 Recovery and cancellation

Coordinator construction for `ui.flipper` marks only that owner's nonterminal durable/session runs `INTERRUPTED`, with unknown peer final state. Other owners are untouched. No resend, inferred TX, or synthetic completion occurs. Memory-only runs disappear with their owning process and are not expected to reappear from Room.

Cancellation is cooperative and bounded. Unknown/already-terminal cancellation can complete as `CANCELLED/not running` without proving output never happened. Disconnect/transport-generation change interrupts local work immediately; stale callbacks cannot move a terminal run backward or resurrect deleted rows.

## 3. Room schema 14 and repository privacy

`MIGRATION_13_14` only creates `probe_runs`, `probe_observations`, and their declared indices. Existing tables are not rewritten or destructively migrated. `probe_runs.id` and `probe_observations.id` are UUID primary keys; observations have a cascade FK to their run and a unique `(runId, dedupeKey)` index. There is no FK to `detections` and no global uniqueness constraint on wire operation ID. Enum values persist as names, never ordinals.

The checked-in Room 13/14 schema JSON and Android `MigrationTestHelper` coverage exercise a real v13 SQLite database, existing-row survival, exact v14 Room validation, run/observation round-trip, cascade deletion, indices/nullability/FK shape, and the absence of a `Detection` FK. Real DAO coverage exercises conditional terminal updates, dedupe/bounds, and purge. Separate JVM registry coverage checks that all migration paths reach 14; that registry test is necessary but not a substitute for SQLite/Room execution.

The database retains `enableMultiInstanceInvalidation()`. Session memory is explicitly **per process**, not a static cross-process store. Durable rows have an owning-process live mirror so a later database error does not erase the visible run; history merges without hiding another process's newer durable update. PR2's real Flipper repository/coordinator owner is in the UI process.

### 3.1 Storage selection and plaintext defaults

- Ephemeral entry purges old durable probe rows and clears the entering process's session; the service repeats durable purge to close preference/Room races. New runs write no durable rows.
- Logging enabled chooses `DURABLE_REQUIRED`; logging disabled chooses `MEMORY_ONLY` and leaves old durable rows to normal retention.
- The current ViewModel launch stores `authorizationNote=null`; it does not silently copy the current settings note. The creation model permits bounded plaintext only through a deliberate per-run opt-in. The existing note/timestamp hash remains local integrity, not an external signature or grant.
- New run location is null when location storage is disabled. Location storage off also forces exported location `REMOVED`; it does not itself force memory-only execution.
- Session history is bounded to 256 runs, evicting oldest terminal rows first without evicting active runs solely for capacity.

`DataRetentionWorker` deletes runs older than the configured cutoff by `createdAtMs`; observations cascade and process memory is pruned. Ephemeral purge, Quick Wipe, tile/confirmation paths, and screen-lock auto-purge reach the same bounded run wipe. Nuke's database deletion covers both tables while live repositories/coordinators are fenced/cleared so late events cannot recreate rows. Wipe does not wait forever for hardware, and failed steps are reported.

## 4. Tire Kicker inputs, schedule, and decoder limits

Typed inputs are duration, per-frequency pre listen, per-frequency post listen, a frequency set, and the one implemented wake profile. Defaults are 2500 ms LF, 500 ms pre, 1000 ms post, both 315 MHz and 433.92 MHz. Validation is strict:

- LF duration 100..5000 ms and no more than configured `maxLfDurationMs`;
- pre 0..1000 ms and post 0..2000 ms per selected frequency;
- stable wire order 315 then 433.92; an empty set explicitly means **LF only / no TPMS listen**;
- `duration + n × (pre + post) <= 8000 ms`, preserving cleanup margin in the unchanged 9000 ms worker budget;
- profile 0 is today's continuous, unmodulated 125 kHz, 50%-duty carrier only.

The unchanged 16000 ms app deadline is an outer bound, not a universal five-second listen assumption. Exact wire layouts and golden vectors are in the protocol document.

| Peer reported by app | LF request | Evidence limit |
|---|---|---|
| Old FAP/no tail | Direct legacy `0x0E`, two-byte duration payload. | App-bounded ordinary `0x41` collection may be weak time-window evidence. No operation tag, pinned receiver schedule, correlated TX start, or guaranteed decoder is invented; no reading normally remains `UNKNOWN`. |
| PR1 FAP/schema 1 | Correlated schema 1 with the same two bytes. | PR1 correlated completion works; app-side decoded frames remain time-window evidence and PR2 events are not assumed. |
| PR2 FAP/schema 2 | Correlated schema 2 with eight bytes. | FAP performs bounded pre windows, LF output, and post windows, emitting observations before terminal. |
| PR1 app to PR2 FAP | Schema 1 as before. | FAP echoes schema 1 and emits no schema-2-only event on that request. |

For each selected frequency in stable order, the FAP runs its baseline using the actual Sub-GHz environment, installed protocol registry, receiver presets, and decoded callback. It then starts LF, emits `RF_OUTPUT START` only after the hardware start succeeds, stops with a true reason, and runs post windows. Scanner ownership is held through tune/stop cleanup and restored on every exit. Cancel/disarm/deadline paths stop listen and LF cooperatively. Phase/generation-stale decoder callbacks are dropped or attributed to their captured window, never guessed into post.

The stock Flipper registry may contain **no TPMS decoder**. The app now merges its own Ford and Toyota decoders into it (`flipper_app/flock_bridge/scanners/subghz/protocols/flock_tpms.c`), never tried on hardware. A weather decoder or local protocol enum is not a TPMS decode. The real phone `TpmsFrameParser` must return a reading before `TPMS_READING/OBSERVED` is stored. Otherwise raw decoder text remains unknown/unparsed; no sensor ID is fabricated.

`NO_RESPONSE` means a completed, actually covered window with a compatible decoder produced no relevant valid reading. `NO_TPMS_DECODER` and `COVERAGE_UNKNOWN` yield `UNKNOWN`, not false no-response confidence. `NOT_APPLICABLE` is for LF-only or deliberately inapplicable paths. A post-only ID is “decoded after LF; baseline not observed”; an ID in both phases is “decoded before and after LF.” Neither wording says “woken by us.”

## 5. History, detail, and authenticated export

Active Probes has a working history entry point and a detail route keyed by local UUID. History/detail read the same repository contract for durable and live session runs. The UI separately presents pending/write accepted, worker accepted, transmitted, completion ACK, effect observed/correlation, operator verdict, and terminal error. Legacy unknowns remain visible. `COMPLETE` is not rendered as “target woke,” and empty observations are not automatic success.

Run export reuses `ExportManager`, user-selected `Uri`/share handling, `EvidenceBundle`, `EvidenceContainer`, and `SecureMemory`. It produces an encrypted `.fyeb` with the existing authenticated GCM/member-hash format. That is integrity/authentication for the passphrase holder, **not a digital signature**, remote identity proof, or RF causality proof.

Members are `README.txt`, `metadata.json`, `probe-run.json`, `probe-observations.json`, `linked-detections.json`, `report.html`, `redaction.json`, and the bundle-generated `manifest.json`. PR2 bounds selection to 64 runs and 2048 total observations before JSON creation, then caps assembled plaintext members at 64 MiB before ZIP/encryption; existing evidence reader limits remain 64 members and 128 MiB. Only still-existing weakly linked detections are exported; deleted links are documented, not recreated. HTML is offline with no remote resources or script requirement. Unrelated detections are not included. Ephemeral/log-off exports use session snapshots as well as Room.

Default redaction is sensitive-safe:

- location `REMOVED` unless exact/approximate is explicitly selected;
- authorization note, operator/user notes, raw identifiers, and raw observation text excluded by default;
- pseudonyms use a random per-bundle salt and domain-separated SHA-256, consistently within that bundle, and are identified as pseudonyms rather than original IDs;
- typed JSON is rebuilt field by field, not by blindly copying stored JSON;
- unknown payloads retain bounded metadata and omit raw bodies by default.

Enabling raw decoder text is an explicit leak choice because it can contain IDs, pressure, or other data. Exporting never resurrects an authorization note that was never stored.

## 6. Verification ledger and readiness

### 6.1 Automated coverage in this slice

JVM tests use fake clocks/executors/stores for coordinator races, pending-before-send and persistence failure, cancellation/FIFO/stale generation, session retention/wipe, export redaction, and Tire parsing/correlation/fallback. Pure protocol tests cover schema 1/2 golden bytes and malformed/bounds cases in Kotlin, C host tests, and the Python mirror. These fake/pure tests do not claim to open Room unless they use a real Android/Room test.

Real Android migration/DAO tests use `MigrationTestHelper`, SQLite, and Room rather than only a mock repository. Specifically, `app/src/androidTest/java/com/flockyou/data/repository/ProbeRunMigrationTest.kt` builds and validates a real v13 database, while `ProbeRunDaoTest.kt` uses an in-memory Room database. `SessionProbeRunStoreTest` is process-memory-only, `ProbeRunRepositoryTest` uses fake DAO/transaction seams, and JVM `DatabaseMigrationCoverageTest` checks registration only. Export JVM tests exercise real evidence-container encryption/decryption and member hashes without implying Android DAO execution. Instrumented tests require compilation to catch entity/SQL mismatch and an attached device/emulator to count as executed. **Compiled, not executed** and **executed on device/emulator** are reported separately below.

The known pre-change protocol baseline remains: clean GCC passed **9803 checks**. The earlier macOS ASan attempt stopped during initialization after **more than nine minutes**; that is an ASan initialization hang, not an ASan pass and not a code failure by itself. Neither is hardware verification.

### 6.2 Actual PR2 execution results

The documentation unit did not run Gradle, `ufbt`, or git; the shared build gate owns those commands. Test source presence alone is not recorded as execution.

| Gate | Actual result at documentation reconciliation | Meaning/limit |
|---|---|---|
| Clean GCC protocol baseline | **9803 checks passed** in the pre-change baseline. | Preserved historical baseline; not a new hardware run. |
| PR2 clean ESP32 sniffer host run | `make -C esp32_sniffer/test clean && make -C esp32_sniffer/test test` **exit 0**: 9,803 checks, 0 failed; generated vectors unchanged and receive-only source check passed. | New clean host result, still not hardware verification or a separate ASan claim. |
| macOS ASan baseline | Stopped during initialization after **more than nine minutes**. | Initialization hang only; no blanket ASan-success claim. |
| PR2 Kotlin/JVM unit suites | **Exit 0** in the final gate: 4,615 tests, 0 failures/errors, 2 skipped; `compileSideloadDebugKotlin` and `compileOemDebugKotlin` also exited 0. | Fake/pure coverage, not real DAO execution. |
| Flock Bridge C host + Python protocol suites | **Exit 0:** 96 passed, including the 8 real `probe_runtime.c` host tests; rerun after the FAP-only libc fix also passed. | Host/wire coverage, not CC1101/LF/sensor bench proof. |
| Android migration/DAO instrumented suites | **Compiled, not executed**: `compileSideloadDebugAndroidTestKotlin` exited 0. The attached shared Pixel is OEM-only; no debug package was installed without Max's explicit approval. | Do not call registry-only JVM coverage a real executed migration test. |
| Flipper FAP build | `ufbt` **exit 0**, Target 7 / API 88.2 after replacing unavailable `strnlen` with a bounded loop. | Compilation and APPCHK are not on-target verification. |
| Flipper/FAP/radio bench and on-target tests | **No PR2 hardware run recorded.** | Bench-pending; use “unit-tested” only for suites actually executed above. |

The checked-in Room 13 schema was emitted by a separate detached PR1-code worktree (`10f8a9db`) with only the new Room `exportSchema`/schemaLocation options enabled, using `:app:kspSideloadDebugKotlin`; the temporary worktree was removed after validation. It replaces the interim source-derived approximation. Its SHA-256 is `98c13af70c8e11775335cd805183f5ca45e22bf4a1c596378987d103deed78d9`, and its pre-change Room identity is `d3f80ff3b2beb2e184ffc589320383ed`. KSP regenerated schema 14 with identity `d7f6ffb642828ba995d092ee7be1ee18`, with 42 run columns and 13 observation columns. AndroidTest and the JVM migration-registry test passed again with this genuine 13 input. No hardware-verified claim is made by this document.

### 6.3 Readiness wording

Say **implemented and unit-tested, bench-pending** only for suites actually run by the shared gate; otherwise say **implemented, test source present, gate-pending**. Firmware compilation and host tests do not prove CC1101 frequency, 125 kHz waveform, installed TPMS decoder, named sensor compatibility, physical effect, on-target timing, or field readiness. `COMPLETED`, socket writes, no-response, operation-tagged observations, and an intact evidence bundle never individually prove wake causality.
