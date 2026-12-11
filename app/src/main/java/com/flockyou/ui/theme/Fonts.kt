package com.flockyou.ui.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.flockyou.R

/**
 * The app's two type families: IBM Plex Sans for all UI text, IBM Plex Mono for identifiers and measurements
 * (MAC, SSID, cell ID, dBm) and every other monospace use.
 *
 * The static TTFs are bundled in `res/font/` and load offline; the app never downloads fonts (privacy invariant).
 * IBM Plex is licensed under the SIL Open Font License 1.1: see `assets/licenses/IBM-Plex-OFL.txt` and
 * `assets/licenses/IBM-Plex-NOTICE.txt` (release tags, sources, SHA-256 of each file), shown in Settings > About.
 *
 * Each family has weights 400, 500, 600 and 700, which covers every weight in [DesignTokens.Type] and the
 * Bold/SemiBold call sites, so no weight is synthesised. There are no italics; the UI uses none.
 */
object FlockFonts {
    /** IBM Plex Sans 400/500/600/700. Use for all UI text. */
    val Sans: FontFamily = FontFamily(
        Font(R.font.ibm_plex_sans_regular, FontWeight.Normal),
        Font(R.font.ibm_plex_sans_medium, FontWeight.Medium),
        Font(R.font.ibm_plex_sans_semibold, FontWeight.SemiBold),
        Font(R.font.ibm_plex_sans_bold, FontWeight.Bold)
    )

    /** IBM Plex Mono 400/500/600/700. Use instead of FontFamily.Monospace. */
    val Mono: FontFamily = FontFamily(
        Font(R.font.ibm_plex_mono_regular, FontWeight.Normal),
        Font(R.font.ibm_plex_mono_medium, FontWeight.Medium),
        Font(R.font.ibm_plex_mono_semibold, FontWeight.SemiBold),
        Font(R.font.ibm_plex_mono_bold, FontWeight.Bold)
    )
}
