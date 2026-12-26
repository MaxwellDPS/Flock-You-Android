package com.flockyou.data.model

/**
 * Names of the hotspots that thermal and night-vision optics open for their phone apps, and the
 * one Bluetooth name found. Every form is quoted from the maker's manual or support page
 * ([DetectionPattern.sourceUrl]). None was checked against a real device.
 *
 * What it can and cannot say:
 * - The hotspot is on only while the owner shares the picture with a phone, and most can be renamed.
 *   An optic with Wi-Fi off is not seen.
 * - Nearly all of these are sold for hunting. The name says that such an optic is near, not who
 *   holds it or where it points, so nothing here is above MEDIUM.
 * - [SPECIFIC_SCORE] (MEDIUM): a name only the product uses. [WEAK_SCORE] (LOW): the name is also an
 *   ordinary word or a short prefix, or its source is a second-hand quote.
 *
 * Left out because other devices share the form: "Wlan-<serial>" (AGM), "A3_<serial>" (InfiRay
 * Aurora), "<model>_<serial>" manuals that do not print a real name (ATN ThOR, Pixfra, InfiRay
 * Iris), and names that are a bare serial number (testo, Lorex).
 * FLIR's fixed and building cameras have a hotspot too, but no manual gives its default name.
 */
internal object OpticsSignatures {

    const val SPECIFIC_SCORE = 50
    const val WEAK_SCORE = 35

    private fun name(
        type: PatternType, pattern: String, deviceType: DeviceType, maker: String, score: Int, description: String, source: String
    ) = DetectionPattern(
        type = type, pattern = pattern, deviceType = deviceType, manufacturer = maker,
        threatScore = score, description = description, sourceUrl = source
    )

    private fun thermal(pattern: String, maker: String, description: String, source: String, score: Int = SPECIFIC_SCORE) =
        name(PatternType.SSID_REGEX, pattern, DeviceType.THERMAL_CAMERA, maker, score, description, source)

    private fun nightVision(pattern: String, maker: String, description: String, source: String, score: Int = SPECIFIC_SCORE) =
        name(PatternType.SSID_REGEX, pattern, DeviceType.NIGHT_VISION, maker, score, description, source)

    val ssidEntries: List<DetectionPattern> = listOf(
        // ==================== Thermal: product names ====================
        // "Hotspot Name: HIKMICRO_Serial No."
        thermal(
            "(?i)^hikmicro[ _-].+", "HIKMICRO", "HIKMICRO thermal optic hotspot, usually a hunting scope or monocular",
            "https://www.optics-trade.eu/blog/hikmicro-condor-cq35l-instruction-manual/"
        ),
        // "Hotspot Name: HIK-IPTS Serial No." Without this entry the hidden-camera names take it for a Hikvision camera.
        thermal(
            "(?i)^hik-ipts[ _-]?.+", "HIKMICRO", "HIKMICRO thermal monocular hotspot (older models)",
            "https://www.optics-trade.eu/blog/hikmicro-owl-oh25-instruction-manual/"
        ),
        // "SSID: Flir SCION PTM366"
        thermal(
            "(?i)^flir[ _-]scion[ _-].+", "FLIR", "FLIR Scion thermal monocular hotspot, sold for outdoor and professional use",
            "https://core.instrumart.com/assets/Scion-OTM-PTM-Manual.pdf"
        ),
        // "HYBRID_HYH50W_XXXX": four letters or digits
        thermal(
            "(?i)^hybrid_hyh50w_[0-9a-z]{4}$", "InfiRay", "InfiRay Hybrid thermal scope hotspot",
            "https://cdn.shopify.com/s/files/1/0520/8123/0009/files/Hybrid_Series_Thermal_Scope_Operating_Manual_V1.0.pdf"
        ),
        // "STORM_S3_XXXXXX"
        thermal(
            "(?i)^storm_s3_[0-9a-z]{4,}$", "RIX", "RIX Storm thermal monocular hotspot",
            "https://www.opticsplanet.com/i/pdf/opplanet-rix-storm-series-manual-pdf.pdf"
        ),
        // "INFRARE_XXXX" (the maker's spelling)
        thermal(
            "(?i)^infrare_[0-9a-z]{4}$", "Plfaon", "Plfaon thermal scope hotspot",
            "https://cdn.shopify.com/s/files/1/0698/0632/6051/files/Plfaon_Manual.pdf"
        ),
        // "Thermion_XXXX, where XXXX are the four last digits of the serial number"; "ThermionDuo_XXXX"
        thermal(
            "(?i)^thermion(duo)?_[0-9]{4}$", "Pulsar", "Pulsar Thermion thermal riflescope hotspot",
            "https://cdn.shopify.com/s/files/1/0708/0420/9914/files/PULSAR-THERMION-XQ38-user-instruction-manual-wolfeyes.pdf"
        ),
        // "AXION2_XXXX"
        thermal(
            "(?i)^axion2_[0-9]{4}$", "Pulsar", "Pulsar Axion 2 thermal monocular hotspot",
            "https://pulsarvision.com/app/uploads/manuals/PULSAR_AXION_2-XG35-manual.pdf"
        ),

        // ==================== Thermal: weak names ====================
        // "Trail_XXXX": an ordinary word with four digits
        thermal(
            "(?i)^trail_[0-9]{4}$", "Pulsar", "Name form of a Pulsar Trail thermal riflescope - also an ordinary word",
            "https://www.pulsar-nv.com/glo/support/manuals/2966/trail-2-lrf-wi-fi-function/s218/", WEAK_SCORE
        ),
        // "Rico_xxxxx-xxxxxx" (third-party guide)
        thermal(
            "(?i)^rico_[0-9a-z]{4,6}-[0-9a-z]{5,7}$", "InfiRay", "Name form of an InfiRay Rico thermal riflescope",
            "https://www.hjalp.ai/article/how-to-set-up-infiray-riflescope-wifi/", WEAK_SCORE
        ),
        // "Handheld-TI-XXXX"
        thermal(
            "(?i)^handheld-ti-[0-9a-z]{4}$", "Guide Sensmart", "Name form of a Guide TrackIR thermal monocular",
            "https://manuals.plus/guide-sensmart/trackir-series-handheld-thermal-imaging-monocular-manual.pdf", WEAK_SCORE
        ),
        // "Thermal-XXXX (XXXX is the last four digits of the device MAC)"
        thermal(
            "(?i)^thermal-[0-9a-f]{4}$", "HTi", "Name form of an HTi thermal camera, a building inspection tool",
            "https://www.manualslib.com/manual/2927310/Hti-Ht-C600.html?page=11", WEAK_SCORE
        ),
        thermal(
            "(?i)^seek ?shot$", "Seek Thermal", "Seek Shot thermal camera hotspot, a building inspection tool",
            "https://support.thermal.com/hc/en-us/articles/360002088099-How-do-I-connect-my-Shot-camera-to-WiFi", WEAK_SCORE
        ),
        // "usually named something like ATN_XXX"; the maker sells thermal and digital night-vision scopes
        thermal(
            "(?i)^atn_[0-9a-z]{3,}$", "ATN", "Name form of an ATN thermal or night-vision scope - also ordinary initials",
            "https://www.atncorp.com/blog/integrating-atn-scopes-with-mobile-devices", WEAK_SCORE
        ),

        // ==================== Night vision ====================
        // "Infiray_XXXXXX": six letters or digits (Tube TD50L, a digital night-vision scope)
        nightVision(
            "(?i)^infiray_[0-9a-z]{4,}$", "InfiRay", "InfiRay night-vision or thermal scope hotspot",
            "https://opticswarehouse.co.uk/media/wysiwyg/Anabel/TD50L-manual.pdf"
        ),
        // "under the name Digex_XXXX"
        nightVision(
            "(?i)^digex_[0-9]{4}$", "Pulsar", "Pulsar Digex night-vision riflescope hotspot",
            "https://www.pulsar-nv.com/glo/support/manuals/2966/digex-wi-fi-settings/s95/"
        ),
        // Example in the guide: "Digiforce_0063"
        nightVision(
            "(?i)^digiforce_[0-9]{4}$", "Pulsar", "Pulsar Digiforce night-vision monocular hotspot",
            "https://issuu.com/yukon2/docs/stream_vision_quick_guide_android_e"
        ),
        // "It is listed as the ID: SiOnyx-00xxxx"
        nightVision(
            "(?i)^sionyx-[0-9a-z]{4,}$", "SiOnyx", "SiOnyx Aurora night-vision camera hotspot",
            "https://support.sionyx.com/support/solutions/articles/61000293882-where-is-the-ssid-"
        ),
        // "This will be named NWD_CRV8xxxxxxxxx"
        nightVision(
            "(?i)^nwd_crv8[0-9a-z]+$", "SiOnyx", "SiOnyx Nightwave night-vision camera hotspot, usually on a boat",
            "https://support.sionyx.com/support/solutions/articles/61000318630-accessing-nightwave-digital-using-wireless-browser"
        ),
        // "SSID: ID for Wi-Fi network (default is "Equinox Z2")"
        nightVision(
            "(?i)^equinox z2$", "Bushnell", "Bushnell Equinox Z2 night-vision monocular hotspot",
            "https://www.optics-trade.eu/blog/?p=5666571"
        ),
        // "WiFi network (named "NV_xxxxxxxxxxxx")"
        nightVision(
            "(?i)^nv_[0-9a-z]{12}$", "AKASO", "Name form of AKASO night-vision binoculars",
            "https://manuals.plus/asin/B092MNL19Z", WEAK_SCORE
        ),
        // "WIFI starts with "TenRings"" (FCC ID 2BAV4-TR-IR-NV100)
        nightVision(
            "(?i)^tenrings.*", "TenRings", "TenRings night-vision device hotspot",
            "https://fcc.report/FCC-ID/2BAV4-TR-IR-NV100/7010646.pdf", WEAK_SCORE
        )
    )

    val bleNameEntries: List<DetectionPattern> = listOf(
        // "select the entry shown for OPSIN_[Address]"
        name(
            PatternType.BLE_NAME_REGEX, "(?i)^opsin_.+", DeviceType.NIGHT_VISION, "SiOnyx", SPECIFIC_SCORE,
            "SiOnyx Opsin head-mounted night-vision device by Bluetooth name",
            "https://support.sionyx.com/support/solutions/articles/61000314940-opsin-mobile-application-connection-guide"
        )
    )
}
