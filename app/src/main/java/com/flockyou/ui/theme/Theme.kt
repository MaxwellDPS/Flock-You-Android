package com.flockyou.ui.theme

import android.content.Context
import androidx.annotation.ColorRes
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.flockyou.R

/**
 * Dark colour scheme. Values are read from colour resources (kept in step with tokens.json by
 * scripts/design_tokens.py) so OEM builds can override them in their own colors.xml.
 *
 * Not composable: [FlockYouTheme] builds it once per configuration inside `remember`, instead of calling
 * `colorResource` ~60 times on every recomposition.
 */
private fun createDarkColorScheme(context: Context): ColorScheme = darkColorScheme(
    primary = context.res(R.color.md_theme_dark_primary),
    onPrimary = context.res(R.color.md_theme_dark_onPrimary),
    primaryContainer = context.res(R.color.md_theme_dark_primaryContainer),
    onPrimaryContainer = context.res(R.color.md_theme_dark_onPrimaryContainer),
    secondary = context.res(R.color.md_theme_dark_secondary),
    onSecondary = context.res(R.color.md_theme_dark_onSecondary),
    secondaryContainer = context.res(R.color.md_theme_dark_secondaryContainer),
    onSecondaryContainer = context.res(R.color.md_theme_dark_onSecondaryContainer),
    tertiary = context.res(R.color.md_theme_dark_tertiary),
    onTertiary = context.res(R.color.md_theme_dark_onTertiary),
    tertiaryContainer = context.res(R.color.md_theme_dark_tertiaryContainer),
    onTertiaryContainer = context.res(R.color.md_theme_dark_onTertiaryContainer),
    error = context.res(R.color.md_theme_dark_error),
    errorContainer = context.res(R.color.md_theme_dark_errorContainer),
    onError = context.res(R.color.md_theme_dark_onError),
    onErrorContainer = context.res(R.color.md_theme_dark_onErrorContainer),
    background = context.res(R.color.md_theme_dark_background),
    onBackground = context.res(R.color.md_theme_dark_onBackground),
    surface = context.res(R.color.md_theme_dark_surface),
    onSurface = context.res(R.color.md_theme_dark_onSurface),
    surfaceVariant = context.res(R.color.md_theme_dark_surfaceVariant),
    onSurfaceVariant = context.res(R.color.md_theme_dark_onSurfaceVariant),
    outline = context.res(R.color.md_theme_dark_outline),
    outlineVariant = context.res(R.color.md_theme_dark_outlineVariant),
    inverseOnSurface = context.res(R.color.md_theme_dark_inverseOnSurface),
    inverseSurface = context.res(R.color.md_theme_dark_inverseSurface),
    inversePrimary = context.res(R.color.md_theme_dark_inversePrimary),
    surfaceTint = context.res(R.color.md_theme_dark_surfaceTint)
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

/** Reads a colour resource; honours OEM overlays of colors.xml. */
private fun Context.res(@ColorRes id: Int): Color = Color(ContextCompat.getColor(this, id))

private fun Context.threatSet(
    @ColorRes accent: Int,
    @ColorRes text: Int,
    @ColorRes container: Int,
    @ColorRes onContainer: Int
) = ThreatColorSet(
    accent = res(accent),
    text = res(text),
    container = res(container),
    onContainer = res(onContainer)
)

/** Dark semantic colours, read from resources for the same OEM-override reason as the colour scheme. */
private fun createDarkFlockColors(context: Context): FlockColors = with(context) { FlockColors(
    isDark = true,
    threatCritical = threatSet(R.color.threat_critical, R.color.threat_critical_text, R.color.threat_critical_container, R.color.threat_critical_on_container),
    threatHigh = threatSet(R.color.threat_high, R.color.threat_high_text, R.color.threat_high_container, R.color.threat_high_on_container),
    threatMedium = threatSet(R.color.threat_medium, R.color.threat_medium_text, R.color.threat_medium_container, R.color.threat_medium_on_container),
    threatLow = threatSet(R.color.threat_low, R.color.threat_low_text, R.color.threat_low_container, R.color.threat_low_on_container),
    threatInfo = threatSet(R.color.threat_info, R.color.threat_info_text, R.color.threat_info_container, R.color.threat_info_on_container),
    protocolWifi = res(R.color.protocol_wifi),
    protocolBluetoothLe = res(R.color.protocol_bluetooth_le),
    protocolCellular = res(R.color.protocol_cellular),
    protocolSatellite = res(R.color.protocol_satellite),
    protocolGnss = res(R.color.protocol_gnss),
    protocolAudio = res(R.color.protocol_audio),
    protocolRf = res(R.color.protocol_rf),
    statusActive = res(R.color.status_active),
    statusError = res(R.color.status_error),
    statusWarning = res(R.color.status_warning),
    statusDisabled = res(R.color.status_disabled),
    statusInactive = res(R.color.status_inactive),
    signalExcellent = res(R.color.signal_excellent),
    signalGood = res(R.color.signal_good),
    signalMedium = res(R.color.signal_medium),
    signalWeak = res(R.color.signal_weak),
    signalVeryWeak = res(R.color.signal_very_weak),
    signalUnknown = res(R.color.signal_unknown),
    network5G = res(R.color.network_5g),
    network4G = res(R.color.network_4g),
    network3G = res(R.color.network_3g),
    network2G = res(R.color.network_2g),
    mapKnownAlpr = res(R.color.map_known_alpr),
    mapKnownCamera = res(R.color.map_known_camera),
    mapRemoteIdDrone = res(R.color.map_remote_id_drone),
    mapRemoteIdOperator = res(R.color.map_remote_id_operator),
    mapAdsbAircraft = res(R.color.map_adsb_aircraft),
    mapAdsbGround = res(R.color.map_adsb_ground),
    mapMarkerOutline = res(R.color.map_marker_outline)
) }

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
 *
 * Colours: use `MaterialTheme.colorScheme` for scheme roles and [FlockTheme.colors] for the semantic families
 * (threat, protocol, status, signal, network, map); `ThreatLevel.toColor()` etc. in ui/components wrap the latter.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun FlockYouTheme(
    darkTheme: Boolean = true, // Dark by default for tactical appearance
    dynamicColor: Boolean = false, // Dynamic colour is never used: severity colours must stay stable
    content: @Composable () -> Unit
) {
    // Built once per context / configuration (resources can change with configuration, e.g. an OEM overlay or
    // night-mode qualifier), not on every recomposition.
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val colorScheme = remember(darkTheme, context, configuration) {
        if (darkTheme) createDarkColorScheme(context) else LightColorScheme
    }
    val flockColors = remember(darkTheme, context, configuration) {
        if (darkTheme) createDarkFlockColors(context) else LightFlockColors
    }

    // The theme does not touch the window: MainActivity calls enableEdgeToEdge() with dark transparent bars.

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
