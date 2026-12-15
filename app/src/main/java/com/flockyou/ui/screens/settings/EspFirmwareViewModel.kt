package com.flockyou.ui.screens.settings

import androidx.lifecycle.ViewModel
import com.flockyou.scanner.esp.flash.EspFirmwareFlasher
import com.flockyou.scanner.esp.flash.EspFlashCandidate
import com.flockyou.scanner.esp.flash.EspFlashState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** The firmware the APK carries, in words for the page; null when the build carries none. */
data class EspBundledFirmware(val version: String, val chips: List<String>, val sourceCommit: String)

/**
 * "Board firmware" group of the USB sniffer board page: what firmware the app carries, the
 * boards it could be written to, and the state of a write. The write itself belongs to
 * [EspFirmwareFlasher], which outlives this view model.
 */
@HiltViewModel
class EspFirmwareViewModel @Inject constructor(
    private val flasher: EspFirmwareFlasher
) : ViewModel() {

    val state: StateFlow<EspFlashState> = flasher.state

    private val _bundled = MutableStateFlow<EspBundledFirmware?>(null)
    val bundled: StateFlow<EspBundledFirmware?> = _bundled

    private val _candidates = MutableStateFlow<List<EspFlashCandidate>>(emptyList())
    val candidates: StateFlow<List<EspFlashCandidate>> = _candidates

    /** Reads the bundled manifest (once) and lists the plugged-in boards. */
    suspend fun refresh() {
        withContext(Dispatchers.IO) {
            if (_bundled.value == null) {
                _bundled.value = flasher.manifest?.let { m ->
                    EspBundledFirmware(m.version, m.chips.map { it.displayName }, m.sourceCommit)
                }
            }
            _candidates.value = flasher.candidates()
        }
    }

    fun write(deviceName: String) = flasher.start(deviceName)
    fun acknowledge() = flasher.acknowledge()
}
