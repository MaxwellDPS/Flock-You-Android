package com.flockyou.ui.components

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.oui.OuiLookupService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CancellationException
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

    // Thread-safe cache of OUI prefix -> manufacturer name. ConcurrentHashMap rejects null values,
    // so prefixes with no known manufacturer go into [misses] instead.
    private val cache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val misses = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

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
        cache[normalized]?.let { return it }
        if (normalized in misses) return null

        // Skip if already loading
        if (loading.contains(normalized)) {
            return null
        }

        // Start async lookup
        loading.add(normalized)
        viewModelScope.launch {
            try {
                val result = ouiLookupService.getManufacturer(macOrOui)
                if (result != null) cache[normalized] = result else misses.add(normalized)
                _lookupResults.value = misses.associateWith { null as String? } + cache
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failing lookup must not crash the screen; the prefix is retried next time.
                Log.w(TAG, "OUI lookup failed: ${e.javaClass.simpleName}")
            } finally {
                loading.remove(normalized)
            }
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

    private companion object {
        const val TAG = "OuiLookupViewModel"
    }
}
