# LLM Assessment System (`ai/`)

**Engine fallback chain** (`LlmEngineManager`): User selection → AUTO mode → Gemini Nano → local model (MediaPipe or LiteRT-LM) → Rule-based.

**Phones without AICore** (e.g. GrapheneOS / ChaOS without Google Play services) have no Gemini Nano: the Gemma model (MediaPipe) or the rule-based engine is the backend. The UI never calls AICore or Gemini Nano missing or broken and never asks for a Play services update there: Gemini Nano is not offered or listed without AICore, and the wording comes from `ai/AiBackendPresentation.kt` (`aiBackendLabel`, e.g. "Automatic: Gemma (on-device)"; `geminiNanoUnavailableMessage` suggests updating Play services only when Play services is installed).

| Engine | Requirements | Format | Speed |
|--------|-------------|--------|-------|
| Gemini Nano | Pixel 8+, Android 14+, AICore | ML Kit managed | Best quality, NPU |
| MediaPipe (Gemma 1B/2B) | Most devices | `.task` or `.bin` (NOT raw GGUF) | Good, CPU/GPU |
| LiteRT-LM (Gemma 3 1B, Gemma 3n E2B, Gemma 4 E2B/E4B) | 64-bit devices, no Play services needed | `.litertlm` (AI Edge Gallery format) | Same engine slot as MediaPipe; the file extension picks the runtime |
| Rule-Based | Always available | DeviceTypeProfileRegistry | <10ms, no model |

**Analysis flow** (`DetectionAnalyzer.analyzeDetection()` - split across `DetectionAnalyzer.kt`, `PatternAnalyzer.kt`, `AnalysisHelpers.kt`):
1. Check cache → instant return if hit
2. Contextual insights gathered by `AnalysisHelpers`
3. LLM analysis when an engine is ready
4. Otherwise the rule-based result (`generateRuleBasedAnalysis` in `PatternAnalyzer.kt`, text from `DescriptionGenerator`)

**Enriched heuristics**: Handlers provide structured data to LLM prompts via `EnrichedDetectorData` (e.g., IMSI catcher score, encryption downgrade chain, C/N0 uniformity analysis, tracker sighting history). Cached with detection ID in `EnrichedDataCache` (per process) and stored in the encrypted `detector_readings` table, because they are measured in `:scanning` and used in the UI process. Pass them as `readings` to `handleDetection(...)`, or put them in the cache before `insertDetectionWithAnalysis(...)`; readers in the UI process use `enrichedDataCache.load(id)`. A new `EnrichedDetectorData` subclass needs an entry in `DetectorReadingsCodec.KINDS`. BLE readings are built in `detection/handler/BleReadings.kt`, RF readings in `service/RfReadings.kt`; both keep the false-positive estimate the detection has without them.

**False positive analysis** (`FalsePositiveAnalyzer`): Multi-layer FP detection using known safe areas, time-of-day context, and LLM-enhanced compact prompts. Batch-processed via `BackgroundAnalysisWorker` (periodic, every 45 minutes, plus a run for pending detections every 15 minutes; default batch 15 detections, 5-25).

**Cross-domain correlation** (`CrossDomainAnalyzer`; each rule sets `combinedThreatLevel` itself, there is no per-type severity multiplier):
- IMSI Catcher Combo (CRITICAL): Cell anomaly + GNSS spoofing or jamming within 5 min
- Following Pattern (HIGH for a tracker, else MEDIUM): Same device at 3+ locations; a known tracker also needs the tracker row's own verdict (`TrackerFollowingRule`)
- Coordinated Surveillance (when a member is HIGH by itself: CRITICAL for cellular with WiFi or BLE, else HIGH; otherwise MEDIUM): Multiple protocols within 100m and 10 min
- Tracker Network (MEDIUM): Multiple trackers from same manufacturer
- Timing Correlation (HIGH when a member is HIGH or above, else MEDIUM): 3+ detections on 2+ protocols first seen within 1 min, 2+ of them MEDIUM or above
- Spatial Clustering (level of the highest member; HIGH at least from 5 devices): 3+ devices within 200m, trackers and following networks left out
- Broadband Jamming (MEDIUM/HIGH, above HIGH only when a jamming member is itself CRITICAL; `BroadbandJammingRule.kt`): jamming in two of sub-GHz / WiFi / GNSS, or one plus supporting evidence, within 5 min. A GNSS loss without interference evidence (`GNSS_SIGNAL_LOSS`), a 2G downgrade and a neighbour collapse are supporting only, never a band. A Flipper held carrier is a band only once HIGH (a single MEDIUM carrier is a handheld radio as often as a jammer); the noise-floor row from MEDIUM

**Prompt system**: `PromptTemplates.buildStructuredOutputPrompt` for Gemini Nano (with the detector's enriched data), `CompactPromptTemplates.compactAnalysisPrompt` for local models. The "Explain this" prompt comes from `PromptSelector.getUserExplanationPrompt` (full or compact), the overview prompt of a period from `SummaryOverview`. The enriched and batch prompts have no caller yet. `DescriptionGenerator` provides rule-based fallback descriptions. Input sanitization strips prompt injection markers like `<start_of_turn>`, `[INST]`.
