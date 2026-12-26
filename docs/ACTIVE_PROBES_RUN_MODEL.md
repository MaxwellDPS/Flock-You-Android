# Active probes PR2: runs, observations, evidence, and Tire Kicker

Status: normative for PR2. PR1 remains in force except where this document explicitly extends it. PR2 is an incremental vertical slice, not the completion of every catalog row. It adds the run model, Room schema 14, the coordinator/executor boundary, real Flipper execution through that boundary, working history/detail/export and privacy lifecycle, and typed Tire Kicker inputs with bounded TPMS evidence. It does not claim that Direct-USB Zigbee, phone presence, or all input-starved probes are now runnable. The schema numbers below are those of PR2; later features have raised `SCHEMA_VERSION` further.

All timestamps ending in `Ms` are signed Kotlin `Long` wall-clock milliseconds unless explicitly called firmware uptime. Firmware uptime is unsigned, wraps modulo 2^32, and is not wall time. Persist enum **names**, never ordinals. UUIDs are random local UUID strings; they are not wire operation IDs. No run or export path adds a network request or telemetry.

## 1. Domain model

New focused files live under `scanner/probes/execution/` (target under 800 lines each):

- `ProbeRun.kt`: run, lifecycle, executor/radio/storage enums, execution environment and immutable creation data.
- `ProbeObservation.kt`: observation, phase/kind/outcome/correlation enums, versioned typed payloads, deduplication and summaries.
- `ProbeRunJson.kt`: explicit versioned field-by-field JSON codecs for typed inputs, runs and observations; no arbitrary reflective UI-state serialization.
- `ProbeInputs.kt`: validated input sealed types and bounded parameter encoders. PR2 implements typed inputs for the six previously app-runnable Flipper probes, including `TireKickerInputs`; an unsupported input type is an error, not an empty/default command.
- `ProbeExecutor.kt`: executor API, events and terminal result types.
- `ProbeRunCoordinator.kt`: small coordinator and per `(executorKind, radioResource)` serializers.
- `ProbeRunStore.kt`: repository-facing contract, implemented by the Room/session repository.

No file imports Compose. Room entities import domain types only for mapping; the domain does not import Room or Android.

### 1.1 `ProbeRun`

`ProbeRun` contains exactly these logical fields. Entity column names are in section 2.

| Field | Type | Meaning |
|---|---|---|
| `id` | `String` UUID | Local primary identity and the only durable run lookup key used by the executor. Never put on the PR1/PR2 wire. |
| `probeId` | `String` | Catalog ID, e.g. `tire_kicker`. |
| `executorKind` | `ProbeExecutorKind` | `FLIPPER`, `DIRECT_ESP32`, `PHONE`. The last two are typed seams in PR2, not promises of new UI. |
| `radioResource` | `ProbeRadioResource` | Serialization resource. Include at least `FLIPPER_WORKER`, `FLIPPER_RFID_LF_AND_CC1101`, `DIRECT_ESP32_802154`, `PHONE_WIFI_MONITOR`; an executor may reject an inappropriate resource. |
| `ownerKey` | `String` | Stable process/executor route, initially `ui.flipper`. Future direct ESP uses `scanning.direct-esp`, and phone uses its existing service route. It is not an interprocess lock. |
| `executionMode` | `ProbeExecutionMode` | `LEGACY` or `CORRELATED`. Direct/phone adapters use `CORRELATED` for their local typed result contract; it does not imply a Flipper wire envelope. |
| `schemaVersion` | `Int?` | Correlated request schema actually sent, currently 1 or 2. Null for legacy. |
| `wireOperationId` | `Long?` | Nullable random nonzero u32 for correlated Flipper work, zero only internal legacy state. It is not globally unique and is never the primary key. |
| `transportGeneration` | `Long?` | Captured PR1 generation. Required for correlated Flipper matching; discarded correlation state is never reconstructed from this value after process death. |
| `lifecycle` | `ProbeRunLifecycle` | Section 1.2. |
| `createdAtMs` | `Long` | Pending-run creation time and retention timestamp. |
| `updatedAtMs` | `Long` | Last accepted mutation; used for display, never to prove peer progress. |
| `endedAtMs` | `Long?` | First terminal transition time. Null while nonterminal. |
| `cancelRequestedAtMs` | `Long?` | Local cancellation request, not proof that output stopped. |
| `writeAcceptedAtMs` | `Long?` | First successful local request-frame socket/write call. A socket write is not RF transmission. |
| `workerAcceptedAtMs` | `Long?` | Matching nonterminal `ACCEPTED`, meaning reassembled and accepted by the worker. Legacy runs normally leave this null. |
| `transmittedAtMs` | `Long?` | Only an executor/hardware-specific positive TX-start event. Never inferred from socket write, `ACCEPTED`, `ProbeDone`, or `COMPLETED`. |
| `completionAckAtMs` | `Long?` | Matching positive `COMPLETED` or legacy `ProbeDone`. Other terminal results leave it null. |
| `effectObservedAtMs` | `Long?` | First substantive `OBSERVED` effect observation, or an explicit operator-effect action. A diagnostic/window record alone does not set it. |
| `operatorConfirmedAtMs` | `Long?` | First explicit operator confirmation timestamp; independent of automated observation. |
| `operatorEffect` | `ProbeOperatorEffect` | Current `UNSET`, `CONFIRMED`, or `REFUTED` operator verdict, allowing a later correction without rewriting automated milestones. |
| `parametersJson` | `String` | Versioned, validated, storage-redacted typed inputs. Maximum 4096 UTF-8 bytes. Never serialize arbitrary UI state by reflection. |
| `authorizationTimestampMs` | `Long` | Authorization snapshot used at confirmation. |
| `authorizationExpiresAtMs` | `Long` | Configured 24 h expiry computed with overflow-safe arithmetic. |
| `authorizationTokenHash` | `String?` | Existing local integrity checksum. This is not a signature or external grant. |
| `authorizationNote` | `String?` | Null by default. Persist plaintext only when the operator explicitly opts in for this run; maximum 512 UTF-8 bytes after validation/redaction. |
| `latitude`, `longitude` | `Double?` | Optional operator/target location only when location storage is enabled and a permitted fix was supplied. Both null otherwise. |
| `firmwareIdentity` | `String?` | Actually reported FAP/firmware identity/version, bounded to 128 UTF-8 bytes. Do not invent a semantic version from `protocolVersion`. |
| `probeSchemaVersion` | `Int?` | Last reported capability-tail value at launch; null when unknown. |
| `implementedProbesMask` | `Long?` | Raw 64-bit bit pattern, or null when tail absent. |
| `externalRadioProtocolVersion` | `Int?` | Last reported value, or null when unknown. |
| `externalCapabilitiesMask` | `Long?` | Raw u32 bit pattern stored in a Long, or null when unknown. |
| `armStateKnown` | `Boolean` | Distinguishes missing arm state from a reported false. |
| `probesArmed` | `Boolean?` | Last reported arm state, meaningful only when `armStateKnown=true`. |
| `armRemainingMs` | `Long?` | Snapshot remaining lease, not an app authorization expiry or guaranteed future state. |
| `statusCapturedAtMs` | `Long?` | Phone receipt time of that status snapshot. |
| `terminalErrorCode` | `Int?` | Existing positive firmware `FLOCK_ERR_*`, or a documented negative local/executor error. Null otherwise. |
| `terminalDetail` | `String?` | Bounded executor/peer text, maximum 512 UTF-8 bytes after storage redaction. |
| `observationCount` | `Int` | Accepted stored observations, capped as below. |
| `observationPayloadBytes` | `Int` | Aggregate accepted observation source payload bytes, capped as below. |
| `observationsDropped` | `Boolean` | At least one otherwise-current observation was dropped for bounds or duplicate/aggregate policy. Stale frames alone need not set it. |

`memoryOnly` is a domain/repository property, not a claim stored in the durable row: ephemeral mode, `logActiveProbeUsage=false`, or a deliberate test-memory backend uses the session store. Durable rows have a session mirror in the owning process so later database errors do not erase the live view.

### 1.2 Lifecycle and milestones

```text
enum ProbeRunLifecycle {
    PENDING, SENT, LISTENING, REFUSED, TIMED_OUT, CANCELLED, INTERRUPTED, COMPLETE
}
```

- `PENDING`, `SENT`, and `LISTENING` are nonterminal. All others are terminal.
- `PENDING` exists **before the executor writes any byte**. Durable-required creation must finish its Room insert successfully before the first write.
- `SENT` records request transport progress only. `LISTENING` may precede `SENT` for a Tire baseline and may follow a completion ACK while an explicitly bounded local listen finishes. These are labels, not a proof ordering for the independent milestones.
- `REFUSED` covers policy/capability/input/local-write/peer refusal or execution failure. Output can already have occurred; refusal does not undo it.
- `TIMED_OUT` is the applicable bounded deadline expiring, not necessarily lack of target response.
- `CANCELLED` follows executor/peer acknowledgement or a confirmed pre-write local cancel. `CANCELLED/not running` says nothing about earlier TX.
- `INTERRUPTED` covers disconnect, transport-generation change, teardown, and process recovery with unknown final peer state.
- `COMPLETE` is a positive execution path plus all executor-owned post-listen cleanup/windows. `NO_RESPONSE` can be `COMPLETE`.
- First terminal state wins. Executor milestones are independently first-write-wins and may remain null forever. The operator may change `operatorEffect` after terminal; the first confirmation timestamp remains historical and a later `REFUTED` does not erase an independently automated effect. In particular, `transmittedAtMs`, `completionAckAtMs`, `effectObservedAtMs`, and `operatorConfirmedAtMs` are not derivable from one another.

### 1.3 `ProbeObservation`

| Field | Type | Meaning |
|---|---|---|
| `id` | `String` UUID | Local observation identity. |
| `runId` | `String` UUID | Parent run; the only structural foreign key. |
| `phase` | `ProbeObservationPhase` | `BASELINE`, `TRANSMIT`, `FOLLOW_UP`, `EXECUTION`, `OPERATOR`. The executor supplies phase context; it is not guessed from wall time alone. |
| `kind` | `ProbeObservationKind` | `RUN_LOG`, `RF_OUTPUT`, `TPMS_WINDOW`, `SUBGHZ_DECODER`, `TPMS_READING`, `WIFI_MANAGEMENT`, `BLE_SCAN_RESPONSE`, `OPERATOR_EFFECT`, `UNKNOWN_RAW`. |
| `outcome` | `ProbeObservationOutcome` | `OBSERVED`, `NO_RESPONSE`, `NOT_APPLICABLE`, `UNKNOWN`. See below. |
| `correlation` | `ProbeObservationCorrelation` | `OPERATION_TAGGED`, `TIME_WINDOW`, `OPERATOR`. Operation-tagged is capture membership, not causal proof; time-window is weaker. |
| `receivedAtMs` | `Long` | Phone repository receipt time. |
| `firmwareUptimeMs` | `Long?` | Raw observed/output event uptime if present; no false precision conversion to UTC. |
| `detectionId` | `String?` | Weak link to an independently stored ordinary detection. No Room FK to `Detection`; deletion leaves the observation valid. |
| `captureId` | `String?` | Weak link to the existing capture store, also with no fragile FK. |
| `payloadJson` | `String` | Versioned typed payload allowlist, maximum 4096 UTF-8 bytes per observation after storage redaction. |
| `payloadBytes` | `Int` | Source payload bytes charged to the aggregate bound, at most 256 for Flipper wire events; local summaries use their bounded encoded source-body size. |
| `dedupeKey` | `String` | Bounded SHA-256 over run-local source identity, phase, generation/op ID where applicable, source timestamp/type and original payload bytes. Duplicate suppression is transport-level, not a claim that two physical transmissions cannot be identical. |

Outcome rules:

- `OBSERVED`: an actual bounded evidence item was received/parsed. `TPMS_READING` requires `TpmsFrameParser` to return a reading. An arbitrary decoder string or run log is not automatically a TPMS reading or wake effect.
- `NO_RESPONSE`: a completed, covered window with an actually available compatible decoder yielded no valid relevant reading. It means **no decoded response evidence**, not sensor absence, no RF energy, or proof the LF wake worked/failed.
- `NOT_APPLICABLE`: this probe/mode has no such observation path or the selected frequency/window was deliberately disabled. Do not use it to conceal an unknown decoder.
- `UNKNOWN`: decoder/registry/coverage unavailable or unknown, parsing inconclusive, observation interrupted, or a legacy best-effort window cannot justify `NO_RESPONSE`.

A run summary is `OBSERVED` only from a substantive effect observation, not a diagnostic. It is `NO_RESPONSE` only if every expected relevant window completed with enough coverage and none observed a reading. Any unknown relevant window makes the summary `UNKNOWN`; all deliberately inapplicable paths yield `NOT_APPLICABLE`.

### 1.4 Bounds, payloads, and weak links

- Keep PR1's 32 emitted observations and 4096 aggregate source-data bytes per operation. The repository accepts at most 32 stored observations and 4096 aggregate `payloadBytes` per run, including local window/operator records. `parametersJson`, `payloadJson`, and `terminalDetail` have their own bounds above.
- Persistence and memory apply the same count, byte, dedupe and terminal checks in one mutex/SQLite transaction. An over-budget item is dropped and marks `observationsDropped`; it never evicts baseline evidence silently.
- Unknown wire types remain bounded raw data and outcome `UNKNOWN`; they are not terminal success.
- `detectionId`/`captureId` are set only when the ordinary independently stored record actually exists. Run correlation never inserts a second special TPMS detection, changes threat score/level, or implies wake causality. Ordinary detection retention/deletion is independent.

## 2. Room schema 14

`FlockYouDatabase.SCHEMA_VERSION` becomes 14. Add `ProbeRunEntity` and `ProbeObservationEntity`, `probeRunDao()` and `probeObservationDao()`, and `MIGRATION_13_14` to `ALL_MIGRATIONS`. Existing `enableMultiInstanceInvalidation()` stays enabled. The migration only creates these two tables and their indices; no existing table is altered, rewritten or destructively migrated.

Use these exact table/column names and SQLite types. Kotlin nullable columns are SQL nullable; all others are `NOT NULL`.

```sql
CREATE TABLE IF NOT EXISTS probe_runs (
  id TEXT NOT NULL PRIMARY KEY,
  probeId TEXT NOT NULL,
  executorKind TEXT NOT NULL,
  radioResource TEXT NOT NULL,
  ownerKey TEXT NOT NULL,
  executionMode TEXT NOT NULL,
  schemaVersion INTEGER,
  wireOperationId INTEGER,
  transportGeneration INTEGER,
  lifecycle TEXT NOT NULL,
  createdAtMs INTEGER NOT NULL,
  updatedAtMs INTEGER NOT NULL,
  endedAtMs INTEGER,
  cancelRequestedAtMs INTEGER,
  writeAcceptedAtMs INTEGER,
  workerAcceptedAtMs INTEGER,
  transmittedAtMs INTEGER,
  completionAckAtMs INTEGER,
  effectObservedAtMs INTEGER,
  operatorConfirmedAtMs INTEGER,
  operatorEffect TEXT NOT NULL,
  parametersJson TEXT NOT NULL,
  authorizationTimestampMs INTEGER NOT NULL,
  authorizationExpiresAtMs INTEGER NOT NULL,
  authorizationTokenHash TEXT,
  authorizationNote TEXT,
  latitude REAL,
  longitude REAL,
  firmwareIdentity TEXT,
  probeSchemaVersion INTEGER,
  implementedProbesMask INTEGER,
  externalRadioProtocolVersion INTEGER,
  externalCapabilitiesMask INTEGER,
  armStateKnown INTEGER NOT NULL,
  probesArmed INTEGER,
  armRemainingMs INTEGER,
  statusCapturedAtMs INTEGER,
  terminalErrorCode INTEGER,
  terminalDetail TEXT,
  observationCount INTEGER NOT NULL,
  observationPayloadBytes INTEGER NOT NULL,
  observationsDropped INTEGER NOT NULL
)
CREATE INDEX IF NOT EXISTS index_probe_runs_createdAtMs
  ON probe_runs(createdAtMs)
CREATE INDEX IF NOT EXISTS index_probe_runs_probeId_createdAtMs
  ON probe_runs(probeId, createdAtMs)
CREATE INDEX IF NOT EXISTS index_probe_runs_ownerKey_lifecycle
  ON probe_runs(ownerKey, lifecycle)

CREATE TABLE IF NOT EXISTS probe_observations (
  id TEXT NOT NULL PRIMARY KEY,
  runId TEXT NOT NULL,
  phase TEXT NOT NULL,
  kind TEXT NOT NULL,
  outcome TEXT NOT NULL,
  correlation TEXT NOT NULL,
  receivedAtMs INTEGER NOT NULL,
  firmwareUptimeMs INTEGER,
  detectionId TEXT,
  captureId TEXT,
  payloadJson TEXT NOT NULL,
  payloadBytes INTEGER NOT NULL,
  dedupeKey TEXT NOT NULL,
  FOREIGN KEY(runId) REFERENCES probe_runs(id) ON DELETE CASCADE
)
CREATE UNIQUE INDEX IF NOT EXISTS index_probe_observations_runId_dedupeKey
  ON probe_observations(runId, dedupeKey)
CREATE INDEX IF NOT EXISTS index_probe_observations_detectionId
  ON probe_observations(detectionId)
CREATE INDEX IF NOT EXISTS index_probe_observations_captureId
  ON probe_observations(captureId)
```

There is deliberately no FK to `detections` and no uniqueness on `(wireOperationId)` without generation/run identity. The run UUID primary key and observation UUID primary key satisfy local indexing. The runId/dedupeKey unique index also indexes the FK prefix. Room's entity schema and hand-written SQL must match exactly, including the cascade FK and index set.

For schema-version tooling, enable Room schema export and check in the pre-change 13 schema plus generated 14 schema. Add an Android `MigrationTestHelper` test that builds a real v13 database with representative existing rows, applies `MIGRATION_13_14`, and runs Room validation at 14. Assert old data survives, exact columns/nullability/PK/FK/indices exist, a run and observation round-trip, cascade deletion, and no `Detection` FK. Add real DAO tests for terminal conditional updates, dedupe, bounds and purge. Compile AndroidTest in CI; if no device/emulator is attached, explicitly record **compiled, not executed**, rather than calling it an executed migration test. The existing JVM migration-path registry tests are necessary but not sufficient.

If 13.json was not previously exported, capture it from the unmodified pre-change schema, not from a hand-invented approximate model. `exportSchema=true`, `room.schemaLocation`, `room-testing` (same version as Room) and ProGuard/R8 serialization rules, if any become necessary, belong to this slice.

## 3. Repository and session/privacy contract

`ProbeRunRepository` implements the domain store with a `ProbeRunDao`, `ProbeObservationDao`, database transaction runner, and a process-local `SessionProbeRunStore`. It is safe for UI and `:scanning` to inject the same contract, but **session memory is per process**, not a static pretend cross-process database.

Core calls are:

```text
createPending(run, DURABLE_REQUIRED | MEMORY_ONLY): ProbeRun
observeHistory(limit)
observeRun(runId)
getRunSnapshot(runId)                       // run plus ordered observations
markWriteAccepted/workerAccepted/transmitted/completionAck(...)
markListening(runId, expectedLiveIdentity)
finish(runId, expectedLiveIdentity, terminal, error, detail, at)
appendObservation(runId, expectedLiveIdentity, observation): ACCEPTED | DUPLICATE | DROPPED | STALE
confirmOperatorEffect(runId, effect: UNSET | CONFIRMED | REFUTED, redactedNote?, at)
recoverInterrupted(ownerKey, at)
deleteOlderThan(cutoff)
purgeDurable()
clearSession()
wipeSessionAndDurable()
```

`expectedLiveIdentity` includes run UUID plus executor generation/operation identity where applicable. DB updates address the run UUID and, for live correlated writes, also check stored generation/op ID. No callback can find a run solely by probe type. A missing/deleted run ignores late work instead of resurrecting it.

Creation and privacy:

1. Resolve the latest multi-process `ActiveProbeSettings` and `PrivacySettings` after confirmation and after input validation. Re-evaluate PR1 authorization/capability immediately before creation.
2. If `ephemeralModeEnabled=true`, always choose `MEMORY_ONLY`, regardless of logging preference. Entering ephemeral mode purges existing durable probe rows and clears the entering process's session store before accepting new work; the service repeats the durable purge to close races.
3. Else if `logActiveProbeUsage=true`, choose `DURABLE_REQUIRED`. Insert the full `PENDING` row and return only after success. Room/key/migration failure prevents every request/chunk write and is shown as **audit unavailable; nothing sent**. Do not silently downgrade to memory unless the requirement explicitly allows it.
4. Else (`logActiveProbeUsage=false`) use `MEMORY_ONLY`; old durable history is subject to normal retention, not instantly erased. Ephemeral entry is the operation that purges old durable rows.
5. Always update the session mirror after the required durable insert. Later write failure preserves the live mirror and surfaces a persistence warning; it cannot rewrite historical milestones or cause retransmission.

When a run was created durable but privacy becomes ephemeral during execution, later repository events update memory only; they do not reinsert a deleted durable row. The entry-time DataStore write followed by both UI/service purges closes the unavoidable preference/Room ordering window. `storeLocationWithDetections=false` means new run locations are null and forces exported location `REMOVED`; it does not by itself make the run memory-only.

Durable observation insert and run account update are one transaction. Memory uses one mutex. Terminal SQL updates are conditional on nonterminal lifecycle; operator confirmation is the intentional exception allowed after terminal. Late observation/terminal callbacks do not move a terminal run backwards. Ordinary remote observations after the peer terminal are stale per PR1; an executor emits post observations before its terminal result. Operator actions after terminal update only their own milestone/observation fields.

History merges durable rows with this process's session rows without hiding another process's newer durable update. There is no requirement that an ephemeral run in `:scanning` magically appear in UI memory: the owning process supplies it through the same repository contract and, when needed later, an explicit bounded IPC snapshot. PR2's real Flipper executor and repository owner both run in the UI process; no fragile service singleton is introduced merely for that fact.

The session store applies the same retention cutoff and a documented bounded history capacity (256 runs, oldest terminal first), while active runs are never evicted merely for capacity. Wipe first fences/cancels live work through the coordinator where available, waits only bounded cooperative cleanup, clears memory and durable rows, and ignores late events; it does not wait forever for hardware.

`DataRetentionWorker` deletes runs whose `createdAtMs` precedes the existing cutoff in the same try/retry unit and prunes its process's memory. `EphemeralStoredDataPurge` adds durable probe run/observation deletion and local session clearing. Quick Wipe (Settings, tile and confirmation), screen-lock auto-purge and nuke must reach the same path. Nuke's existing database-file deletion covers the new tables, while live repositories/coordinators are fenced/cleared so they cannot recreate rows. Failed purge steps are reported, not swallowed. No new single-process DataStore is introduced.

## 4. Coordinator and executor seams

The coordinator has one coroutine/Mutex serializer per `(executorKind, radioResource)`, not one global `Executing` boolean. Maps are keyed by run UUID and bounded by actually supported outstanding executor operations. Tire uses `FLIPPER_RFID_LF_AND_CC1101` to prevent overlapping its LF and receiver schedule. Flock Bridge's existing worker adds its own serialization and one queued operation; app radio serialization must not bypass firmware BUSY handling.

```text
ProbeExecutor.execute(launch, sink): ProbeTerminal
ProbeExecutor.cancel(runId): Boolean
ProbeExecutor.recover(ownerKey): Unit             // no retransmit

ProbeEventSink.writeAccepted(at)
ProbeEventSink.workerAccepted(at)
ProbeEventSink.transmitted(at, evidence)
ProbeEventSink.listening(at)
ProbeEventSink.observation(observation)
ProbeEventSink.completionAck(at)
```

`ProbeTerminal` carries lifecycle, existing firmware/local error and redacted detail. An executor may return `COMPLETE` with no effect observations. Only it may mark transmission. The coordinator owns pending-before-send, live identity mapping, deadlines, terminal races, process recovery and operator confirmation; the executor owns transport/radio cleanup and actual protocol events.

The Flipper adapter **moves/reuses** PR1's `FlipperProbeOperationTracker`, `FlipperProbeProtocol`, captured-generation checks, bounded request/chunk construction, message collection-before-write, FIFO `ProbeWrite` Channel, timeout mapping and old-peer fallback. Add requested schema to tracker operations and match `(generation, opId, requested schema, innerType)`; never change the legacy single-outstanding/arbitrary-`Error` rules or writer-FIFO cancel guarantee. Cancellation enqueues after every request/chunk write and waits for matching terminal/deadline. A full/failing writer completes the operation rather than hanging. Disconnect advances generation and persists `INTERRUPTED` immediately; stale old-generation messages cannot settle a new run.

On coordinator singleton construction for `ui.flipper`, `recoverInterrupted("ui.flipper")` marks only nonterminal rows owned by that route `INTERRUPTED`, with unknown final state. It does not recover unrelated live work in `:scanning`, recreate `FlipperProbeOperationTracker` entries from Room, resend requests, or set `transmittedAtMs`. Each future service owner invokes recovery only for its own route exactly once per process lifetime. Ordinary ViewModel recreation does not create a second coordinator singleton.

`DIRECT_ESP32` and `PHONE` are typed adapter registrations with capability/`NOT_APPLICABLE` results in PR2. Do not add a competing USB session or declare Direct-USB Zigbee implemented. A phone adapter may set transmitted only from its real monitor-daemon/on-air path, not when a DataStore request was written.

The ViewModel injects coordinator/repository and builds typed, validated launch data plus authorization/capability snapshots. UI state is keyed by run/probe ID and can represent simultaneous independent resources. Preserve confirmation on initial tap and immediately before execution, the five-minute arm gate, policy failures-before-write, and legacy timeout/cancellation restrictions.

## 5. Tire Kicker typed inputs and wire schema 2

### 5.1 App input contract

```text
TireKickerInputs(
  durationMs: Int,
  preListenMsPerFrequency: Int,
  postListenMsPerFrequency: Int,
  frequencies: Set<TpmsFrequency>,
  wakeProfile: TireWakeProfile
)

TpmsFrequency = MHZ_315(315_000_000) | MHZ_433_92(433_920_000)
TireWakeProfile = CONTINUOUS_UNMODULATED_125KHZ  // wire value 0, PR2 only
```

Validation, after also applying the user's `maxLfDurationMs` limit:

- `durationMs` is 100..5000 and does not exceed that setting. Do not silently turn invalid values into a different run.
- pre listen is 0..1000 ms per selected frequency; post listen is 0..2000 ms per selected frequency. Defaults are 500 and 1000 respectively. These are listen bounds, not a universal 5 s assumption.
- frequencies may be `{315}`, `{433.92}`, or both; both is the default. Empty is valid only when the UI explicitly selects **LF only / no TPMS listen**, making observation `NOT_APPLICABLE`.
- For `n` selected frequencies, require `durationMs + n × (pre + post) <= 8000 ms`, reserving at least 1 s of the unchanged 9000 ms worker budget for tune/stop/cleanup. The existing 16000 ms app deadline remains the outer bound, not permission to exceed the worker budget.
- PR2's sole wake profile accurately describes today's 125 kHz, 50%-duty, unmodulated carrier. It does not claim Schrader/BERU/etc. modulation compatibility. Add another profile only with an actual emitted waveform and golden/on-target evidence.

Typed parameter/input JSON has an explicit version. Storage contains these numeric/profile values by default and no freeform authorization note. UI displays actual selected frequency (`433.92 MHz`), the duration/listen totals, decoder uncertainty and old-firmware reduced evidence before send.

### 5.2 Correlated schema negotiation and legacy payload

The outer frame remains `VERSION=1`. PR1 correlated envelope schema 1 and its two-byte LF parameter body are unchanged:

```text
schema 1, inner 0x0E, params length 2: duration_ms:u16 LE
```

PR2 allocates **correlated schema 2**, with the following exact eight-byte LF parameter body (all reserved/nondefined mask bits zero):

```text
offset size field
0      2    duration_ms:u16 LE
2      2    pre_listen_ms_per_frequency:u16 LE
4      2    post_listen_ms_per_frequency:u16 LE
6      1    frequency_mask: bit0 = 315000000; bit1 = 433920000; other bits zero
7      1    wake_profile: 0 = continuous unmodulated 125 kHz
```

New FAP status reports highest supported `probe_schema_version=2` in the same 42-byte status layout. Parsers/serializers accept schemas 1 and 2, and each result/observation echoes the exact request schema. PR2 FAP accepts schema 2 for `0x0E`; other schema-1 probes continue to send schema 1. A schema-2 non-LF probe is refused unless its own explicitly allocated schema-2 layout exists. Unsupported masks/profile, wrong exact length, invalid ranges/total budget and missing required capability are refusals, never clamps.

Peer behavior:

| Peer | App request | Observation/milestone truth |
|---|---|---|
| Old FAP/no status tail | Direct legacy `0x0E` with exactly two parameter bytes. | Best-effort ordinary `0x41` decoded frames in explicitly bounded app pre/post windows may become `TIME_WINDOW` observations. No operation tag, pinned-frequency guarantee, correlated output-start event or guaranteed decoder is invented. Coverage unknown normally makes no-reading outcome `UNKNOWN`. |
| PR1 FAP/status tail version 1 | Correlated schema 1 with exactly the same two-byte parameters. | Matching ACCEPTED/terminal works as PR1. App-side `0x41` frames remain weak time-window evidence; schema-1 FAP is not assumed to emit PR2 output/window events. |
| PR2 FAP/version 2 | Correlated schema 2 and eight-byte parameters. | FAP performs bounded pre/output/post schedule and emits typed operation-tagged observations before terminal. |
| PR1 app, PR2 FAP | Schema 1 as before. | FAP echoes schema 1 and retains all PR1 behavior; no schema-2-only event appears on a schema-1 request. |

Legacy two-byte parsing remains compatible indefinitely. The existing legacy parser must require at least the legacy two bytes for old callers but schema dispatch validates exact parameter lengths before the handler, avoiding accidental extension/trailing-data interpretations. New-app old-FAP UI states reduced evidence rather than disabling a previously runnable probe.

### 5.3 Bounded pre/output/post schedule

For each selected frequency, in stable mask order 315 then 433.92:

1. Park/pause the scheduler's existing Sub-GHz scanner through `flock_probe_subghz_radio_acquire` and retain ownership until all receive/tune/worker cleanup finishes. Restore its prior mode/frequency/preset through existing release paths on every exit.
2. Start a dedicated receiver using the same actual `subghz_environment` / installed protocol registry (built-in protocols merged with the app's own decoders) / `SubGhzScanner.decoded_callback` infrastructure. Do not create a weather-sensor-to-TPMS fiction from the local enum ID alone.
3. Run the bounded baseline window, retune safely when no frame transition can be truncated, stop/join before changing executor phase, and emit its window record plus each decoded event. Then perform the next baseline.
4. Start the LF carrier; emit `RF_OUTPUT START` only after the hardware start path succeeds. Stop in bounded cancel/disarm/deadline slices, emit output STOP with the true stop reason, and always reset pins.
5. Run each bounded post window in the same order, emitting decoded events before its window record. Stop all receive activity, release ownership, then emit terminal `COMPLETED`/refusal/cancel/timeout/interrupted. No observation follows terminal.

A failed frequency tune/receiver allocation yields bounded `UNKNOWN` evidence and, if LF output is still possible, does not pretend the run failed at TX. Cancellation stops both current listen and LF output cooperatively; the full operation remains within 9000 ms including cleanup. Listen and decode callbacks are in the active phase only; a late callback is associated with its captured phase/scanner generation or dropped, never guessed into post.

Decoder truth is checked against the actual installed registry and receiver/preset support. Stock may lack a TPMS decoder (the app adds Ford and Toyota ones); report `NO_TPMS_DECODER` when that is positively determined and `COVERAGE_UNKNOWN` when it cannot enumerate/prove coverage. `NO_RESPONSE` is emitted only for a completed covered window with an available compatible decoder and zero valid relevant decodes. Any received decoder text is passed unchanged to the real `TpmsFrameParser` on the phone; a parser miss leaves raw `UNKNOWN`, not a made-up sensor ID.

### 5.4 New observation bodies

Keep types 0..3 unchanged. Register these exact new IDs in C, Kotlin and Python documentation/tests; old peers simply retain unknown bounded bodies.

`RF_OUTPUT_EVENT = 4`, data length 8:

```text
0:u8 event       1 = START, 2 = STOP
1:u32 frequency  125000 for PR2
5:u16 planned_duration_ms
7:u8 stop_reason 0 = normal/not-applicable (START), 1 = cancelled,
                 2 = disarmed, 3 = deadline, 4 = radio/hardware error
```

Only START sets `transmittedAtMs`; it is a firmware-reported LF output event, not proof a TPMS woke. START/STOP are diagnostic output records and do not alone set `effectObservedAtMs`.

`TPMS_LISTEN_WINDOW = 5`, data length 11:

```text
0:u8 phase             1 = PRE, 2 = POST
1:u8 window_status     1 = COMPLETE, 2 = CANCELLED, 3 = RADIO_ERROR,
                       4 = NO_TPMS_DECODER, 5 = COVERAGE_UNKNOWN
2:u32 frequency_hz
6:u16 actual_duration_ms
8:u8 emitted_decoder_frames  // saturated at 255; all types, not invented TPMS count
9:u16 preset_mask       bit0 OOK650, bit1 OOK270,
                         bit2 2FSK dev 2.38 kHz, bit3 2FSK dev 4.76 kHz
```

The pre-existing `SUBGHZ_DECODER_TEXT = 3` carries actual decoder name/text, frequency, RSSI and protocol ID. It remains the raw source for `TpmsFrameParser`; the new window record never substitutes a count for a sensor reading. All types remain under 256 bytes, 32 events and 4096 aggregate bytes, with `observations dropped` in terminal detail after overflow. All new little-endian multibyte fields have exact length validation and no C struct padding on the wire.

## 5.5 App correlation and ordinary detections

`FlipperScannerManager` fans each actual decoded frame into one ordinary detection path and the run executor's bounded subscription. Schema-2 type-3 observations and legacy/global `0x41` frames must both continue through `TpmsMonitor.onDecodedFrame` and existing `saveDetection` exactly once as applicable; suppressing ordinary TPMS during run parking must not silently delete run evidence either.

- Correlated run events use `OPERATION_TAGGED` and exact live identity. Pre and post context comes from the executor's captured phase.
- Legacy/global frames accept only the selected frequency and explicit pre/post wall-clock bounds with capture receipt at or after window start. Clock and firmware uptime are not conflated. Their correlation is `TIME_WINDOW`, and no matching rule upgrades them to operation-tagged.
- A parsed `TPMS_READING` payload includes sensor ID, protocol name, optional pressure/temperature, frequency, RSSI, raw decoder text (subject to export redaction), phase and window bounds. A post-only ID is labelled **decoded after LF; baseline not observed**, never “woken by us.” An ID present in baseline and post is **decoded before and after LF**, also not causal proof.
- The observation's nullable `detectionId` is filled from the actual independently stored output where one exists. Lack of an ordinary detection does not erase the run observation. No threat multiplier is added because of run correlation.

## 6. History, detail, and authenticated evidence export

PR2 adds a working history entry point to Active Probes, a run list, and a detail route keyed by local UUID. Routes/ViewModels use repository flows and work for ephemeral/log-off memory while the owning process lives.

History shows probe, creation time, lifecycle, execution mode, observation summary and persistence warning. Detail shows distinct cards/rows for:

1. pending/request write accepted;
2. worker accepted (when available);
3. transmitted (explicit evidence only);
4. completion ACK (`ProbeDone`/`COMPLETED` only);
5. effect observed with its correlation and baseline/post qualifications;
6. operator confirmed;
7. terminal refusal/timeout/cancel/interrupted state and error.

A `COMPLETE` badge is not green “target woke.” `NO_RESPONSE` is a valid complete result. Legacy rows say when TX/decoders/capabilities were unknown. Operator control can mark expected effect `CONFIRMED`, `REFUTED` or `UNSET` and add a bounded optional redacted note; it sets the current verdict and confirmation timestamp and independently may set `effectObservedAtMs`, never `transmittedAtMs` or `completionAckAtMs`.

### 6.1 Export members

Reuse `ExportManager`'s user-selected `Uri`/share handling, `EvidenceBundle`, `EvidenceContainer`, and `SecureMemory`; reuse `EvidenceBundleContent` for optional linked detections. A run export is an encrypted `.fyeb`, with passphrase rules and the existing authenticated GCM format. GCM plus member hashes is integrity/authentication for the passphrase holder, **not a digital signature**, identity assertion or causality proof.

Members are exactly:

| Member | Content |
|---|---|
| `README.txt` | Offline explanation of milestones, observation outcomes/correlation, uncertainty, clock and integrity-not-signature language. |
| `metadata.json` | Existing `EvidenceMetadata` plus run-export schema version, run selection, run/observation counts, and integrity wording; field-by-field JSON so R8 cannot change members. |
| `probe-run.json` | All selected stored run fields after redaction, including independent milestones and explicit execution environment/unknowns. |
| `probe-observations.json` | Ordered, bounded observations after payload-aware redaction; weak IDs remain weak. |
| `linked-detections.json` | Only still-existing weakly linked ordinary detections, after existing `ExportRedaction`; omitted links are documented rather than recreated. |
| `report.html` | Readable offline run/milestone/baseline/post report, with no remote resources or script dependency. |
| `redaction.json` | Applied privacy options, pseudonym salt, omitted raw fields and pseudonym/location rules. |
| `manifest.json` | Generated last by `EvidenceBundle`; excludes itself as before. |

Observe the existing 64-member/128 MiB reader limits; PR2 normally emits the seven content members above plus manifest. Bound selected runs/observations before JSON/ZIP allocation and never export unrelated detections. Use `ExportManager` for ciphertext creation/sharing/wiping; plaintext lives only in memory except the operator's chosen document/decrypted ZIP. Ephemeral/log-off exports load the same repository session snapshots, not an empty Room-only history.

### 6.2 Redaction defaults

Introduce `ProbeRunExportRedaction` (default sensitive-safe) and a single pure `apply(runWithObservations, linkedDetections)` function used before every writer:

```text
location = REMOVED                       // EXACT or APPROXIMATE only by explicit choice
includeAuthorizationNote = false         // also null unless it was deliberately stored
includeUserNotes = false                 // includes operator note and existing detection notes
includeIdentifiers = false               // TPMS IDs, MAC/BSSID, capture/detection raw identifiers
includeRawObservationText = false        // decoder/run-log/freeform text and unknown raw bytes
```

- When identifiers are excluded, use a random per-bundle salt and domain-separated SHA-256 pseudonyms (for example the first 16 digest bytes rendered as 32 lowercase hex characters) consistently for the same source ID within this bundle. Do not silently pretend a pseudonym is the original sensor/MAC. If omitted instead, JSON uses null explicitly.
- `APPROXIMATE` uses `ExportRedaction.roundCoordinate`; `REMOVED` removes run and linked-detection coordinates and embedded location supported by existing redaction.
- Typed JSON is rebuilt field by field after redaction, not produced by blindly serializing `parametersJson`/`payloadJson`. Sensitive allowlisted input values are preserved; unknown payloads fall back to kind/outcome/correlation/timestamps/size, with raw omitted by default.
- Raw decoder text can itself contain an ID, pressure or other data, so enabling it is an explicit leak choice. Enabling user notes does not resurrect an authorization note never stored or overwrite the current settings note into an old run.
- Honor `ExportRedaction.allowedLocation(requested, storeLocationWithDetections)` so location storage off always forces removal.
- The run and observations already stored in SQLCipher remain bounded; redaction is still required before evidence creation because evidence is portable and separate from the database.

Tests decrypt and read the actual bundle, verify member hashes, inspect no authorization-note/location/raw-ID/raw-text leaks by default, verify pseudonym consistency and linked deletion, test each opt-in, and reiterate that an intact bundle says nothing about RF causality.

## 7. PR2 verification and readiness

Required JVM tests (using fake clocks/executors/stores plus pure protocol code):

1. **Pending/audit:** durable PENDING insert happens before the first request write; insert exception means zero writes/TX; logging false uses memory; ephemeral purges old rows and writes no new durable row; plaintext authorization note null by default.
2. **Lifecycle/races:** write-vs-ACCEPTED-vs-TX-vs-COMPLETE independence, completion after no observations, refusal after possible TX, `NO_RESPONSE + COMPLETE`, duplicate terminals, first terminal wins, late observations and milestones, operator-after-terminal, terminal DB races.
3. **Cancellation/stale identity:** queued/running/idempotent/unknown cancel, FIFO behind final chunk, writer failure, generation disconnect, wrong op/schema/type, op ID collision across generations, stale post-terminal events; no legacy behavior regression.
4. **Recovery:** nonterminal owner rows become interrupted once on process coordinator construction; other owner rows are untouched; no automatic resend/cancel-as-resend, tracker resurrection or inferred TX. Memory-only disappearance is explicit.
5. **Retention/wipe:** old rows and cascaded observations deleted, recent rows retained, ephemeral entry/quick wipe/screen lock/nuke paths, session memory cleared, late executor event cannot resurrect deleted rows.
6. **Export:** section 6 cases plus bounded/unknown observations and memory-only export.
7. **Tire app:** every input/budget boundary, exact 433.92 encoding, baseline/post parsing, no decoder/unknown/no-response/observed summaries, operation-tag versus time-window/operator correlation, stale window rejection, ordinary detection link and unchanged threat, schema 1/two-byte legacy fallback.
8. **Real Room/migration/DAO:** section 2's instrumented tests, compiled in CI and marked compiled-only when no device executes them. Add protocol Kotlin golden/bounds tests for schema 1 and 2, exact result/observation lengths and requested-schema matching.

Firmware/Bridge/Python required tests:

- Schema-1 golden LF bytes remain unchanged. Schema-2 golden vector, both masks, LF-only mask zero, exact eight-byte length, invalid profile/mask/ranges, and total 8000/8001 ms boundaries.
- C parser/serializer exact schemas, result echo, unknown-body preservation, output/window bodies, 32/4096 overflow, and old app/schema 1 on new FAP.
- Host worker tests cover cancel during pre/LF/post, disarm/deadline, tune/allocation failure, observation-before-terminal, scanner ownership restoration, stale callback phase, no retransmission across teardown, and no pretend decode with an empty registry.
- Python `flock_protocol.py` mirrors schema 2 and types 4/5 with the same 500-byte payload cap, plus interoperability vectors. C/Kotlin/Python vectors agree byte for byte.
- Run the existing protocol/unit suites and separately preserve the clean GCC baseline history (**9803 checks**) versus macOS ASan's initialization hang; do not claim ASan or hardware passed without a new recorded run.

No hardware-verified claim is made by this contract. Until actual records exist say **implemented and unit-tested, bench-pending**. Firmware compile/host tests do not prove a CC1101 frequency, LF wake waveform, installed TPMS decoder, sensor compatibility, physical effect, field readiness, or on-target timing. `COMPLETED`, socket writes, no-response and operation-tagged observations never individually prove wake causality.

## 8. PR1 audit findings required in the PR2 exit gate

These are explicit user-supplied audit findings, not optional polish. Verify actual code/tests; do not blindly change intentional compatibility behavior.

1. **Observations must be wired end to end.** Firmware must actually call `flock_protocol_create_probe_observation()` for the new Tire output/window/TPMS paths, route them with the live operation identity, parse/store/display them, and prove a received observation no longer leaves UI at a hard-coded zero. Do not synthesize a fake reading merely to make the count nonzero. Other probes may legitimately remain observation-free until their own vertical slices.
2. **Disarm must not turn every OK into CANCELLED.** `probe_runtime_send_ok()` and the worker deadline/cancel helpers must distinguish arm-gated handlers from replies that are legal without arm (notably BLE passive restore), teardown and an explicit cancel. Preserve exactly one terminal, and add a regression for the legal unarmed completion. This is not fixed merely because Android has no caller for that reply yet.
3. **Test the riskiest implementation, not just serializers.** Execute real `probe_runtime.c` host tests for reassembly, queueing, running/queued cancel, accept-to-deadline, expired assembly, disarm and teardown. Execute app tests through coordinator/VM `execute`, ordered writer/cancel, disconnect/generation and registration refusal. Source-present tests alone are not an executed gate.
4. **Tracker refusal must prevent TX.** If a probe has a known message type but tracker/coordinator registration fails, abort before every legacy or v2 frame write. Do not fall through to a legacy command or report only "no confirmation". Test selected-v2 registration refusal and an immediate cancel/write race.
5. **Preserve explicit compatibility gates, remove accidental fail-open behavior.** A blank legacy note/timestamp hash is allowed only through the documented atomic backfill; a malformed or marked-backfilled blank hash fails closed. `false+empty` consent preserves the legacy global note, `true+empty` means none, and legacy nonempty membership still applies. Geofence absence is intentionally optional, but partial bounds/invalid/freshness fail closed. Clearing to "No area" is explicit and atomically refreshes the authorization policy/snapshot rather than leaving surprising stale acceptance. Availability UI blocks known unsupported states; firmware arm/airtime remains authoritative.
6. **Required external radio absence must appear before confirmation.** Once a valid probe status tail is present, a required radio with `wifiBoardConnected=false` is unavailable even when external protocol version is zero. Distinguish absent radio from a present radio with the required capability bit clear. Pre-tail/missing status remains capability unknown, not proof of absence. Add Honey-Potter, BlueForce, Zigbee and nRF cases where applicable.
7. **Resolve dead API paths deliberately.** The coordinator should consume the new frame/protocol path rather than leaving two competing execution mechanisms. Either reuse the relevant `FlipperClient.send*` wrappers or remove only genuinely obsolete wrappers after checking future-probe callers. Retire obsolete `probeReplyFor()`/tests when the executor subsumes them. Chunking remains intentional infrastructure for later long captures even if no current legacy frame needs a second chunk.
8. **Refresh the inventory to PR2 reality.** Fix claims that hash is never verified, consent methods have no callers, geofence has no UI, no persistent audit exists, Ghost Car uses exactly three pulses, and Replay Injector firmware is 26-bit-only. Distinguish original baseline observations from updated state; retain correct 26/34 support and the 37-bit follow-up.
9. Preserve the independently verified C/Kotlin/Python **byte-for-byte layouts** and add schema-2 golden vectors rather than breaking them.
10. Preserve **passive-by-default external WiFi scanning**, including legacy zero-length request compatibility and immediate passive restoration after policy/arm changes.
11. **Cover the entire executor operation with its bounded deadline.** Compilation must remove stale `ActiveRunForDetail` helpers; `remoteReceived(active)` checks `active.remote.isCompleted`; request enqueue+write and remote reply together cannot outlast the applicable deadline. Overall launch timeout maps once to `TIMED_OUT`, not `REFUSED/write failed`. Actual request write refusal remains `REFUSED`.
12. **Validate generated Room schema assets, not interim source-derived placeholders.** Central gate records the SHA-256 of `app/schemas/com.flockyou.data.repository.FlockYouDatabase/13.json` before Gradle and proves it unchanged afterward. KSP must regenerate `14.json`; inspect the real Room identityHash and validate exact DDL/nullability/FK/indices against the entity/migration. Run `ProbeRunMigrationTest` and `ProbeRunDaoTest` on an attached compatible device when available; otherwise compile AndroidTests and say compiled-not-executed. Never hand-edit only the 14 hash without checking the full schema.
13. **Emit a genuine pre-change 13 schema.** The source-derived 13 is not enough when no previous Room export existed. In a temporary separate worktree containing PR1's unmodified schema-13 entities (`10f8a9db` or its PR1 merge), enable only the existing PR2 Room `exportSchema`/schemaLocation options and run KSP for one debug variant. Replace 13.json with that generated artifact, leave all generated v13 table definitions/hashes intact, and record its SHA-256 before and after the PR2 build. Remove only the temporary worktree afterward; do not mix in PR2 entities/DAOs or overwrite 13 with an approximation. If this fails, preserve the genuine failure in verification rather than claiming pre-change KSP output.
