package com.flockyou.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The few fields of GitHub's release list that are read. */
@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tagName: String,
    val draft: Boolean = false,
    val assets: List<GitHubAsset> = emptyList()
)

@Serializable
data class GitHubAsset(
    val name: String,
    val size: Long,
    @SerialName("browser_download_url") val url: String,
    /** "sha256:<hex>", computed by GitHub on upload; absent on old releases. */
    val digest: String? = null
)

sealed interface GitHubPick {
    data class Update(val release: AppUpdateRelease) : GitHubPick
    /** Newest installable version, but signed with another key than the installed copy. */
    data class OtherSigner(val release: AppUpdateRelease) : GitHubPick
    data object UpToDate : GitHubPick
    /** There are newer releases, none of which may be offered. */
    data object NothingInstallable : GitHubPick
}

/**
 * Finds the update of a sideload build among the releases of the app's GitHub repository.
 *
 * The release list is used because "latest" leaves out pre-releases, which is what this repository
 * publishes. It needs no token. Each release has an `update-sideload.json` written by
 * `scripts/ci-update-feed.sh`, which also says whether the APK was signed with the permanent key.
 */
object GitHubReleases {
    const val FEED_ASSET = "update-sideload.json"
    /** Largest list read. A real one is about 200 KB. */
    const val MAX_LIST_BYTES = 4L * 1024 * 1024
    private const val RELEASES_LISTED = 20
    /** Update files read per check, newest release first. */
    private const val MAX_FEEDS_READ = 5
    private val REPO = Regex("https://github\\.com/([A-Za-z0-9-]+)/([A-Za-z0-9._-]+?)(?:\\.git)?/?")
    private val TAG = Regex("v?(\\d{1,4})\\.(\\d{1,2})\\.(\\d{1,2})(?:-([0-9A-Za-z.]+))?(?:\\+.*)?")
    private val json = Json { ignoreUnknownKeys = true }

    /** Address of the release list, or null when [repoUrl] is not a GitHub repository. */
    fun listUrl(repoUrl: String): String? = REPO.matchEntire(repoUrl)?.destructured?.let { (owner, repo) ->
        "https://api.github.com/repos/$owner/$repo/releases?per_page=$RELEASES_LISTED"
    }

    /** Null when [text] is not a release list. */
    fun parseList(text: String): List<GitHubRelease>? = try {
        json.decodeFromString<List<GitHubRelease>>(text)
    } catch (e: SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /**
     * versionCode a release tag stands for: the rule of `deriveVersionCode` in app/build.gradle.kts.
     * Only decides which update files are read, and in which order; the files have the real one.
     */
    fun tagVersionCode(tag: String): Long? {
        val (major, minor, patch, pre) = TAG.matchEntire(tag)?.destructured ?: return null
        val suffix = if (pre.isEmpty()) 99L else {
            (Regex("\\d+$").find(pre)?.value?.toLongOrNull() ?: 1L).coerceIn(1L, 98L)
        }
        return major.toLong() * 1_000_000 + minor.toLong() * 10_000 + patch.toLong() * 100 + suffix
    }

    /**
     * The newest release that may be offered to [installed]. A release without a usable update file
     * or signed with a one-off key is passed over. [readFeed] returns null for a missing file.
     */
    suspend fun pick(
        releases: List<GitHubRelease>,
        installed: ApkIdentity,
        readFeed: suspend (GitHubAsset) -> String?
    ): GitHubPick {
        val newer = releases
            .filter { !it.draft }
            .mapNotNull { release -> tagVersionCode(release.tagName)?.let { it to release } }
            .filter { (code, _) -> code > installed.versionCode }
            .sortedByDescending { (code, _) -> code }
            .map { (_, release) -> release }
        if (newer.isEmpty()) return GitHubPick.UpToDate

        val withFeed = newer.mapNotNull { release ->
            release.assets.find { it.name == FEED_ASSET && isHttps(it) }?.let { release to it }
        }
        for ((release, feedAsset) in withFeed.take(MAX_FEEDS_READ)) {
            val text = readFeed(feedAsset) ?: continue
            val update = usable(text, release, installed) ?: continue
            return if (installed.certSha256 == setOf(update.certSha256)) {
                GitHubPick.Update(update)
            } else {
                GitHubPick.OtherSigner(update)
            }
        }
        return GitHubPick.NothingInstallable
    }

    private fun usable(text: String, release: GitHubRelease, installed: ApkIdentity): AppUpdateRelease? {
        val parsed = AppUpdateFeed.parseSideload(text, installed.packageName) as? AppUpdateParseResult.Ok ?: return null
        val update = parsed.release
        if (update.signing != AppUpdateRelease.SIGNING_PERMANENT) return null
        if (!AppUpdatePolicy.isNewer(update, installed.versionCode)) return null
        // The APK must be a file of this same release, as GitHub itself describes it.
        val apk = release.assets.find { it.name == update.apk.url.substringAfterLast('/') } ?: return null
        if (!isHttps(apk) || apk.size != update.apk.size) return null
        if (apk.digest != null && apk.digest != "sha256:${update.apk.sha256}") return null
        return update.copy(apk = update.apk.copy(url = apk.url))
    }

    private fun isHttps(asset: GitHubAsset) = asset.url.startsWith("https://")
}
