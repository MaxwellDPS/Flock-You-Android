plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.dagger.hilt.android")
    id("com.google.devtools.ksp")
    // Baseline Profile consumer: adds the nonMinifiedRelease / benchmarkRelease build types and
    // the generateBaselineProfile task (profile producer is the :baselineprofile module).
    id("androidx.baselineprofile")
}

// OEM configurable application ID
// OEM partners can set OEM_PACKAGE_NAME in gradle.properties to use their own package name
val oemPackageName: String = project.findProperty("OEM_PACKAGE_NAME")?.toString() ?: "com.flockyou"
val defaultPackageName = "com.flockyou"

// ================================================================
// OEM Feature Flags Configuration
// ================================================================
// Read feature flags from gradle.properties (can be overridden via command line)
// Example: ./gradlew assembleOemRelease -POEM_FEATURE_FLIPPER_ENABLED=false

fun getOemFeatureFlag(name: String, defaultValue: Boolean = true): Boolean {
    return project.findProperty(name)?.toString()?.toBoolean() ?: defaultValue
}

// Build types created by the androidx.baselineprofile plugin (see "Benchmark-only sources").
val benchmarkBuildTypeNames = listOf("nonMinifiedRelease", "benchmarkRelease")

val oemFeatureFlipperEnabled = getOemFeatureFlag("OEM_FEATURE_FLIPPER_ENABLED")
val oemFeatureUltrasonicEnabled = getOemFeatureFlag("OEM_FEATURE_ULTRASONIC_ENABLED")
val oemFeatureAndroidAutoEnabled = getOemFeatureFlag("OEM_FEATURE_ANDROID_AUTO_ENABLED")
val oemFeatureNukeEnabled = getOemFeatureFlag("OEM_FEATURE_NUKE_ENABLED")
val oemFeatureAiEnabled = getOemFeatureFlag("OEM_FEATURE_AI_ENABLED")
val oemFeatureTorEnabled = getOemFeatureFlag("OEM_FEATURE_TOR_ENABLED")
val oemFeatureMapEnabled = getOemFeatureFlag("OEM_FEATURE_MAP_ENABLED")
val oemFeatureShannonDiagEnabled = getOemFeatureFlag("OEM_FEATURE_SHANNON_DIAG_ENABLED")
val oemFeatureWifiMonitorEnabled = getOemFeatureFlag("OEM_FEATURE_WIFI_MONITOR_ENABLED")
val oemFeatureEsp32SnifferEnabled = getOemFeatureFlag("OEM_FEATURE_ESP32_SNIFFER_ENABLED")
val oemFeatureAdsbEnabled = getOemFeatureFlag("OEM_FEATURE_ADSB_ENABLED")
val oemFeatureSelfUpdateEnabled = getOemFeatureFlag("OEM_FEATURE_SELF_UPDATE_ENABLED")
// Pre-unlock capture skeleton: default OFF. Do not enable before FlockYouApplication is safe
// to create before first unlock (see app/src/oem/.../directboot/DirectBootReceiver.kt).
val oemFeatureDirectBootScanEnabled = getOemFeatureFlag("OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED", false)
// android:persistent for the OEM build's main process: default OFF (see app/src/oem/AndroidManifest.xml).
val oemPersistentProcess = getOemFeatureFlag("OEM_PERSISTENT_PROCESS", false)
if (oemFeatureDirectBootScanEnabled) {
    logger.warn(
        "WARNING: OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED=true enables a direct-boot-aware receiver. " +
            "FlockYouApplication.onCreate() is not yet safe before first unlock; expect a crash " +
            "in the :directboot process on every boot until that is fixed."
    )
}

// ================================================================
// Release version
// ================================================================
// Local builds (and the ChaOS image build, which calls Gradle directly) keep the defaults
// below: versionName "1.0.0" (+ flavor suffix), versionCode 1. Release builds pass the
// release version so the installed APK identifies itself (the v0.0.5 OEM build reported
// "1.0.0-oem", versionCode 1):
//   FLOCKYOU_VERSION_NAME  e.g. "0.0.6" or "0.0.6-rc1" (a leading "v" from a tag is dropped)
//   FLOCKYOU_VERSION_CODE  optional; derived from the name when absent
// as a Gradle property (-PFLOCKYOU_VERSION_NAME=0.0.6) or an environment variable (what the
// workflows set). A blank value counts as absent.
//
// Derived versionCode, monotonic over semantic versions:
//   major * 1_000_000 + minor * 10_000 + patch * 100 + (99 for a final release,
//   1..98 for a pre-release such as -rc3 / -beta2, the trailing number capped at 98)
// so 0.0.5 -> 599, 0.0.6-rc1 -> 601, 0.0.6 -> 699, 1.2.3 -> 1020399. Always above the local
// default of 1, so a release installs over a local build.
fun releaseSetting(name: String): String? =
    (project.findProperty(name)?.toString() ?: System.getenv(name))?.trim()?.takeIf { it.isNotEmpty() }

val releaseVersionName: String? = releaseSetting("FLOCKYOU_VERSION_NAME")?.removePrefix("v")

fun deriveVersionCode(name: String): Int {
    val match = Regex("""^(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z.]+))?(?:\+.*)?$""").matchEntire(name)
        ?: throw GradleException(
            "FLOCKYOU_VERSION_NAME '$name' is not MAJOR.MINOR.PATCH[-pre]; pass FLOCKYOU_VERSION_CODE as well"
        )
    val (major, minor, patch, pre) = match.destructured
    val ma = major.toInt()
    val mi = minor.toInt()
    val pa = patch.toInt()
    require(mi < 100 && pa < 100 && ma < 2100) { "Version $name is out of range for the derived versionCode" }
    val suffix = if (pre.isEmpty()) 99 else (Regex("(\\d+)$").find(pre)?.value?.toInt() ?: 1).coerceIn(1, 98)
    return ma * 1_000_000 + mi * 10_000 + pa * 100 + suffix
}

val releaseVersionCode: Int? = releaseSetting("FLOCKYOU_VERSION_CODE")?.toInt()
    ?: releaseVersionName?.let { deriveVersionCode(it) }

// ================================================================
// Optional release signing (sideload and system flavors only)
// ================================================================
// Used only when ALL of these environment variables are set and the keystore exists:
//   FLOCKYOU_RELEASE_STORE_FILE      absolute path to the release keystore (.jks / .p12)
//   FLOCKYOU_RELEASE_STORE_PASSWORD  keystore password
//   FLOCKYOU_RELEASE_KEY_ALIAS       key alias
//   FLOCKYOU_RELEASE_KEY_PASSWORD    key password
// Passwords are read from the environment (not -P properties) so they do not appear in
// process listings or CI command logs. Without them, sideload/system release builds are
// produced unsigned (app-<flavor>-release-unsigned.apk) and must be signed before install.
// The oem flavor never uses this config: OEM APKs are signed externally with the platform key.
val releaseSigningEnv: Map<String, String>? = listOf(
    "FLOCKYOU_RELEASE_STORE_FILE",
    "FLOCKYOU_RELEASE_STORE_PASSWORD",
    "FLOCKYOU_RELEASE_KEY_ALIAS",
    "FLOCKYOU_RELEASE_KEY_PASSWORD"
).associateWith { System.getenv(it).orEmpty() }
    .takeIf { env -> env.values.all { it.isNotEmpty() } && file(env.getValue("FLOCKYOU_RELEASE_STORE_FILE")).isFile }

android {
    namespace = "com.flockyou"
    compileSdk = 34
    // NDK for the aircraft receiver's USB driver (libusb + librtlsdr from pinned source in
    // src/main/cpp/third_party, docs/ADSB_RECEIVER.md). Pinned so CI and local builds compile
    // the same thing; CI installs this exact version (.github/workflows/android-ci.yml).
    ndkVersion = "27.2.12479018"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        if (releaseSigningEnv != null) {
            create("release") {
                storeFile = file(releaseSigningEnv.getValue("FLOCKYOU_RELEASE_STORE_FILE"))
                storePassword = releaseSigningEnv.getValue("FLOCKYOU_RELEASE_STORE_PASSWORD")
                keyAlias = releaseSigningEnv.getValue("FLOCKYOU_RELEASE_KEY_ALIAS")
                keyPassword = releaseSigningEnv.getValue("FLOCKYOU_RELEASE_KEY_PASSWORD")
            }
        }
    }

    defaultConfig {
        applicationId = "com.flockyou"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
        // Release builds: version from the release tag / input (see "Release version" above)
        releaseVersionName?.let { versionName = it }
        releaseVersionCode?.let { versionCode = it }

        testInstrumentationRunner = "com.flockyou.HiltTestRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        // Default build config values (can be overridden by flavors)
        buildConfigField("boolean", "IS_SYSTEM_BUILD", "false")
        buildConfigField("boolean", "IS_OEM_BUILD", "false")
        buildConfigField("String", "BUILD_MODE", "\"sideload\"")

        // Pre-unlock (direct boot) capture exists only in the oem flavor; off everywhere else.
        buildConfigField("boolean", "FEATURE_DIRECT_BOOT_SCAN_ENABLED", "false")

        // Self-update: off here and in the system flavor. The sideload and oem flavors switch it on
        // (their manifests have the permissions and the receiver).
        buildConfigField("boolean", "FEATURE_SELF_UPDATE_ENABLED", "false")

        // Manifest placeholders for android:enabled on feature-specific components
        // (nuke receivers, Flipper alert receiver, Car App service). The oem flavor
        // overrides these from the OEM_FEATURE_* properties.
        manifestPlaceholders["featureNukeEnabled"] = "true"
        manifestPlaceholders["featureFlipperEnabled"] = "true"
        manifestPlaceholders["featureAndroidAutoEnabled"] = "true"
        manifestPlaceholders["appLabel"] = "@string/app_name"

        // ================================================================
        // Network URL Configuration (OEM-overridable)
        // ================================================================
        // These URLs can be overridden via gradle.properties for OEM customization.
        // Usage: ./gradlew assembleOemRelease -PURL_GITHUB_REPO="https://custom.repo.com"

        // External Service URLs
        buildConfigField("String", "URL_GITHUB_REPO",
            "\"${project.findProperty("URL_GITHUB_REPO") ?: "https://github.com/MaxwellDPS/Flock-You-Android"}\"")

        // AI Model Download URLs (Hugging Face)
        buildConfigField("String", "URL_AI_MODEL_GEMMA3_1B",
            "\"${project.findProperty("URL_AI_MODEL_GEMMA3_1B") ?: "https://huggingface.co/litert-community/Gemma3-1B-IT/resolve/main/gemma3-1b-it-int4.task"}\"")
        buildConfigField("String", "URL_AI_MODEL_GEMMA3_1B_LITERTLM",
            "\"${project.findProperty("URL_AI_MODEL_GEMMA3_1B_LITERTLM") ?: "https://huggingface.co/litert-community/Gemma3-1B-IT/resolve/main/gemma3-1b-it-int4.litertlm"}\"")
        buildConfigField("String", "URL_AI_MODEL_GEMMA3N_E2B_LITERTLM",
            "\"${project.findProperty("URL_AI_MODEL_GEMMA3N_E2B_LITERTLM") ?: "https://huggingface.co/google/gemma-3n-E2B-it-litert-lm/resolve/main/gemma-3n-E2B-it-int4.litertlm"}\"")
        // Gemma 4: pinned to a repository revision, because the files are updated in place and a
        // newer revision can need a newer LiteRT-LM runtime than the one bundled
        // (litertlm-bridge/build.gradle.kts). Raise the revision together with the runtime.
        buildConfigField("String", "URL_AI_MODEL_GEMMA4_E2B_LITERTLM",
            "\"${project.findProperty("URL_AI_MODEL_GEMMA4_E2B_LITERTLM") ?: "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/ee5aff3ceb300961612fa38b314dd4ff8dfabea0/gemma-4-E2B-it.litertlm"}\"")
        buildConfigField("String", "URL_AI_MODEL_GEMMA4_E4B_LITERTLM",
            "\"${project.findProperty("URL_AI_MODEL_GEMMA4_E4B_LITERTLM") ?: "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/80a37bb066c198b9464c839124b8541c33d5463f/gemma-4-E4B-it.litertlm"}\"")
        buildConfigField("String", "URL_AI_MODEL_GEMMA_2B_CPU",
            "\"${project.findProperty("URL_AI_MODEL_GEMMA_2B_CPU") ?: "https://huggingface.co/t-ghosh/gemma-tflite/resolve/main/gemma-1.1-2b-it-cpu-int4.bin"}\"")
        buildConfigField("String", "URL_AI_MODEL_GEMMA_2B_GPU",
            "\"${project.findProperty("URL_AI_MODEL_GEMMA_2B_GPU") ?: "https://huggingface.co/t-ghosh/gemma-tflite/resolve/main/gemma2-2b-it-cpu-int8.task"}\"")

        // Map Tile Server URLs (OpenStreetMap)
        buildConfigField("String", "URL_MAP_TILE_A",
            "\"${project.findProperty("URL_MAP_TILE_A") ?: "https://a.tile.openstreetmap.org/"}\"")
        buildConfigField("String", "URL_MAP_TILE_B",
            "\"${project.findProperty("URL_MAP_TILE_B") ?: "https://b.tile.openstreetmap.org/"}\"")
        buildConfigField("String", "URL_MAP_TILE_C",
            "\"${project.findProperty("URL_MAP_TILE_C") ?: "https://c.tile.openstreetmap.org/"}\"")

        // Network Check URLs
        buildConfigField("String", "URL_TOR_CHECK",
            "\"${project.findProperty("URL_TOR_CHECK") ?: "https://check.torproject.org/api/ip"}\"")

        // Data Source URLs
        buildConfigField("String", "URL_OUI_DATABASE",
            "\"${project.findProperty("URL_OUI_DATABASE") ?: "https://standards-oui.ieee.org/oui/oui.csv"}\"")
        // App update feed, written by `./chaos app publish` in the ChaOS repository (oem flavor)
        buildConfigField("String", "URL_APP_UPDATES",
            "\"${project.findProperty("URL_APP_UPDATES") ?: "https://os.chaos.com.co/apps/"}\"")
    }

    // Product flavors for different installation modes
    flavorDimensions += "installMode"
    productFlavors {
        // Standard sideload version (Play Store, APK install) - set as default
        create("sideload") {
            isDefault = true
            dimension = "installMode"
            applicationIdSuffix = ""
            versionNameSuffix = ""

            buildConfigField("boolean", "IS_SYSTEM_BUILD", "false")
            buildConfigField("boolean", "IS_OEM_BUILD", "false")
            buildConfigField("String", "BUILD_MODE", "\"sideload\"")

            // Sideload builds have all features enabled
            buildConfigField("boolean", "FEATURE_FLIPPER_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_ULTRASONIC_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_ANDROID_AUTO_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_NUKE_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_AI_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_TOR_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_MAP_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_SHANNON_DIAG_ENABLED", "false")
            buildConfigField("boolean", "FEATURE_WIFI_MONITOR_ENABLED", "false")
            buildConfigField("boolean", "FEATURE_ESP32_SNIFFER_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_ADSB_ENABLED", "true")
            // Updates from the GitHub releases of URL_GITHUB_REPO (docs/SELF_UPDATE.md)
            buildConfigField("boolean", "FEATURE_SELF_UPDATE_ENABLED", "true")

            // Standard manifest - no special OEM configurations
            manifestPlaceholders["appLabel"] = "@string/app_name"

            // Release builds are signed only when the FLOCKYOU_RELEASE_* env vars are set
            // (debug builds keep the debug key: the debug build type's config wins).
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }

        // System privileged app version (installed in /system/priv-app)
        create("system") {
            dimension = "installMode"
            applicationIdSuffix = ""
            versionNameSuffix = "-system"

            buildConfigField("boolean", "IS_SYSTEM_BUILD", "true")
            buildConfigField("boolean", "IS_OEM_BUILD", "false")
            buildConfigField("String", "BUILD_MODE", "\"system\"")

            // System builds have all features enabled
            buildConfigField("boolean", "FEATURE_FLIPPER_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_ULTRASONIC_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_ANDROID_AUTO_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_NUKE_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_AI_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_TOR_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_MAP_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_SHANNON_DIAG_ENABLED", "false")
            buildConfigField("boolean", "FEATURE_WIFI_MONITOR_ENABLED", "false")
            buildConfigField("boolean", "FEATURE_ESP32_SNIFFER_ENABLED", "true")
            buildConfigField("boolean", "FEATURE_ADSB_ENABLED", "true")

            // System app label suffix for identification
            manifestPlaceholders["appLabel"] = "@string/app_name_system"

            // Same optional release key as sideload (see releaseSigningEnv above).
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }

        // OEM embedded version (signed with platform certificate)
        // OEM partners can customize the application ID via OEM_PACKAGE_NAME in gradle.properties
        create("oem") {
            dimension = "installMode"
            // Use OEM-specified package name if provided, otherwise default to com.flockyou
            applicationId = oemPackageName
            applicationIdSuffix = ""
            versionNameSuffix = "-oem"

            buildConfigField("boolean", "IS_SYSTEM_BUILD", "true")
            buildConfigField("boolean", "IS_OEM_BUILD", "true")
            buildConfigField("String", "BUILD_MODE", "\"oem\"")
            // Expose the configured package name for runtime checks
            buildConfigField("String", "OEM_PACKAGE_NAME", "\"$oemPackageName\"")

            // OEM builds use configurable feature flags (read from gradle.properties)
            // OEMs can override these in their local gradle.properties or via command line
            buildConfigField("boolean", "FEATURE_FLIPPER_ENABLED", "$oemFeatureFlipperEnabled")
            buildConfigField("boolean", "FEATURE_ULTRASONIC_ENABLED", "$oemFeatureUltrasonicEnabled")
            buildConfigField("boolean", "FEATURE_ANDROID_AUTO_ENABLED", "$oemFeatureAndroidAutoEnabled")
            buildConfigField("boolean", "FEATURE_NUKE_ENABLED", "$oemFeatureNukeEnabled")
            buildConfigField("boolean", "FEATURE_AI_ENABLED", "$oemFeatureAiEnabled")
            buildConfigField("boolean", "FEATURE_TOR_ENABLED", "$oemFeatureTorEnabled")
            buildConfigField("boolean", "FEATURE_MAP_ENABLED", "$oemFeatureMapEnabled")
            buildConfigField("boolean", "FEATURE_SHANNON_DIAG_ENABLED", "$oemFeatureShannonDiagEnabled")
            buildConfigField("boolean", "FEATURE_WIFI_MONITOR_ENABLED", "$oemFeatureWifiMonitorEnabled")
            buildConfigField("boolean", "FEATURE_ESP32_SNIFFER_ENABLED", "$oemFeatureEsp32SnifferEnabled")
            buildConfigField("boolean", "FEATURE_ADSB_ENABLED", "$oemFeatureAdsbEnabled")
            buildConfigField("boolean", "FEATURE_SELF_UPDATE_ENABLED", "$oemFeatureSelfUpdateEnabled")
            buildConfigField("boolean", "FEATURE_DIRECT_BOOT_SCAN_ENABLED", "$oemFeatureDirectBootScanEnabled")

            // OEM app label suffix
            manifestPlaceholders["appLabel"] = "@string/app_name_oem"

            // Components of features compiled out of this build are disabled in the manifest
            // too, so the system never starts them (see android:enabled in the manifests).
            manifestPlaceholders["featureNukeEnabled"] = "$oemFeatureNukeEnabled"
            manifestPlaceholders["featureFlipperEnabled"] = "$oemFeatureFlipperEnabled"
            manifestPlaceholders["featureAndroidAutoEnabled"] = "$oemFeatureAndroidAutoEnabled"
            // Used only by app/src/oem/AndroidManifest.xml
            manifestPlaceholders["featureDirectBootScanEnabled"] = "$oemFeatureDirectBootScanEnabled"
            manifestPlaceholders["featureWifiMonitorEnabled"] = "$oemFeatureWifiMonitorEnabled"
            manifestPlaceholders["featureSelfUpdateEnabled"] = "$oemFeatureSelfUpdateEnabled"
            manifestPlaceholders["oemPersistentProcess"] = "$oemPersistentProcess"

            // Optional: restrict bundled native ABIs for OEM images, e.g.
            //   ./gradlew assembleOemRelease -POEM_ABI_FILTERS=arm64-v8a
            // (Pixel/Tensor devices only need arm64-v8a; cuts the APK roughly in half.)
            project.findProperty("OEM_ABI_FILTERS")?.toString()
                ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
                ?.takeIf { it.isNotEmpty() }
                ?.let { abis -> ndk { abiFilters += abis } }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            // NOTE for system/oem flavors: this makes oemDebug/systemDebug install as
            // "<package>.debug". The privapp allowlist, default-permissions and sysconfig
            // files name "<package>" (no suffix), so a debug APK dropped into priv-app gets
            // NO privileged permissions (and fails the allowlist check on user builds), and
            // BuildConfig.OEM_PACKAGE_NAME no longer equals the runtime package name. Use
            // release builds for images, or regenerate the system files for the ".debug" id.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources {
        // The US aircraft registry (assets/faa_airframes.bin) is memory-mapped out of the APK by
        // FaaAirframeDb, which needs it stored uncompressed.
        noCompress += "bin"
    }

    buildFeatures {
        compose = true
        buildConfig = true  // Enable BuildConfig for debug checks
    }
    // Note: composeOptions.kotlinCompilerExtensionVersion is not needed with Kotlin 2.0+
    // The compose compiler is now a Kotlin compiler plugin (org.jetbrains.kotlin.plugin.compose)
    // MigrationTestHelper reads the exact exported schemas as instrumentation assets.
    sourceSets {
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            keepDebugSymbols += listOf(
                "*/libllm_inference_engine_jni.so",
                "*/libsqlcipher.so",
                "*/libtensorflowlite_gpu_jni.so",
                "*/libtensorflowlite_jni.so"
            )
        }
    }

    // ================================================================
    // Benchmark-only sources (seed data for the Macrobenchmarks)
    // ================================================================
    // app/src/benchmark/ holds BenchmarkSeedActivity, which inserts synthetic [TEST_MODE]
    // detections so the scroll / map-pan benchmarks have something to draw. It is wired ONLY
    // into the build types the androidx.baselineprofile plugin creates (nonMinifiedRelease for
    // profile generation, benchmarkRelease for benchmarks). debug, release and every shipped
    // flavor variant never contain it. The plugin creates those build types in its own
    // finalizeDsl callback, which runs before this one (plugins are applied before this block).
    androidComponents {
        finalizeDsl { ext ->
            benchmarkBuildTypeNames.forEach { name ->
                val buildType = ext.buildTypes.findByName(name)
                if (buildType == null) {
                    logger.warn("Build type '$name' not created by androidx.baselineprofile; benchmark seed sources not added")
                    return@forEach
                }
                ext.sourceSets.getByName(name).apply {
                    java.srcDir("src/benchmark/java")
                    manifest.srcFile("src/benchmark/AndroidManifest.xml")
                }
                // Release builds are unsigned unless the FLOCKYOU_RELEASE_* env vars are set; an
                // unsigned APK cannot be installed for benchmarking, so fall back to the debug key
                // (benchmark builds are local-only and never distributed). With the env vars set,
                // the sideload flavor's release signing config is used as usual.
                if (buildType.signingConfig == null && releaseSigningEnv == null) {
                    buildType.signingConfig = ext.signingConfigs.getByName("debug")
                }
            }
        }
    }

    // Ensure all build variants are visible in Android Studio
    // This creates: sideloadDebug, sideloadRelease, systemDebug, systemRelease, oemDebug, oemRelease
    androidComponents {
        beforeVariants { _ ->
            // All variants are enabled by default - no filtering
            // Debug variants: oemDebug, sideloadDebug, systemDebug
            // Release variants: oemRelease, sideloadRelease, systemRelease
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// ================================================================
// Aircraft receiver native library (ADS-B, docs/ADSB_RECEIVER.md)
// ================================================================
// libflockyou_rtlsdr.so (libusb + librtlsdr, GPL-2.0+/LGPL-2.1+) is compiled for every flavor.
// An OEM build with -POEM_FEATURE_ADSB_ENABLED=false must not ship it: the library is
// excluded from that variant's APK here (packaging exclude on the variant, applied when the
// native libraries are merged), and BuildConfig.FEATURE_ADSB_ENABLED=false keeps the code from
// loading it. Sideload and system always enable the feature.
val adsbNativeLibraryPattern = "**/libflockyou_rtlsdr.so"
androidComponents {
    onVariants(selector().withFlavor("installMode" to "oem")) { variant ->
        if (!oemFeatureAdsbEnabled) {
            variant.packaging.jniLibs.excludes.add(adsbNativeLibraryPattern)
        }
    }
}

// ================================================================
// Baseline Profile
// ================================================================
// One profile in src/main/generated/baselineProfiles applies to all three flavors. The
// :baselineprofile module benchmarks the sideload flavor only (system / oem need a privileged
// install). Generating needs a device or emulator (API 28+):
//   ./gradlew :app:generateBaselineProfile     (or: make baseline-profile)
// Never generated during a normal build, so assemble / CI need no device. Until a profile has
// been generated and committed, no baseline-prof.txt exists and builds ship without one.
baselineProfile {
    mergeIntoMain = true
    saveInSrc = true
    automaticGenerationDuringBuild = false
}

// ================================================================
// Compose compiler: stability configuration and reports
// ================================================================
// compose_stability.conf lists external types treated as stable (see the comments in it).
// Reports (composables' restartable/skippable status, class stability) and metrics:
//   ./gradlew :app:compileSideloadReleaseKotlin -PcomposeCompilerReports=true
//   (or: make compose-reports) -> app/build/compose_compiler/
// Use a release variant: debug builds disable some optimisations, so their reports mislead.
composeCompiler {
    stabilityConfigurationFiles.add(project.layout.projectDirectory.file("compose_stability.conf"))
    if (project.findProperty("composeCompilerReports")?.toString()?.toBoolean() == true) {
        reportsDestination.set(layout.buildDirectory.dir("compose_compiler"))
        metricsDestination.set(layout.buildDirectory.dir("compose_compiler"))
    }
}

// Hilt's processors read Kotlin metadata with the kotlin-metadata-jvm library, and the one Hilt
// 2.58 brings stops at metadata 2.3. kotlin-stdlib 2.4.0 (pulled in by LiteRT-LM, see
// litertlm-bridge/build.gradle.kts) carries 2.4, which fails hiltJavaCompile*. Use the reader
// that matches. Drop this when Hilt itself ships a new enough one (Hilt 2.59.1+ needs AGP 9).
configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin" && requested.name == "kotlin-metadata-jvm") {
            useVersion("2.4.21")
            because("reads the Kotlin 2.4 metadata of kotlin-stdlib 2.4.0")
        }
    }
}

dependencies {
    // Core Android
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    // Installs the bundled Baseline Profile on sideload installs (Play installs it otherwise)
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    // Producer of the Baseline Profile (see "Baseline Profile" above)
    baselineProfile(project(":baselineprofile"))
    
    // Compose
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    
    // Lifecycle
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    
    // Hilt
    implementation("com.google.dagger:hilt-android:2.58")
    ksp("com.google.dagger:hilt-android-compiler:2.58")
    implementation("androidx.hilt:hilt-navigation-compose:1.2.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    
    // Room with SQLCipher encryption
    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")
    implementation("net.zetetic:sqlcipher-android:4.12.0@aar")
    implementation("androidx.sqlite:sqlite-ktx:2.4.0")
    
    // Location
    implementation("com.google.android.gms:play-services-location:21.1.0")
    
    // Maps - OpenStreetMap (no API key required)
    implementation("org.osmdroid:osmdroid-android:6.1.18")
    
    // DataStore
    // 1.1+ is required for MultiProcessDataStoreFactory: settings are written by the UI
    // process and read by the :scanning process (see data/MultiProcessDataStore.kt).
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    // okio is used directly by the multi-process Preferences serializer adapter.
    implementation("com.squareup.okio:okio:3.6.0")
    
    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.7.3")
    
    // JSON
    implementation("com.google.code.gson:gson:2.10.1")

    // WorkManager for periodic background tasks
    implementation("androidx.work:work-runtime-ktx:2.9.0")
    implementation("androidx.hilt:hilt-work:1.1.0")
    ksp("androidx.hilt:hilt-compiler:1.1.0")

    // Guava for ListenableFuture (needed by WorkManager awaits)
    implementation("com.google.guava:guava:32.1.3-android")

    // OkHttp for HTTP downloads with TLS support
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-tls:4.12.0")

    // USB Serial for Flipper Zero USB CDC communication
    implementation("com.github.mik3y:usb-serial-for-android:3.7.0")

    // Security - Encrypted SharedPreferences for storing DB passphrase
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // Biometric authentication
    implementation("androidx.biometric:biometric:1.1.0")

    // Android Auto - Car App Library (optional)
    implementation("androidx.car.app:app:1.4.0")

    // Google AI - On-device inference (LOCAL ONLY - no cloud API)
    // LiteRT for GGUF model inference
    implementation("com.google.ai.edge.litert:litert:1.0.1")
    implementation("com.google.ai.edge.litert:litert-gpu:1.0.1")
    implementation("com.google.ai.edge.litert:litert-support:1.0.1")

    // MediaPipe LLM Inference for GGUF models on-device
    // 0.10.24 has fixes for DetokenizerCalculator native crash (RET_CHECK id >= 0)
    implementation("com.google.mediapipe:tasks-genai:0.10.24")

    // LiteRT-LM runtime for .litertlm models, behind a Java bridge (runtime-only for :app;
    // see litertlm-bridge/build.gradle.kts for why)
    implementation(project(":litertlm-bridge"))

    // ML Kit GenAI Prompt API for Gemini Nano on-device inference (Alpha)
    // This provides access to the on-device Gemini Nano model via AICore
    // Requires Pixel 8+ or compatible device with Android 14+
    // Note: Alpha API - not subject to SLA or deprecation policy
    implementation("com.google.mlkit:genai-prompt:1.0.0-alpha1")
    
    // Testing - Unit Tests
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.mockito:mockito-core:5.8.0")
    testImplementation("org.mockito.kotlin:mockito-kotlin:5.2.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    testImplementation("app.cash.turbine:turbine:1.0.0")
    testImplementation("androidx.arch.core:core-testing:2.2.0")
    testImplementation("io.mockk:mockk:1.13.8")
    
    // Testing - Instrumented Tests
    androidTestImplementation("androidx.room:room-testing:2.7.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test:rules:1.5.0")
    androidTestImplementation("io.mockk:mockk-android:1.13.8")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    androidTestImplementation("app.cash.turbine:turbine:1.0.0")

    // Hilt Testing
    androidTestImplementation("com.google.dagger:hilt-android-testing:2.58")
    kspAndroidTest("com.google.dagger:hilt-android-compiler:2.58")
    
    // Debug implementations
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// ================================================================
// OUI Database Update Task
// ================================================================

/**
 * Task to download/refresh the IEEE OUI database CSV for bundled assets.
 *
 * Run explicitly: ./gradlew updateOuiDatabase  (or: make update-oui), then review and commit
 * the changed src/main/assets/oui.csv. It is NOT run automatically by any build, so release
 * builds use the reviewed, checked-in asset and `-x updateOuiDatabase` is a harmless no-op.
 *
 * The download goes to a temporary file and only replaces the asset after it passes sanity
 * checks (IEEE header, minimum size, minimum number of well-formed MA-L/MA-M/MA-S rows). On any
 * failure the existing asset is left untouched and the task fails.
 */
tasks.register("updateOuiDatabase") {
    group = "assets"
    description = "Downloads the latest IEEE OUI database for bundled assets (explicit task)"

    val ouiUrl = "https://standards-oui.ieee.org/oui/oui.csv"
    val assetsDir = file("src/main/assets")
    val ouiFile = file("src/main/assets/oui.csv")
    val tmpFile = file("${layout.buildDirectory.get()}/tmp/oui-download.csv")

    // The current IEEE file is ~3.9 MB with ~40k rows; these floors only reject truncated
    // or error-page downloads, they are not meant to track the exact size.
    val minBytes = 1_000_000L
    val minRows = 20_000
    val expectedHeaderPrefix = "Registry,Assignment,Organization Name"
    val rowPattern = Regex("^MA-[LMS],[0-9A-Fa-f]{6,9},")

    doLast {
        tmpFile.parentFile.mkdirs()
        tmpFile.delete()

        println("Downloading OUI database from $ouiUrl ...")
        try {
            val connection = uri(ouiUrl).toURL().openConnection() as javax.net.ssl.HttpsURLConnection
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "text/csv")
            connection.setRequestProperty("User-Agent", "FlockYou-Build/1.0")
            connection.connectTimeout = 30000
            connection.readTimeout = 60000
            try {
                if (connection.responseCode != 200) {
                    throw GradleException("HTTP ${connection.responseCode}")
                }
                connection.inputStream.use { input ->
                    tmpFile.outputStream().use { output -> input.copyTo(output) }
                }
            } finally {
                connection.disconnect()
            }

            val size = tmpFile.length()
            if (size < minBytes) {
                throw GradleException("download too small ($size bytes, expected >= $minBytes)")
            }
            val lines = tmpFile.readLines()
            val header = lines.firstOrNull()?.removePrefix("\uFEFF").orEmpty()
            if (!header.startsWith(expectedHeaderPrefix)) {
                throw GradleException("unexpected CSV header: '${header.take(80)}'")
            }
            val rows = lines.count { rowPattern.containsMatchIn(it) }
            if (rows < minRows) {
                throw GradleException("only $rows OUI rows (expected >= $minRows)")
            }

            assetsDir.mkdirs()
            tmpFile.copyTo(ouiFile, overwrite = true)
            tmpFile.delete()
            println("Updated ${ouiFile.path}: ${size / 1024} KB, $rows OUI rows. Review and commit it.")
        } catch (e: Exception) {
            tmpFile.delete()
            throw GradleException(
                "OUI database update failed (${e.message}); existing ${ouiFile.path} left unchanged", e
            )
        }
    }
}

// ================================================================
// Law-enforcement aircraft list (ADS-B)
// ================================================================

/**
 * Rebuilds src/main/assets/le_aircraft.csv, the built-in list of aircraft registered to US
 * law-enforcement agencies (docs/ADSB_RECEIVER.md, "Law-enforcement registry"), and from the
 * same download src/main/assets/faa_airframes.bin, the registry of every US aircraft with a
 * Mode S code (scripts/faa_airframes.py; docs/ADSB_RECEIVER.md, "Airframe registry").
 *
 * Run explicitly: ./gradlew updateLeAircraftDatabase  (or: make update-le-aircraft), then
 * review the match counts it prints and commit the changed asset. Like updateOuiDatabase it is
 * not part of any build; the app itself never downloads anything.
 *
 * Downloads the FAA Releasable Aircraft Database (public domain, about 70 MB) to build/tmp and
 * runs scripts/le_aircraft.py (Python 3, standard library) over it, which writes the asset
 * with the source URL, the download date and the zip's SHA-256 in its header. The FAA's CDN
 * refused requests without a User-Agent or with a browser-like one (403) and accepted a plain
 * tool name (December 2026). On any failure the existing asset is left untouched.
 */
tasks.register("updateLeAircraftDatabase") {
    group = "assets"
    description = "Rebuilds the bundled law-enforcement aircraft list from the FAA registry (explicit task)"

    val faaUrl = "https://registry.faa.gov/database/ReleasableAircraft.zip"
    val script = file("${rootDir}/scripts/le_aircraft.py")
    val assetFile = file("src/main/assets/le_aircraft.csv")
    val tmpDir = file("${layout.buildDirectory.get()}/tmp/le-aircraft")
    val zipFile = File(tmpDir, "ReleasableAircraft.zip")
    val tmpAsset = File(tmpDir, "le_aircraft.csv")
    // Second source: plane-alert-db (Open Database License), see scripts/le_aircraft_community.py
    val communityUrl = "https://raw.githubusercontent.com/sdr-enthusiasts/plane-alert-db/main/plane-alert-db.csv"
    val communityScript = file("${rootDir}/scripts/le_aircraft_community.py")
    val communityAssetFile = file("src/main/assets/le_aircraft_community.csv")
    val communityCsv = File(tmpDir, "plane-alert-db.csv")
    val tmpCommunityAsset = File(tmpDir, "le_aircraft_community.csv")
    // Third output: every US aircraft with a Mode S code, see scripts/faa_airframes.py
    val airframeScript = file("${rootDir}/scripts/faa_airframes.py")
    val airframeAssetFile = file("src/main/assets/faa_airframes.bin")
    val tmpAirframeAsset = File(tmpDir, "faa_airframes.bin")
    // The December 2026 file is about 70 MB; this floor only rejects error pages and truncation
    val minBytes = 20_000_000L

    doLast {
        tmpDir.mkdirs()
        zipFile.delete()
        tmpAsset.delete()
        println("Downloading the FAA aircraft registry from $faaUrl ...")
        try {
            val connection = uri(faaUrl).toURL().openConnection() as javax.net.ssl.HttpsURLConnection
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", "dataset-download/1.0")
            connection.connectTimeout = 30000
            connection.readTimeout = 120000
            try {
                if (connection.responseCode != 200) throw GradleException("HTTP ${connection.responseCode}")
                connection.inputStream.use { input -> zipFile.outputStream().use { input.copyTo(it) } }
            } finally {
                connection.disconnect()
            }
            val size = zipFile.length()
            if (size < minBytes) throw GradleException("download too small ($size bytes, expected >= $minBytes)")
            val magic = zipFile.inputStream().use { it.readNBytes(2) }
            if (!(magic.size == 2 && magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte())) {
                throw GradleException("download is not a zip file")
            }

            val process = ProcessBuilder(
                "python3", "-I", script.absolutePath,
                "--zip", zipFile.absolutePath, "--out", tmpAsset.absolutePath, "--stats"
            ).redirectErrorStream(true).start()
            process.inputStream.bufferedReader().forEachLine { println(it) }
            if (process.waitFor() != 0) throw GradleException("le_aircraft.py failed (exit ${process.exitValue()})")

            // The community part (plane-alert-db, ODbL): checked against the FAA file just downloaded
            println("Downloading plane-alert-db from $communityUrl ...")
            val communityConnection = uri(communityUrl).toURL().openConnection() as javax.net.ssl.HttpsURLConnection
            communityConnection.setRequestProperty("User-Agent", "dataset-download/1.0")
            communityConnection.connectTimeout = 30000
            communityConnection.readTimeout = 120000
            try {
                if (communityConnection.responseCode != 200) throw GradleException("plane-alert-db: HTTP ${communityConnection.responseCode}")
                communityConnection.inputStream.use { input -> communityCsv.outputStream().use { input.copyTo(it) } }
            } finally {
                communityConnection.disconnect()
            }
            if (communityCsv.length() < 500_000L) throw GradleException("plane-alert-db download too small (${communityCsv.length()} bytes)")
            val communityProcess = ProcessBuilder(
                "python3", "-I", communityScript.absolutePath,
                "--csv", communityCsv.absolutePath, "--faa-zip", zipFile.absolutePath, "--out", tmpCommunityAsset.absolutePath
            ).redirectErrorStream(true).start()
            communityProcess.inputStream.bufferedReader().forEachLine { println(it) }
            if (communityProcess.waitFor() != 0) {
                throw GradleException("le_aircraft_community.py failed (exit ${communityProcess.exitValue()})")
            }

            val airframeProcess = ProcessBuilder(
                "python3", "-I", airframeScript.absolutePath,
                "--zip", zipFile.absolutePath, "--out", tmpAirframeAsset.absolutePath
            ).redirectErrorStream(true).start()
            airframeProcess.inputStream.bufferedReader().forEachLine { println(it) }
            if (airframeProcess.waitFor() != 0) throw GradleException("faa_airframes.py failed (exit ${airframeProcess.exitValue()})")

            tmpAsset.copyTo(assetFile, overwrite = true)
            tmpCommunityAsset.copyTo(communityAssetFile, overwrite = true)
            tmpAirframeAsset.copyTo(airframeAssetFile, overwrite = true)
            println("Updated ${airframeAssetFile.path} (${airframeAssetFile.length() / 1024} KB).")
            println("Updated ${assetFile.path} (${assetFile.length() / 1024} KB) and ${communityAssetFile.path} " +
                "(${communityAssetFile.length() / 1024} KB). Review the counts above and commit them.")
        } catch (e: Exception) {
            throw GradleException(
                "Law-enforcement aircraft update failed (${e.message}); existing ${assetFile.path} left unchanged", e
            )
        } finally {
            zipFile.delete()
            tmpAsset.delete()
            communityCsv.delete()
            tmpCommunityAsset.delete()
            tmpAirframeAsset.delete()
        }
    }
}

// ================================================================
// Flipper Zero FAP Build Tasks
// ================================================================

/**
 * Configuration for Flipper Zero FAP building.
 * The FAP (Flipper Application Package) is built using the ufbt tool.
 *
 * Prerequisites:
 * - ufbt installed: pip install ufbt
 * - FLIPPER_FIRMWARE_PATH environment variable (optional)
 *
 * Set SKIP_FLIPPER_BUILD=true to skip Flipper-related tasks (e.g., in CI).
 */
val flipperAppDir = file("${rootDir}/flipper_app/flock_bridge")
val flipperBuildDir = layout.buildDirectory.dir("flipper").get().asFile
val fapOutputName = "flock_bridge.fap"

// Check if Flipper build should be skipped (e.g., in CI without ufbt)
val skipFlipperBuild = System.getenv("SKIP_FLIPPER_BUILD")?.toBoolean() == true ||
    project.findProperty("skipFlipperBuild")?.toString()?.toBoolean() == true

// Check if ufbt is available (cached result)
val ufbtAvailable: Boolean by lazy {
    if (skipFlipperBuild) {
        println("Flipper build skipped via SKIP_FLIPPER_BUILD")
        false
    } else {
        try {
            val process = ProcessBuilder("ufbt", "--version")
                .redirectErrorStream(true)
                .start()
            val exitCode = process.waitFor()
            exitCode == 0
        } catch (e: Exception) {
            false
        }
    }
}

/**
 * Check if ufbt (micro Flipper Build Tool) is available.
 */
tasks.register("checkUfbt") {
    group = "flipper"
    description = "Check if ufbt is installed"

    doLast {
        if (skipFlipperBuild) {
            println("Flipper build skipped via SKIP_FLIPPER_BUILD environment variable")
            return@doLast
        }
        if (!ufbtAvailable) {
            println("WARNING: ufbt not available. Flipper FAP will not be built.")
            println("Install with: pip install ufbt")
            return@doLast
        }
        println("ufbt found")
    }
}

/**
 * Build the Flipper FAP using ufbt.
 * Run: ./gradlew buildFlipperFap
 */
tasks.register("buildFlipperFap") {
    group = "flipper"
    description = "Build the Flock Bridge FAP for Flipper Zero"
    dependsOn("checkUfbt")

    inputs.dir(flipperAppDir)
    outputs.file(file("${flipperBuildDir}/${fapOutputName}"))

    onlyIf { ufbtAvailable }

    doLast {
        // Create build directory
        flipperBuildDir.mkdirs()
        // A stale file in dist/ must not be taken for this build's output
        delete(file("${flipperAppDir}/dist"))

        println("Building Flock Bridge FAP...")
        println("Source: ${flipperAppDir.absolutePath}")

        exec {
            workingDir = flipperAppDir
            // Plain "ufbt" builds the app and puts the .fap in dist/, as the Flipper CI
            // workflow does. The "fap_flock_bridge" target used here before built it in
            // ~/.ufbt/build only, so the copy below found nothing.
            commandLine("ufbt")
        }

        // Copy the built FAP to our build directory
        val distDir = file("${flipperAppDir}/dist")
        val builtFap = fileTree(distDir).matching {
            include("**/*.fap")
        }.singleFile

        copy {
            from(builtFap)
            into(flipperBuildDir)
            rename { fapOutputName }
        }

        println("FAP built successfully: ${flipperBuildDir}/${fapOutputName}")
    }
}

/**
 * Clean Flipper build artifacts.
 */
tasks.register("cleanFlipperFap") {
    group = "flipper"
    description = "Clean Flipper FAP build artifacts"

    doLast {
        if (ufbtAvailable) {
            exec {
                workingDir = flipperAppDir
                commandLine("ufbt", "clean")
                isIgnoreExitValue = true
            }
        }
        delete(flipperBuildDir)
        println("Flipper build artifacts cleaned")
    }
}

/**
 * Copy the FAP to Android assets for bundling with the app.
 * This allows the Android app to install the FAP to connected Flipper devices.
 */
tasks.register("bundleFlipperFap") {
    group = "flipper"
    description = "Bundle the FAP in Android assets for in-app installation"
    dependsOn("buildFlipperFap")

    val assetsFlipperDir = file("src/main/assets/flipper")
    val targetFap = file("${assetsFlipperDir}/${fapOutputName}")

    onlyIf { ufbtAvailable }

    inputs.file(file("${flipperBuildDir}/${fapOutputName}"))
    outputs.file(targetFap)

    doLast {
        assetsFlipperDir.mkdirs()

        copy {
            from(file("${flipperBuildDir}/${fapOutputName}"))
            into(assetsFlipperDir)
        }

        // Also copy the ESP32 firmware for in-app flashing
        val esp32FirmwareDir = file("${rootDir}/flipper_app/esp32_firmware")
        if (esp32FirmwareDir.exists()) {
            copy {
                from(esp32FirmwareDir)
                into(file("${assetsFlipperDir}/esp32"))
                include("*.ino", "*.h", "*.cpp")
            }
            println("ESP32 firmware copied to assets")
        }

        println("FAP bundled in assets: ${targetFap.absolutePath}")
        println("Size: ${targetFap.length() / 1024} KB")
    }
}

/**
 * Install FAP to connected Flipper via qFlipper CLI.
 * Requires qFlipper to be installed with CLI tools.
 */
tasks.register("installFlipperFap") {
    group = "flipper"
    description = "Install FAP to connected Flipper Zero via USB"
    dependsOn("buildFlipperFap")

    onlyIf { ufbtAvailable }

    doLast {
        val fapFile = file("${flipperBuildDir}/${fapOutputName}")

        println("Installing FAP to Flipper Zero...")

        // Try using qFlipper CLI
        try {
            exec {
                commandLine(
                    "qFlipper-cli",
                    "storage", "write",
                    fapFile.absolutePath,
                    "/ext/apps/Tools/${fapOutputName}"
                )
            }
            println("FAP installed successfully!")
            println("Location: /ext/apps/Tools/${fapOutputName}")
        } catch (e: Exception) {
            // Try ufbt's built-in launch feature
            println("qFlipper CLI not found, trying ufbt...")
            exec {
                workingDir = flipperAppDir
                commandLine("ufbt", "launch")
            }
        }
    }
}

/**
 * Full Flipper workflow: build, bundle, and optionally install.
 */
tasks.register("prepareFlipperFap") {
    group = "flipper"
    description = "Build and bundle the FAP for distribution"
    dependsOn("bundleFlipperFap")

    onlyIf { ufbtAvailable }

    doLast {
        println("")
        println("=== Flipper FAP Ready ===")
        println("FAP file: ${flipperBuildDir}/${fapOutputName}")
        println("Bundled in: src/main/assets/flipper/${fapOutputName}")
        println("")
        println("To install manually:")
        println("  1. Connect Flipper Zero via USB")
        println("  2. Run: ./gradlew installFlipperFap")
        println("")
        println("Or use the in-app Flipper installer")
    }
}

// Automatically bundle FAP for release builds (must run before any task that reads assets)
afterEvaluate {
    tasks.matching { task ->
        task.name.contains("Release") && (
            task.name.startsWith("merge") && task.name.endsWith("Assets") ||
            task.name.contains("Lint") ||
            task.name.contains("Assets") ||
            task.name.startsWith("process") && task.name.endsWith("Resources")
        )
    }.configureEach {
        dependsOn("bundleFlipperFap")
    }
}

// ================================================================
// OEM System Integration Tasks
// ================================================================

/**
 * Render one of the system/ XML templates for the configured package name.
 * The templates are the checked-in files for the default package (com.flockyou), so the
 * permission lists exist in exactly one place.
 */
fun renderOemSystemTemplate(template: File, packageName: String): String {
    if (!template.exists()) {
        throw GradleException("OEM system template not found: ${template.absolutePath}")
    }
    val text = template.readText()
    val marker = "package=\"$defaultPackageName\""
    if (!text.contains(marker)) {
        throw GradleException("${template.name} has no $marker attribute to substitute")
    }
    return text.replace(marker, "package=\"$packageName\"")
}

/**
 * Generate privapp-permissions XML file dynamically based on the configured application ID.
 * This is required for OEM partners who use custom package names.
 *
 * Run manually: ./gradlew generatePrivappPermissions
 * Runs automatically before OEM release builds.
 *
 * Output: build/generated/oem/privapp-permissions-<package>.xml
 */
tasks.register("generatePrivappPermissions") {
    group = "oem"
    description = "Generate privapp-permissions XML with the configured OEM package name"

    val templateFile = file("${rootDir}/system/privapp-permissions-flockyou.xml")
    val outputFile = file("${layout.buildDirectory.get()}/generated/oem/privapp-permissions-${oemPackageName.replace(".", "-")}.xml")

    inputs.property("packageName", oemPackageName)
    inputs.file(templateFile)
    outputs.file(outputFile)

    doLast {
        // Create output directory
        outputFile.parentFile.mkdirs()

        // Templated from system/privapp-permissions-flockyou.xml so the permission list is
        // maintained in one place (the hand-written copy here had drifted from the manifest).
        outputFile.writeText(renderOemSystemTemplate(templateFile, oemPackageName))

        println("Generated privapp-permissions XML:")
        println("  Package: $oemPackageName")
        println("  Output: ${outputFile.absolutePath}")

        // Also update the source file if using a custom package name
        if (oemPackageName != defaultPackageName) {
            println("")
            println("NOTE: Copy this file to your system integration:")
            println("  cp ${outputFile.absolutePath} /path/to/aosp/vendor/flockyou/privapp-permissions-flockyou.xml")
        }
    }
}

/**
 * Generate default-permissions XML file dynamically based on the configured application ID.
 * This pre-grants runtime permissions on first boot.
 *
 * Run manually: ./gradlew generateDefaultPermissions
 * Runs automatically before OEM release builds.
 */
tasks.register("generateDefaultPermissions") {
    group = "oem"
    description = "Generate default-permissions XML with the configured OEM package name"

    val templateFile = file("${rootDir}/system/default-permissions-flockyou.xml")
    val outputFile = file("${layout.buildDirectory.get()}/generated/oem/default-permissions-${oemPackageName.replace(".", "-")}.xml")

    inputs.property("packageName", oemPackageName)
    inputs.property("ultrasonicEnabled", oemFeatureUltrasonicEnabled)
    inputs.file(templateFile)
    outputs.file(outputFile)

    doLast {
        outputFile.parentFile.mkdirs()

        // Templated from system/default-permissions-flockyou.xml (includes RECORD_AUDIO).
        var xml = renderOemSystemTemplate(templateFile, oemPackageName)
        if (!oemFeatureUltrasonicEnabled) {
            // No ultrasonic detection in this build: do not pre-grant the microphone.
            xml = xml.lines()
                .filterNot { it.contains("name=\"android.permission.RECORD_AUDIO\"") }
                .joinToString("\n")
        }
        outputFile.writeText(xml)

        println("Generated default-permissions XML:")
        println("  Package: $oemPackageName")
        println("  Output: ${outputFile.absolutePath}")
    }
}

/**
 * Generate the sysconfig XML (Doze / App Standby exemption) for the configured application ID.
 *
 * Output: build/generated/oem/sysconfig-<package>.xml
 */
tasks.register("generateSysconfig") {
    group = "oem"
    description = "Generate sysconfig XML (allow-in-power-save) with the configured OEM package name"

    val templateFile = file("${rootDir}/system/sysconfig-flockyou.xml")
    val outputFile = file("${layout.buildDirectory.get()}/generated/oem/sysconfig-${oemPackageName.replace(".", "-")}.xml")

    inputs.property("packageName", oemPackageName)
    inputs.file(templateFile)
    outputs.file(outputFile)

    doLast {
        outputFile.parentFile.mkdirs()
        outputFile.writeText(renderOemSystemTemplate(templateFile, oemPackageName))

        println("Generated sysconfig XML:")
        println("  Package: $oemPackageName")
        println("  Output: ${outputFile.absolutePath}")
    }
}

/**
 * Generate all OEM system integration files.
 * This creates the necessary XML files and also generates a setup script.
 *
 * Run: ./gradlew generateOemSystemFiles
 */
tasks.register("generateOemSystemFiles") {
    group = "oem"
    description = "Generate all system integration files for OEM deployment"
    dependsOn("generatePrivappPermissions", "generateDefaultPermissions", "generateSysconfig")

    val outputDir = file("${layout.buildDirectory.get()}/generated/oem")
    val scriptFile = file("${outputDir}/setup-oem-integration.sh")

    doLast {
        // Generate a setup script for OEM partners
        val scriptContent = """#!/bin/bash
# OEM System Integration Setup Script
# Generated by: ./gradlew generateOemSystemFiles
#
# Package Name: $oemPackageName
#
# This script copies the generated files to the appropriate locations
# for AOSP/ROM integration.

set -e

SCRIPT_DIR="${'$'}(cd "${'$'}(dirname "${'$'}{BASH_SOURCE[0]}")" && pwd)"
PACKAGE_NAME="$oemPackageName"

echo "=========================================="
echo "OEM System Integration for: ${'$'}PACKAGE_NAME"
echo "=========================================="
echo ""

# Check if AOSP root is provided
if [ -z "${'$'}1" ]; then
    echo "Usage: ${'$'}0 <aosp-root> [vendor-path]"
    echo ""
    echo "Arguments:"
    echo "  aosp-root    - Path to AOSP source tree"
    echo "  vendor-path  - Optional: vendor directory name (default: flockyou)"
    echo ""
    echo "Example:"
    echo "  ${'$'}0 /path/to/aosp flockyou"
    echo "  ${'$'}0 /path/to/grapheneos partner_security"
    exit 1
fi

AOSP_ROOT="${'$'}1"
VENDOR_PATH="${'$'}{2:-flockyou}"
TARGET_DIR="${'$'}AOSP_ROOT/vendor/${'$'}VENDOR_PATH"

echo "AOSP Root: ${'$'}AOSP_ROOT"
echo "Target: ${'$'}TARGET_DIR"
echo ""

# Create target directory
mkdir -p "${'$'}TARGET_DIR"

# Copy XML files
echo "Copying permission files..."
cp "${'$'}SCRIPT_DIR/privapp-permissions-${oemPackageName.replace(".", "-")}.xml" "${'$'}TARGET_DIR/privapp-permissions-flockyou.xml"
cp "${'$'}SCRIPT_DIR/default-permissions-${oemPackageName.replace(".", "-")}.xml" "${'$'}TARGET_DIR/default-permissions-flockyou.xml"
cp "${'$'}SCRIPT_DIR/sysconfig-${oemPackageName.replace(".", "-")}.xml" "${'$'}TARGET_DIR/sysconfig-flockyou.xml"

echo ""
echo "Files copied successfully!"
echo ""
echo "Next steps:"
echo "1. Copy the OEM APK to: ${'$'}TARGET_DIR/FlockYou.apk"
echo "   (the unsigned app-oem-release-unsigned.apk: with certificate \"platform\" in Android.bp"
echo "   the ROM build signs it. Only with presigned: true must it already be signed.)"
echo "2. Update Android.bp/Android.mk in ${'$'}TARGET_DIR if needed"
echo "3. Add 'FlockYou' to PRODUCT_PACKAGES in your device.mk"
echo "4. Build your ROM"
echo ""
echo "Not covered by these files (device-specific, done in the device's vendor tree):"
echo "- Shannon modem diagnostics: SELinux type and rules for /dev/umts_dm0 and node"
echo "  mode 0666. See oem/SHANNON_INTEGRATION.md. Without it the app reports"
echo "  'Access denied' for modem diagnostics; everything else works."
echo "- WiFi monitor mode: the image's sniffer daemon and socket."
echo "  See docs/WIFI_MONITOR_DAEMON.md."
"""
        scriptFile.writeText(scriptContent)
        scriptFile.setExecutable(true)

        println("")
        println("=== OEM System Files Generated ===")
        println("Output directory: ${outputDir.absolutePath}")
        println("")
        println("Files:")
        println("  - privapp-permissions-${oemPackageName.replace(".", "-")}.xml")
        println("  - default-permissions-${oemPackageName.replace(".", "-")}.xml")
        println("  - sysconfig-${oemPackageName.replace(".", "-")}.xml")
        println("  - setup-oem-integration.sh")
        println("")
        println("Run the setup script:")
        println("  ${scriptFile.absolutePath} /path/to/aosp [vendor-name]")
    }
}

// Hook OEM file generation into OEM release builds
tasks.matching { it.name == "assembleOemRelease" }.configureEach {
    dependsOn("generateOemSystemFiles")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
