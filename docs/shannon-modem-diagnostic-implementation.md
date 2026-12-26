# Samsung Shannon Modem Diagnostic Support: Implementation Plan

An implementation plan for adding Samsung Shannon/Exynos modem diagnostic capabilities to Flock-You, enabling IMSI catcher detection on Pixel 6-9 and Samsung Exynos devices.

> **This is the original research and plan, written before the code.** Read the next section for what was built; where the plan below differs, the code and `oem/SHANNON_INTEGRATION.md` are authoritative.

## Implementation Status

What exists in the app (`app/src/main/java/com/flockyou/shannon/`, OEM flavor only, flag `OEM_FEATURE_SHANNON_DIAG_ENABLED`):

| Plan item | Status |
|---|---|
| Phase 2/3 capture of `/dev/umts_dm0` | Implemented inside the app's scanning service in Kotlin (`ShannonDiagMonitor.kt`). There is no native daemon, no JNI bridge, no init service, no GSMTAP output and no Unix socket |
| SCAT parser port (2.1) | Partly: SDM framing (`sdm/SdmFrameParser.kt`), session commands (`sdm/SdmCommands.kt`), signalling records (`sdm/SdmSignaling.kt`), and a NAS decoder limited to the messages below (`sdm/NasMessageParser.kt`, `sdm/NasPduLocator.kt`). No PHY, PDCP or L2 parsing; RRC only as listed below |
| Events decoded | Identity Request (IMSI; IMEI / IMEISV when sent without a NAS security header), Security Mode Command with a null cipher or null integrity, Authentication Request with malformed RAND/AUTN (LTE EMM, 5G NAS, GSM MM / RR ciphering mode command), silent SMS (Type 0) in LTE Downlink NAS Transport. Attach / TAU / registration / service / location updating reject and network-initiated detach / deregistration are parsed and are an anomaly only within 30 s after an IMSI request (LOW on LTE when the tower is not of the SIM's home network). A plain LTE IMSI request is held up to 15 s and reported LOW when the phone's own Security Mode Complete follows (the network proved it holds the SIM key), at its full rating otherwise. Advanced mode shows each decoded message with the verdict (Cell info > Modem diagnostics > Signalling log). Rules and ratings: `ShannonAnomalyRules.kt` |
| RRC events, forced-2G redirect | Yes for LTE; for 5G the security mode command only. LTE RRC records (item 2/0x52) are requested. `sdm/LteRrcParser.kt` reads RRCConnectionRelease with a redirect to GERAN and the RRC SecurityModeCommand bit by bit. `sdm/LteRrcSysInfo.kt` uses a schema-driven unaligned PER decoder (`sdm/UperDecoder.kt`, schema generated from the TS 36.331 ASN.1 by `tools/rrc_schema/gen_rrc_schema.py`) for: reselection priorities in system information (2G in SIB7 or 3G in SIB6 ranked at or above the cell's own SIB3 priority), SIB1 that schedules no SIB3, the security algorithms of a handover (`securityConfigHO` in RRCConnectionReconfiguration), and handover / cell change order to GERAN (MobilityFromEUTRACommand). 5G RRC (1/0x08): only the SecurityModeCommand is read (`sdm/NrRrcParser.kt`). SCAT has no parser for that record; its layout (segment count, segment index, counter, channel, direction, length, RRC bytes) was worked out from records sampled on an Exynos 5400 and is described in `NrRrcParser`. The records are still counted and sampled (`sdm/RecordSampler.kt`; `nrRrcKinds`, `nrRrcFirst` and the `SDM nrRrc shapes` lines in logcat). Not decoded: paging, and every other 5G RRC message. The LTE record layout is SCAT's and was confirmed on an Exynos 5400 on a live network (December 2026): the statistics line prints `rrcKinds` (records by channel/direction) and `rrcFirst` (first five bytes of each kind) |
| AT interface `/dev/umts_router` (2.4) | Not implemented |
| SIPC interception, RIL shim (3.3) | Not implemented |
| SELinux for a `shannon_diag` daemon domain (3.1), init service (3.2) | Not applicable to what was built. The app itself needs read and write access to the node; an example policy is in `oem/sepolicy/flockyou_shannon.te` (own type for the node, read and write for the platform app domains; the per-device parts are described in `oem/SHANNON_INTEGRATION.md`) |
| Phase 4 listeners | `service/telephony/OemSecurityCallback.java` registers for security-algorithm and identifier-disclosure callbacks on privileged installs; the framework API names are assumed and not verified against SDK stubs (see the class comment) |

How the reader works: it opens the node read-write, writes an SDM start sequence that selects only NAS and RRC signalling items, waits with `poll()`, treats an empty read as "no data yet", restarts a session that stopped answering (after about 70 s), and retries faults with backoff for as long as it runs. It is started only when the capability check finds read and write access to the node; a node that is readable but not writable is reported as "Access denied". If that check passes and the read-write open is still refused, it listens read-only and reports "no write access".

Device status (Pixel 9 Pro XL, Exynos 5400, ChaOS userdebug build, app v0.1.1-oem, December 2026; node `crw-rw-rw- system:system`, SELinux type `chaos_shannon_diag_device`): the session starts and the modem streams. With the vendor DM daemon (`dmd`) stopped: 14.1 MB / 16,858 frames in the first 60 s, about 315 KB/s afterwards, 431,215 frames in 15 minutes with none rejected, of which 8 LTE NAS and 8 NR NAS messages and 4 events were decoded, no anomaly; the stream continued across an airplane-mode cycle. With `dmd` running the node gives each frame to only one reader, so the two split the stream: 6.5 MB / 5,083 frames at 60 s, 15.1 MB / 13,512 frames at 181 s (about 83 KB/s), no corrupt frame, 4 reads lost to the other reader. The app then sees roughly a third to a half of the frames and can miss NAS messages; NAS decoding was not measured in that state. The app therefore stops `dmd` while it monitors where the image allows it (`ShannonModemLogDaemon.kt`). The scanning process used 23–25% of one CPU core while reading the full stream and about 20% with Shannon off (60 s samples), so reading costs about 3–5% of a core; the 20% baseline is the rest of scanning. The zero bytes seen with v0.0.16 came from its start sequence, not from `dmd`.

---

## Table of Contents

1. [Correction: "SAEL" Does Not Exist](#correction-sael-does-not-exist)
2. [What Actually Exists: The Shannon Diagnostic Stack](#what-actually-exists)
3. [Open-Source Tooling Inventory](#open-source-tooling-inventory)
4. [Device Node Map](#device-node-map)
5. [Shannon SDM Protocol vs Qualcomm QCDM](#shannon-sdm-protocol-vs-qualcomm-qcdm)
6. [Implementation Plan](#implementation-plan)
   - [Phase 1: Standard Android APIs (No Root)](#phase-1-standard-android-apis-no-root)
   - [Phase 2: Root-Level Shannon DM Access](#phase-2-root-level-shannon-dm-access)
   - [Phase 3: Custom OS Integration](#phase-3-custom-os-integration)
   - [Phase 4: Future Android APIs (IRadio 3.0)](#phase-4-future-android-apis-iradio-30)
7. [Target Hardware Matrix](#target-hardware-matrix)
8. [The Magic Number Problem](#the-magic-number-problem)
9. [SCAT Integration Architecture](#scat-integration-architecture)
10. [SIPC Protocol Interception](#sipc-protocol-interception)
11. [Security Considerations](#security-considerations)
12. [References & Sources](#references--sources)

---

## Correction: "SAEL" Does Not Exist

**"SAEL" (Samsung Abstraction/Access Layer) is not a real interface.** Exhaustive search across academic papers, security research (Google Project Zero, Comsecuris, taszk.io, FirmWire), GitHub repositories, XDA forums, firmware analysis tools, and Samsung kernel source trees yields zero references to "SAEL" as an acronym or interface name.

The term was speculative -- likely a conflation of real internal Shannon module names:

| Actual Name | What It Is |
|---|---|
| **PAL** (Platform Abstraction Layer) | Shannon RTOS abstraction. Provides `pal_MsgSendTo()`, `pal_MemAlloc()`, `pal_Sleep()`. Internal to modem firmware. |
| **SAE** modules (SAEMM, SAECOMM, SAERC, SAEQM) | Layer 3 / NAS protocol entities within Shannon firmware. SAEMM = SAE Mobility Management (LTE attach, authentication, TAU). |
| **SIPC** (Samsung IPC) | The actual AP-CP transport protocol. This is the real diagnostic interface. |
| **SDM** (Samsung Diagnostic Message) | The diagnostic output format from `/dev/umts_dm0`. Shannon's equivalent of Qualcomm DIAG/QMDL. |

**The real interfaces for surveillance detection are SIPC (for IPC interception) and SDM (for diagnostic capture via `/dev/umts_dm0`).** The rest of this document uses these correct names.

---

## What Actually Exists

Samsung Shannon modems expose a rich set of interfaces between the Application Processor (AP) and Communication Processor (CP). The AP and CP share a ~120MB memory region, with interrupt-based mailbox signaling.

### Communication Architecture

```
┌─────────────────────────────────────────────────────────────────────┐
│ Application Processor (Android)                                     │
│                                                                     │
│  ┌──────────────┐  ┌───────────────┐  ┌──────────────────────────┐ │
│  │ Flock-You    │  │ libsec-ril.so │  │ cbd (CP Boot Daemon)     │ │
│  │ Detection    │  │ (Samsung RIL) │  │                          │ │
│  │ Daemon       │  │               │  │                          │ │
│  └──────┬───────┘  └───────┬───────┘  └────────────┬─────────────┘ │
│         │                  │                        │               │
│  /dev/umts_dm0      /dev/umts_ipc0          /dev/umts_boot0        │
│  (Diagnostic)       (Primary IPC)           (Firmware Upload)      │
│         │                  │                        │               │
│  ┌──────┴──────────────────┴────────────────────────┴──────────────┐│
│  │              CPIF Kernel Driver (cpif.ko)                       ││
│  │              Shared Memory IPC  (shm_ipc.ko)                   ││
│  └─────────────────────────┬───────────────────────────────────────┘│
└────────────────────────────┼────────────────────────────────────────┘
                    ┌────────┴────────┐
                    │  Mailbox IRQs   │
                    │  Shared Memory  │
                    │  (~120MB SBD)   │
                    └────────┬────────┘
┌────────────────────────────┼────────────────────────────────────────┐
│ Communication Processor (Shannon Baseband RTOS)                     │
│                                                                     │
│  ┌────────────┐ ┌────────────┐ ┌────────────┐ ┌─────────────────┐  │
│  │ PAL (RTOS  │ │ SAEMM (NAS │ │ RRC (Radio │ │ PHY (Physical   │  │
│  │ Abstraction│ │ Mobility   │ │ Resource   │ │ Layer, Modem    │  │
│  │ Layer)     │ │ Management)│ │ Control)   │ │ DSP)            │  │
│  └────────────┘ └────────────┘ └────────────┘ └─────────────────┘  │
│                                                                     │
│  Closed-source firmware. QCDM-style observability via SDM output.  │
│  No control -- modem will always respond to network commands.       │
└─────────────────────────────────────────────────────────────────────┘
```

---

## Open-Source Tooling Inventory

### Tools That Interact With Shannon Modems

| Tool | Purpose | Maturity | Link |
|---|---|---|---|
| **SCAT** | Signaling capture from Shannon DM port → GSMTAP for Wireshark | Production-grade | [fgsect/scat](https://github.com/fgsect/scat) |
| **SCAT (HandyMenny fork)** | Improved 5G/Exynos support, split item handling | Active fork | [HandyMenny/scat](https://github.com/HandyMenny/scat) |
| **libsamsung-ipc** | Open-source SIPC protocol implementation | Mature (legacy devices) | [morphis/libsamsung-ipc](https://github.com/morphis/libsamsung-ipc) |
| **ShannonBaseband** | Ghidra loader, BTL parser, firmware analysis | Research-grade | [grant-h/ShannonBaseband](https://github.com/grant-h/ShannonBaseband) |
| **shannon_s5000** | Reconstructed code skeleton (150K+ debug strings) | Reference | [grant-h/shannon_s5000](https://github.com/grant-h/shannon_s5000) |
| **shannon_S5123** | 5G modem code skeleton | Reference | [grant-h/shannon_S5123](https://github.com/grant-h/shannon_S5123) |
| **FirmWire** | Full-system Shannon baseband emulator (NDSS 2022) | Research-grade | [FirmWire/FirmWire](https://github.com/FirmWire/FirmWire) |
| **BaseMirror** | Automated RIL command extraction (CCS 2024) | Research-grade | [OSUSecLab/BaseMirror](https://github.com/OSUSecLab/BaseMirror) |
| **shannonRE** | IDA/010 Editor RE scripts (REcon 2016) | Legacy | [Comsecuris/shannonRE](https://github.com/Comsecuris/shannonRE) |
| **shannon_modem_loader** | IDA Pro 8.x/9.x firmware loader | Active | [alexander-pick/shannon_modem_loader](https://github.com/alexander-pick/shannon_modem_loader) |
| **shannon-ril** | WIP open-source Shannon RIL | Early WIP | [cult-of-mari/shannon-ril](https://github.com/cult-of-mari/shannon-ril) |
| **Pixel modem NV scripts** | AT command NV item tools for Pixel Shannon | Utility | [davwheat/shannon-pixel-modem-nvitem-enabler-scripts](https://github.com/davwheat/shannon-pixel-modem-nvitem-enabler-scripts) |
| **Pixel modem tweaks app** | Android app for Shannon modem configuration | Utility | [davwheat/shannon-pixel-modem-tweaks-app](https://github.com/davwheat/shannon-pixel-modem-tweaks-app) |
| **SM-A217F forensics** | Samsung AT command documentation over USB | Reference | [Tomiwa-Ot/SM-A217F_forensics](https://github.com/Tomiwa-Ot/SM-A217F_forensics) |
| **galaxy-at-tool** | USB AT modem tool for Galaxy S8/S9 | Utility | [apeppels/galaxy-at-tool](https://github.com/apeppels/galaxy-at-tool) |

### Proprietary Tools (Not Publicly Distributed)

| Tool | Purpose | Availability |
|---|---|---|
| **ShannonDM** | Samsung's official diagnostic monitor (equivalent to Qualcomm QXDM) | [Internet Archive (v1.5.1.2)](https://archive.org/details/exynos-log-tool.-7z) |
| **Network Signal Guru (NSG)** | Commercial Layer 3 signaling viewer, supports Shannon | Play Store (paid, requires root + Samsung token for Exynos) |

---

## Device Node Map

Samsung Shannon modems on both Samsung Galaxy and Google Pixel devices expose these character device nodes via the CPIF kernel driver:

| Device Node | Channel ID | Format | Purpose | SELinux Context (Stock) |
|---|---|---|---|---|
| `/dev/umts_ipc0` | 235 | IPC_FMT | **Primary RIL IPC** -- all solicited/unsolicited modem commands | `rild` only |
| `/dev/umts_ipc1` | 236 | IPC_FMT | **Secondary RIL IPC** | `rild` only |
| `/dev/umts_rfs0` | 245 | IPC_RFS | **Remote File System** -- modem NV data, EFS access | `rild` only |
| `/dev/umts_dm0` | 28 | IPC_RAW | **Diagnostic Monitor** -- SDM-format diagnostic output (128 DL buffers) | Blocked |
| `/dev/umts_router` | 25 | IPC_RAW | **AT command interface** -- `AT+GOOGSETNV`/`AT+GOOGGETNV` on Pixel | Root only |
| `/dev/umts_boot0` | 215 | IPC_BOOT | **CP Boot** -- firmware upload (used by `cbd` daemon) | `cbd` only |
| `/dev/umts_ramdump0` | 225 | IPC_DUMP | **CP Crash Dump** -- modem RAM dump on crash | `cbd` only |
| `/dev/umts_csd` | 1 | IPC_RAW | Circuit-switched data (CSVT) | Restricted |
| `/dev/umts_cass` | 35 | IPC_RAW | Audio streaming | Restricted |
| `/dev/umts_ciq0` | 26 | IPC_RAW | Carrier IQ / diagnostics (US carrier-specific) | Restricted |
| `/dev/rmnet0`-`rmnet7` | 10-17 | IPC_RAW | Mobile data network interfaces | `system` |

### Pixel-Specific Details

| Pixel Gen | SoC | Modem | Modem Codename | Kernel CPIF Path |
|---|---|---|---|---|
| Pixel 6/6 Pro/6a | Tensor G1 (GS101) | Exynos Modem 5123 | s5123 | `drivers/soc/google/cpif/` |
| Pixel 7/7 Pro/7a | Tensor G2 (GS201) | Exynos Modem 5300 | g5300b | `drivers/soc/google/cpif/` |
| Pixel 8/8 Pro/8a | Tensor G3 (Zuma) | Exynos Modem 5300 | g5300b | `drivers/soc/google/cpif/` |
| Pixel 9/9 Pro | Tensor G4 | Exynos Modem 5400 | g5400 (baseband version prefix) | `drivers/soc/google/cpif/` |

Note: `ShannonCapabilityDetector` names the modem from the baseband version (`Build.getRadioVersion()`): a `g5300` prefix is an Exynos Modem 5300 (Pixel 8 family), `g5400` a 5400 (Pixel 9 family, checked on a Pixel 9 Pro XL). A device code name table (shiba, husky; tokay, caiman, komodo, comet) is the fallback when the radio reports no version, followed by the older unchecked property matches (`ro.hardware.chipname` `s5123ap` / `s5300ap`, `ro.board.platform` starting with `exynos`, `ro.soc.model` containing `Tensor`). The suffix letters in the codename column (`g5300b`) are not checked.

Google uses the **exact same CPIF driver and device node naming** as Samsung. The RIL library is also Samsung's `libsec-ril.so`. The kernel modules loaded at boot are `cpif.ko`, `cpif_page.ko`, and `shm_ipc.ko`.

---

## Shannon SDM Protocol vs Qualcomm QCDM

| Feature | Qualcomm DIAG (QCDM) | Samsung SDM (Shannon DM) |
|---|---|---|
| **Device node** | `/dev/diag` | `/dev/umts_dm0` |
| **Protocol** | HDLC-like framing with CRC | Proprietary Samsung framing |
| **Authentication** | None (open once SELinux allows) | A session must be started by writing a control start packet that carries a magic value |
| **USB access** | Standard `qcserial`/`option` kernel module | No standard module -- Samsung CPIF driver |
| **Log format** | QMDL files | SDM files (`.sdm` extension) |
| **Vendor tool** | QXDM (Qualcomm) | ShannonDM (Samsung, not publicly distributed) |
| **Open-source parser** | QCSuper (P1sec) | **SCAT** (fgsect) |
| **Output capability** | Raw 2G/3G/4G/5G radio frames, NV items, EFS, memory dumps | Control plane signaling → GSMTAP |
| **Wireshark integration** | GSMTAP via QCSuper | GSMTAP via SCAT |
| **Protocol documentation** | Partially documented (leaked docs, QCSuper) | Undocumented, reverse-engineered |
| **Autodetection** | USB VID/PID | SCAT 1.2+ autodetects Shannon baseband type |
| **5G support** | Mature | Partial (SCAT HandyMenny fork improving) |

**Key difference**: Qualcomm DIAG is essentially open once SELinux permits access. Samsung SDM sends nothing until a client starts a diagnostic session with a control packet carrying a magic value; see [The Magic Number Problem](#the-magic-number-problem) for what the code does.

---

## Implementation Plan

### Phase 1: Standard Android APIs (No Root)

**Goal**: Maximize IMSI catcher detection using only public Android APIs. This is the current Flock-You approach, refined for Shannon-specific behavior.

**What works today on Pixel 6-9:**

| Detection Method | API | Reliability | Notes |
|---|---|---|---|
| RAT downgrade (4G/5G → 2G) | `TelephonyCallback.ServiceStateListener` | HIGH | Single strongest non-root indicator |
| Rapid cell tower switching | `TelephonyCallback.CellInfoListener` | HIGH | Threshold: 3/min stationary, 8/min moving |
| Signal strength anomaly | `TelephonyCallback.SignalStrengthsListener` | MEDIUM | >25 dBm change in 5s |
| Unknown cell tower | `TelephonyManager.getAllCellInfo()` + local DB | MEDIUM | CellGuard-validated approach |
| LAC/TAC change without movement | `CellInfoListener` + location | MEDIUM | |
| Test MCC/MNC (001-01, 999-99) | `CellIdentity.getMccString()` | HIGH | Only catches misconfigured IMSI catchers |
| PCI change on same frequency | `CellInfoListener` | MEDIUM | |
| Neighboring cell disappearance | `getAllCellInfo()` | LOW-MEDIUM | |
| 2G disable status check | `UserManager.hasUserRestriction(DISALLOW_CELLULAR_2G)` | N/A | Recommend enabling |

**Implementation tasks:**

1. **Add Shannon-aware timing to `CellularMonitor`**: Shannon modems on Pixel report cell info updates at slightly different cadences than Qualcomm. Test and calibrate thresholds on Pixel 6-9 hardware.

2. **Implement `DISALLOW_CELLULAR_2G` status check**: Query whether 2G is disabled and include this in the security posture assessment. Recommend users enable it if available.

3. **Track ARFCN/EARFCN/NRARFCN transitions**: Shannon modems report these reliably. Unusual frequency changes can indicate forced handover to an IMSI catcher.

4. **Build Shannon-specific cell trust database**: Cell tower parameters (PCI, EARFCN, TAC) reported by Shannon modems may have different precision than Qualcomm. Validate and adjust trust thresholds.

**What cannot be detected without root:**
- Null cipher usage (A5/0, EEA0)
- IMSI/IMEI disclosure events
- NAS Security Mode Command details
- Authentication algorithm selection
- Encryption downgrade within the same RAT
- Silent SMS (Type 0)

---

### Phase 2: Root-Level Shannon DM Access

**Goal**: On rooted devices, capture Shannon diagnostic data via `/dev/umts_dm0` for definitive IMSI catcher detection.

**Architecture (as planned; not what was built, see [Implementation Status](#implementation-status)):**

```
┌─────────────────────────────────────────────────┐
│ Flock-You App (Android)                         │
│  ┌───────────────────────────────────────────┐  │
│  │ ShannonDiagService (Native Daemon)        │  │
│  │                                           │  │
│  │  ┌─────────────┐  ┌───────────────────┐   │  │
│  │  │ SDM Parser  │  │ GSMTAP Generator  │   │  │
│  │  │ (from SCAT) │  │                   │   │  │
│  │  └──────┬──────┘  └────────┬──────────┘   │  │
│  │         │                  │               │  │
│  │  ┌──────┴──────┐  ┌───────┴───────────┐   │  │
│  │  │ NAS Analyzer│  │ RRC Analyzer      │   │  │
│  │  │ - A5/0 det. │  │ - Handover cmds   │   │  │
│  │  │ - IMSI page │  │ - Reselection     │   │  │
│  │  │ - Auth vect │  │ - Security Mode   │   │  │
│  │  │ - Silent SMS│  │ - Config changes  │   │  │
│  │  └─────────────┘  └───────────────────┘   │  │
│  └───────────────────────┬───────────────────┘  │
│                          │ JNI / Unix Socket     │
│  ┌───────────────────────┴───────────────────┐  │
│  │ CellularDetectionHandler                  │  │
│  │ (Existing detection pipeline)             │  │
│  └───────────────────────────────────────────┘  │
└─────────────────────────────────────────────────┘
         │
    /dev/umts_dm0
         │
┌────────┴────────┐
│ Shannon Modem   │
│ (SDM output)    │
└─────────────────┘
```

**Implementation tasks:**

#### 2.1: Port SCAT SDM Parser to Kotlin/Native

SCAT (Python) parses Samsung SDM diagnostic messages. Port the relevant parsing code to a native library callable from Flock-You:

```
src/scat/parsers/samsung/        (file names as in fgsect/scat)
  samsungparser.py      -- session start/stop (init_diag / stop_diag), read loop
  sdmcmd.py             -- SDM packet layout, command groups and numbers, item selection
  sdmcontrolparser.py   -- control messages
  sdmcommonparser.py    -- common records: 2G/3G signalling, 5G NAS signalling  ← used
  sdmlteparser.py       -- LTE records, including LTE NAS EMM                  ← used
  sdmedgeparser.py      -- 2G/EDGE records
  sdmhspaparser.py      -- 3G HSPA records
  sdmipparser.py        -- IP dump
  sdmtraceparser.py     -- traces
```

(The one-line descriptions of the files the app does not use are inferred from their names.)

**What was ported**: the packet layout and control commands from `sdmcmd.py`, the start/stop sequence from `samsungparser.py`, and the NAS / layer-3 signalling record layouts from `sdmlteparser.py` and `sdmcommonparser.py`. The NAS messages themselves are decoded by the app's own parser (SCAT hands them to Wireshark).

**Language choice**: the port is plain Kotlin in `shannon/sdm/` (no native code, no JNI).

#### 2.2: Implement SDM Capture Daemon

As planned, a native daemon (as built, the Kotlin class `ShannonDiagMonitor` in the scanning service) that:
1. Opens `/dev/umts_dm0` read-write and writes the SDM session start commands; the modem sends nothing before that, so read access alone is not enough (requires root or custom SELinux policy)
2. Parses SDM framing (proprietary Samsung header format)
3. Extracts control plane messages (NAS, RRC)
4. Generates structured events for the detection pipeline

The pseudo-code below is the pre-implementation sketch. The real types are `NasSignalingEvent`, `ShannonAnomaly` and `ShannonAnomalyType` in `shannon/`, and the detection methods are `SDM_NULL_CIPHER_DETECTED`, `SDM_IMSI_PAGING_DETECTED`, `SDM_SILENT_SMS_DETECTED`, `SDM_FORCED_2G_DETECTED` and `SDM_AUTHENTICATION_ANOMALY` (ratings: `ShannonAnomalyRules.kt`).

```kotlin
// Pseudo-code for the Shannon diagnostic interface
class ShannonDiagCapture {
    private val dmDevice = "/dev/umts_dm0"

    // SDM message types relevant to IMSI catcher detection
    enum class SdmEventType {
        NAS_SECURITY_MODE_COMMAND,    // Cipher algorithm selection
        NAS_IDENTITY_REQUEST,         // Network requesting IMSI/IMEI
        NAS_AUTHENTICATION_REQUEST,   // Authentication challenge
        RRC_SECURITY_MODE_COMMAND,    // RRC-level security config
        RRC_RECONFIGURATION,          // Cell handover/reselection
        SMS_TYPE_0_RECEIVED,          // Silent SMS
        CIPHER_MODE_CHANGE,           // GSM cipher mode (A5/0, A5/1, A5/3)
        ATTACH_REJECT,                // Network rejecting attach (cause analysis)
        TAU_REJECT,                   // Tracking area update reject
    }

    data class SdmEvent(
        val type: SdmEventType,
        val timestamp: Long,
        val rawBytes: ByteArray,
        val parsed: Map<String, Any>  // Structured parsed fields
    )

    // Detections derivable from SDM events
    fun analyzeForImsiCatcher(event: SdmEvent): CellularAnomaly? {
        return when (event.type) {
            SdmEventType.CIPHER_MODE_CHANGE -> {
                val cipher = event.parsed["cipher_algorithm"] as String
                if (cipher == "A5/0" || cipher == "EEA0") {
                    // DEFINITIVE IMSI catcher indicator
                    CellularAnomaly(
                        method = DetectionMethod.NULL_CIPHER_DETECTED,
                        confidence = 0.95,
                        details = "Null cipher $cipher selected by network"
                    )
                } else null
            }
            SdmEventType.NAS_IDENTITY_REQUEST -> {
                val identityType = event.parsed["identity_type"] as Int
                if (identityType == 1) { // IMSI request
                    CellularAnomaly(
                        method = DetectionMethod.IMSI_PAGING_DETECTED,
                        confidence = 0.7,
                        details = "Network requested IMSI (should use TMSI)"
                    )
                } else null
            }
            SdmEventType.SMS_TYPE_0_RECEIVED -> {
                CellularAnomaly(
                    method = DetectionMethod.SILENT_SMS_DETECTED,
                    confidence = 0.85,
                    details = "Type 0 (silent) SMS received"
                )
            }
            else -> null
        }
    }
}
```

#### 2.3: Enable DM Port on Rooted Pixel

On a rooted Pixel 6-9, the diagnostic port can be enabled with:

```bash
# Enable DM port
resetprop ro.bootmode usbradio
resetprop ro.build.type userdebug
stop DM-daemon && start DM-daemon
setprop sys.usb.config acm,dm,adb
setprop persist.vendor.usb.usbradio.config dm
```

For on-device capture (no USB needed), directly read from `/dev/umts_dm0`:

```bash
# Verify device node exists
ls -la /dev/umts_dm0

# Test read (root required)
cat /dev/umts_dm0 | hexdump -C | head
```

A plain read like this shows data only while some client has a diagnostic session running: the modem sends nothing until the session start commands have been written, and a `read()` on the node returns 0 bytes when no frame is queued.

#### 2.4: AT Command Interface for NV Items

On Pixel devices, Shannon modem NV items can be queried via `/dev/umts_router`:

```bash
# Read NV item (root required)
echo 'AT+GOOGGETNV="NR.CONFIG.MODE"' > /dev/umts_router
cat /dev/umts_router

# List supported AT commands
echo 'AT+CLAC' > /dev/umts_router
cat /dev/umts_router
```

**Useful NV items for surveillance detection:**
- `NR.CONFIG.MODE` -- 5G configuration
- `DS.VOICE.ALLOW.2G` -- Whether 2G voice is allowed
- Band lock/unlock settings
- Carrier aggregation configuration

**Warning**: On production devices with `ro.product_ship=true`, most AT commands are **whitelisted to information-gathering only**. Non-whitelisted commands return generic OK regardless of validity.

---

### Phase 3: Custom OS Integration

**Goal**: Full Shannon diagnostic integration as a system service in a custom AOSP fork.

#### 3.1: SELinux Policy for `/dev/umts_dm0`

> **What was built instead.** The shipped OEM build has no daemon: the platform-signed app
> opens the node itself, read-write (it has to write the session start commands). The
> policy that works on a device is described in `oem/SHANNON_INTEGRATION.md` with an example
> in `oem/sepolicy/flockyou_shannon.te`: the node gets its own type (stock labels it
> `radio_device`, which no core domain may open), the modem services get the same access on
> that type, each platform-app domain gets `{ open read write getattr }`, and the node's
> mode becomes `0666`. The daemon design below is kept as the original plan; its type names
> (`umts_dm_device`, ...) do not exist in a Pixel tree.

Create a custom SELinux domain for the Shannon diagnostic daemon (plan only: no such daemon exists):

```
# file: sepolicy/shannon_diag.te

# Define the shannon_diag domain
type shannon_diag, domain;
type shannon_diag_exec, exec_type, file_type, system_file_type;

# Transition from init
init_daemon_domain(shannon_diag)

# Grant access to the diagnostic monitor device
allow shannon_diag umts_dm_device:chr_file { open read write ioctl };

# Grant access to AT command interface
allow shannon_diag umts_router_device:chr_file { open read write ioctl };

# Allow IPC with the detection service
allow shannon_diag flockyou_service:unix_stream_socket { connectto read write };

# Networking for GSMTAP output (localhost only, for Wireshark debugging)
allow shannon_diag self:udp_socket { create connect write };
allow shannon_diag node:udp_socket { node_bind };

# Deny everything else (principle of least privilege)
neverallow shannon_diag { file_type -umts_dm_device -umts_router_device }:chr_file *;
```

Device node labeling:

```
# file: sepolicy/file_contexts
/dev/umts_dm0       u:object_r:umts_dm_device:s0
/dev/umts_router     u:object_r:umts_router_device:s0
/dev/umts_ipc[0-9]   u:object_r:umts_ipc_device:s0
```

#### 3.2: System Service for Continuous Shannon Monitoring

Register the Shannon diagnostic capture as a native system service started by init (plan only: not built, and the app does not read `persist.flockyou.shannon_diag`):

```
# file: init.shannon_diag.rc

service shannon_diag /system/bin/shannon_diag_daemon
    class main
    user system
    group system diag radio
    capabilities NET_RAW
    seclabel u:r:shannon_diag:s0
    disabled

on property:persist.flockyou.shannon_diag=1
    start shannon_diag

on property:persist.flockyou.shannon_diag=0
    stop shannon_diag
```

#### 3.3: IPC Interception via SIPC Protocol Parsing

For deeper observability, intercept all AP-CP communication on `/dev/umts_ipc0`:

The SIPC message format (from BaseMirror CCS 2024 research and taszk.io vulnerability analysis):

```c
struct sipc_fmt_hdr {
    uint16_t length;      // Total packet length (self-describing)
    uint8_t  msg_seq;     // Message sequence number
    uint8_t  ack_seq;     // Acknowledgment sequence number
    uint8_t  main_cmd;    // Primary command group
    uint8_t  sub_cmd;     // Subcommand within group
    uint8_t  cmd_type;    // IPC_TYPE_EXEC, IPC_TYPE_NOTI, etc.
    // ... data payload follows
};

// Command types
#define IPC_TYPE_EXEC   0x01  // Execute command
#define IPC_TYPE_GET    0x02  // Get value
#define IPC_TYPE_SET    0x03  // Set value
#define IPC_TYPE_CFRM   0x04  // Confirm
#define IPC_TYPE_EVENT  0x05  // Event notification
#define IPC_TYPE_INDI   0x01  // Indication (unsolicited)
#define IPC_TYPE_RESP   0x02  // Response (solicited)
#define IPC_TYPE_NOTI   0x03  // Notification
```

**IPC command groups relevant to surveillance detection:**

| main_cmd | Group | Relevant sub_cmds |
|---|---|---|
| NET | Network | PLMN selection, registration, band selection, identity, RRC status |
| SEC | Security | PIN/SIM status, authentication, lock info |
| MISC | Miscellaneous | IMEI/IMSI, serial number, debug level |
| SMS | SMS | Send/receive/delete, **Type 0 SMS detection** |
| CALL | Call | Call state, DTMF, emergency |

BaseMirror (CCS 2024) extracted **873 unique vendor-specific commands** from 28 Samsung firmware versions. Modern Ipc41X (5G-era) firmware contains 3,300-4,580 commands per device including a ~160-command "Security" module. These undocumented security commands likely include cipher mode queries, but their exact format requires per-firmware reverse engineering.

**Implementation approach**: Rather than reverse-engineering individual SIPC commands (fragile across firmware versions), use a **RIL shim wrapper** approach:

```
┌──────────────┐     ┌─────────────────┐     ┌──────────────┐
│ Android      │     │ RIL Shim        │     │ libsec-ril   │
│ Telephony    │────▶│ (libril_shim.so)│────▶│ (Samsung)    │
│ Framework    │     │                 │     │              │
│              │◀────│ Log + Forward   │◀────│              │
└──────────────┘     └─────────────────┘     └──────────────┘
                            │
                            ▼
                     ┌──────────────┐
                     │ Detection    │
                     │ Pipeline     │
                     └──────────────┘
```

The shim intercepts all `RIL_REQUEST_*` and `RIL_UNSOL_*` messages, logging them and forwarding transparently. This provides:
- Real-time cipher mode change notifications (when the RIL reports them)
- Cell reselection and handover command logging
- PLMN search results with full signal details
- Network registration events with security context

#### 3.4: `/dev/umts_dm0` vs `/dev/umts_ipc0` -- Which to Use

| Approach | Interface | What You Get | Effort |
|---|---|---|---|
| **SDM Diagnostic Capture** | `/dev/umts_dm0` | Pre-formatted diagnostic messages including L3 signaling. SCAT-compatible. | Medium (port SCAT parser) |
| **IPC Interception** | `/dev/umts_ipc0` | Raw AP-CP commands. All 873+ command types. | High (need SIPC protocol RE per firmware) |
| **RIL Shim** | `libril_shim.so` | RIL-level abstractions of modem events. | Medium (well-understood API boundary) |
| **eBPF on CPIF driver** | Kernel tracepoints | Message timing, sizes, patterns (not content) | Low (but limited utility for cipher detection) |

**Recommendation**: Start with SDM diagnostic capture (`/dev/umts_dm0` + SCAT parser port). This provides the richest signaling data with the most mature open-source tooling. Add RIL shim for complementary real-time event capture. Use IPC interception only for research/development.

---

### Phase 4: Future Android APIs (IRadio 3.0)

**Goal**: Prepare for Android 16+ APIs that will provide cipher algorithm notifications without root.

Android 14+ defined but does not yet have hardware support for:

| API | Purpose | Required HAL | Status |
|---|---|---|---|
| `TelephonyCallback.SecurityAlgorithmsListener` | Cipher algorithm change notifications | IRadio 3.0 | **No hardware support as of Pixel 9** |
| `SecurityAlgorithmUpdate` | Cipher algorithm details | IRadio 3.0 | **No hardware support** |
| `setCellularIdentifierTransparencyEnabled` | IMSI/IMEI disclosure notifications | IRadio 3.0 | **Added to Android 15, then removed from UI** -- no hardware support |
| `cellularIdentifierDisclosed` | Notification when network requests identity | IRadio 3.0 | **Expected on Pixel 10 (2026)** |

**Status in code**: `service/telephony/OemTelephonyMonitor.kt` and `OemSecurityCallback.java` register for these callbacks on privileged installs (they need `READ_PRIVILEGED_PHONE_STATE`), with every failure treated as "feature unavailable". The interface names are assumed for the Android 16 line and are not verified against SDK stubs. There is no cross-validation with SDM data (task 3).

**Implementation tasks:**

1. **Runtime capability detection**: Check for IRadio 3.0 support at startup:
```kotlin
// Check if SecurityAlgorithmsListener is supported
val hasCipherNotifications = try {
    TelephonyCallback.SecurityAlgorithmsListener::class.java
    telephonyManager.registerTelephonyCallback(executor, securityCallback)
    true
} catch (e: UnsupportedOperationException) {
    false
}
```

2. **Register listeners when available**: When IRadio 3.0 hardware is detected, register for cipher algorithm change and identifier disclosure callbacks.

3. **Merge with SDM data**: When both SDM capture (Phase 2/3) and IRadio 3.0 APIs are available, cross-validate for consistency. Disagreement between the two sources indicates either a modem bug or a sophisticated attack.

**Timeline estimate**: IRadio 3.0 hardware support is expected in devices launching with Android 16, likely starting with Pixel 10 (late 2026). Samsung Galaxy S-series may follow 6-12 months later.

---

## Target Hardware Matrix

| Device | Modem | `/dev/umts_dm0` | SCAT Support | AT Commands | Recommended | Notes |
|---|---|---|---|---|---|---|
| **Pixel 6/6a/6 Pro** | Exynos 5123 | Yes | Yes | `AT+GOOGSETNV/GETNV` | Yes | Good AOSP support, active community |
| **Pixel 7/7a/7 Pro** | Exynos 5300 | Yes | Yes | `AT+GOOGSETNV/GETNV` | Yes | Project Zero validated (CVE research) |
| **Pixel 8/8a/8 Pro** | Exynos 5300 | Yes | Likely | `AT+GOOGSETNV/GETNV` | Yes | Google baseband hardening applied |
| **Pixel 9/9 Pro** | Exynos 5400 | Yes | Untested | `AT+GOOGSETNV/GETNV` | Proceed with caution | Newest modem, SCAT may need updates |
| **Samsung S20 (Exynos)** | Exynos 5123 | Yes | Yes | Samsung AT set | Yes | Good Nexmon WiFi + Shannon combo |
| **Samsung S21 (Exynos)** | Exynos 5123 | Yes | Yes | Samsung AT set | Yes | |
| **Samsung S22 (Exynos)** | Exynos 5300 | Yes | Yes | Samsung AT set | Yes | |
| **Samsung S23/S24** | Qualcomm X70/X75 | **No** (QCDM) | **No** (use QCSuper) | Qualcomm AT | Different path | These use Qualcomm modem, not Shannon |

**Key insight**: Samsung Galaxy S23 and S24 globally switched to Qualcomm modems. For Shannon modem work, target Pixel 6-9 or Samsung S20-S22 Exynos variants.

---

## The Magic Number Problem

Samsung's SDM diagnostic protocol needs a session to be started before the modem sends anything, and the start packet carries a magic value.

**What the code does** (`shannon/sdm/SdmCommands.kt`, from SCAT's `sdmcmd.py` and `samsungparser.py` `init_diag`, corrected to a trace of the vendor daemon):
- The control start packet carries the fixed bytes `00 6F 6F 47`, as the vendor daemon sends them (SCAT's `start_magic` is `0x41414141`). In this app it is a constant, not derived from the device
- The same start sequence is needed for on-device access. The original plan assumed that reading `/dev/umts_dm0` directly needed no session start; that was wrong: the modem sends nothing on the node until a client writes the start commands
- Consequence: read access is not enough. The node has to be writable for the app (see `oem/SHANNON_INTEGRATION.md`)

Whether some modem generations or the USB path need a different value has not been checked here.

---

## SCAT Integration Architecture

SCAT is the most mature open-source tool for Shannon diagnostic parsing. The integration strategy:

### Option A: Port SCAT Parsers to Native Code

**Pros**: No Python dependency, better performance, tighter integration
**Cons**: Significant development effort, must track SCAT updates manually

This is the option that was taken, in Kotlin rather than C and for the NAS and LTE RRC signalling records only:
1. `sdmcmd.py` (packet layout, header, commands) → `shannon/sdm/SdmFrameParser.kt`, `SdmCommands.kt`
2. `samsungparser.py` (`init_diag` / `stop_diag`) → `SdmCommands.startSequence()` / `stopSequence()`
3. `sdmlteparser.py` (LTE NAS EMM and RRC records) and `sdmcommonparser.py` (2G/3G and 5G NAS signalling records) → `shannon/sdm/SdmSignaling.kt`
4. NAS message decoding → `shannon/sdm/NasMessageParser.kt`, `NasPduLocator.kt` (not from SCAT)

Not ported: PHY, PDCP, EDGE, HSPA, IP and trace parsers.

### Option B: Embed SCAT via Chaquopy or Subprocess

**Pros**: Reuse SCAT directly, automatic updates
**Cons**: Python runtime on Android, performance overhead, complexity

### Option C: SCAT as a Companion Process with GSMTAP Bridge

**Pros**: Cleanest separation, SCAT runs unmodified, Wireshark-compatible output
**Cons**: Requires Python on device, IPC overhead

```
SCAT (Python) → GSMTAP (UDP :4729) → Flock-You GSMTAP Listener → Detection Pipeline
```

**Recommendation**: **Option A** (native port) for production. Use **Option C** (GSMTAP bridge) for development and validation (Option C was not built; the app has no GSMTAP listener). The GSMTAP format is well-defined and Wireshark-compatible, making it ideal for debugging. The native port ensures production performance and eliminates the Python dependency.

---

## SIPC Protocol Interception

For maximum observability, intercept the SIPC IPC protocol between `libsec-ril.so` and the Shannon modem.

### libsamsung-ipc Reference

The Replicant project's [libsamsung-ipc](https://github.com/morphis/libsamsung-ipc) provides the most complete open-source documentation of the Samsung IPC protocol. IPC message groups:

| Group | Category | Surveillance-Relevant Sub-commands |
|---|---|---|
| **NET** | Network | PLMN selection, registration state, band info, cell identity, RRC status |
| **SEC** | Security | SIM authentication, PIN status, lock info |
| **MISC** | Miscellaneous | IMEI, IMSI, serial number, debug level |
| **SMS** | SMS | Send/receive, **Type 0 silent SMS** |
| **CALL** | Call | Call state, emergency |
| **GPRS** | Data | PDP context, QoS |

**Caveat**: libsamsung-ipc supports the legacy Ipc41 protocol (pre-2019 devices: Galaxy S through Note 9). Modern devices use Ipc41X, which is modularized and expanded (3,300-4,580 commands vs ~500). The message group structure is similar but command IDs and payload formats differ.

### Samsung Modem Backdoor Context

The Replicant project discovered (2014) that Samsung's proprietary RIL implements **RFS (Remote File System) commands** giving the modem read/write access to the phone's storage via path traversal. Commands include `IPC_RFS_READ_FILE`, `IPC_RFS_WRITE_FILE`, `IPC_RFS_OPEN_FILE`, etc. The implementation appends `/efs/root/` but allows `../../` traversal.

This was documented as a security vulnerability, but for a custom OS it represents an additional monitoring surface: if the modem is compromised (e.g., by a sophisticated IMSI catcher exploiting Shannon vulnerabilities), RFS commands could be used for data exfiltration. Monitoring RFS traffic on a custom OS would detect this.

### OEM RIL Hooks (Roberto Paleari Research)

Samsung's `libsec-ril.so` exposes undocumented OEM methods via `InvokeOemRequestHookRaw`:
- `DoOemRawIpc` -- provides direct access to the IPC channel
- Raw APDU sending to UICC (SIM card)
- Network traffic capture into local PCAP
- Modem power control

On Samsung devices, a UNIX socket named "Multiclient" can be used to interact with RILD without standard Android constraints (research by Roberto Paleari, `nocve-2016-0005`).

---

## Security Considerations

### Responsible Use

Shannon modem diagnostic access exposes sensitive cellular signaling data. On a custom OS:

1. **All captured data stays on-device.** No diagnostic data should ever leave the device. This is consistent with Flock-You's zero-cloud architecture.

2. **Minimize captured data.** Only parse and retain signaling events relevant to surveillance detection. Discard raw SDM frames after analysis. Do not log full NAS messages that may contain user plane data. (As built: only NAS and RRC signalling items are selected, the TCP/IP dump is switched off, SIP records are dropped unread, and raw frames are not stored.)

3. **Protect the diagnostic daemon.** The `shannon_diag` SELinux domain should be tightly constrained (see Phase 3). Access to `/dev/umts_dm0` should not grant broader system access. (As built there is no daemon: the app's own domain gets the access. The example rule for `platform_app` covers every platform-signed app; `oem/sepolicy/flockyou_shannon.te` says so and contains no dedicated-domain alternative.)

4. **User transparency.** If Shannon diagnostic capture is enabled, the user should be informed that baseband signaling is being monitored for security purposes.

### Attack Surface

Running a daemon that reads from `/dev/umts_dm0` introduces risk:
- **Malformed SDM messages**: The modem could (via exploit) send crafted diagnostic messages designed to exploit bugs in the parser. All SDM parsing must be fuzz-tested.
- **Resource exhaustion**: The modem could flood the diagnostic channel. Rate limiting and buffer management are essential.
- **Privilege escalation**: The diagnostic daemon has access to sensitive device nodes. Compromise of this daemon could provide a stepping stone to full system compromise. Run with minimal capabilities.

### Testing with FirmWire

[FirmWire](https://github.com/FirmWire/FirmWire) enables testing Shannon modem behavior without real hardware:
- Emulate Shannon modem firmware images
- Inject crafted protocol messages (LTE, GSM, 5G NR)
- Test SDM parser against known-malformed input
- Validate detection logic against simulated IMSI catcher scenarios

This is valuable for CI/CD testing of the Shannon diagnostic integration without requiring physical devices.

---

## References & Sources

### Primary Open-Source Tools
- [SCAT - Signaling Collection and Analysis Tool](https://github.com/fgsect/scat)
- [SCAT (HandyMenny fork with 5G improvements)](https://github.com/HandyMenny/scat)
- [libsamsung-ipc (Replicant/LineageOS)](https://github.com/morphis/libsamsung-ipc)
- [ShannonBaseband (Grant Hernandez)](https://github.com/grant-h/ShannonBaseband)
- [FirmWire Baseband Emulator](https://github.com/FirmWire/FirmWire)
- [BaseMirror (OSU SecLab)](https://github.com/OSUSecLab/BaseMirror)
- [Shannon Pixel Modem NV Scripts](https://github.com/davwheat/shannon-pixel-modem-nvitem-enabler-scripts)
- [Shannon Pixel Modem Tweaks App](https://github.com/davwheat/shannon-pixel-modem-tweaks-app)
- [shannonRE (Comsecuris)](https://github.com/Comsecuris/shannonRE)
- [Shannon Modem Loader for IDA Pro](https://github.com/alexander-pick/shannon_modem_loader)
- [Shannon S5000 Code Skeleton](https://github.com/grant-h/shannon_s5000)
- [Shannon S5123 (5G) Code Skeleton](https://github.com/grant-h/shannon_S5123)

### Academic Papers
- BaseMirror: "Automatic Reverse Engineering of Baseband Commands from Android's Radio Interface Layer" -- [ACM CCS 2024](https://dl.acm.org/doi/10.1145/3658644.3690254), [arXiv](https://arxiv.org/html/2409.00475v1)
- FirmWire: "Transparent Dynamic Analysis for Cellular Baseband Firmware" -- [NDSS 2022](https://www.ndss-symposium.org/wp-content/uploads/2022-136-paper.pdf)
- FirmState: "Bringing Cellular Protocol States to Shannon Baseband Emulation" -- [WiSec 2025](https://dl.acm.org/doi/10.1145/3734477.3734726)
- BaseSpec: "Comparative Analysis of Baseband Software and Cellular Specifications" -- [NDSS 2021](https://insuyun.github.io/pubs/2021/kim:basespec.pdf)
- BVFINDER: "Semantic-Enhanced Static Vulnerability Detection in Baseband Firmware" -- [ICSE 2024](https://dl.acm.org/doi/10.1145/3597503.3639158)

### Security Research
- Google Project Zero: [18 Zero-Days in Exynos Modems](https://projectzero.google/2023/03/multiple-internet-to-baseband-remote-rce.html)
- Natalie Silvanovich: [How to Hack Shannon Baseband](https://cfp.recon.cx/2023/talk/H78TBV/) (REcon 2023)
- Comsecuris: [Breaking Band - Shannon RE](https://comsecuris.com/slides/recon2016-breaking_band.pdf) (REcon 2016)
- Grant Hernandez: [Emulating Samsung's Baseband](https://i.blackhat.com/USA-20/Wednesday/us-20-Hernandez-Emulating-Samsungs-Baseband-For-Security-Testing.pdf) (Black Hat 2020)
- TASZK.io: [Samsung SIPC RIL Vulnerabilities](https://labs.taszk.io/blog/tags/samsung/) (CVE-2023-30644 through CVE-2023-30649)
- Synacktiv: [How to Design a Baseband Debugger](https://www.sstic.org/2020/presentation/how_to_design_a_baseband_debugger/) (SSTIC 2020)
- Roberto Paleari: [Samsung RIL / Multiclient Socket Research](https://roberto.greyhats.it/2016/05/samsung-access-rild.html)
- Replicant: [Samsung Galaxy Backdoor (RFS)](https://redmine.replicant.us/projects/replicant/wiki/SamsungGalaxyBackdoor)

### Google Baseband Security
- [Hardening Cellular Basebands in Android](https://security.googleblog.com/2023/12/hardening-cellular-basebands-in-android.html) (December 2023)
- [Pixel's Proactive Approach to Security: Cellular Modems](https://security.googleblog.com/2024/10/pixel-proactive-security-cellular-modems.html) (October 2024)
- [Android Mobile Network Security](https://source.android.com/docs/security/features/cellular-security/mobile-network-security)
- [Disable 2G](https://source.android.com/docs/security/features/cellular-security/disable-2g)

### Samsung Debug Interfaces
- [Samsung SysDump Guide](https://techblogs.42gears.com/generate-dumpstate-logs-on-samsung-android-devices/)
- [Samsung ServiceMode Reference (XDA)](https://xdaforums.com/t/ref-servicemode-how-to-make-your-samsung-perform-dog-tricks.2734094/)
- [Reverse Engineering Samsung SysDump Utilities](https://nickvsnetworking.com/reverse-engineering-samsung-sysdump-utils-to-unlock-ims-debug-tcpdump-on-samsung-phones/)
- [ShannonDM 1.5.1.2 (Internet Archive)](https://archive.org/details/exynos-log-tool.-7z)
- [Samsung S5000AP SIPC Device Tree](https://github.com/ianmacd/d2s/blob/master/arch/arm64/boot/dts/samsung/modem-s5000ap-sipc-pdata.dtsi)
- [Pixel 6a DM Port Discussion (XDA)](https://xdaforums.com/t/pixel-6a-diag-dm-port.4491121/)
- [Booting the Samsung Galaxy S7 Modem](https://eighty-twenty.org/2020/09/10/booting-samsung-galaxy-s7-modem)

### Android APIs
- [CellInfo API](https://developer.android.com/reference/android/telephony/CellInfo)
- [TelephonyManager API](https://developer.android.com/reference/android/telephony/TelephonyManager)
- [Android 14 Cellular Security](https://9to5google.com/2023/08/08/android-14-cellular-security/)
- [Android 15 Mobile Network Security Delay](https://www.androidauthority.com/android-15-mobile-network-security-pixel-3490909/)
- [Android 16 Mobile Network Security](https://www.androidauthority.com/android-16-mobile-network-security-3571497/)
- [Null Ciphers and Android (RWC 2023)](https://iacr.org/submit/files/slides/2023/rwc/rwc2023/3/slides.pdf)

### Curated Resource Lists
- [awesome-baseband-research](https://github.com/lololosys/awesome-baseband-research)
- [Cellular-Security-Papers](https://github.com/onehouwong/Cellular-Security-Papers)
- [FuzzingLabs: Shannon In A Nutshell](https://fuzzinglabs.com/breaking-down-the-baseband-shannon-in-a-nutshell/)
