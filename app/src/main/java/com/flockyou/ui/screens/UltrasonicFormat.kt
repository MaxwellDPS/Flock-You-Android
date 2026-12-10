package com.flockyou.ui.screens

import java.util.Locale

/**
 * Formats a frequency in Hz as kHz with one decimal place, e.g. 18500 -> "18.5kHz".
 * Integer division would show 18,500 Hz as "18kHz", hiding the difference between
 * beacon families that sit 500 Hz apart.
 */
internal fun formatKhz(hz: Int): String =
    String.format(Locale.US, "%.1fkHz", hz / 1000.0)
