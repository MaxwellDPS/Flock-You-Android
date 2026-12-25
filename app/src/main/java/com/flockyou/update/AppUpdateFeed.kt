package com.flockyou.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** One file of a published update: where it is, its exact size and its SHA-256 (lower-case hex). */
@Serializable
data class AppUpdateFile(
    val url: String,
    val size: Long,
    val sha256: String
)

/**
 * One published version. Two writers use this shape:
 * - OEM: `./chaos app publish` writes the newest version for one phone model to
 *   `<feed>/<package>/<device>.json` ([device] and [idsig] are set).
 * - Sideload: `scripts/ci-update-feed.sh` attaches `update-sideload.json` to each GitHub release
 *   ([flavor], [signing] and [certSha256] are set), see [GitHubReleases].
 *
 * The file is not itself signed. What protects the install is Android: an update must be signed
 * with the same key as the installed copy and must not have a lower versionCode. The hashes here
 * only catch damaged or mixed-up downloads.
 */
@Serializable
data class AppUpdateRelease(
    @SerialName("package") val packageName: String,
    val device: String? = null,
    val versionCode: Long,
    val versionName: String,
    val apk: AppUpdateFile,
    /** APK Signature Scheme v4 file; GrapheneOS-based images need it to set up fs-verity. */
    val idsig: AppUpdateFile? = null,
    val flavor: String? = null,
    /** [SIGNING_PERMANENT], or "one-off" for a key that exists only for that release. */
    val signing: String? = null,
    /** SHA-256 of the signing certificate, lower-case hex. */
    val certSha256: String? = null
) {
    companion object {
        const val SIGNING_PERMANENT = "permanent"
        const val FLAVOR_SIDELOAD = "sideload"
    }
}

sealed interface AppUpdateParseResult {
    data class Ok(val release: AppUpdateRelease) : AppUpdateParseResult
    data class Invalid(val reason: String) : AppUpdateParseResult
}

object AppUpdateFeed {
    /** Largest feed file read. A real one is under 1 KB. */
    const val MAX_FEED_BYTES = 64 * 1024L
    private const val MAX_APK_BYTES = 1024L * 1024 * 1024
    private const val MAX_IDSIG_BYTES = 64L * 1024 * 1024
    private val SHA256 = Regex("[0-9a-f]{64}")
    private val NAME = Regex("[A-Za-z0-9._-]+")
    private val json = Json { ignoreUnknownKeys = true }

    /** Feed address for this app on this phone model, or null when it cannot be built. */
    fun url(base: String, packageName: String, device: String): String? {
        if (!base.startsWith("https://")) return null
        if (!NAME.matches(packageName) || !NAME.matches(device)) return null
        return "${base.trimEnd('/')}/$packageName/$device.json"
    }

    /** The feed of one phone model (OEM builds). */
    fun parse(text: String, packageName: String, device: String): AppUpdateParseResult =
        parseAndCheck(text, packageName) { release ->
            when {
                release.device != device -> "it is for another phone model"
                release.idsig == null -> "it has no v4 signature"
                else -> fileProblem(release.idsig, MAX_IDSIG_BYTES)
            }
        }

    /** The update file attached to a GitHub release (sideload builds). */
    fun parseSideload(text: String, packageName: String): AppUpdateParseResult =
        parseAndCheck(text, packageName) { release ->
            when {
                release.flavor != AppUpdateRelease.FLAVOR_SIDELOAD -> "it is for another kind of build"
                release.certSha256 == null || !SHA256.matches(release.certSha256) -> "it names no signing certificate"
                else -> null
            }
        }

    private fun parseAndCheck(
        text: String,
        packageName: String,
        problemOf: (AppUpdateRelease) -> String?
    ): AppUpdateParseResult {
        val release = try {
            json.decodeFromString<AppUpdateRelease>(text)
        } catch (e: SerializationException) {
            return AppUpdateParseResult.Invalid("not an update file")
        } catch (e: IllegalArgumentException) {
            return AppUpdateParseResult.Invalid("not an update file")
        }
        val problem = when {
            release.packageName != packageName -> "it is for another app"
            release.versionCode <= 0 || release.versionName.isBlank() -> "it has no version"
            else -> problemOf(release) ?: fileProblem(release.apk, MAX_APK_BYTES)
        }
        return if (problem == null) AppUpdateParseResult.Ok(release) else AppUpdateParseResult.Invalid(problem)
    }

    private fun fileProblem(file: AppUpdateFile, maxBytes: Long): String? = when {
        !file.url.startsWith("https://") -> "a download address is not https"
        file.size !in 1..maxBytes -> "a file size is out of range"
        !SHA256.matches(file.sha256) -> "a file hash is malformed"
        else -> null
    }
}

/** When to look for and install updates. Pure, so it is unit-tested. */
object AppUpdatePolicy {
    fun isNewer(release: AppUpdateRelease, installedVersionCode: Long): Boolean =
        release.versionCode > installedVersionCode

    /**
     * An automatic run hands each version to Android once. If Android refused it, or the user
     * dismissed the prompt, trying again every day would only repeat the download.
     */
    fun mayInstall(release: AppUpdateRelease, userInitiated: Boolean, lastAttemptedVersionCode: Long): Boolean =
        userInitiated || release.versionCode != lastAttemptedVersionCode

    /** What is wrong with a downloaded APK, or null when Android can be asked to install it. */
    fun apkProblem(apk: ApkIdentity?, installed: ApkIdentity, release: AppUpdateRelease): ApkProblem? = when {
        apk == null || apk.certSha256.isEmpty() -> ApkProblem.UNREADABLE
        apk.packageName != installed.packageName -> ApkProblem.OTHER_APP
        apk.certSha256 != installed.certSha256 -> ApkProblem.OTHER_SIGNER
        apk.versionCode != release.versionCode || apk.versionCode <= installed.versionCode -> ApkProblem.WRONG_VERSION
        else -> null
    }

    fun installByHandMessage(versionName: String): String =
        "Version $versionName is signed with a different key than this copy, so it cannot be installed as an " +
            "update. It must be installed by hand: download it from the releases page, uninstall this copy, " +
            "then install it. Uninstalling erases the app's data (detections and settings)"
}

enum class ApkProblem { UNREADABLE, OTHER_APP, OTHER_SIGNER, WRONG_VERSION }
