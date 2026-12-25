package com.flockyou.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.security.MessageDigest

/** What Android compares when an app is updated: name, version and signing certificates. */
data class ApkIdentity(
    val packageName: String,
    val versionCode: Long,
    /** SHA-256 of each current signing certificate, lower-case hex. */
    val certSha256: Set<String>
) {
    @Suppress("DEPRECATION") // the flag-object overloads need API 33; GET_SIGNATURES is all API 26 has
    companion object {
        // Both flags: before Android 10 an APK file's certificates are only read for GET_SIGNATURES.
        private val FLAGS: Int
            get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNATURES or PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }

        fun ofInstalled(context: Context): ApkIdentity =
            of(context.packageManager.getPackageInfo(context.packageName, FLAGS))

        /** Null when [file] is not an APK Android can read. */
        fun ofFile(context: Context, file: File): ApkIdentity? =
            context.packageManager.getPackageArchiveInfo(file.absolutePath, FLAGS)?.let(::of)

        private fun of(info: PackageInfo): ApkIdentity {
            val current = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.apkContentsSigners
            } else {
                null
            }
            val signers = current?.takeIf { it.isNotEmpty() } ?: info.signatures
            return ApkIdentity(
                packageName = info.packageName,
                versionCode = PackageInfoCompat.getLongVersionCode(info),
                certSha256 = signers.orEmpty().map { sha256Hex(it.toByteArray()) }.toSet()
            )
        }

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
