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
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data object UpToDate : AppUpdateState
    data class Available(val release: AppUpdateRelease) : AppUpdateState
    data class Downloading(val release: AppUpdateRelease, val percent: Int) : AppUpdateState
    /** Handed to Android. On success Android stops this process and starts the new version. */
    data class Installing(val versionName: String) : AppUpdateState
    data class NeedsConfirmation(val versionName: String) : AppUpdateState
    data class Failed(val message: String) : AppUpdateState
}

/** A failure worth showing as is. [transient]: trying again later may work. */
class AppUpdateException(message: String, val transient: Boolean) : IOException(message)

/**
 * Updates this app from the ChaOS host, for OEM builds only: the platform-signed copy in the OS
 * image cannot be updated by an app store, and an OS build only to ship a new APK is slow.
 *
 * It needs no privileged permission. An app may update itself through [PackageInstaller]; Android
 * checks that the new APK has the same signer and is not older.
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
            install(release, userInitiated)
        }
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
        val message = e.message ?: e.javaClass.simpleName
        Log.w(TAG, "Update failed: $message")
        settings.recordError(message)
        _state.value = AppUpdateState.Failed(message)
        throw e
    }

    private suspend fun fetchNewer(): AppUpdateRelease? {
        _state.value = AppUpdateState.Checking
        val url = AppUpdateFeed.url(NetworkConfig.APP_UPDATES_URL, context.packageName, Build.DEVICE)
            ?: throw AppUpdateException("This build has no update address", transient = false)
        val text = get(httpClient.getClient(), url) { body, _ ->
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

    private suspend fun install(release: AppUpdateRelease, userInitiated: Boolean) {
        _state.value = AppUpdateState.Downloading(release, 0)
        val installer = context.packageManager.packageInstaller
        // Sessions of an earlier run that died half way would keep their partial download.
        installer.mySessions.forEach { old -> runCatching { installer.abandonSession(old.sessionId) } }

        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(release.apk.size + release.idsig.size)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                val client = httpClient.getClient()
                download(client, release.apk, session, APK_NAME) { percent ->
                    _state.value = AppUpdateState.Downloading(release, percent)
                }
                download(client, release.idsig, session, "$APK_NAME.idsig") {}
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
        get(client, file.url) { body, _ ->
            session.openWrite(name, 0, file.size).use { out ->
                copyVerified(body, out, file, onPercent)
                session.fsync(out)
            }
        }
    }

    private suspend fun <T> get(
        client: OkHttpClient,
        url: String,
        read: suspend (InputStream, Long) -> T
    ): T {
        val request = Request.Builder().url(url).header("Cache-Control", "no-cache").build()
        client.newCall(request).execute().use { response ->
            // A redirect to http would give away what is being fetched.
            if (!response.request.isHttps) {
                throw AppUpdateException("The update server redirected to an unencrypted address", transient = false)
            }
            when {
                response.code == 404 ->
                    throw AppUpdateException("No update is published for this phone model", transient = false)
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
