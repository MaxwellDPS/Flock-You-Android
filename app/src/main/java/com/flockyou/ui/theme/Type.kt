package com.flockyou.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/*
 * Type scale. Sizes, line heights, weights and tracking come from design-system/tokens/tokens.json through the
 * generated DesignTokens.Type; change them there and run scripts/design_tokens.py.
 * Families: IBM Plex Sans for UI text, IBM Plex Mono for data styles (see [FlockFonts]). Both bundle weights
 * 400/500/600/700, the full set the scale uses.
 */

private fun tokenStyle(size: Float, lineHeight: Float, weight: Int, tracking: Float, mono: Boolean) = TextStyle(
    fontFamily = if (mono) FlockFonts.Mono else FlockFonts.Sans,
    fontWeight = FontWeight(weight),
    fontSize = size.sp,
    lineHeight = lineHeight.sp,
    letterSpacing = tracking.sp
)

val Typography = DesignTokens.Type.run {
    Typography(
        displayLarge = tokenStyle(displayLargeSize, displayLargeLineHeight, displayLargeWeight, displayLargeTracking, displayLargeMono),
        displayMedium = tokenStyle(displayMediumSize, displayMediumLineHeight, displayMediumWeight, displayMediumTracking, displayMediumMono),
        displaySmall = tokenStyle(displaySmallSize, displaySmallLineHeight, displaySmallWeight, displaySmallTracking, displaySmallMono),
        headlineLarge = tokenStyle(headlineLargeSize, headlineLargeLineHeight, headlineLargeWeight, headlineLargeTracking, headlineLargeMono),
        headlineMedium = tokenStyle(headlineMediumSize, headlineMediumLineHeight, headlineMediumWeight, headlineMediumTracking, headlineMediumMono),
        headlineSmall = tokenStyle(headlineSmallSize, headlineSmallLineHeight, headlineSmallWeight, headlineSmallTracking, headlineSmallMono),
        titleLarge = tokenStyle(titleLargeSize, titleLargeLineHeight, titleLargeWeight, titleLargeTracking, titleLargeMono),
        titleMedium = tokenStyle(titleMediumSize, titleMediumLineHeight, titleMediumWeight, titleMediumTracking, titleMediumMono),
        titleSmall = tokenStyle(titleSmallSize, titleSmallLineHeight, titleSmallWeight, titleSmallTracking, titleSmallMono),
        bodyLarge = tokenStyle(bodyLargeSize, bodyLargeLineHeight, bodyLargeWeight, bodyLargeTracking, bodyLargeMono),
        bodyMedium = tokenStyle(bodyMediumSize, bodyMediumLineHeight, bodyMediumWeight, bodyMediumTracking, bodyMediumMono),
        bodySmall = tokenStyle(bodySmallSize, bodySmallLineHeight, bodySmallWeight, bodySmallTracking, bodySmallMono),
        labelLarge = tokenStyle(labelLargeSize, labelLargeLineHeight, labelLargeWeight, labelLargeTracking, labelLargeMono),
        labelMedium = tokenStyle(labelMediumSize, labelMediumLineHeight, labelMediumWeight, labelMediumTracking, labelMediumMono),
        labelSmall = tokenStyle(labelSmallSize, labelSmallLineHeight, labelSmallWeight, labelSmallTracking, labelSmallMono)
    )
}

/** Monospace style for identifiers and measurements (MAC, SSID, cell ID, dBm). */
internal val DataMediumTextStyle = DesignTokens.Type.run {
    tokenStyle(dataMediumSize, dataMediumLineHeight, dataMediumWeight, dataMediumTracking, dataMediumMono)
}

/** Dense monospace style for technical detail rows. */
internal val DataSmallTextStyle = DesignTokens.Type.run {
    tokenStyle(dataSmallSize, dataSmallLineHeight, dataSmallWeight, dataSmallTracking, dataSmallMono)
}
