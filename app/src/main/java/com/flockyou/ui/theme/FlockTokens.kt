package com.flockyou.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel

/*
 * Typed design tokens for Compose. Values come from the generated [DesignTokens] object, which is produced from
 * design-system/tokens/tokens.json by scripts/design_tokens.py. Do not put literal colours, dp or durations here:
 * add them to tokens.json and regenerate.
 *
 * Read tokens through [FlockTheme]:
 *   FlockTheme.colors.threat(level).text      FlockTheme.spacing.lg      FlockTheme.shapes.md
 *   FlockTheme.elevation.level1               FlockTheme.motion.standard  FlockTheme.sizes.touchTarget
 */

/** The four colour roles of one threat level. */
@Immutable
data class ThreatColorSet(
    /** Stripes, icons, graphics. 3:1 against surfaces; do not use for small text. */
    val accent: Color,
    /** Coloured text on background / surface / surfaceVariant. 4.5:1. */
    val text: Color,
    /** Opaque badge / banner background. */
    val container: Color,
    /** Text and icons on [container]. 4.5:1. */
    val onContainer: Color
)

/**
 * Semantic colours that Material's ColorScheme does not cover.
 *
 * Divider / hairline colour is deliberately not duplicated here: use `MaterialTheme.colorScheme.outlineVariant`
 * (fy-outline-variant, #30363D in dark). Likewise background / surface / primary etc. live only in the colour scheme.
 */
@Immutable
data class FlockColors(
    val isDark: Boolean,
    val threatCritical: ThreatColorSet,
    val threatHigh: ThreatColorSet,
    val threatMedium: ThreatColorSet,
    val threatLow: ThreatColorSet,
    val threatInfo: ThreatColorSet,
    val protocolWifi: Color,
    val protocolBluetoothLe: Color,
    val protocolCellular: Color,
    val protocolSatellite: Color,
    val protocolGnss: Color,
    val protocolAudio: Color,
    val protocolRf: Color,
    val statusActive: Color,
    val statusError: Color,
    val statusWarning: Color,
    val statusDisabled: Color,
    val statusInactive: Color,
    val signalExcellent: Color,
    val signalGood: Color,
    val signalMedium: Color,
    val signalWeak: Color,
    val signalVeryWeak: Color,
    val signalUnknown: Color,
    val network5G: Color,
    val network4G: Color,
    val network3G: Color,
    val network2G: Color,
    /**
     * Map overlay categories (not severities). Drawn on the map tiles, which look the same in both themes,
     * so dark and light share the values. Every marker is outlined with [mapMarkerOutline].
     */
    val mapKnownAlpr: Color,
    val mapKnownCamera: Color,
    val mapRemoteIdDrone: Color,
    val mapRemoteIdOperator: Color,
    /** Aircraft heard by the USB receiver: in the air / on the ground (ADS-B map layer). */
    val mapAdsbAircraft: Color,
    val mapAdsbGround: Color,
    val mapMarkerOutline: Color
) {
    fun threat(level: ThreatLevel): ThreatColorSet = when (level) {
        ThreatLevel.CRITICAL -> threatCritical
        ThreatLevel.HIGH -> threatHigh
        ThreatLevel.MEDIUM -> threatMedium
        ThreatLevel.LOW -> threatLow
        ThreatLevel.INFO -> threatInfo
    }

    fun protocol(protocol: DetectionProtocol): Color = when (protocol) {
        DetectionProtocol.WIFI -> protocolWifi
        DetectionProtocol.BLUETOOTH_LE -> protocolBluetoothLe
        DetectionProtocol.CELLULAR -> protocolCellular
        DetectionProtocol.SATELLITE -> protocolSatellite
        DetectionProtocol.GNSS -> protocolGnss
        DetectionProtocol.AUDIO -> protocolAudio
        DetectionProtocol.RF -> protocolRf
    }

    fun signal(strength: SignalStrength): Color = when (strength) {
        SignalStrength.EXCELLENT -> signalExcellent
        SignalStrength.GOOD -> signalGood
        SignalStrength.MEDIUM -> signalMedium
        SignalStrength.WEAK -> signalWeak
        SignalStrength.VERY_WEAK -> signalVeryWeak
        SignalStrength.UNKNOWN -> signalUnknown
    }
}

internal val DarkFlockColors: FlockColors = DesignTokens.DarkColors.run {
    FlockColors(
        isDark = true,
        threatCritical = ThreatColorSet(Color(threatCriticalAccent), Color(threatCriticalText), Color(threatCriticalContainer), Color(threatCriticalOnContainer)),
        threatHigh = ThreatColorSet(Color(threatHighAccent), Color(threatHighText), Color(threatHighContainer), Color(threatHighOnContainer)),
        threatMedium = ThreatColorSet(Color(threatMediumAccent), Color(threatMediumText), Color(threatMediumContainer), Color(threatMediumOnContainer)),
        threatLow = ThreatColorSet(Color(threatLowAccent), Color(threatLowText), Color(threatLowContainer), Color(threatLowOnContainer)),
        threatInfo = ThreatColorSet(Color(threatInfoAccent), Color(threatInfoText), Color(threatInfoContainer), Color(threatInfoOnContainer)),
        protocolWifi = Color(protocolWifi),
        protocolBluetoothLe = Color(protocolBluetoothLe),
        protocolCellular = Color(protocolCellular),
        protocolSatellite = Color(protocolSatellite),
        protocolGnss = Color(protocolGnss),
        protocolAudio = Color(protocolAudio),
        protocolRf = Color(protocolRf),
        statusActive = Color(statusActive),
        statusError = Color(statusError),
        statusWarning = Color(statusWarning),
        statusDisabled = Color(statusDisabled),
        statusInactive = Color(statusInactive),
        signalExcellent = Color(signalExcellent),
        signalGood = Color(signalGood),
        signalMedium = Color(signalMedium),
        signalWeak = Color(signalWeak),
        signalVeryWeak = Color(signalVeryWeak),
        signalUnknown = Color(signalUnknown),
        network5G = Color(networkGen5),
        network4G = Color(networkGen4),
        network3G = Color(networkGen3),
        network2G = Color(networkGen2),
        mapKnownAlpr = Color(mapKnownAlpr),
        mapKnownCamera = Color(mapKnownCamera),
        mapRemoteIdDrone = Color(mapRemoteIdDrone),
        mapRemoteIdOperator = Color(mapRemoteIdOperator),
        mapAdsbAircraft = Color(mapAdsbAircraft),
        mapAdsbGround = Color(mapAdsbGround),
        mapMarkerOutline = Color(mapMarkerOutline)
    )
}

internal val LightFlockColors: FlockColors = DesignTokens.LightColors.run {
    FlockColors(
        isDark = false,
        threatCritical = ThreatColorSet(Color(threatCriticalAccent), Color(threatCriticalText), Color(threatCriticalContainer), Color(threatCriticalOnContainer)),
        threatHigh = ThreatColorSet(Color(threatHighAccent), Color(threatHighText), Color(threatHighContainer), Color(threatHighOnContainer)),
        threatMedium = ThreatColorSet(Color(threatMediumAccent), Color(threatMediumText), Color(threatMediumContainer), Color(threatMediumOnContainer)),
        threatLow = ThreatColorSet(Color(threatLowAccent), Color(threatLowText), Color(threatLowContainer), Color(threatLowOnContainer)),
        threatInfo = ThreatColorSet(Color(threatInfoAccent), Color(threatInfoText), Color(threatInfoContainer), Color(threatInfoOnContainer)),
        protocolWifi = Color(protocolWifi),
        protocolBluetoothLe = Color(protocolBluetoothLe),
        protocolCellular = Color(protocolCellular),
        protocolSatellite = Color(protocolSatellite),
        protocolGnss = Color(protocolGnss),
        protocolAudio = Color(protocolAudio),
        protocolRf = Color(protocolRf),
        statusActive = Color(statusActive),
        statusError = Color(statusError),
        statusWarning = Color(statusWarning),
        statusDisabled = Color(statusDisabled),
        statusInactive = Color(statusInactive),
        signalExcellent = Color(signalExcellent),
        signalGood = Color(signalGood),
        signalMedium = Color(signalMedium),
        signalWeak = Color(signalWeak),
        signalVeryWeak = Color(signalVeryWeak),
        signalUnknown = Color(signalUnknown),
        network5G = Color(networkGen5),
        network4G = Color(networkGen4),
        network3G = Color(networkGen3),
        network2G = Color(networkGen2),
        mapKnownAlpr = Color(mapKnownAlpr),
        mapKnownCamera = Color(mapKnownCamera),
        mapRemoteIdDrone = Color(mapRemoteIdDrone),
        mapRemoteIdOperator = Color(mapRemoteIdOperator),
        mapAdsbAircraft = Color(mapAdsbAircraft),
        mapAdsbGround = Color(mapAdsbGround),
        mapMarkerOutline = Color(mapMarkerOutline)
    )
}

/** Spacing scale (dp). 4dp grid with a 2dp half step for dense metadata. */
@Immutable
data class FlockSpacing(
    val none: Dp = DesignTokens.Spacing.none.dp,
    val xxs: Dp = DesignTokens.Spacing.xxs.dp,
    val xs: Dp = DesignTokens.Spacing.xs.dp,
    val sm: Dp = DesignTokens.Spacing.sm.dp,
    val md: Dp = DesignTokens.Spacing.md.dp,
    val lg: Dp = DesignTokens.Spacing.lg.dp,
    val xl: Dp = DesignTokens.Spacing.xl.dp,
    val xxl: Dp = DesignTokens.Spacing.xxl.dp,
    val xxxl: Dp = DesignTokens.Spacing.xxxl.dp
)

/** Corner-radius scale. [md] is the card radius; [xs] badges; [sm] chips; [xl] sheets and dialogs. */
@Immutable
data class FlockShapes(
    val none: Shape = RoundedCornerShape(DesignTokens.Radius.none.dp),
    val xs: Shape = RoundedCornerShape(DesignTokens.Radius.xs.dp),
    val sm: Shape = RoundedCornerShape(DesignTokens.Radius.sm.dp),
    val md: Shape = RoundedCornerShape(DesignTokens.Radius.md.dp),
    val lg: Shape = RoundedCornerShape(DesignTokens.Radius.lg.dp),
    val xl: Shape = RoundedCornerShape(DesignTokens.Radius.xl.dp),
    val full: Shape = CircleShape
)

@Immutable
data class FlockElevation(
    val level0: Dp = DesignTokens.Elevation.level0.dp,
    val level1: Dp = DesignTokens.Elevation.level1.dp,
    val level2: Dp = DesignTokens.Elevation.level2.dp,
    val level3: Dp = DesignTokens.Elevation.level3.dp,
    val level4: Dp = DesignTokens.Elevation.level4.dp
)

/** Fixed component dimensions (dp). */
@Immutable
data class FlockSizes(
    /** Minimum interactive size (WCAG 2.5.8 / Material). */
    val touchTarget: Dp = DesignTokens.Size.touchTarget.dp,
    val rowMinHeight: Dp = DesignTokens.Size.rowMinHeight.dp,
    val iconXs: Dp = DesignTokens.Size.iconXs.dp,
    val iconSm: Dp = DesignTokens.Size.iconSm.dp,
    val iconMd: Dp = DesignTokens.Size.iconMd.dp,
    val iconLg: Dp = DesignTokens.Size.iconLg.dp,
    val iconXl: Dp = DesignTokens.Size.iconXl.dp,
    val avatar: Dp = DesignTokens.Size.avatar.dp,
    val severityStripe: Dp = DesignTokens.Size.severityStripe.dp,
    val statusDot: Dp = DesignTokens.Size.statusDot.dp
)

/**
 * Animation durations in milliseconds, for `tween(durationMillis = ...)`.
 *
 * NavHost `enterTransition` / `exitTransition` lambdas are not composable and cannot read [FlockTheme.motion];
 * read `DesignTokens.Motion.*` (e.g. `tween(DesignTokens.Motion.standard)`) directly there. The values are the same.
 */
@Immutable
data class FlockMotion(
    val fast: Int = DesignTokens.Motion.fast,
    val standard: Int = DesignTokens.Motion.standard,
    val emphasized: Int = DesignTokens.Motion.emphasized,
    val pulse: Int = DesignTokens.Motion.pulse,
    val sweep: Int = DesignTokens.Motion.sweep
)

/** Alpha values. Prefer an opaque token colour where one exists; alpha reduces contrast. */
@Immutable
data class FlockOpacity(
    val disabled: Float = DesignTokens.Opacity.disabled,
    val muted: Float = DesignTokens.Opacity.muted,
    val tint: Float = DesignTokens.Opacity.tint,
    val tintStrong: Float = DesignTokens.Opacity.tintStrong,
    val scrim: Float = DesignTokens.Opacity.scrim
)

/** Type styles beyond Material's fifteen: monospace styles for identifiers and measurements. */
@Immutable
data class FlockTypography(
    val dataMedium: TextStyle = DataMediumTextStyle,
    val dataSmall: TextStyle = DataSmallTextStyle
)

internal val LocalFlockColors = staticCompositionLocalOf { DarkFlockColors }
internal val LocalFlockSpacing = staticCompositionLocalOf { FlockSpacing() }
internal val LocalFlockShapes = staticCompositionLocalOf { FlockShapes() }
internal val LocalFlockElevation = staticCompositionLocalOf { FlockElevation() }
internal val LocalFlockSizes = staticCompositionLocalOf { FlockSizes() }
internal val LocalFlockMotion = staticCompositionLocalOf { FlockMotion() }
internal val LocalFlockOpacity = staticCompositionLocalOf { FlockOpacity() }
internal val LocalFlockTypography = staticCompositionLocalOf { FlockTypography() }

/**
 * Entry point to the design tokens, alongside [MaterialTheme] (colorScheme, typography, shapes).
 * Safe to read outside [FlockYouTheme]: the locals default to the dark token set.
 */
object FlockTheme {
    val colors: FlockColors
        @Composable @ReadOnlyComposable get() = LocalFlockColors.current
    val spacing: FlockSpacing
        @Composable @ReadOnlyComposable get() = LocalFlockSpacing.current
    val shapes: FlockShapes
        @Composable @ReadOnlyComposable get() = LocalFlockShapes.current
    val elevation: FlockElevation
        @Composable @ReadOnlyComposable get() = LocalFlockElevation.current
    val sizes: FlockSizes
        @Composable @ReadOnlyComposable get() = LocalFlockSizes.current
    val motion: FlockMotion
        @Composable @ReadOnlyComposable get() = LocalFlockMotion.current
    val opacity: FlockOpacity
        @Composable @ReadOnlyComposable get() = LocalFlockOpacity.current
    val typography: FlockTypography
        @Composable @ReadOnlyComposable get() = LocalFlockTypography.current
}

/**
 * Opaque chip / tile background for a semantic colour: [this] at `opacity.tint` composited over the surface.
 * The contrast of the colour on this background is checked for every protocol / status / network colour.
 */
@Composable
@ReadOnlyComposable
fun Color.tintedContainer(strong: Boolean = false): Color {
    val alpha = if (strong) FlockTheme.opacity.tintStrong else FlockTheme.opacity.tint
    return copy(alpha = alpha).compositeOver(MaterialTheme.colorScheme.surface)
}
