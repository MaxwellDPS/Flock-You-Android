package com.flockyou.ui.screens

import com.flockyou.ai.DetectionAnalyzer
import com.flockyou.ai.EnrichmentStatus
import com.flockyou.ai.GeminiNanoStatus
import com.flockyou.data.AiAnalysisResult
import com.flockyou.data.AiModel
import com.flockyou.data.AiModelStatus
import com.flockyou.data.AiSettings
import com.flockyou.data.ConditionLogic
import com.flockyou.data.HeuristicCondition
import com.flockyou.data.HeuristicField
import com.flockyou.data.HeuristicOperator
import com.flockyou.data.HeuristicRule
import com.flockyou.data.LlmEnginePreference
import com.flockyou.data.RuleSettingsRepository
import com.flockyou.data.ScannerType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.detection.remoteid.RemoteIdTrackCodec
import com.flockyou.detection.remoteid.RemoteIdTrackPoint
import com.flockyou.service.ScanError
import com.flockyou.service.ScanStatus
import com.flockyou.service.ScanningServiceIpc
import com.flockyou.service.ServiceFlags
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.TechContract.assertLine
import com.flockyou.ui.TechContract.assertRow
import com.flockyou.ui.TechContract.assertRows
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.screens.onboarding.OnboardingDiagnostics
import com.flockyou.ui.screens.onboarding.OnboardingPermissionState
import com.flockyou.ui.screens.onboarding.onboardingTechGroups
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Advanced mode is a superset (docs/ui-rework/advanced-data-manifest.md): every row the converted technical panels
 * showed as key/value rows is still in their visual groups. The expected rows are written out as the old code
 * rendered them.
 */
class TechnicalPanelsContractTest {

    private val now = 1_700_000_000_000L

    private fun detection(
        fp: Float? = 0.42f,
        analyzedAt: Long? = now - 1_000,
        llm: Boolean = true,
        category: String? = "KNOWN_INFRASTRUCTURE"
    ) = Detection(
        id = "id-7",
        timestamp = now - 100_000,
        lastSeenTimestamp = now,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.AIRTAG,
        deviceName = "Tag",
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 55,
        fpScore = fp,
        fpReason = if (fp != null) "Seen at home" else null,
        fpCategory = category,
        analyzedAt = analyzedAt,
        llmAnalyzed = llm
    )

    // region Home

    @Test
    fun `home technical rows are all shown`() {
        val error = ScanError(timestamp = now - 5_000, subsystem = "BLE", code = 4, message = "scan failed", recoverable = false)
        val state = HomeUiState(
            isScanning = true,
            scanStatus = ScanStatus.Active,
            bleStatus = SubsystemStatus.Paused("device idle"),
            wifiStatus = SubsystemStatus.Active,
            sensorsOn = 4,
            sensorsTotal = 9,
            lastPassAt = now - 2_000,
            recentErrors = listOf(error),
            totalCount = 12,
            highThreatCount = 3,
            needsAttentionTotal = 2,
            lastDetection = detection(),
            batteryState = ScanningServiceIpc.BatteryState("eco", "Battery saver", 34, true),
            serviceFlags = ServiceFlags(microphoneForegroundRefused = true, highActivityDevices = listOf("AA:BB", "CC:DD"))
        )
        val g = homeTechGroups(state, "Sideload")
        val p = "yyyy-MM-dd HH:mm:ss"
        assertRows(
            g,
            listOf(
                "Scan status class" to "Active",
                "Scan status" to ScanStatus.Active.toString(),
                "Scanning" to "true",
                "Privilege mode" to "Sideload",
                "Sensors on" to "4 / 9",
                "Last pass" to "${UiTimeFormat.format(now - 2_000, p)} (${now - 2_000})",
                "#1 subsystem" to "BLE",
                "#1 code" to "4",
                "#1 recoverable" to "false",
                "#1 message" to "scan failed",
                "#1 time" to "${UiTimeFormat.format(now - 5_000, p)} (${now - 5_000})",
                "Mode id" to "eco",
                "Mode name" to "Battery saver",
                "Battery" to "34%",
                "Charging" to "true",
                "Microphone foreground refused" to "true",
                "Database available" to "true",
                "High-activity devices (2)" to "AA:BB\nCC:DD",
                "Shannon diag status" to SubsystemStatus.Idle.toString(),
                "Total count" to "12",
                "High threat count" to "3",
                "Needs attention" to "2",
                "Last detection type" to "${DeviceType.AIRTAG.displayName} (AIRTAG)",
                "Last detection name" to "Tag",
                "Last detection id" to "id-7"
            )
        )
        homeSubsystemStatuses(state).forEach { (name, status) ->
            assertRow(g, name, "${status.javaClass.simpleName} · ${status.presentation().oneLine()}")
        }
        assertTrue(g.any { it.title == "Recent errors (1)" })

        val empty = homeTechGroups(HomeUiState(), "System")
        assertRows(empty, listOf("Errors" to "none", "Battery state" to null, "High-activity devices (0)" to "none", "Last pass" to null))
    }

    // endregion

    // region AI settings

    private fun aiState(caps: DetectionAnalyzer.DeviceCapabilities?) = AiTechnicalState(
        settings = AiSettings(enabled = true, selectedModel = "gemma3-1b", preferredEngine = "auto"),
        deviceCapabilities = caps,
        playServicesInstalled = false,
        geminiNanoStatus = GeminiNanoStatus.Downloading(40),
        geminiNanoDiagnostics = null,
        activeEngine = "MediaPipe LLM",
        backendLabel = "Automatic: Gemma (on-device, MediaPipe)",
        engineNote = "Gemini Nano: not supported",
        modelStatus = AiModelStatus.Downloading(40),
        downloadProgress = 40,
        isDownloading = true,
        downloadError = null,
        downloadedModels = setOf("gemma3-1b", "a-model")
    )

    @Test
    fun `ai technical rows are all shown`() {
        val caps = DetectionAnalyzer.DeviceCapabilities(
            isPixel8OrNewer = true, hasNpu = false, hasAiCore = true, availableRamMb = 12_000,
            supportedModels = listOf(AiModel.RULE_BASED)
        )
        val g = aiTechGroups(aiState(caps))
        assertRows(
            g,
            listOf(
                "isPixel8OrNewer" to "true",
                "hasNpu" to "false",
                "hasAiCore" to "true",
                "availableRamMb" to "12000",
                "supportedModels" to AiModel.RULE_BASED.id,
                "playServicesInstalled" to "false",
                "AI backend" to "Automatic: Gemma (on-device, MediaPipe)",
                "Active engine" to "MediaPipe LLM",
                "Preferred engine" to "AUTO (auto)",
                "Engine note" to "Gemini Nano: not supported",
                "Selected model" to "gemma3-1b",
                "Selected model format" to AiModel.fromId("gemma3-1b").modelFormat.name,
                "Model status" to "Downloading (40%)",
                "Downloading" to "true",
                "Download progress" to "40%",
                "Download error" to null,
                "Downloaded models" to "a-model, gemma3-1b",
                "Gemini Nano status" to "Downloading (40%)"
            )
        )
        // Capabilities not detected yet: the rows stay, empty
        assertRows(aiTechGroups(aiState(null)), listOf("isPixel8OrNewer" to null, "supportedModels" to null))
    }

    @Test
    fun `engine chain ends at the engine in use`() {
        assertEquals(listOf("Gemini Nano (ML Kit)", "MediaPipe LLM"), aiEngineChain("auto", "MediaPipe LLM"))
        assertEquals(listOf("MediaPipe LLM"), aiEngineChain(LlmEnginePreference.MEDIAPIPE.id, "MediaPipe LLM"))
        assertEquals(listOf("Rule-Based"), aiEngineChain(LlmEnginePreference.RULE_BASED.id, "Rule-Based"))
        assertEquals(
            listOf("Gemini Nano (ML Kit)", "MediaPipe LLM", "Rule-Based"),
            aiEngineChain("gemini-nano", "unknown")
        )
    }

    // endregion

    // region Detection rules

    @Test
    fun `detection rule rows are all shown`() {
        val field = HeuristicField.entries.first()
        val rule = HeuristicRule(
            id = "r1",
            name = "Signal spike",
            scannerType = ScannerType.CELLULAR,
            conditions = listOf(
                HeuristicCondition(field, HeuristicOperator.GREATER_THAN, "25"),
                HeuristicCondition(field, HeuristicOperator.BETWEEN, "1", "5")
            ),
            conditionLogic = ConditionLogic.OR,
            threatScore = 80,
            cooldownMs = 90_000,
            enabled = false,
            createdAt = 0L
        )
        val settings = RuleSettingsRepository.RuleSettings(heuristicRules = listOf(rule))
        val counts = listOf("SSID patterns" to 3, "BLE name patterns" to 4, "MAC prefixes" to 5, "Raven service UUIDs" to 2, "Built-in total" to 14)
        assertRows(
            listOf(ruleCountsTechGroup(counts, settings)),
            counts.map { (l, c) -> l to c.toString() } + listOf(
                "Custom rules" to "0 enabled of 0",
                "Heuristic rules" to "0 enabled of 1",
                "Total" to "15"
            )
        )

        val g = listOf(heuristicRuleTechGroup(rule, "created-text"))
        assertRows(
            g,
            listOf(
                "Scanner" to "CELLULAR",
                "Logic" to "OR (${ConditionLogic.OR.displayName})",
                "Conditions" to "2",
                "Device type" to rule.deviceType.name,
                "Threat score" to "80/100 (HIGH)",
                "Cooldown" to "90s (90000 ms)",
                "Rule id" to "r1",
                "Created" to "created-text"
            )
        )
        rule.conditions.forEachIndexed { i, c ->
            assertLine(g, "What each condition checks", i, c.describe())
            assertLine(g, "Field / operator", i, "${c.field.name} / ${c.operator.name}")
        }

        DetectionPatterns.ravenServiceUuids.forEach { info ->
            val sig = info.uuid in DetectionPatterns.ravenStandardSigServiceUuids
            assertRows(
                listOf(ravenUuidTechGroup(info, sig)),
                listOf(
                    "UUID" to info.uuid.toString(),
                    "Description" to info.description,
                    "Data exposed" to info.dataExposed,
                    "Firmware versions" to info.firmwareVersions.joinToString(", "),
                    "Standard SIG service" to sig.toString()
                )
            )
        }
    }

    // endregion

    // region Onboarding

    @Test
    fun `onboarding rows are all shown`() {
        val sdk = 34
        val steps = listOf(OnboardingStep.LOCATION, OnboardingStep.BLUETOOTH)
        val location = onboardingPermissions(OnboardingStep.LOCATION, sdk)
        val bluetooth = onboardingPermissions(OnboardingStep.BLUETOOTH, sdk)
        val states = mapOf(
            location.first() to OnboardingPermissionState(location.first(), granted = true, shouldShowRationale = false),
            bluetooth.first() to OnboardingPermissionState(bluetooth.first(), granted = false, shouldShowRationale = true)
        )
        val diag = OnboardingDiagnostics(
            sdkInt = sdk,
            privilegeMode = "Sideload",
            ultrasonicFeatureEnabled = true,
            ultrasonicEnabled = false,
            planPosition = "2 of 5",
            plan = steps,
            permanentlyDenied = setOf(OnboardingStep.BLUETOOTH)
        )
        val g = onboardingTechGroups(steps, states, diag)
        steps.forEach { step ->
            onboardingPermissions(step, sdk).forEach { permission ->
                val s = states[permission]
                assertRow(g, permission, when (s?.granted) { true -> "granted"; false -> "denied"; null -> null })
                assertRow(g, "shouldShowRationale (${permission.substringAfterLast('.')})", s?.shouldShowRationale?.toString())
            }
            assertRow(g, "minSdk", step.minSdk.toString())
            assertRow(g, "Required", if (step.essential) "essential" else "optional")
            assertRow(g, "Looks permanently denied", (step in diag.permanentlyDenied).toString())
        }
        assertRows(
            g,
            listOf(
                "Current SDK" to "34",
                "Plan position" to "2 of 5",
                "Privilege mode" to "Sideload",
                "Ultrasonic compiled in" to "true",
                "Ultrasonic enabled" to "false"
            )
        )
        // The plan ("LOCATION, BLUETOOTH") is a chain of the same step names, in order
        val plan = g.flatMap { it.blocks }.filterIsInstance<TechBlock.Chain>().single { it.label == "Plan" }
        assertEquals(steps.map { it.name }, plan.steps)

        // A step with no permission on this SDK says so
        val old = onboardingTechGroups(listOf(OnboardingStep.NOTIFICATIONS), emptyMap(), diag.copy(sdkInt = 30))
        assertRow(old, "Permissions", "none on API 30")
    }

    // endregion

    // region Detection analysis

    @Test
    fun `analysis rows are all shown`() {
        val d = detection()
        val result = AiAnalysisResult(
            success = true,
            analysis = "text",
            threatAssessment = "Low",
            recommendations = listOf("Check bag", "Scan again"),
            confidence = 0.8f,
            processingTimeMs = 1234,
            modelUsed = "gemma",
            isFalsePositive = false,
            falsePositiveConfidence = 0.25f,
            falsePositiveReasons = emptyList(),
            isFalsePositiveLikely = true,
            falsePositiveLikelihoodPercent = 61,
            simpleExplanation = "Probably yours"
        )
        val g = analysisTechGroups(d, isAnalyzing = false, isEnrichmentQueued = true, userVerdict = false, aiResult = result, aiModelStatus = AiModelStatus.Ready)
        assertRows(
            g,
            listOf(
                "Enrichment" to EnrichmentStatus.label(EnrichmentStatus.stateOf(d.analyzedAt, d.llmAnalyzed)),
                "Activity" to "Queued",
                "FP %" to "42%",
                "fpScore" to "0.42",
                "fpReason" to "Seen at home",
                "fpCategory" to "KNOWN_INFRASTRUCTURE",
                "llmAnalyzed" to "true",
                "Analyzed at (Unix)" to (now - 1_000).toString(),
                "Analyzed at" to UiTimeFormat.format(now - 1_000, SHARE_TIME_PATTERN),
                "User verdict" to "no",
                "AI model status" to "Ready",
                "success" to "true",
                "modelUsed" to "gemma",
                "processingTimeMs" to "1234 ms",
                "wasOnDevice" to "true",
                "confidence" to "0.8",
                "error" to "null",
                "wasCancelled" to "false",
                "simpleExplanation" to "Probably yours",
                "threatAssessment" to "Low",
                "recommendations" to "Check bag\nScan again",
                "isFalsePositive" to "false",
                "falsePositiveConfidence" to "0.25",
                "falsePositiveBanner" to "null",
                "falsePositiveReasons" to "[]",
                "isFalsePositiveLikely" to "true",
                "falsePositiveLikelihoodPercent" to "61%",
                "technicalDetails" to "null"
            )
        )

        val pending = analysisTechGroups(detection(fp = null, analyzedAt = null, llm = false, category = null), true, false, false, null, null)
        assertRows(
            pending,
            listOf(
                "Activity" to "Analyzing…",
                "FP %" to "not analysed",
                "fpScore" to "null",
                "fpReason" to "null",
                "fpCategory" to "null",
                "Analyzed at (Unix)" to "null",
                "AI model status" to "not reported"
            )
        )
        assertTrue(pending.none { it.title == "AI run" })
    }

    @Test
    fun `remote id rows are all shown`() {
        val points = listOf(
            RemoteIdTrackPoint(now - 2_000, 47.1, -122.1, 100.0, 30.0, 5.0, 90.0),
            RemoteIdTrackPoint(now - 1_000, 47.2, -122.2)
        )
        val snapshot = RemoteIdSnapshot(
            addresses = listOf("AA:BB:CC:DD:EE:01", "AA:BB:CC:DD:EE:02"),
            protocolVersion = 2,
            firstSeenAt = now - 60_000,
            updatedAt = now,
            track = RemoteIdTrackCodec.encode(points),
            flightStatus = "UNKNOWN_STATUS",
            flightDetail = "240 m"
        )
        val g = remoteIdTechGroups(snapshot)
        val decoded = snapshot.trackPoints()
        assertRows(
            g,
            listOf(
                "Addresses" to "AA:BB:CC:DD:EE:01\nAA:BB:CC:DD:EE:02",
                "Protocol version" to "2",
                "First seen (Unix)" to (now - 60_000).toString(),
                "Updated (Unix)" to now.toString(),
                "Flight status" to (snapshot.flightStatusEnum?.let { "UNKNOWN_STATUS (${it.displayText})" } ?: "UNKNOWN_STATUS"),
                "Flight pattern" to null,
                "Flight detail" to "240 m",
                "Track points" to decoded.size.toString(),
                "Track (encoded)" to snapshot.track
            )
        )
        decoded.forEachIndexed { i, p ->
            assertLine(
                g, "Track (time, lat, lon, alt, height, speed, dir)", i,
                listOf(p.timeMs, p.latitude, p.longitude, p.altitudeM, p.heightM, p.speedMps, p.directionDeg)
                    .joinToString(", ") { it?.toString() ?: "-" }
            )
        }
        assertRows(remoteIdTechGroups(RemoteIdSnapshot()), listOf("Addresses" to "[]", "Track points" to "0", "Protocol version" to null))
    }

    // endregion
}
