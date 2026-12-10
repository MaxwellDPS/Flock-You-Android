package com.flockyou.ui.theme

import android.app.Activity
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.core.view.WindowCompat
import com.flockyou.R

/**
 * Colour accessors kept for source compatibility.
 *
 * New code should use `MaterialTheme.colorScheme` for scheme roles and [FlockTheme.colors] for the semantic
 * families (threat, protocol, status, signal, network). The threat / signal / status / network accessors here
 * delegate to [FlockTheme.colors], so they follow the active theme; the threat ones return the `accent` role,
 * which is for icons and graphics. For coloured text use `FlockTheme.colors.threat(level).text`.
 */
object AppColors {
    // Theme colors - accessed via colorResource() in Composable context
    val Primary: Color @Composable get() = colorResource(R.color.md_theme_dark_primary)
    val OnPrimary: Color @Composable get() = colorResource(R.color.md_theme_dark_onPrimary)
    val PrimaryContainer: Color @Composable get() = colorResource(R.color.md_theme_dark_primaryContainer)
    val OnPrimaryContainer: Color @Composable get() = colorResource(R.color.md_theme_dark_onPrimaryContainer)
    val Secondary: Color @Composable get() = colorResource(R.color.md_theme_dark_secondary)
    val OnSecondary: Color @Composable get() = colorResource(R.color.md_theme_dark_onSecondary)
    val SecondaryContainer: Color @Composable get() = colorResource(R.color.md_theme_dark_secondaryContainer)
    val OnSecondaryContainer: Color @Composable get() = colorResource(R.color.md_theme_dark_onSecondaryContainer)
    val Tertiary: Color @Composable get() = colorResource(R.color.md_theme_dark_tertiary)
    val OnTertiary: Color @Composable get() = colorResource(R.color.md_theme_dark_onTertiary)
    val TertiaryContainer: Color @Composable get() = colorResource(R.color.md_theme_dark_tertiaryContainer)
    val OnTertiaryContainer: Color @Composable get() = colorResource(R.color.md_theme_dark_onTertiaryContainer)
    val Error: Color @Composable get() = colorResource(R.color.md_theme_dark_error)
    val ErrorContainer: Color @Composable get() = colorResource(R.color.md_theme_dark_errorContainer)
    val OnError: Color @Composable get() = colorResource(R.color.md_theme_dark_onError)
    val OnErrorContainer: Color @Composable get() = colorResource(R.color.md_theme_dark_onErrorContainer)
    val Background: Color @Composable get() = colorResource(R.color.md_theme_dark_background)
    val OnBackground: Color @Composable get() = colorResource(R.color.md_theme_dark_onBackground)
    val Surface: Color @Composable get() = colorResource(R.color.md_theme_dark_surface)
    val OnSurface: Color @Composable get() = colorResource(R.color.md_theme_dark_onSurface)
    val SurfaceVariant: Color @Composable get() = colorResource(R.color.md_theme_dark_surfaceVariant)
    val OnSurfaceVariant: Color @Composable get() = colorResource(R.color.md_theme_dark_onSurfaceVariant)
    val Outline: Color @Composable get() = colorResource(R.color.md_theme_dark_outline)
    val InverseOnSurface: Color @Composable get() = colorResource(R.color.md_theme_dark_inverseOnSurface)
    val InverseSurface: Color @Composable get() = colorResource(R.color.md_theme_dark_inverseSurface)
    val InversePrimary: Color @Composable get() = colorResource(R.color.md_theme_dark_inversePrimary)
    val SurfaceTint: Color @Composable get() = colorResource(R.color.md_theme_dark_surfaceTint)

    // Threat level colors
    val ThreatCritical: Color @Composable get() = FlockTheme.colors.threatCritical.accent
    val ThreatHigh: Color @Composable get() = FlockTheme.colors.threatHigh.accent
    val ThreatMedium: Color @Composable get() = FlockTheme.colors.threatMedium.accent
    val ThreatLow: Color @Composable get() = FlockTheme.colors.threatLow.accent
    val ThreatInfo: Color @Composable get() = FlockTheme.colors.threatInfo.accent

    // Signal strength colors
    val SignalExcellent: Color @Composable get() = FlockTheme.colors.signalExcellent
    val SignalGood: Color @Composable get() = FlockTheme.colors.signalGood
    val SignalMedium: Color @Composable get() = FlockTheme.colors.signalMedium
    val SignalWeak: Color @Composable get() = FlockTheme.colors.signalWeak
    val SignalVeryWeak: Color @Composable get() = FlockTheme.colors.signalVeryWeak

    // Status colors for subsystems and indicators
    val StatusActive: Color @Composable get() = FlockTheme.colors.statusActive
    val StatusError: Color @Composable get() = FlockTheme.colors.statusError
    val StatusWarning: Color @Composable get() = FlockTheme.colors.statusWarning
    val StatusDisabled: Color @Composable get() = FlockTheme.colors.statusDisabled
    val StatusInactive: Color @Composable get() = FlockTheme.colors.statusInactive

    // Network generation colors
    val Network5G: Color @Composable get() = FlockTheme.colors.network5G
    val Network4G: Color @Composable get() = FlockTheme.colors.network4G
    val Network3G: Color @Composable get() = FlockTheme.colors.network3G
    val Network2G: Color @Composable get() = FlockTheme.colors.network2G
}

// Legacy color aliases for backwards compatibility
// These are deprecated - use AppColors object instead
@Deprecated("Use AppColors.ThreatCritical instead", ReplaceWith("AppColors.ThreatCritical"))
val ThreatCritical: Color @Composable get() = AppColors.ThreatCritical
@Deprecated("Use AppColors.ThreatHigh instead", ReplaceWith("AppColors.ThreatHigh"))
val ThreatHigh: Color @Composable get() = AppColors.ThreatHigh
@Deprecated("Use AppColors.ThreatMedium instead", ReplaceWith("AppColors.ThreatMedium"))
val ThreatMedium: Color @Composable get() = AppColors.ThreatMedium
@Deprecated("Use AppColors.ThreatLow instead", ReplaceWith("AppColors.ThreatLow"))
val ThreatLow: Color @Composable get() = AppColors.ThreatLow
@Deprecated("Use AppColors.ThreatInfo instead", ReplaceWith("AppColors.ThreatInfo"))
val ThreatInfo: Color @Composable get() = AppColors.ThreatInfo
@Deprecated("Use AppColors.SignalExcellent instead", ReplaceWith("AppColors.SignalExcellent"))
val SignalExcellent: Color @Composable get() = AppColors.SignalExcellent
@Deprecated("Use AppColors.SignalGood instead", ReplaceWith("AppColors.SignalGood"))
val SignalGood: Color @Composable get() = AppColors.SignalGood
@Deprecated("Use AppColors.SignalMedium instead", ReplaceWith("AppColors.SignalMedium"))
val SignalMedium: Color @Composable get() = AppColors.SignalMedium
@Deprecated("Use AppColors.SignalWeak instead", ReplaceWith("AppColors.SignalWeak"))
val SignalWeak: Color @Composable get() = AppColors.SignalWeak
@Deprecated("Use AppColors.SignalVeryWeak instead", ReplaceWith("AppColors.SignalVeryWeak"))
val SignalVeryWeak: Color @Composable get() = AppColors.SignalVeryWeak
@Deprecated("Use AppColors.StatusActive instead", ReplaceWith("AppColors.StatusActive"))
val StatusActive: Color @Composable get() = AppColors.StatusActive
@Deprecated("Use AppColors.StatusError instead", ReplaceWith("AppColors.StatusError"))
val StatusError: Color @Composable get() = AppColors.StatusError
@Deprecated("Use AppColors.StatusWarning instead", ReplaceWith("AppColors.StatusWarning"))
val StatusWarning: Color @Composable get() = AppColors.StatusWarning
@Deprecated("Use AppColors.StatusDisabled instead", ReplaceWith("AppColors.StatusDisabled"))
val StatusDisabled: Color @Composable get() = AppColors.StatusDisabled
@Deprecated("Use AppColors.StatusInactive instead", ReplaceWith("AppColors.StatusInactive"))
val StatusInactive: Color @Composable get() = AppColors.StatusInactive
@Deprecated("Use AppColors.Network5G instead", ReplaceWith("AppColors.Network5G"))
val Network5G: Color @Composable get() = AppColors.Network5G
@Deprecated("Use AppColors.Network4G instead", ReplaceWith("AppColors.Network4G"))
val Network4G: Color @Composable get() = AppColors.Network4G
@Deprecated("Use AppColors.Network3G instead", ReplaceWith("AppColors.Network3G"))
val Network3G: Color @Composable get() = AppColors.Network3G
@Deprecated("Use AppColors.Network2G instead", ReplaceWith("AppColors.Network2G"))
val Network2G: Color @Composable get() = AppColors.Network2G

/**
 * Dark colour scheme. Values are read from colour resources (kept in step with tokens.json by
 * scripts/design_tokens.py) so OEM builds can override them in their own colors.xml.
 */
@Composable
private fun createDarkColorScheme(): ColorScheme = darkColorScheme(
    primary = colorResource(R.color.md_theme_dark_primary),
    onPrimary = colorResource(R.color.md_theme_dark_onPrimary),
    primaryContainer = colorResource(R.color.md_theme_dark_primaryContainer),
    onPrimaryContainer = colorResource(R.color.md_theme_dark_onPrimaryContainer),
    secondary = colorResource(R.color.md_theme_dark_secondary),
    onSecondary = colorResource(R.color.md_theme_dark_onSecondary),
    secondaryContainer = colorResource(R.color.md_theme_dark_secondaryContainer),
    onSecondaryContainer = colorResource(R.color.md_theme_dark_onSecondaryContainer),
    tertiary = colorResource(R.color.md_theme_dark_tertiary),
    onTertiary = colorResource(R.color.md_theme_dark_onTertiary),
    tertiaryContainer = colorResource(R.color.md_theme_dark_tertiaryContainer),
    onTertiaryContainer = colorResource(R.color.md_theme_dark_onTertiaryContainer),
    error = colorResource(R.color.md_theme_dark_error),
    errorContainer = colorResource(R.color.md_theme_dark_errorContainer),
    onError = colorResource(R.color.md_theme_dark_onError),
    onErrorContainer = colorResource(R.color.md_theme_dark_onErrorContainer),
    background = colorResource(R.color.md_theme_dark_background),
    onBackground = colorResource(R.color.md_theme_dark_onBackground),
    surface = colorResource(R.color.md_theme_dark_surface),
    onSurface = colorResource(R.color.md_theme_dark_onSurface),
    surfaceVariant = colorResource(R.color.md_theme_dark_surfaceVariant),
    onSurfaceVariant = colorResource(R.color.md_theme_dark_onSurfaceVariant),
    outline = colorResource(R.color.md_theme_dark_outline),
    outlineVariant = colorResource(R.color.md_theme_dark_outlineVariant),
    inverseOnSurface = colorResource(R.color.md_theme_dark_inverseOnSurface),
    inverseSurface = colorResource(R.color.md_theme_dark_inverseSurface),
    inversePrimary = colorResource(R.color.md_theme_dark_inversePrimary),
    surfaceTint = colorResource(R.color.md_theme_dark_surfaceTint)
)

/** Light colour scheme, straight from the design tokens. Not user-selectable yet; used by previews. */
private val LightColorScheme: ColorScheme = DesignTokens.LightColors.run {
    lightColorScheme(
        primary = Color(primary),
        onPrimary = Color(onPrimary),
        primaryContainer = Color(primaryContainer),
        onPrimaryContainer = Color(onPrimaryContainer),
        secondary = Color(secondary),
        onSecondary = Color(onSecondary),
        secondaryContainer = Color(secondaryContainer),
        onSecondaryContainer = Color(onSecondaryContainer),
        tertiary = Color(tertiary),
        onTertiary = Color(onTertiary),
        tertiaryContainer = Color(tertiaryContainer),
        onTertiaryContainer = Color(onTertiaryContainer),
        error = Color(error),
        errorContainer = Color(errorContainer),
        onError = Color(onError),
        onErrorContainer = Color(onErrorContainer),
        background = Color(background),
        onBackground = Color(onBackground),
        surface = Color(surface),
        onSurface = Color(onSurface),
        surfaceVariant = Color(surfaceVariant),
        onSurfaceVariant = Color(onSurfaceVariant),
        outline = Color(outline),
        outlineVariant = Color(outlineVariant),
        inverseOnSurface = Color(inverseOnSurface),
        inverseSurface = Color(inverseSurface),
        inversePrimary = Color(inversePrimary),
        surfaceTint = Color(surfaceTint)
    )
}

@Composable
private fun threatSet(accent: Int, text: Int, container: Int, onContainer: Int) = ThreatColorSet(
    accent = colorResource(accent),
    text = colorResource(text),
    container = colorResource(container),
    onContainer = colorResource(onContainer)
)

/** Dark semantic colours, read from resources for the same OEM-override reason as the colour scheme. */
@Composable
private fun createDarkFlockColors(): FlockColors = FlockColors(
    isDark = true,
    threatCritical = threatSet(R.color.threat_critical, R.color.threat_critical_text, R.color.threat_critical_container, R.color.threat_critical_on_container),
    threatHigh = threatSet(R.color.threat_high, R.color.threat_high_text, R.color.threat_high_container, R.color.threat_high_on_container),
    threatMedium = threatSet(R.color.threat_medium, R.color.threat_medium_text, R.color.threat_medium_container, R.color.threat_medium_on_container),
    threatLow = threatSet(R.color.threat_low, R.color.threat_low_text, R.color.threat_low_container, R.color.threat_low_on_container),
    threatInfo = threatSet(R.color.threat_info, R.color.threat_info_text, R.color.threat_info_container, R.color.threat_info_on_container),
    protocolWifi = colorResource(R.color.protocol_wifi),
    protocolBluetoothLe = colorResource(R.color.protocol_bluetooth_le),
    protocolCellular = colorResource(R.color.protocol_cellular),
    protocolSatellite = colorResource(R.color.protocol_satellite),
    protocolGnss = colorResource(R.color.protocol_gnss),
    protocolAudio = colorResource(R.color.protocol_audio),
    protocolRf = colorResource(R.color.protocol_rf),
    statusActive = colorResource(R.color.status_active),
    statusError = colorResource(R.color.status_error),
    statusWarning = colorResource(R.color.status_warning),
    statusDisabled = colorResource(R.color.status_disabled),
    statusInactive = colorResource(R.color.status_inactive),
    signalExcellent = colorResource(R.color.signal_excellent),
    signalGood = colorResource(R.color.signal_good),
    signalMedium = colorResource(R.color.signal_medium),
    signalWeak = colorResource(R.color.signal_weak),
    signalVeryWeak = colorResource(R.color.signal_very_weak),
    signalUnknown = colorResource(R.color.signal_unknown),
    network5G = colorResource(R.color.network_5g),
    network4G = colorResource(R.color.network_4g),
    network3G = colorResource(R.color.network_3g),
    network2G = colorResource(R.color.network_2g),
    mapKnownAlpr = colorResource(R.color.map_known_alpr),
    mapKnownCamera = colorResource(R.color.map_known_camera),
    mapRemoteIdDrone = colorResource(R.color.map_remote_id_drone),
    mapRemoteIdOperator = colorResource(R.color.map_remote_id_operator),
    mapMarkerOutline = colorResource(R.color.map_marker_outline)
)

/** Material shapes from the radius tokens, so stock M3 components match [FlockTheme.shapes]. */
private val FlockMaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(DesignTokens.Radius.xs.dp),
    small = RoundedCornerShape(DesignTokens.Radius.sm.dp),
    medium = RoundedCornerShape(DesignTokens.Radius.md.dp),
    large = RoundedCornerShape(DesignTokens.Radius.lg.dp),
    extraLarge = RoundedCornerShape(DesignTokens.Radius.xl.dp)
)

/**
 * App theme. Provides MaterialTheme (colour scheme, typography, shapes) and the [FlockTheme] tokens.
 *
 * The app ships dark-only ("tactical" identity), so [darkTheme] defaults to true and every production call
 * site uses the default. Passing `darkTheme = false` selects the light token set; it exists so components can
 * be previewed and checked in light, and so a user-facing theme setting can be added without touching components.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun FlockYouTheme(
    darkTheme: Boolean = true, // Dark by default for tactical appearance
    dynamicColor: Boolean = false, // Dynamic colour is never used: severity colours must stay stable
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) createDarkColorScheme() else LightColorScheme
    val flockColors = if (darkTheme) createDarkFlockColors() else LightFlockColors

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            window.statusBarColor = colorScheme.background.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
        }
    }

    val spacing = remember { FlockSpacing() }
    val shapes = remember { FlockShapes() }
    val elevation = remember { FlockElevation() }
    val sizes = remember { FlockSizes() }
    val motion = remember { FlockMotion() }
    val opacity = remember { FlockOpacity() }
    val typography = remember { FlockTypography() }

    CompositionLocalProvider(
        LocalFlockColors provides flockColors,
        LocalFlockSpacing provides spacing,
        LocalFlockShapes provides shapes,
        LocalFlockElevation provides elevation,
        LocalFlockSizes provides sizes,
        LocalFlockMotion provides motion,
        LocalFlockOpacity provides opacity,
        LocalFlockTypography provides typography
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = FlockMaterialShapes,
            content = content
        )
    }
}
