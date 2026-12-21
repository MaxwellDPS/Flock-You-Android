package com.flockyou.export

import com.flockyou.export.evidence.EvidenceBundle
import com.flockyou.export.evidence.EvidenceBundleContent
import com.flockyou.export.evidence.EvidenceContainer
import com.flockyou.export.evidence.EvidenceMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * Agreement between the app and scripts/open_evidence_bundle.py, which a recipient without the
 * app uses. Both directions are covered: a file made by an independent Python implementation
 * opens here, and (on request) a file made here is written out for the script to open.
 */
class EvidenceBundleInteropTest {

    /**
     * Produced with Python `cryptography` (PBKDF2HMAC + AESGCM, header as associated data) and
     * Python `zipfile`, following docs/EVIDENCE_BUNDLE_FORMAT.md: 100,000 iterations, salt
     * 00..0f, nonce 64..6f, passphrase "correct horse battery staple " + U+00E4, one member
     * note.txt = "interop test member\n".
     */
    private val pythonMadeBundle =
            "RllFQgEBAAGGoAABAgMEBQYHCAkKCwwNDg9kZWZnaGlqa2xtbm8/tlQ3faDpNpI2WaAYtYuj83cc1n5Ux3BqZCwC8nzluIrf" +
            "fso756KND1I4MTLOtouThFPtidMtue3UBOw+8sur/NYbPHFQr1hUVz/L7FKlvbGBpVevqxpP2u/ZCtLWySPlY7AK2hRMrvps" +
            "ZdduX38H5bMPF+ZfquqQbkdOyuYveKk+D0LzSvvBdqgC1Djoe+RIXRzdHeXmCqk2Nl/ooxT4Gecr4lW99uwpUV4O+0ZatfNI" +
            "h/eGPDRwiPTScP9PyaYEoI88j9cAY6wlK69fAiF/93DEzyoiBut5+AGA91nL9iud5HTGIFOQ5VXfLHvTASX+Ore5+zhd/1xh" +
            "B/sbjFWYIwGcqS2OFnReTUpOt1Bql/1kH+HQpuFJ2PSOX9PYJjF7bM4kQFpYJHIbZ3aoihUPjOanWrBXMKPXfHXdUBvouKw2" +
            "hPuceMzkJwcMRo8DD0oq600EKdJTvgoIGnsEYSJuufsaE1pgV/uewWTdUbJ5qIXFj98Z4FeE4CvvNo0+6mIrrnCrUA3Wdr3A" +
            "s+e/G0IrQI3gEfdNA4YTq3uwTNZ3b/6MscTd36d+h9d6SbMwXBMAh6qVECXZmGGkWFLsWQ=="

    private val passphrase get() = ("correct horse battery staple " + 0xE4.toChar()).toCharArray()

    @Test
    fun `a bundle made by the python implementation opens and verifies`() {
        val container = Base64.getDecoder().decode(pythonMadeBundle)
        val header = EvidenceContainer.parseHeader(container)
        assertEquals(100_000, header.iterations)

        val verified = EvidenceBundle.read(EvidenceContainer.decrypt(container, passphrase))
        assertTrue(verified.intact)
        assertEquals("2024-05-01T12:00:00Z", verified.manifest.createdUtc)
        assertEquals("interop test member\n", String(verified.members.getValue("note.txt")))
    }

    /**
     * Writes a bundle for the script to open when FYEB_SAMPLE_OUT names a file; otherwise does
     * nothing. Check with:
     *   FYEB_PASSPHRASE='interop passphrase 123' python3 scripts/open_evidence_bundle.py <file> --verify-only
     */
    @Test
    fun `writes a sample bundle for the standalone script when asked`() {
        val target = System.getenv("FYEB_SAMPLE_OUT") ?: return
        val metadata = EvidenceMetadata(
            appName = "Flock-You", appVersion = "test", appVersionCode = 0, buildMode = "sideload",
            privilegeMode = "Sideload", capabilities = mapOf("realMacAddresses" to false), enabledFeatures = emptyList(),
            deviceManufacturer = "test", deviceModel = "test", androidRelease = "0", androidSdk = 0, createdAtMs = T0,
            selectionDescription = "interop sample", locationPrecision = LocationPrecision.EXACT,
            userNotesIncluded = true, ephemeralMode = false, caseNote = null
        )
        val rows = listOf(detection("a1", rawData = "raw <data> \"x\"", note = "note"), detection("b1", firstSeen = T0 + MIN))
        // The path the app takes: members streamed into the ZIP, the ZIP encrypted as it is written
        File(target).outputStream().use { out ->
            EvidenceContainer.encryptTo(out, "interop passphrase 123".toCharArray()) { plain ->
                EvidenceBundle.write(plain, "2024-05-01T12:00:00Z") { bundle ->
                    EvidenceBundleContent.writeMembers(bundle, rows, metadata) { it.append("<html></html>") }
                }
            }
        }
    }
}
