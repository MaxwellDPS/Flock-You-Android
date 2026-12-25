package com.flockyou.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import com.flockyou.BuildConfig
import com.flockyou.config.NetworkConfig
import com.flockyou.network.TorAwareHttpClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data object UpToDate : AppUpdateState
    data class Available(val release: AppUpdateRelease) : AppUpdateState
    data class Downloading(val release: AppUpdateRelease, val percent: Int) : AppUpdateState
    /** Handed to Android. On success Android stops this process and starts the new version. */
    data class Installing(val versionName: String) : AppUpdateState
    data class NeedsConfirmation(val versionName: String) : AppUpdateState
    /** Newer releases exist or may exist, but none this app may install (no update file, one-off key). */
    data object NothingInstallable : AppUpdateState
    /** The newest version has another signer; Android would refuse it as an update. */
    data class ManualInstall(val versionName: String) : AppUpdateState
    data class Failed(val message: String) : AppUpdateState
}

/** A failure worth showing as is. [transient]: trying again later may work. */
class AppUpdateException(message: String, val transient: Boolean) : IOException(message)

/** Where this build looks for its updates. */
enum class AppUpdateSource {
    /** The ChaOS host's feed per phone model; the APK is signed with that phone's platform key. */
    DEVICE_FEED,
    /** The releases of the app's GitHub repository, see [GitHubReleases]. */
    GITHUB_RELEASES;

    companion object {
        val current: AppUpdateSource
            get() = if (BuildConfig.IS_OEM_BUILD) DEVICE_FEED else GITHUB_RELEASES
    }
}

/**
 * Updates this app: OEM builds from the ChaOS host (the platform-signed copy in the OS image cannot
 * be updated by an app store), sideload builds from GitHub releases. System builds do not have it.
 *
 * It needs no privileged permission. An app may update itself through [PackageInstaller]; Android
 * checks that the new APK has the same signer and is not older. A sideload build also needs the
 * user to allow "Install unknown apps" for it ([installAllowed]).
 */
@Singleton
class AppUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val httpClient: TorAwareHttpClient,
    private val settings: AppUpdateSettingsRepository
) {
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    private val mutex = Mutex()

    /** Looks for a newer version and returns it; null when this is the newest. */
    suspend fun check(): AppUpdateRelease? = mutex.withLock {
        reporting { fetchNewer() }
    }

    /** Checks, then downloads and hands a newer version to Android. */
    suspend fun checkAndInstall(userInitiated: Boolean) = mutex.withLock {
        reporting {
            val release = fetchNewer() ?: return@reporting
            val attempted = settings.settings.first().lastAttemptedVersionCode
            if (!AppUpdatePolicy.mayInstall(release, userInitiated, attempted)) {
                Log.i(TAG, "Version ${release.versionName} was already offered to Android; waiting for the user")
                return@reporting
            }
            when (AppUpdateSource.current) {
                AppUpdateSource.DEVICE_FEED -> installStreamed(release, userInitiated)
                AppUpdateSource.GITHUB_RELEASES -> installChecked(release, userInitiated)
            }
        }
    }

    /** False while Android's "Install unknown apps" setting blocks this app. OEM builds do not ask. */
    fun installAllowed(): Boolean = when (AppUpdateSource.current) {
        AppUpdateSource.DEVICE_FEED -> true
        AppUpdateSource.GITHUB_RELEASES -> context.packageManager.canRequestPackageInstalls()
    }

    internal fun onInstallerState(state: AppUpdateState) {
        _state.value = state
    }

    private suspend fun <T> reporting(block: suspend () -> T): T = try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        _state.value = AppUpdateState.Idle
        throw e
    } catch (e: Exception) {
        val message = when (e) {
            is UnknownHostException, is ConnectException, is SocketTimeoutException, is SSLException ->
                "The update server could not be reached. Try again later"
            else -> e.message ?: e.javaClass.simpleName
        }
        Log.w(TAG, "Update failed: $message")
        settings.recordError(message)
        _state.value = AppUpdateState.Failed(message)
        throw e
    }

    private suspend fun fetchNewer(): AppUpdateRelease? {
        _state.value = AppUpdateState.Checking
        return when (AppUpdateSource.current) {
            AppUpdateSource.DEVICE_FEED -> fetchFromDeviceFeed()
            AppUpdateSource.GITHUB_RELEASES -> fetchFromGitHub()
        }
    }

    private suspend fun fetchFromGitHub(): AppUpdateRelease? {
        val url = GitHubReleases.listUrl(NetworkConfig.GITHUB_REPO_URL)
            ?: throw AppUpdateException("This build has no update address", transient = false)
        val client = httpClient.getClient()
        val list = get(client, url, "The releases page was not found") { body, _ ->
            String(body.readNBytesCompat(GitHubReleases.MAX_LIST_BYTES), Charsets.UTF_8)
        }
        val releases = GitHubReleases.parseList(list)
            ?: throw AppUpdateException("The list of releases is not usable", transient = false)
        val pick = GitHubReleases.pick(releases, ApkIdentity.ofInstalled(context)) { asset ->
            try {
                get(client, asset.url, "The update file is missing") { body, _ ->
                    String(body.readNBytesCompat(AppUpdateFeed.MAX_FEED_BYTES), Charsets.UTF_8)
                }
            } catch (e: AppUpdateException) {
                if (e.transient) throw e
                Log.i(TAG, "Skipping a release: ${e.message}")
                null
            }
        }
        settings.recordCheck()
        return when (pick) {
            is GitHubPick.Update -> {
                _state.value = AppUpdateState.Available(pick.release)
                pick.release
            }
            is GitHubPick.OtherSigner -> {
                reportManualInstall(pick.release)
                null
            }
            GitHubPick.UpToDate -> {
                _state.value = AppUpdateState.UpToDate
                null
            }
            GitHubPick.NothingInstallable -> {
                _state.value = AppUpdateState.NothingInstallable
                null
            }
        }
    }

    /** Stored as well, so the page still says it after an automatic check. */
    private suspend fun reportManualInstall(release: AppUpdateRelease) {
        settings.recordError(AppUpdatePolicy.installByHandMessage(release.versionName))
        _state.value = AppUpdateState.ManualInstall(release.versionName)
    }

    private suspend fun fetchFromDeviceFeed(): AppUpdateRelease? {
        val url = AppUpdateFeed.url(NetworkConfig.APP_UPDATES_URL, context.packageName, Build.DEVICE)
            ?: throw AppUpdateException("This build has no update address", transient = false)
        val text = get(httpClient.getClient(), url, "No update is published for this phone model") { body, _ ->
            val bytes = body.readNBytesCompat(AppUpdateFeed.MAX_FEED_BYTES)
            String(bytes, Charsets.UTF_8)
        }
        val release = when (val result = AppUpdateFeed.parse(text, context.packageName, Build.DEVICE)) {
            is AppUpdateParseResult.Ok -> result.release
            is AppUpdateParseResult.Invalid ->
                throw AppUpdateException("The update file is not usable: ${result.reason}", transient = false)
        }
        settings.recordCheck()
        val newer = AppUpdatePolicy.isNewer(release, BuildConfig.VERSION_CODE.toLong())
        _state.value = if (newer) AppUpdateState.Available(release) else AppUpdateState.UpToDate
        return release.takeIf { newer }
    }

    /** OEM: straight into the installer session, with the v4 signature next to the APK. */
    private suspend fun installStreamed(release: AppUpdateRelease, userInitiated: Boolean) {
        _state.value = AppUpdateState.Downloading(release, 0)
        installSession(release, userInitiated) { session ->
            val client = httpClient.getClient()
            download(client, release.apk, session, APK_NAME) { percent ->
                _state.value = AppUpdateState.Downloading(release, percent)
            }
            release.idsig?.let { download(client, it, session, "$APK_NAME.idsig") {} }
        }
    }

    /**
     * Sideload: into the cache first, because the package name and signing certificate can only be
     * read from a file. An APK that Android would refuse never reaches the installer.
     */
    private suspend fun installChecked(release: AppUpdateRelease, userInitiated: Boolean) {
        if (!installAllowed()) {
            // Not downloaded: without the permission it would be thrown away.
            if (userInitiated) throw AppUpdateException(INSTALL_NOT_ALLOWED, transient = false)
            settings.recordAttempt(release.versionCode)
            AppUpdateNotifier.available(context, release.versionName)
            return
        }
        _state.value = AppUpdateState.Downloading(release, 0)
        val dir = File(context.cacheDir, DOWNLOAD_DIR)
        try {
            dir.deleteRecursively()
            if (!dir.mkdirs()) throw AppUpdateException("There is no room for the download", transient = false)
            val apk = File(dir, APK_NAME)
            get(httpClient.getClient(), release.apk.url, "The update is no longer published") { body, _ ->
                apk.outputStream().use { out ->
                    copyVerified(body, out, release.apk) { percent ->
                        _state.value = AppUpdateState.Downloading(release, percent)
                    }
                }
            }
            when (AppUpdatePolicy.apkProblem(ApkIdentity.ofFile(context, apk), ApkIdentity.ofInstalled(context), release)) {
                null -> installSession(release, userInitiated) { session ->
                    session.openWrite(APK_NAME, 0, release.apk.size).use { out ->
                        apk.inputStream().use { it.copyTo(out, BUFFER_SIZE) }
                        session.fsync(out)
                    }
                }
                ApkProblem.OTHER_SIGNER -> reportManualInstall(release)
                ApkProblem.UNREADABLE ->
                    throw AppUpdateException("The downloaded file is not a readable app; nothing was installed", transient = false)
                ApkProblem.OTHER_APP -> throw AppUpdateException(
                    "The download is a different app than this one, so it cannot be an update; nothing was installed",
                    transient = false
                )
                ApkProblem.WRONG_VERSION ->
                    throw AppUpdateException("The download is not the published version; nothing was installed", transient = false)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private suspend fun installSession(
        release: AppUpdateRelease,
        userInitiated: Boolean,
        write: suspend (PackageInstaller.Session) -> Unit
    ) {
        val installer = context.packageManager.packageInstaller
        // Sessions of an earlier run that died half way would keep their partial download.
        installer.mySessions.forEach { old -> runCatching { installer.abandonSession(old.sessionId) } }

        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(release.apk.size + (release.idsig?.size ?: 0L))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                write(session)
                settings.recordAttempt(release.versionCode)
                _state.value = AppUpdateState.Installing(release.versionName)
                session.commit(statusIntent(sessionId, release.versionName, userInitiated).intentSender)
                committed = true
            }
        } finally {
            if (!committed) runCatching { installer.abandonSession(sessionId) }
        }
    }

    private suspend fun download(
        client: OkHttpClient,
        file: AppUpdateFile,
        session: PackageInstaller.Session,
        name: String,
        onPercent: (Int) -> Unit
    ) {
        get(client, file.url, "The update is no longer published") { body, _ ->
            session.openWrite(name, 0, file.size).use { out ->
                copyVerified(body, out, file, onPercent)
                session.fsync(out)
            }
        }
    }

    private suspend fun <T> get(
        client: OkHttpClient,
        url: String,
        notFound: String,
        read: suspend (InputStream, Long) -> T
    ): T {
        val request = Request.Builder().url(url)
            .header("Cache-Control", "no-cache")
            // Says nothing about the app, its version or the phone. GitHub refuses requests without one.
            .header("User-Agent", "okhttp")
            .build()
        // A redirect to http would give away what is being fetched, so it is not followed.
        val httpsOnly = client.newBuilder().followSslRedirects(false).build()
        httpsOnly.newCall(request).execute().use { response ->
            if (!response.request.isHttps || response.isRedirect) {
                throw AppUpdateException("The update server redirected to an unencrypted address", transient = false)
            }
            when {
                response.code == 404 ->
                    throw AppUpdateException(notFound, transient = false)
                isRateLimited(response.code, response.header("x-ratelimit-remaining"), response.header("retry-after")) ->
                    // Not transient: an early retry only uses up the next allowance.
                    throw AppUpdateException(
                        "The update server limits how often one internet address may ask. Try again in an hour",
                        transient = false
                    )
                !response.isSuccessful ->
                    throw AppUpdateException("The update server answered HTTP ${response.code}", transient = response.code >= 500)
            }
            val body = response.body ?: throw AppUpdateException("Empty answer from the update server", transient = true)
            return read(body.byteStream(), body.contentLength())
        }
    }

    private fun statusIntent(sessionId: Int, versionName: String, userInitiated: Boolean): PendingIntent {
        val intent = Intent(context, AppUpdateReceiver::class.java)
            .setAction(AppUpdateReceiver.ACTION_INSTALL_STATUS)
            .putExtra(AppUpdateReceiver.EXTRA_VERSION_NAME, versionName)
            .putExtra(AppUpdateReceiver.EXTRA_USER_INITIATED, userInitiated)
        // Mutable: Android adds the result to it. The intent names our own unexported receiver.
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, sessionId, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
    }

    companion object {
        private const val TAG = "AppUpdater"
        private const val APK_NAME = "base.apk"
        private const val BUFFER_SIZE = 64 * 1024
        private const val DOWNLOAD_DIR = "app_update"
        private const val INSTALL_NOT_ALLOWED =
            "Android does not allow this app to install apps yet. Allow it on this page, then try again"

        /** GitHub answers 403 or 429 when an address has used up its 60 anonymous requests an hour. */
        internal fun isRateLimited(code: Int, remaining: String?, retryAfter: String?): Boolean =
            code == 429 || (code == 403 && (remaining == "0" || retryAfter != null))

        /** Copies [input] to [out]; throws unless it has exactly the published size and hash. */
        internal suspend fun copyVerified(
            input: InputStream,
            out: OutputStream,
            file: AppUpdateFile,
            onPercent: (Int) -> Unit
        ) {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(BUFFER_SIZE)
            var total = 0L
            var lastPercent = -1
            while (true) {
                kotlin.coroutines.coroutineContext.ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > file.size) throw AppUpdateException("The download is larger than published", transient = false)
                digest.update(buffer, 0, read)
                out.write(buffer, 0, read)
                val percent = (total * 100 / file.size).toInt()
                if (percent != lastPercent) {
                    lastPercent = percent
                    onPercent(percent)
                }
            }
            if (total != file.size) throw AppUpdateException("The download stopped early", transient = true)
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != file.sha256) throw AppUpdateException("The download does not match its published hash", transient = false)
        }

        private fun InputStream.readNBytesCompat(limit: Long): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val read = read(buffer)
                if (read < 0) return out.toByteArray()
                out.write(buffer, 0, read)
                if (out.size() > limit) throw AppUpdateException("The update file is too large", transient = false)
            }
        }
    }
}
