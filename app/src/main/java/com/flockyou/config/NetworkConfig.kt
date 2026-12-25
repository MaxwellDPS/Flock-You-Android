package com.flockyou.config

import com.flockyou.BuildConfig

/**
 * Centralized network URL configuration.
 * All URLs can be overridden via BuildConfig fields, which can be set
 * via gradle.properties for OEM customization.
 *
 * Usage:
 * - Default values are defined in build.gradle.kts defaultConfig
 * - OEMs can override via gradle.properties or command line:
 *   ./gradlew assembleOemRelease -PURL_GITHUB_REPO="https://custom.repo.com"
 *
 * URL Categories:
 * - External Services: GitHub, model downloads
 * - Map Tiles: OpenStreetMap tile servers
 * - Network Checks: Tor verification, Tor exit country lookup (off with the default URL)
 * - Data Sources: OUI database, etc.
 */
object NetworkConfig {

    // ================================================================
    // External Service URLs
    // ================================================================

    /**
     * GitHub repository URL: source code link, and where sideload builds look for updates
     * (`com.flockyou.update.GitHubReleases`; only a https://github.com/<owner>/<repo> address works).
     */
    val GITHUB_REPO_URL: String
        get() = BuildConfig.URL_GITHUB_REPO

    // ================================================================
    // AI Model Download URLs (Hugging Face)
    // ================================================================

    /**
     * Gemma 3 1B model (litert-community, INT4 QAT).
     * Official repository with GPU/CPU support.
     */
    val AI_MODEL_GEMMA3_1B_URL: String
        get() = BuildConfig.URL_AI_MODEL_GEMMA3_1B

    /** Gemma 3 1B in LiteRT-LM format (litert-community, INT4). Same repository as the .task file. */
    val AI_MODEL_GEMMA3_1B_LITERTLM_URL: String
        get() = BuildConfig.URL_AI_MODEL_GEMMA3_1B_LITERTLM

    /** Gemma 3n E2B in LiteRT-LM format (google, INT4). */
    val AI_MODEL_GEMMA3N_E2B_LITERTLM_URL: String
        get() = BuildConfig.URL_AI_MODEL_GEMMA3N_E2B_LITERTLM

    /** Gemma 4 E2B in LiteRT-LM format (litert-community, Apache-2.0, not gated). */
    val AI_MODEL_GEMMA4_E2B_LITERTLM_URL: String
        get() = BuildConfig.URL_AI_MODEL_GEMMA4_E2B_LITERTLM

    /** Gemma 4 E4B in LiteRT-LM format (litert-community, Apache-2.0, not gated). */
    val AI_MODEL_GEMMA4_E4B_LITERTLM_URL: String
        get() = BuildConfig.URL_AI_MODEL_GEMMA4_E4B_LITERTLM

    /**
     * Gemma 2B CPU model (t-ghosh repository, INT4).
     * Public repository, no authentication required.
     */
    val AI_MODEL_GEMMA_2B_CPU_URL: String
        get() = BuildConfig.URL_AI_MODEL_GEMMA_2B_CPU

    /**
     * Gemma 2 2B model (t-ghosh repository, INT8).
     * Higher quality, larger size.
     */
    val AI_MODEL_GEMMA_2B_GPU_URL: String
        get() = BuildConfig.URL_AI_MODEL_GEMMA_2B_GPU

    // ================================================================
    // Map Tile Server URLs
    // ================================================================

    /**
     * OpenStreetMap tile servers (A, B, C for load balancing).
     * These can be replaced with custom tile servers for OEM deployments.
     */
    val MAP_TILE_SERVERS: List<String>
        get() = listOf(
            BuildConfig.URL_MAP_TILE_A,
            BuildConfig.URL_MAP_TILE_B,
            BuildConfig.URL_MAP_TILE_C
        )

    /**
     * Primary map tile server URL.
     */
    val MAP_TILE_SERVER_A: String
        get() = BuildConfig.URL_MAP_TILE_A

    /**
     * Secondary map tile server URL.
     */
    val MAP_TILE_SERVER_B: String
        get() = BuildConfig.URL_MAP_TILE_B

    /**
     * Tertiary map tile server URL.
     */
    val MAP_TILE_SERVER_C: String
        get() = BuildConfig.URL_MAP_TILE_C

    // ================================================================
    // Network Check URLs
    // ================================================================

    /**
     * Tor Project check API for verifying Tor connectivity.
     */
    val TOR_CHECK_URL: String
        get() = BuildConfig.URL_TOR_CHECK

    // ================================================================
    // Data Source URLs
    // ================================================================

    /**
     * IEEE OUI database CSV URL for MAC address manufacturer lookup.
     */
    val OUI_DATABASE_URL: String
        get() = BuildConfig.URL_OUI_DATABASE

    /**
     * Base address of the app update feed (`com.flockyou.update`) of OEM builds. The app
     * reads `<base>/<package>/<device>.json`.
     */
    val APP_UPDATES_URL: String
        get() = BuildConfig.URL_APP_UPDATES
}
