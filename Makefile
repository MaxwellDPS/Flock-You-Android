# Flock You Android - Makefile
# ============================

.PHONY: help build build-debug build-release clean test lint \
        sideload sideload-release install uninstall \
        system-debug system-release oem-debug oem-release \
        logcat devices update-oui update-le-aircraft flipper-fap design-tokens design-check design-artifact \
        baseline-profile benchmark compose-reports

# Default target
.DEFAULT_GOAL := help

# Configuration
GRADLE := ./gradlew
ADB := adb
PACKAGE := com.flockyou
PACKAGE_DEBUG := com.flockyou.debug

# APK paths
APK_SIDELOAD_DEBUG := app/build/outputs/apk/sideload/debug/app-sideload-debug.apk
# Release APKs are signed only when FLOCKYOU_RELEASE_STORE_FILE / _STORE_PASSWORD /
# _KEY_ALIAS / _KEY_PASSWORD are set in the environment (see app/build.gradle.kts).
# Otherwise Gradle writes app-<flavor>-release-unsigned.apk, which cannot be installed.
APK_SIDELOAD_RELEASE := app/build/outputs/apk/sideload/release/app-sideload-release.apk
APK_SIDELOAD_RELEASE_UNSIGNED := app/build/outputs/apk/sideload/release/app-sideload-release-unsigned.apk
APK_SYSTEM_DEBUG := app/build/outputs/apk/system/debug/app-system-debug.apk
APK_SYSTEM_RELEASE := app/build/outputs/apk/system/release/app-system-release.apk
APK_OEM_DEBUG := app/build/outputs/apk/oem/debug/app-oem-debug.apk
APK_OEM_RELEASE := app/build/outputs/apk/oem/release/app-oem-release.apk

# ============================================================================
# Help
# ============================================================================

help:
	@echo "Flock You Android - Build & Install Commands"
	@echo "============================================="
	@echo ""
	@echo "Build Commands:"
	@echo "  make build            Build sideload debug APK (default)"
	@echo "  make build-debug      Build sideload debug APK"
	@echo "  make build-release    Build sideload release APK (unsigned unless FLOCKYOU_RELEASE_* env vars are set)"
	@echo "  make system-debug     Build system debug APK"
	@echo "  make system-release   Build system release APK"
	@echo "  make oem-debug        Build OEM debug APK"
	@echo "  make oem-release      Build OEM release APK (always unsigned; sign with the platform key)"
	@echo "  make build-all        Build all variants"
	@echo ""
	@echo "Install Commands:"
	@echo "  make sideload         Build and install sideload debug APK via ADB"
	@echo "  make sideload-release Build and install sideload release APK via ADB"
	@echo "  make install          Alias for sideload"
	@echo "  make uninstall        Uninstall the app from connected device"
	@echo ""
	@echo "Development:"
	@echo "  make clean            Clean build artifacts"
	@echo "  make test             Run unit tests"
	@echo "  make lint             Run lint checks"
	@echo "  make design-tokens    Regenerate Kotlin/CSS/preview cards from design-system/tokens/tokens.json"
	@echo "  make design-check     Fail if the design system has drifted from tokens.json"
	@echo "  make design-artifact  Build the claude.ai Design System page files into build/design-system-artifact"
	@echo "  make compose-reports  Compose compiler stability reports/metrics into app/build/compose_compiler"
	@echo "  make logcat           Show app logs (filtered)"
	@echo "  make devices          List connected ADB devices"
	@echo ""
	@echo "Performance (need a connected device or emulator, API 28+):"
	@echo "  make baseline-profile Generate the Baseline Profile into app/src/main/generated/baselineProfiles"
	@echo "  make benchmark        Run the Macrobenchmarks (cold start, Detections scroll, Map pan)"
	@echo ""
	@echo "Utilities:"
	@echo "  make update-oui       Update IEEE OUI database"
	@echo "  make update-le-aircraft  Rebuild the law-enforcement aircraft list (FAA registry)"
	@echo "  make flipper-fap      Build Flipper Zero FAP"
	@echo ""

# ============================================================================
# Build Commands
# ============================================================================

build: build-debug

build-debug:
	$(GRADLE) assembleSideloadDebug

build-release:
	$(GRADLE) assembleSideloadRelease

system-debug:
	$(GRADLE) assembleSystemDebug

system-release:
	$(GRADLE) assembleSystemRelease

oem-debug:
	$(GRADLE) assembleOemDebug

oem-release:
	$(GRADLE) assembleOemRelease

build-all:
	$(GRADLE) assemble

# ============================================================================
# Install Commands
# ============================================================================

sideload: build-debug
	@echo "Installing sideload debug APK..."
	$(ADB) install -r $(APK_SIDELOAD_DEBUG)
	@echo "Installed successfully. Launching app..."
	$(ADB) shell am start -n $(PACKAGE_DEBUG)/com.flockyou.MainActivity

sideload-release: build-release
	@if [ -f "$(APK_SIDELOAD_RELEASE)" ] && \
	    { [ ! -f "$(APK_SIDELOAD_RELEASE_UNSIGNED)" ] || [ "$(APK_SIDELOAD_RELEASE)" -nt "$(APK_SIDELOAD_RELEASE_UNSIGNED)" ]; }; then \
		echo "Installing signed sideload release APK..."; \
	else \
		echo "ERROR: the sideload release APK was built UNSIGNED ($(APK_SIDELOAD_RELEASE_UNSIGNED))."; \
		echo "Set FLOCKYOU_RELEASE_STORE_FILE, FLOCKYOU_RELEASE_STORE_PASSWORD,"; \
		echo "FLOCKYOU_RELEASE_KEY_ALIAS and FLOCKYOU_RELEASE_KEY_PASSWORD and run again,"; \
		echo "or sign it yourself with apksigner."; \
		exit 1; \
	fi
	$(ADB) install -r $(APK_SIDELOAD_RELEASE)
	@echo "Installed successfully. Launching app..."
	$(ADB) shell am start -n $(PACKAGE)/com.flockyou.MainActivity

install: sideload

uninstall:
	-$(ADB) uninstall $(PACKAGE_DEBUG)
	-$(ADB) uninstall $(PACKAGE)

# ============================================================================
# Testing & Quality
# ============================================================================

test:
	$(GRADLE) test

lint:
	$(GRADLE) lint

check: lint test

# Design system: regenerate / verify everything derived from design-system/tokens/tokens.json
design-tokens:
	python3 scripts/design_tokens.py

design-check:
	python3 scripts/design_tokens.py --check

# File tree of the Design System page on claude.ai (see design-system/README.md, "Publishing to Claude")
design-artifact:
	python3 scripts/design_system_artifact.py --out build/design-system-artifact

# ============================================================================
# Performance: Baseline Profile, Macrobenchmarks, Compose compiler reports
# ============================================================================

# Needs a device/emulator (API 28+). Benchmarks the sideload flavor's nonMinifiedRelease build
# and writes app/src/main/generated/baselineProfiles (used by all flavors); review and commit it.
baseline-profile:
	$(GRADLE) :app:generateBaselineProfile

# Needs a device (frame timing targets, under 5% janky frames, are only meaningful on a physical
# device). Runs only the Macrobenchmark tests, not the profile generator. Results land in
# baselineprofile/build/outputs/connected_android_test_additional_output/.
benchmark:
	$(GRADLE) :baselineprofile:connectedBenchmarkReleaseAndroidTest \
		-Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=Macrobenchmark

# No device needed. Release variant: debug reports are misleading.
compose-reports:
	$(GRADLE) :app:compileSideloadReleaseKotlin -PcomposeCompilerReports=true
	@echo "Reports: app/build/compose_compiler/"

# ============================================================================
# Cleanup
# ============================================================================

clean:
	$(GRADLE) clean

# ============================================================================
# Development Utilities
# ============================================================================

devices:
	$(ADB) devices -l

logcat:
	$(ADB) logcat -v time | grep -E "(FlockYou|$(PACKAGE))"

logcat-all:
	$(ADB) logcat -v time *:V

# ============================================================================
# Asset & Build Tasks
# ============================================================================

update-oui:
	$(GRADLE) updateOuiDatabase

update-le-aircraft:
	$(GRADLE) updateLeAircraftDatabase

flipper-fap:
	$(GRADLE) prepareFlipperFap

flipper-install:
	$(GRADLE) installFlipperFap
