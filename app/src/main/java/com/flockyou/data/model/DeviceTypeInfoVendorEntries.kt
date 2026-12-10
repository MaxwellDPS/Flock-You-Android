package com.flockyou.data.model

/**
 * [DetectionPatterns.DeviceTypeInfo] entries for camera smart glasses, multi-vendor ALPR,
 * enterprise surveillance cameras and the Amazon Sidewalk mesh. Kept apart from
 * DeviceTypeInfoEntries.kt (file size); that file's `when` returns these.
 *
 * Sources:
 * - Smart glasses detection by Bluetooth SIG company ID: https://www.helpnetsecurity.com/2026/02/27/nearby-glasses-android-app-detect-smart-glasses/
 * - Ray-Ban Meta face-recognition demo: Harvard students' I-XRAY project (2024)
 * - ALPR vendors and data sharing: https://www.eff.org/pages/automated-license-plate-readers-alpr
 * - Sidewalk BLE advertising layout: https://github.com/nrfconnect/sdk-sidewalk/blob/main/doc/sid_ble_advertising_format.md
 */
internal object DeviceTypeInfoVendorEntries {

    val smartGlasses = DetectionPatterns.DeviceTypeInfo(
        name = "Camera Smart Glasses",
        shortDescription = "Wearable Camera Glasses",
        fullDescription = "Ordinary-looking glasses with a built-in camera and microphones: Ray-Ban and Oakley " +
            "Meta (made by EssilorLuxottica with Meta), Snap Spectacles, Vuzix and similar. The wearer can take " +
            "photos, record video or livestream the people around them, and on Meta glasses ask the onboard AI " +
            "about what the camera sees. The only cue is a small capture LED that is easy to miss or cover. In " +
            "2024 students paired Ray-Ban Meta glasses with face search to identify strangers in real time. " +
            "Detection uses the vendor's Bluetooth identifier, which names the maker, not the model: a Meta " +
            "identifier can also be a Quest VR headset.",
        capabilities = listOf(
            "Photo and video capture from eye level",
            "Livestreaming to Instagram / Facebook (Meta)",
            "Open-ear microphones that can record conversations",
            "On-device / cloud AI describing what the camera sees",
            "Images can be fed to face-search services"
        ),
        privacyConcerns = listOf(
            "Bystanders are recorded without noticing or consenting",
            "Capture LED is small and can be obscured",
            "Footage syncs to the vendor's cloud and app",
            "Enables real-time identification when paired with face search",
            "Banned in many venues (gyms, clinics, schools) but hard to spot"
        ),
        recommendations = listOf(
            "Look for someone nearby wearing thick-framed glasses, often with a small LED at the temple",
            "A Meta-only match (no Luxottica / Snap identifier) may be a Quest headset rather than glasses",
            "If you do not want to be recorded, say so or move away; venues may ban camera glasses",
            "Check whether the detection follows you between locations"
        )
    )

    val licensePlateReader = DetectionPatterns.DeviceTypeInfo(
        name = "License Plate Reader",
        shortDescription = "ALPR Camera (non-Flock vendors)",
        fullDescription = "Automated License Plate Reader from a vendor other than Flock: Motorola Solutions " +
            "Vigilant (L5 cameras, LEARN database), Genetec AutoVu (SharpV), Rekor (Scout / Edge), Leonardo " +
            "ELSAG, Neology (formerly 3M PIPS), Tattile and Adaptive Recognition (Carmen). Fixed units sit on " +
            "poles and gantries; mobile units ride on patrol cars, parking-enforcement and repossession " +
            "vehicles. Each read stores plate, photo, time and GPS position, and reads are commonly pooled " +
            "into shared databases searchable by many agencies for months or years.",
        capabilities = listOf(
            "Plate capture across multiple lanes, day and night (infrared)",
            "Vehicle make / model / colour classification",
            "Real-time hotlist alerts",
            "Historical location search across a shared database",
            "Mobile (car-mounted) and fixed deployments"
        ),
        privacyConcerns = listOf(
            "Builds a location history of every passing vehicle, not just suspects",
            "Retention ranges from days to years depending on vendor and agency",
            "Commercial databases (e.g. Vigilant / DRN) are sold to private parties",
            "Data shared across jurisdictions, often without a warrant"
        ),
        recommendations = listOf(
            "Note the location; check DeFlock (deflock.me) or local ALPR policy records",
            "Repeated detections on your routes mean your trips are being logged",
            "Public-records requests can reveal retention and sharing policies"
        )
    )

    val cctvCamera = DetectionPatterns.DeviceTypeInfo(
        name = "Surveillance Camera",
        shortDescription = "IP / Enterprise Camera",
        fullDescription = "Networked surveillance camera or recorder, usually recognised by its maker's " +
            "hardware address or Bluetooth identifier: Hikvision (and its EZVIZ brand), Dahua, Uniview, Tiandy, Axis, " +
            "Hanwha Vision (Wisenet), Bosch, Mobotix, Vivotek, Verkada or Avigilon Alta. Cloud platforms such " +
            "as Verkada add face search and people analytics across every site. Hikvision and Dahua are on " +
            "the US FCC Covered List and are tied to mass-surveillance deployments.",
        capabilities = listOf(
            "Continuous HD / 4K video recording",
            "Person and vehicle analytics, line-crossing alerts",
            "Face detection / search on many models and cloud platforms",
            "Remote viewing and cloud upload"
        ),
        privacyConcerns = listOf(
            "Continuous recording of everyone in view",
            "Face search links your appearance across sites (cloud platforms)",
            "Retention and access policies set by the operator, rarely disclosed",
            "Some vendors have documented security flaws and state ties"
        ),
        recommendations = listOf(
            "The vendor match means a camera or recorder is nearby, not that it points at you",
            "A camera in a private space (rental, bathroom, bedroom) should be reported",
            "Signal strength helps locate it; check the room for small lenses"
        )
    )

    val amazonSidewalk = DetectionPatterns.DeviceTypeInfo(
        name = "Amazon Sidewalk Device",
        shortDescription = "Neighbourhood Sensing Mesh",
        fullDescription = "Amazon Sidewalk is a neighbourhood-wide mesh built from customers' Echo speakers " +
            "(3rd gen and later) and some wired Ring Floodlight / Spotlight cameras. These bridges were " +
            "switched on by default in 2021 (opt-out) and share a slice of each home's internet connection " +
            "over Bluetooth LE, 900 MHz FSK and LoRa, reaching roughly half a mile. Any Sidewalk endpoint " +
            "nearby - Tile trackers, pet trackers, smart locks, sensors - is relayed and can be located " +
            "through other people's bridges. A Sidewalk endpoint advertising here means that mesh is active " +
            "around you.",
        capabilities = listOf(
            "Neighbourhood-scale mesh over BLE, 900 MHz FSK and LoRa",
            "Relays and locates Sidewalk endpoints (Tile, pet trackers, sensors) via neighbours' bridges",
            "Amazon Sidewalk location service for asset tracking",
            "Enabled by default on supported Echo and Ring devices"
        ),
        privacyConcerns = listOf(
            "Creates a neighbourhood sensing network nobody nearby agreed to",
            "Trackers can be located through strangers' devices",
            "Bridges share bandwidth (up to 500 MB/month per account) without per-use consent",
            "Encrypted, but Amazon controls the network and its metadata"
        ),
        recommendations = listOf(
            "Owners can turn Sidewalk off in the Alexa or Ring app",
            "A Sidewalk endpoint that keeps appearing at your locations may be a tracker",
            "Check for Tile or other trackers in bags and vehicles"
        )
    )
}
