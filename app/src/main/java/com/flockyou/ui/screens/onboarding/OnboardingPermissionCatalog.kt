package com.flockyou.ui.screens.onboarding

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.ui.components.toColor
import com.flockyou.ui.screens.OnboardingStep

/*
 * Content of the onboarding steps, keyed by [OnboardingStep]:
 * - plain-language copy for the step layout (headline, body, button label, icon, hue, bullets);
 * - the detection methods each permission enables, moved verbatim from the old permission wizard
 *   (every method with every field), shown under "What this lets Flock You detect".
 */

/**
 * Information about a detection method enabled by a permission.
 */
data class DetectionMethodInfo(
    val name: String,
    val description: String,
    val devicesDetected: List<String>,
    val historyInfo: String,
    val nearbyInfo: String,
    val evidenceCollected: List<String>
)

/** Plain-language copy of one onboarding step. */
internal data class OnboardingStepCopy(
    /** Short name, e.g. for the essentials list and the welcome summary. */
    val title: String,
    val headline: String,
    val body: String,
    val allowLabel: String,
    val icon: ImageVector,
    val bullets: List<String>
)

/** The three check bullets of the design, used by every sensor step. */
internal val DefaultOnboardingBullets: List<String> = listOf(
    "Scans stay on this phone. Nothing is uploaded.",
    "Flock You never connects to the devices it sees.",
    "You can turn this sensor off later in Settings."
)

private val NotificationBullets: List<String> = listOf(
    "Alerts are created on this phone. Nothing is uploaded.",
    "Flock You never connects to the devices it sees.",
    "You can change which alerts you get later in Settings."
)

internal fun OnboardingStep.stepCopy(): OnboardingStepCopy = when (this) {
    OnboardingStep.LOCATION -> OnboardingStepCopy(
        title = "Location",
        headline = "Let Flock You use your location",
        body = "Android needs location access before any app can scan for Wi-Fi and Bluetooth devices. " +
            "Flock You also saves where each detection happened, so it can tell when a device follows you.",
        allowLabel = "Allow location",
        icon = Icons.Filled.LocationOn,
        bullets = DefaultOnboardingBullets
    )
    OnboardingStep.BLUETOOTH -> OnboardingStepCopy(
        title = "Bluetooth",
        headline = "Let Flock You see nearby Bluetooth devices",
        body = "This is how it spots AirTags and other trackers that move with you, police body cameras, " +
            "and tools like the Flipper Zero.",
        allowLabel = "Allow Bluetooth",
        icon = Icons.Filled.Bluetooth,
        bullets = DefaultOnboardingBullets
    )
    OnboardingStep.NEARBY_WIFI -> OnboardingStepCopy(
        title = "Nearby Wi-Fi devices",
        headline = "Let Flock You see nearby Wi-Fi devices",
        body = "This finds license plate cameras, police hotspots, hidden cameras and fake access points " +
            "by the Wi-Fi signals they send.",
        allowLabel = "Allow Wi-Fi scanning",
        icon = Icons.Filled.Wifi,
        bullets = DefaultOnboardingBullets
    )
    OnboardingStep.PHONE_STATE -> OnboardingStepCopy(
        title = "Phone state",
        headline = "Let Flock You watch your cell connection",
        body = "This is how it notices fake cell towers (IMSI catchers) and forced downgrades to weak 2G " +
            "encryption. Android calls this \"Phone\" access; Flock You only reads cell network details " +
            "such as the tower, network type and signal.",
        allowLabel = "Allow phone access",
        icon = Icons.Filled.CellTower,
        bullets = DefaultOnboardingBullets
    )
    OnboardingStep.NOTIFICATIONS -> OnboardingStepCopy(
        title = "Notifications",
        headline = "Get an alert when something is found",
        body = "Flock You tells you when it detects a surveillance device or a tracker following you, " +
            "and shows that scanning is running.",
        allowLabel = "Allow notifications",
        icon = Icons.Filled.Notifications,
        bullets = NotificationBullets
    )
    OnboardingStep.BACKGROUND_LOCATION -> OnboardingStepCopy(
        title = "Background location",
        headline = "Keep scanning when the app is closed",
        body = "Android will show its location options next. Choose \"Allow all the time\" so Flock You " +
            "can keep scanning while the screen is off or another app is open.",
        allowLabel = "Allow all the time",
        icon = Icons.Filled.MyLocation,
        bullets = DefaultOnboardingBullets
    )
    OnboardingStep.MICROPHONE -> OnboardingStepCopy(
        title = "Microphone",
        headline = "Let Flock You listen for ultrasonic beacons",
        body = "Some ads, TVs and shops play inaudible tones (18-22 kHz) to link your devices and track you. " +
            "The microphone is only used to hear those tones, and the audio is analysed on this phone.",
        allowLabel = "Allow microphone",
        icon = Icons.Filled.Mic,
        bullets = DefaultOnboardingBullets
    )
}

/**
 * Accent colour of a step's icon tile: the protocol hue for sensor steps, primary otherwise.
 */
@Composable
@ReadOnlyComposable
internal fun OnboardingStep.hue(): Color = when (this) {
    OnboardingStep.BLUETOOTH -> DetectionProtocol.BLUETOOTH_LE.toColor()
    OnboardingStep.NEARBY_WIFI -> DetectionProtocol.WIFI.toColor()
    OnboardingStep.PHONE_STATE -> DetectionProtocol.CELLULAR.toColor()
    OnboardingStep.MICROPHONE -> DetectionProtocol.AUDIO.toColor()
    OnboardingStep.LOCATION,
    OnboardingStep.BACKGROUND_LOCATION,
    OnboardingStep.NOTIFICATIONS -> MaterialTheme.colorScheme.primary
}

/** Title the old wizard used for the step's permission category. */
internal fun OnboardingStep.categoryTitle(): String = when (this) {
    OnboardingStep.LOCATION -> "Location Access"
    OnboardingStep.BACKGROUND_LOCATION -> "Background Location"
    OnboardingStep.BLUETOOTH -> "Bluetooth Access"
    OnboardingStep.PHONE_STATE -> "Phone State (Cellular)"
    OnboardingStep.MICROPHONE -> "Microphone Access"
    OnboardingStep.NOTIFICATIONS -> "Notifications"
    OnboardingStep.NEARBY_WIFI -> "Nearby WiFi Devices"
}

/** The detection methods the step's permission enables (every field of the old wizard). */
internal fun OnboardingStep.detectionMethods(): List<DetectionMethodInfo> = when (this) {
    OnboardingStep.LOCATION -> locationMethods
    OnboardingStep.BACKGROUND_LOCATION -> backgroundLocationMethods
    OnboardingStep.BLUETOOTH -> bluetoothMethods
    OnboardingStep.PHONE_STATE -> phoneStateMethods
    OnboardingStep.MICROPHONE -> microphoneMethods
    OnboardingStep.NOTIFICATIONS -> notificationMethods
    OnboardingStep.NEARBY_WIFI -> nearbyWifiMethods
}

// Location Access
private val locationMethods: List<DetectionMethodInfo> = listOf(
    DetectionMethodInfo(
        name = "WiFi Network Scanning",
        description = "Scans WiFi networks to identify surveillance devices by SSID patterns and MAC addresses",
        devicesDetected = listOf(
            "Flock Safety ALPR cameras",
            "Penguin/Pigvision surveillance systems",
            "Police vehicle routers (Sierra Wireless, Cradlepoint)",
            "Hidden cameras broadcasting WiFi",
            "Rogue access points / Evil twin attacks",
            "Surveillance vans with mobile hotspots"
        ),
        historyInfo = "Each WiFi detection is stored with timestamp, location (GPS coordinates), signal strength, and how many times the device has been seen. View it on the Detections tab, sorted by date or threat level.",
        nearbyInfo = "Real-time list of all WiFi networks currently visible, with threat matches highlighted. Signal strength indicates approximate distance (stronger = closer).",
        evidenceCollected = listOf(
            "SSID (network name)",
            "MAC address with manufacturer lookup",
            "Signal strength (dBm) and estimated distance",
            "GPS location where detected",
            "Timestamp of first and last detection",
            "Number of times seen at this and other locations",
            "Matched pattern rules that triggered detection"
        )
    ),
    DetectionMethodInfo(
        name = "Bluetooth LE Scanning",
        description = "Scans for Bluetooth Low Energy devices that match surveillance equipment signatures",
        devicesDetected = listOf(
            "Flock Safety cameras (ALPR)",
            "Raven gunshot/scream detectors",
            "Axon body cameras and Signal triggers",
            "Police radio systems (Motorola APX)",
            "Emergency vehicle lightbars (Whelen, Federal Signal)",
            "Cellebrite/GrayKey forensic devices"
        ),
        historyInfo = "BLE detections logged with device name, MAC, service UUIDs, and location. Tracks if device is following you by appearing at multiple locations.",
        nearbyInfo = "Shows all BLE devices broadcasting nearby. Suspicious devices sorted to top. Tap to see detailed characteristics and threat assessment.",
        evidenceCollected = listOf(
            "Device advertised name",
            "MAC address (may be randomized)",
            "BLE Service UUIDs (identifies device capabilities)",
            "Signal strength and proximity estimate",
            "GPS location of detection",
            "For Raven: GPS data, battery status, LTE signal, upload stats (from service UUIDs)",
            "Advertisement data characteristics"
        )
    ),
    DetectionMethodInfo(
        name = "Location Correlation",
        description = "Correlates detections across time and location to identify devices following you",
        devicesDetected = listOf(
            "Any tracking device appearing at multiple locations",
            "Surveillance vehicles following your route",
            "WiFi networks that shouldn't be mobile but appear in different places"
        ),
        historyInfo = "Map view shows all detection locations. Timeline shows when devices were detected. Alerts when same device seen at 3+ locations.",
        nearbyInfo = "Current location compared against historical detections to identify following patterns.",
        evidenceCollected = listOf(
            "GPS coordinates of each detection",
            "Route/path of detections over time",
            "Time gaps between sightings",
            "Distance traveled between sightings",
            "Location clustering analysis"
        )
    )
)

// Background Location
private val backgroundLocationMethods: List<DetectionMethodInfo> = listOf(
    DetectionMethodInfo(
        name = "Background Scanning",
        description = "Keeps WiFi, Bluetooth and location-based detection running while the screen is off or another app is open",
        devicesDetected = listOf(
            "Trackers following you while the phone is in your pocket",
            "Surveillance devices passed while driving or walking"
        ),
        historyInfo = "Detections made in the background are stored with their location like any other detection.",
        nearbyInfo = "Without it, scanning results can stop updating when the app is not on screen.",
        evidenceCollected = listOf(
            "Same evidence as foreground scanning",
            "GPS location of background detections"
        )
    )
)

// Bluetooth Access
private val bluetoothMethods: List<DetectionMethodInfo> = listOf(
    DetectionMethodInfo(
        name = "BLE Device Name Matching",
        description = "Matches Bluetooth device names against known surveillance equipment patterns",
        devicesDetected = listOf(
            "Raven-XXXX (gunshot detectors)",
            "Axon Body 3/4 cameras",
            "WatchGuard body cameras",
            "Motorola APX radios",
            "Whelen/Federal Signal lightbars"
        ),
        historyInfo = "All BLE device matches logged with full device information. Search history by device name or type.",
        nearbyInfo = "Live scanning shows device names. Red highlight for known threats, yellow for suspicious patterns.",
        evidenceCollected = listOf(
            "Exact device name as broadcast",
            "Pattern rule that matched",
            "Manufacturer identification",
            "Time device has been broadcasting",
            "Signal strength variations over time"
        )
    ),
    DetectionMethodInfo(
        name = "BLE Service UUID Analysis",
        description = "Identifies devices by their Bluetooth service characteristics",
        devicesDetected = listOf(
            "Raven devices (8 known service UUIDs expose GPS, battery, network status)",
            "Axon Signal auto-activators",
            "Law enforcement radio accessories",
            "Forensic data extraction devices"
        ),
        historyInfo = "Service UUID fingerprints stored for device identification even when names change.",
        nearbyInfo = "UUID analysis runs automatically. Devices with surveillance-associated services flagged immediately.",
        evidenceCollected = listOf(
            "All service UUIDs advertised",
            "Characteristic values (if readable)",
            "For Raven: GPS coords, solar/battery %, LTE carrier, data usage, firmware version",
            "Device capability fingerprint",
            "UUID-to-manufacturer correlation"
        )
    ),
    DetectionMethodInfo(
        name = "Body Camera Trigger Detection",
        description = "Detects Axon Signal devices that auto-activate body cameras when sirens or weapons are drawn",
        devicesDetected = listOf(
            "Axon Signal Sidearm (holster trigger)",
            "Axon Signal Fleet (vehicle trigger)",
            "Axon Signal Performance (CEW trigger)",
            "Any high-frequency BLE advertisement spikes"
        ),
        historyInfo = "Trigger events logged with spike analysis. Shows correlation with nearby body cameras.",
        nearbyInfo = "Monitors advertisement rate. Alert when 20+ packets/second detected (indicates trigger activation).",
        evidenceCollected = listOf(
            "Advertisement packet rate",
            "Spike timestamps",
            "Duration of high-activity period",
            "Nearby body cameras detected simultaneously",
            "Pattern correlation with police activity"
        )
    )
)

// Phone State (Cellular)
private val phoneStateMethods: List<DetectionMethodInfo> = listOf(
    DetectionMethodInfo(
        name = "IMSI Catcher (StingRay) Detection",
        description = "Detects cell site simulators that capture phone identifiers and intercept communications",
        devicesDetected = listOf(
            "StingRay / StingRay II",
            "Hailstorm (portable StingRay)",
            "Kingfish (handheld)",
            "Crossbow (vehicle-mounted)",
            "Dirtbox (aircraft-mounted)",
            "Any rogue base station"
        ),
        historyInfo = "Cellular anomalies logged in dedicated timeline. Shows network type changes, signal anomalies, and suspicious tower behavior over time.",
        nearbyInfo = "Real-time monitoring of connected cell tower. Alerts on encryption downgrades, suspicious identifiers, or unusual signal patterns.",
        evidenceCollected = listOf(
            "Cell tower ID (CID) and Location Area Code (LAC)",
            "Network type (2G/3G/4G/5G) and changes",
            "Signal strength and sudden changes (>25dBm spike = suspicious)",
            "MCC/MNC (carrier) codes - invalid codes indicate fake tower",
            "Encryption status (2G has weak/no encryption)",
            "Tower switching frequency and pattern",
            "Trusted vs untrusted tower classification"
        )
    ),
    DetectionMethodInfo(
        name = "Encryption Downgrade Detection",
        description = "Alerts when phone is forced from 4G/5G to 2G, bypassing modern encryption",
        devicesDetected = listOf(
            "Cell site simulators forcing 2G",
            "Rogue base stations",
            "Network manipulation attacks"
        ),
        historyInfo = "All network type transitions logged. Highlights suspicious downgrades (4G→2G when 4G coverage available).",
        nearbyInfo = "Current network type displayed prominently. Warning banner when on 2G in area with known 4G/5G coverage.",
        evidenceCollected = listOf(
            "Previous network type",
            "New network type (2G = weak encryption)",
            "Time of transition",
            "Location of downgrade",
            "Whether voluntary or forced",
            "Duration on downgraded network"
        )
    ),
    DetectionMethodInfo(
        name = "Rapid Tower Switching Detection",
        description = "Detects abnormal cell tower handoff patterns indicating tracking or interception",
        devicesDetected = listOf(
            "Mobile IMSI catchers in vehicles",
            "Portable cell site simulators",
            "Aircraft-mounted surveillance (Dirtbox)"
        ),
        historyInfo = "Tower change velocity tracked. History shows normal vs anomalous switching patterns.",
        nearbyInfo = "Live counter of tower changes per minute. Alert at 5+ changes/min (stationary) or 12+ changes/min (moving).",
        evidenceCollected = listOf(
            "Tower IDs in switching sequence",
            "Time between switches",
            "User movement during switches (GPS correlation)",
            "Signal strength of each tower",
            "Geographic logic of switches",
            "Comparison to trusted tower database"
        )
    )
)

// Microphone Access
private val microphoneMethods: List<DetectionMethodInfo> = listOf(
    DetectionMethodInfo(
        name = "Ultrasonic Beacon Detection",
        description = "Detects inaudible ultrasonic signals (18-22 kHz) used for cross-device tracking",
        devicesDetected = listOf(
            "Silverpush/Alphonso TV beacons (in ads)",
            "Shopkick retail tracking beacons",
            "Cross-device tracking infrastructure",
            "Continuous surveillance audio beacons"
        ),
        historyInfo = "Ultrasonic detections logged with frequency analysis. Shows pattern of beacon encounters over time.",
        nearbyInfo = "Real-time frequency spectrum display for 18-22kHz range. Alert when persistent ultrasonic signals detected.",
        evidenceCollected = listOf(
            "Detected frequency (Hz)",
            "Signal strength above noise floor",
            "Duration of transmission",
            "Modulation pattern (if determinable)",
            "GPS location",
            "Correlation with TV/retail environments",
            "Time patterns (continuous vs intermittent)"
        )
    ),
    DetectionMethodInfo(
        name = "Cross-Device Tracking Detection",
        description = "Identifies when ultrasonic beacons are being used to link your devices together",
        devicesDetected = listOf(
            "Advertising SDK tracking (SilverPush, Signal360)",
            "Smart TV tracking beacons",
            "Retail location analytics",
            "Multi-device fingerprinting systems"
        ),
        historyInfo = "Links detected beacons to apps/content that may be emitting them. Timeline correlates with media consumption.",
        nearbyInfo = "Alert when same beacon frequency detected repeatedly, indicating intentional tracking vs random noise.",
        evidenceCollected = listOf(
            "Beacon signature/pattern",
            "Apps active during detection",
            "Media playing during detection",
            "Duration and repetition",
            "Other devices potentially affected"
        )
    )
)

// Notifications
private val notificationMethods: List<DetectionMethodInfo> = listOf(
    DetectionMethodInfo(
        name = "Real-Time Threat Alerts",
        description = "Push notifications when surveillance devices are detected nearby",
        devicesDetected = listOf(
            "All high-threat devices (ALPR cameras, gunshot detectors)",
            "Critical threats (IMSI catchers, encryption downgrades)",
            "Devices following you (appearing at multiple locations)",
            "Configurable alerts for any threat level"
        ),
        historyInfo = "Notification history stored with full detection details. Tap any notification to see evidence.",
        nearbyInfo = "Notifications include estimated distance and direction when possible.",
        evidenceCollected = listOf(
            "Notification timestamp",
            "Detection that triggered alert",
            "User location at time of alert",
            "Whether notification was viewed/dismissed",
            "Actions taken from notification"
        )
    ),
    DetectionMethodInfo(
        name = "Background Scanning Status",
        description = "Persistent notification shows scanning is active and working",
        devicesDetected = listOf(
            "N/A - Status indicator only"
        ),
        historyInfo = "Service uptime and scan statistics available in notification.",
        nearbyInfo = "Quick-access notification shows last scan time and threat count.",
        evidenceCollected = listOf(
            "Scan intervals and timing",
            "Detection counts per session",
            "Battery usage",
            "Service health metrics"
        )
    )
)

// Nearby WiFi Devices
private val nearbyWifiMethods: List<DetectionMethodInfo> = listOf(
    DetectionMethodInfo(
        name = "Enhanced WiFi Device Detection",
        description = "Improved WiFi scanning capabilities for Android 13+ devices",
        devicesDetected = listOf(
            "All WiFi-based surveillance devices",
            "WiFi Direct devices",
            "Peer-to-peer networks",
            "IoT cameras and sensors"
        ),
        historyInfo = "Enhanced metadata captured on Android 13+ for better device fingerprinting.",
        nearbyInfo = "More detailed WiFi device information including capabilities and protocols.",
        evidenceCollected = listOf(
            "WiFi capabilities",
            "Supported protocols",
            "Device characteristics",
            "Connection capabilities",
            "Extended device metadata"
        )
    ),
    DetectionMethodInfo(
        name = "Rogue Access Point Detection",
        description = "Identifies evil twin attacks and suspicious access points",
        devicesDetected = listOf(
            "Evil twin APs (same name, different MAC)",
            "Karma attack APs (respond to all probes)",
            "Deauth attack sources",
            "Suspicious mobile hotspots"
        ),
        historyInfo = "AP fingerprints stored for comparison. Alert when known AP appears with new MAC (potential evil twin).",
        nearbyInfo = "Compares visible APs against known legitimate networks. Flags duplicates or anomalies.",
        evidenceCollected = listOf(
            "SSID and BSSID (MAC)",
            "Security type (open/WPA/WPA2/WPA3)",
            "Channel and frequency",
            "Signal strength",
            "Vendor from MAC OUI",
            "Historical AP fingerprint comparison",
            "Nearby AP deduplication analysis"
        )
    )
)
