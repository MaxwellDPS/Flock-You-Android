package com.flockyou.data.patterns

import android.content.Context
import android.util.Log
import com.flockyou.BuildConfig
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.SurveillancePattern
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Service for managing detection pattern updates.
 * Provides a mechanism for downloading updated patterns while maintaining
 * built-in defaults that are always available.
 *
 * Pattern sources (in priority order):
 * 1. Downloaded patterns (if newer than built-in)
 * 2. Built-in patterns (compiled into app)
 *
 * Downloaded patterns are stored locally and validated before use.
 */
@Singleton
class PatternUpdateService @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "PatternUpdateService"
        private const val PATTERNS_FILE = "custom_patterns.json"
        private const val PATTERNS_VERSION_KEY = "patterns_version"

        // Built-in pattern version (increment when DetectionPatterns.kt is updated)
        const val BUILTIN_VERSION = 1
    }

    private val gson: Gson = GsonBuilder()
        .setPrettyPrinting()
        .create()

    private val patternsDir: File by lazy {
        File(context.filesDir, "patterns").also { it.mkdirs() }
    }

    private val patternsFile: File by lazy {
        File(patternsDir, PATTERNS_FILE)
    }

    // State for UI
    private val _customPatterns = MutableStateFlow<List<SurveillancePattern>>(emptyList())
    val customPatterns: StateFlow<List<SurveillancePattern>> = _customPatterns

    private val _lastUpdateTime = MutableStateFlow<Long?>(null)
    val lastUpdateTime: StateFlow<Long?> = _lastUpdateTime

    private val _patternVersion = MutableStateFlow(BUILTIN_VERSION)
    val patternVersion: StateFlow<Int> = _patternVersion

    init {
        loadCustomPatterns()
    }

    /**
     * Get all active patterns (built-in + custom).
     * Custom patterns override built-in patterns with the same ID.
     */
    fun getAllPatterns(): List<SurveillancePattern> {
        val builtIn = DetectionPatterns.allPatterns
        val custom = _customPatterns.value

        if (custom.isEmpty()) {
            return builtIn
        }

        // Merge: custom patterns override built-in patterns with same ID
        val customIds = custom.map { it.id }.toSet()
        val filtered = builtIn.filter { it.id !in customIds }

        return custom + filtered
    }

    /**
     * Add a custom pattern.
     */
    suspend fun addCustomPattern(pattern: SurveillancePattern) = withContext(Dispatchers.IO) {
        val current = _customPatterns.value.toMutableList()
        current.removeAll { it.id == pattern.id }
        current.add(pattern)
        _customPatterns.value = current
        saveCustomPatterns(current)

        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Added custom pattern: ${pattern.id}")
        }
    }

    /**
     * Remove a custom pattern.
     */
    suspend fun removeCustomPattern(patternId: String) = withContext(Dispatchers.IO) {
        val current = _customPatterns.value.toMutableList()
        current.removeAll { it.id == patternId }
        _customPatterns.value = current
        saveCustomPatterns(current)

        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Removed custom pattern: $patternId")
        }
    }

    /**
     * Clear all custom patterns.
     */
    suspend fun clearCustomPatterns() = withContext(Dispatchers.IO) {
        _customPatterns.value = emptyList()
        if (patternsFile.exists()) {
            patternsFile.delete()
        }

        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Cleared all custom patterns")
        }
    }

    /**
     * Import patterns from JSON string.
     * Returns the number of patterns imported.
     */
    suspend fun importPatterns(json: String): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val export = parseExport(json)
                ?: return@withContext Result.failure(Exception("No valid patterns found"))

            // Validate patterns
            val validPatterns = export.patterns.filter { validatePattern(it) }

            if (validPatterns.isEmpty()) {
                return@withContext Result.failure(Exception("No valid patterns found"))
            }

            // Merge with existing custom patterns
            val current = _customPatterns.value.toMutableList()
            val importedIds = validPatterns.map { it.id }.toSet()
            current.removeAll { it.id in importedIds }
            current.addAll(validPatterns)

            _customPatterns.value = current
            _patternVersion.value = export.version
            saveCustomPatterns(current)

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Imported ${validPatterns.size} patterns (version ${export.version})")
            }

            Result.success(validPatterns.size)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import patterns", e)
            Result.failure(e)
        }
    }

    /**
     * Export all custom patterns to JSON.
     */
    suspend fun exportPatterns(): String = withContext(Dispatchers.IO) {
        val export = PatternExport(
            version = _patternVersion.value,
            exportedAt = System.currentTimeMillis(),
            patterns = _customPatterns.value
        )
        gson.toJson(export)
    }

    /**
     * Validate a pattern before importing.
     */
    private fun validatePattern(pattern: SurveillancePattern): Boolean {
        // Basic validation
        if (pattern.id.isBlank()) return false
        if (pattern.name.isBlank()) return false

        // At least one matching criteria must be present
        val hasMatchCriteria = !pattern.ssidPatterns.isNullOrEmpty() ||
                !pattern.bleNamePatterns.isNullOrEmpty() ||
                !pattern.macPrefixes.isNullOrEmpty() ||
                !pattern.serviceUuids.isNullOrEmpty()

        if (!hasMatchCriteria) return false

        // Validate regex patterns
        pattern.ssidPatterns?.forEach { regex ->
            try {
                Regex(regex)
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) {
                    Log.w(TAG, "Invalid SSID regex: $regex")
                }
                return false
            }
        }

        pattern.bleNamePatterns?.forEach { regex ->
            try {
                Regex(regex)
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) {
                    Log.w(TAG, "Invalid BLE name regex: $regex")
                }
                return false
            }
        }

        return true
    }

    private fun loadCustomPatterns() {
        try {
            if (patternsFile.exists()) {
                val json = patternsFile.readText()
                val export = parseExport(json) ?: return

                _customPatterns.value = export.patterns.filter { validatePattern(it) }
                _patternVersion.value = export.version
                _lastUpdateTime.value = export.exportedAt

                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "Loaded ${_customPatterns.value.size} custom patterns")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load custom patterns", e)
            _customPatterns.value = emptyList()
        }
    }

    private fun saveCustomPatterns(patterns: List<SurveillancePattern>) {
        try {
            val export = PatternExport(
                version = _patternVersion.value,
                exportedAt = System.currentTimeMillis(),
                patterns = patterns
            )
            patternsFile.writeText(gson.toJson(export))
            _lastUpdateTime.value = export.exportedAt
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save custom patterns", e)
        }
    }

    /**
     * Parse pattern JSON defensively.
     *
     * Gson instantiates Kotlin classes without running their constructors, so deserializing
     * straight into [SurveillancePattern] ignores default values and can leave null in
     * non-null fields: a pattern that omits `enabled` came out disabled, and one that omits
     * `description`, `deviceType` or `threatLevel` (or uses an unknown enum name) carried a
     * null that crashed later at the use site. Parse into a nullable DTO and apply the
     * defaults explicitly instead.
     */
    private fun parseExport(json: String): PatternExport? {
        val dto: PatternExportDto = gson.fromJson(json, PatternExportDto::class.java) ?: return null
        val patterns = dto.patterns.orEmpty().mapNotNull { it?.toPattern() }
        return PatternExport(
            version = dto.version ?: BUILTIN_VERSION,
            exportedAt = dto.exportedAt ?: System.currentTimeMillis(),
            patterns = patterns
        )
    }

    private data class PatternExportDto(
        val version: Int? = null,
        val exportedAt: Long? = null,
        val patterns: List<PatternDto?>? = null
    )

    private data class PatternDto(
        val id: String? = null,
        val name: String? = null,
        val description: String? = null,
        val deviceType: com.flockyou.data.model.DeviceType? = null,
        val manufacturer: String? = null,
        val threatLevel: com.flockyou.data.model.ThreatLevel? = null,
        val ssidPatterns: List<String?>? = null,
        val bleNamePatterns: List<String?>? = null,
        val macPrefixes: List<String?>? = null,
        val serviceUuids: List<String?>? = null,
        val enabled: Boolean? = null,
        val isBuiltIn: Boolean? = null,
        val createdAt: Long? = null
    ) {
        fun toPattern(): SurveillancePattern? {
            val safeId = id?.takeIf { it.isNotBlank() } ?: return null
            val safeName = name?.takeIf { it.isNotBlank() } ?: return null
            return SurveillancePattern(
                id = safeId,
                name = safeName,
                description = description ?: "",
                deviceType = deviceType ?: com.flockyou.data.model.DeviceType.UNKNOWN_SURVEILLANCE,
                manufacturer = manufacturer,
                threatLevel = threatLevel ?: com.flockyou.data.model.ThreatLevel.HIGH,
                ssidPatterns = ssidPatterns?.filterNotNull(),
                bleNamePatterns = bleNamePatterns?.filterNotNull(),
                macPrefixes = macPrefixes?.filterNotNull(),
                serviceUuids = serviceUuids?.filterNotNull(),
                enabled = enabled ?: true,
                // Imported/custom patterns are never built-in, whatever the file claims
                isBuiltIn = false,
                createdAt = createdAt ?: System.currentTimeMillis()
            )
        }
    }

    /**
     * Data class for pattern import/export.
     */
    data class PatternExport(
        val version: Int,
        val exportedAt: Long,
        val patterns: List<SurveillancePattern>
    )
}
