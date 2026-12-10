package com.flockyou.ui.components

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.oui.OuiLookupService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel for OUI lookups that can be shared across composables.
 * Uses a thread-safe cache to avoid repeated database lookups for the same MAC address.
 */
@HiltViewModel
class OuiLookupViewModel @Inject constructor(
    private val ouiLookupService: OuiLookupService
) : ViewModel() {

    // Thread-safe cache of OUI prefix -> manufacturer name
    private val cache = java.util.concurrent.ConcurrentHashMap<String, String?>()

    // Thread-safe set of currently loading OUIs
    private val loading = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    // State flow for reactive updates
    private val _lookupResults = MutableStateFlow<Map<String, String?>>(emptyMap())
    val lookupResults: StateFlow<Map<String, String?>> = _lookupResults.asStateFlow()

    /**
     * Lookup manufacturer for a MAC address or OUI prefix.
     * Returns cached result if available, otherwise triggers async lookup.
     */
    fun lookupManufacturer(macOrOui: String): String? {
        val normalized = normalizeOui(macOrOui)

        // Return cached result if available
        if (cache.containsKey(normalized)) {
            return cache[normalized]
        }

        // Skip if already loading
        if (loading.contains(normalized)) {
            return null
        }

        // Start async lookup
        loading.add(normalized)
        viewModelScope.launch {
            val result = ouiLookupService.getManufacturer(macOrOui)
            cache[normalized] = result
            loading.remove(normalized)
            _lookupResults.value = cache.toMap()
        }

        return null
    }

    /**
     * Get cached manufacturer name, or null if not yet looked up.
     */
    fun getCachedManufacturer(macOrOui: String): String? {
        val normalized = normalizeOui(macOrOui)
        return cache[normalized]
    }

    /**
     * Normalize OUI to a consistent format for caching.
     */
    private fun normalizeOui(oui: String): String {
        return oui.uppercase()
            .replace("-", "")
            .replace(":", "")
            .replace(".", "")
            .take(6)
    }
}
