package com.flockyou.detection.remoteid

/**
 * Drone maker and model from the start of a Remote ID serial number. A label only: it changes no
 * score, type or alert.
 *
 * The prefixes were collected by OVERWATCH (KaraZajac, BSD-3-Clause, RemoteId.kt) from the FAA's
 * public Declarations of Compliance (uasdoc.faa.gov) in November 2026; they were not checked
 * against that site here. Only serials in the ANSI/CTA-2063-A layout ([RemoteIdSerialNumber]) get
 * a label.
 *
 * What a label does not show: the serial is broadcast unsigned, so anyone can send any serial;
 * and a model says nothing about who flies it. Dock and thermal models are flown by utilities,
 * builders and security firms as well as by police.
 */
object RemoteIdModelNames {

    /** Shown wherever the label is shown. */
    const val CAUTION = "from the serial number, which can be faked; does not show who operates it"

    private val MODELS = mapOf(
        "1914CR1D" to "BRINC Responder",
        "1914CL2D" to "BRINC LEMUR 2",
        "1668BR40" to "Skydio X10",
        "1668BR70" to "Skydio R10",
        "1668BE10" to "Skydio X2E",
        "1581F5BL" to "DJI M30 Dock",
        "1581F5BM" to "DJI M30T Dock",
        "1581F6QA" to "DJI M3D Dock",
        "1581F6Q8" to "DJI M3TD Dock",
        "1581F8HH" to "DJI Matrice 4D Dock",
        "1581F8HG" to "DJI Matrice 4TD Dock",
        "1581F5BK" to "DJI M30T",
        "1581F5FJ" to "DJI Mavic 3T",
        "1581F7K3" to "DJI Matrice 4T",
        "1748FEV3" to "Autel EVO Max",
        "1748FEV4" to "Autel Alpha"
    )

    private val MAKERS = mapOf(
        "1914" to "BRINC", "1668" to "Skydio", "1588" to "Parrot", "1839" to "Teal", "1867" to "Hoverfly",
        "1898" to "Fotokite", "1701" to "Percepto", "1748" to "Autel", "1581" to "DJI"
    )

    /** "DJI M30T", or the maker alone ("DJI"), or null for an unknown or malformed serial number. */
    fun label(uasId: String?): String? {
        val serial = RemoteIdSerialNumber.parse(uasId) ?: return null
        return MODELS[uasId!!.take(8)] ?: MAKERS[serial.manufacturerCode]
    }
}
