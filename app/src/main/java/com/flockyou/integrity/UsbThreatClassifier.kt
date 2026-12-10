package com.flockyou.integrity

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.nuke.UsbWatchdogReceiver

/** A peripheral plugged into the phone (the phone is the USB host). */
data class AttachedUsbDevice(
    val name: String,
    val vendorId: Int,
    val productId: Int,
    /** USB interface class codes the device exposes. */
    val interfaceClasses: Set<Int>
)

/** USB facts at one moment. Built by [UsbThreatInspector]; tests build it directly. */
data class UsbSnapshot(
    /** A USB host (computer, charger with data lines, extraction box) is connected. */
    val connectedToHost: Boolean = false,
    /** The host has enumerated and configured the phone. */
    val configured: Boolean = false,
    /** The system reports the data connection as unlocked. */
    val dataUnlocked: Boolean = false,
    /** Active gadget functions as named in the USB_STATE broadcast: mtp, ptp, rndis, midi, ncm, uvc, accessory, adb. */
    val functions: Set<String> = emptySet(),
    /** A USB accessory (Android Open Accessory host) is attached. */
    val accessoryAttached: Boolean = false,
    val attachedDevices: List<AttachedUsbDevice> = emptyList(),
    val deviceLocked: Boolean = false,
    val adbEnabled: Boolean = false,
    val wirelessAdbEnabled: Boolean = false,
    val developerOptionsEnabled: Boolean = false
)

/**
 * Turns a [UsbSnapshot] into findings. Pure Kotlin.
 *
 * The "is data exposed to the host" rules are the ones the USB wipe trigger already uses
 * ([UsbWatchdogReceiver.hasDataFunction], [UsbWatchdogReceiver.isAccessoryOnly]) so the two
 * features agree on what a data connection is.
 */
object UsbThreatClassifier {

    /** Interface class codes, as in `android.hardware.usb.UsbConstants`. */
    const val USB_CLASS_HID = 3
    const val USB_CLASS_MASS_STORAGE = 8

    private const val FUNCTION_ADB = "adb"
    private const val FUNCTION_ACCESSORY = "accessory"

    private const val ADVICE_CHARGE_ONLY =
        "For charging from a port you do not control, use a wall charger, a charge-only cable or a USB data " +
            "blocker, and keep \"USB controlled by\" / \"Use USB for\" on charging only."

    fun classify(s: UsbSnapshot): List<IntegrityFinding> {
        val findings = ArrayList<IntegrityFinding>()
        val hostLink = s.connectedToHost && s.configured
        val accessoryOnly = UsbWatchdogReceiver.isAccessoryOnly(s.functions)
        val dataExposed = hostLink && UsbWatchdogReceiver.hasDataFunction(s.functions, s.dataUnlocked)
        val adbOverUsb = hostLink && s.adbEnabled && (FUNCTION_ADB in s.functions || !accessoryOnly)

        // --- The phone as a USB device, connected to a host ---
        when {
            dataExposed && s.deviceLocked -> findings += IntegrityFinding(
                id = "usb:data_while_locked",
                category = IntegrityCategory.USB,
                severity = ThreatLevel.HIGH,
                title = "USB data connection while locked",
                explanation = "The phone is connected to a computer or other USB host with a data function active " +
                    "(${functionList(s)}) while the screen is locked. A locked phone should only be charging. " +
                    "Extraction tools and malicious charging ports use exactly this kind of connection.",
                advice = "Unplug the cable if you did not set this up. $ADVICE_CHARGE_ONLY",
                settingsTarget = SettingsTarget.DEVELOPER_OPTIONS,
                evidence = listOf("Active USB functions: ${functionList(s)}")
            )
            dataExposed -> findings += IntegrityFinding(
                id = "usb:data_connection",
                category = IntegrityCategory.USB,
                severity = ThreatLevel.LOW,
                title = "USB data connection active",
                explanation = "The phone is sharing data over USB (${functionList(s)}) with whatever it is plugged " +
                    "into. That is expected when you are copying files or tethering yourself.",
                advice = "If you only meant to charge, switch USB to charging only. $ADVICE_CHARGE_ONLY",
                settingsTarget = SettingsTarget.DEVELOPER_OPTIONS,
                evidence = listOf("Active USB functions: ${functionList(s)}")
            )
            // Low, and so not alerted: plugging a locked phone into your own computer to
            // charge looks exactly like this. It becomes HIGH above once data is exposed.
            hostLink && s.deviceLocked && !accessoryOnly -> findings += IntegrityFinding(
                id = "usb:host_while_locked",
                category = IntegrityCategory.USB,
                severity = ThreatLevel.LOW,
                title = "Connected to a computer or USB host while locked",
                explanation = "Something that is more than a charger has enumerated the phone over USB while it is " +
                    "locked. No data function is active, so nothing is being shared, but a plain wall charger " +
                    "would not do this.",
                advice = "Normal for your own computer. $ADVICE_CHARGE_ONLY",
                settingsTarget = SettingsTarget.DEVELOPER_OPTIONS
            )
        }

        if (adbOverUsb) {
            findings += IntegrityFinding(
                id = "usb:adb_connected",
                category = IntegrityCategory.USB,
                severity = if (s.deviceLocked) ThreatLevel.HIGH else ThreatLevel.MEDIUM,
                title = "USB debugging is on and a host is connected",
                explanation = "USB debugging (ADB) lets a connected computer install apps, read data and control the " +
                    "phone once it has been authorised. It is on, and the phone is connected to a USB host right now.",
                advice = "Turn USB debugging off unless you are developing, and revoke USB debugging authorisations " +
                    "in Developer options. Never accept an \"Allow USB debugging?\" prompt you did not expect.",
                settingsTarget = SettingsTarget.DEVELOPER_OPTIONS
            )
        }

        // --- Accessory role ---
        if (s.accessoryAttached || (hostLink && FUNCTION_ACCESSORY in s.functions)) {
            findings += IntegrityFinding(
                id = if (s.deviceLocked) "usb:accessory_while_locked" else "usb:accessory",
                category = IntegrityCategory.USB,
                severity = if (s.deviceLocked) ThreatLevel.MEDIUM else ThreatLevel.INFO,
                title = "USB accessory connected",
                explanation = "The phone is in USB accessory mode. Car head units (wired Android Auto) and some docks " +
                    "use this; an accessory can talk to apps that support it." +
                    if (s.deviceLocked) " It attached while the phone was locked." else "",
                advice = "Expected in your own car or dock. Unplug it if you do not know what the phone is connected to.",
                settingsTarget = SettingsTarget.SETTINGS_HOME
            )
        }

        // --- The phone as USB host: peripherals plugged into it ---
        for (device in s.attachedDevices) {
            val label = device.name.ifBlank { "USB device" }
            val ids = "%04x:%04x".format(device.vendorId and 0xFFFF, device.productId and 0xFFFF)
            if (USB_CLASS_HID in device.interfaceClasses) {
                findings += IntegrityFinding(
                    id = "usb:hid:$ids",
                    category = IntegrityCategory.USB,
                    severity = if (s.deviceLocked) ThreatLevel.HIGH else ThreatLevel.MEDIUM,
                    title = "Keyboard-type USB device attached",
                    explanation = "\"$label\" ($ids) presents itself as a keyboard or mouse. Keystroke-injection tools " +
                        "(\"BadUSB\" cables and sticks) look exactly like this and can type commands faster than you can " +
                        "react. Real keyboards, mice, barcode scanners and security keys also appear here.",
                    advice = "Unplug it unless it is your own keyboard, mouse or security key. Be wary of cables and " +
                        "adapters you were given.",
                    settingsTarget = SettingsTarget.SETTINGS_HOME,
                    evidence = listOf("USB ID $ids", "Interface classes: ${device.interfaceClasses.sorted().joinToString()}")
                )
            }
            if (USB_CLASS_MASS_STORAGE in device.interfaceClasses) {
                findings += IntegrityFinding(
                    id = "usb:storage:$ids",
                    category = IntegrityCategory.USB,
                    severity = if (s.deviceLocked) ThreatLevel.MEDIUM else ThreatLevel.LOW,
                    title = "USB storage attached",
                    explanation = "\"$label\" ($ids) is a storage device plugged into the phone. Files can be copied " +
                        "to and from it, and files on an unknown drive can be malicious.",
                    advice = "Fine if it is your own drive. Do not open files from a drive you found or were handed.",
                    settingsTarget = SettingsTarget.SETTINGS_HOME,
                    evidence = listOf("USB ID $ids")
                )
            }
        }

        // --- Standing configuration ---
        if (s.adbEnabled && !adbOverUsb) {
            findings += IntegrityFinding(
                id = "usb:adb_enabled",
                category = IntegrityCategory.USB,
                severity = ThreatLevel.MEDIUM,
                title = "USB debugging is on",
                explanation = "USB debugging (ADB) is enabled. Anyone who can plug into the phone while it is unlocked, " +
                    "or who has a previously authorised computer, can install apps and read data.",
                advice = "Turn it off in Developer options unless you are actively developing, and revoke existing " +
                    "USB debugging authorisations.",
                settingsTarget = SettingsTarget.DEVELOPER_OPTIONS
            )
        }
        if (s.wirelessAdbEnabled) {
            findings += IntegrityFinding(
                id = "usb:wireless_adb",
                category = IntegrityCategory.USB,
                severity = ThreatLevel.MEDIUM,
                title = "Wireless debugging is on",
                explanation = "Debugging over Wi-Fi is enabled. A paired computer on the same network can control the " +
                    "phone without a cable.",
                advice = "Turn wireless debugging off in Developer options when you are not using it.",
                settingsTarget = SettingsTarget.DEVELOPER_OPTIONS
            )
        }
        if (s.developerOptionsEnabled && !s.adbEnabled && !s.wirelessAdbEnabled) {
            findings += IntegrityFinding(
                id = "usb:developer_options",
                category = IntegrityCategory.USB,
                severity = ThreatLevel.LOW,
                title = "Developer options are on",
                explanation = "Developer options are enabled. On their own they are harmless, but they put USB " +
                    "debugging, default USB configuration and OEM unlocking one tap away.",
                advice = "Turn Developer options off if you do not use them.",
                settingsTarget = SettingsTarget.DEVELOPER_OPTIONS
            )
        }
        return findings
    }

    /**
     * Findings worth interrupting the user for when a cable is plugged in: MEDIUM and above
     * that describe the connection itself, not the standing configuration.
     */
    fun alertWorthy(findings: List<IntegrityFinding>): List<IntegrityFinding> =
        findings.filter {
            it.severity.severity >= ThreatLevel.MEDIUM.severity && it.id !in STANDING_CONFIG_IDS
        }

    private val STANDING_CONFIG_IDS = setOf("usb:adb_enabled", "usb:wireless_adb", "usb:developer_options")

    private fun functionList(s: UsbSnapshot): String =
        s.functions.sorted().joinToString().ifEmpty { "data unlocked" }
}
