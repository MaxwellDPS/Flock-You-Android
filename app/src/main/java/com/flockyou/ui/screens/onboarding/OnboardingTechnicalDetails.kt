package com.flockyou.ui.screens.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DevicesOther
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.NearMe
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.flockyou.ui.components.ExpandableSection
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.screens.OnboardingStep
import com.flockyou.ui.screens.onboardingPermissions
import com.flockyou.ui.theme.FlockTheme

/** Grant state of one Android permission, read on resume and after every request. */
@Immutable
internal data class OnboardingPermissionState(
    val permission: String,
    val granted: Boolean,
    val shouldShowRationale: Boolean
)

/** Wizard-wide values shown in the advanced technical details. */
@Immutable
internal data class OnboardingDiagnostics(
    val sdkInt: Int,
    val privilegeMode: String,
    val ultrasonicFeatureEnabled: Boolean,
    val ultrasonicEnabled: Boolean,
    /** e.g. "2 of 5", "welcome", "essentials check". */
    val planPosition: String,
    val plan: List<OnboardingStep>,
    val permanentlyDenied: Set<OnboardingStep>
)

/**
 * "What this lets Flock You detect": every detection method the step's permission enables, with all of
 * its fields (description, devices detected, history, nearby detection, evidence collected). Collapsed in
 * simple mode, expanded in advanced mode.
 */
@Composable
internal fun DetectionMethodsSection(step: OnboardingStep, modifier: Modifier = Modifier) {
    val methods = step.detectionMethods()
    ExpandableSection(
        title = "What this lets Flock You detect",
        modifier = modifier,
        initiallyExpanded = LocalAdvancedMode.current,
        subtitle = step.categoryTitle(),
        icon = Icons.Filled.Radar,
        badge = methods.size.toString()
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)) {
            methods.forEachIndexed { index, method ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DetectionMethodBlock(method)
            }
        }
    }
}

@Composable
private fun DetectionMethodBlock(method: DetectionMethodInfo) {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        Text(
            text = method.name,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = method.description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        MethodList(icon = Icons.Filled.DevicesOther, title = "Devices Detected", items = method.devicesDetected)
        MethodText(icon = Icons.Filled.History, title = "History", content = method.historyInfo)
        MethodText(icon = Icons.Filled.NearMe, title = "Nearby Detection", content = method.nearbyInfo)
        MethodList(icon = Icons.Filled.FindInPage, title = "Evidence Collected", items = method.evidenceCollected)
    }
}

@Composable
private fun MethodLabel(icon: ImageVector, title: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun MethodList(icon: ImageVector, title: String, items: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
        MethodLabel(icon, title)
        items.forEach { item ->
            Text(
                text = "•  $item",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = FlockTheme.sizes.iconSm + FlockTheme.spacing.sm)
            )
        }
    }
}

@Composable
private fun MethodText(icon: ImageVector, title: String, content: String) {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
        MethodLabel(icon, title)
        Text(
            text = content,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = FlockTheme.sizes.iconSm + FlockTheme.spacing.sm)
        )
    }
}

/**
 * Advanced-only technical details of the permission requests for [steps]: every Android permission string
 * with granted / denied and shouldShowRationale, each step's minSdk and essential / optional, then the
 * wizard values (SDK, plan position, privilege mode, ultrasonic). Ends with a [RawFieldsSection] of the same
 * map so nothing is filtered.
 */
@Composable
internal fun OnboardingTechnicalDetails(
    steps: List<OnboardingStep>,
    permissionStates: Map<String, OnboardingPermissionState>,
    diagnostics: OnboardingDiagnostics,
    modifier: Modifier = Modifier
) {
    TechnicalDetailsSection(modifier = modifier, visibleInSimpleMode = false) {
        val fields = remember(steps, permissionStates, diagnostics) {
            onboardingTechnicalFields(steps, permissionStates, diagnostics)
        }
        steps.forEach { step ->
            Text(
                text = step.name,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(top = FlockTheme.spacing.sm)
                    .semantics { heading() }
            )
            val permissions = onboardingPermissions(step, diagnostics.sdkInt)
            if (permissions.isEmpty()) {
                KeyValueRow(label = "Permissions", value = "none on API ${diagnostics.sdkInt}")
            }
            permissions.forEach { permission ->
                val state = permissionStates[permission]
                KeyValueRow(label = permission, value = grantLabel(state?.granted))
                KeyValueRow(
                    label = "shouldShowRationale (${permission.substringAfterLast('.')})",
                    value = state?.shouldShowRationale?.toString()
                )
            }
            KeyValueRow(label = "minSdk", value = step.minSdk.toString())
            KeyValueRow(label = "Required", value = if (step.essential) "essential" else "optional")
            KeyValueRow(
                label = "Looks permanently denied",
                value = (step in diagnostics.permanentlyDenied).toString()
            )
        }
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant,
            modifier = Modifier.padding(vertical = FlockTheme.spacing.sm)
        )
        KeyValueRow(label = "Current SDK", value = diagnostics.sdkInt.toString())
        KeyValueRow(label = "Plan position", value = diagnostics.planPosition)
        KeyValueRow(
            label = "Plan",
            value = diagnostics.plan.joinToString(", ") { it.name }.ifEmpty { "empty" }
        )
        KeyValueRow(label = "Privilege mode", value = diagnostics.privilegeMode)
        KeyValueRow(label = "Ultrasonic compiled in", value = diagnostics.ultrasonicFeatureEnabled.toString())
        KeyValueRow(label = "Ultrasonic enabled", value = diagnostics.ultrasonicEnabled.toString())
        RawFieldsSection(map = fields)
    }
}

private fun grantLabel(granted: Boolean?): String? = when (granted) {
    true -> "granted"
    false -> "denied"
    null -> null
}

/** Flat key/value map of everything the technical details show (input of the raw-fields fallback). */
internal fun onboardingTechnicalFields(
    steps: List<OnboardingStep>,
    permissionStates: Map<String, OnboardingPermissionState>,
    diagnostics: OnboardingDiagnostics
): Map<String, Any?> {
    val map = linkedMapOf<String, Any?>()
    steps.forEach { step ->
        val prefix = "step.${step.name}"
        map["$prefix.minSdk"] = step.minSdk
        map["$prefix.essential"] = step.essential
        map["$prefix.existsOnThisSdk"] = diagnostics.sdkInt >= step.minSdk
        map["$prefix.permanentlyDenied"] = step in diagnostics.permanentlyDenied
        map["$prefix.permissions"] = onboardingPermissions(step, diagnostics.sdkInt)
    }
    permissionStates.values.forEach { state ->
        map["permission.${state.permission}.granted"] = state.granted
        map["permission.${state.permission}.shouldShowRationale"] = state.shouldShowRationale
    }
    map["sdkInt"] = diagnostics.sdkInt
    map["planPosition"] = diagnostics.planPosition
    map["plan"] = diagnostics.plan.map { it.name }
    map["privilegeMode"] = diagnostics.privilegeMode
    map["ultrasonicFeatureEnabled"] = diagnostics.ultrasonicFeatureEnabled
    map["ultrasonicEnabled"] = diagnostics.ultrasonicEnabled
    return map
}
