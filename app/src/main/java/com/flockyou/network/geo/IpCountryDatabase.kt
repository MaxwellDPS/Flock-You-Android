package com.flockyou.network.geo

import android.content.Context
import android.net.Uri
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.channels.FileChannel
import javax.inject.Inject
import javax.inject.Singleton

/** Country of an IP address as stored in the imported database. */
data class IpCountry(val country: String?, val countryCode: String?)

/** What is known about the imported database file. */
data class IpCountryDatabaseInfo(
    val databaseType: String,
    val buildEpochSeconds: Long,
    val sizeBytes: Long
)

/**
 * Country lookup for an IP address, answered on the phone from a database file the user
 * imports. Nothing is sent anywhere: the app used to be able to ask a web service for the
 * country of the Tor exit address, and this replaces that request.
 *
 * The expected file is the free "IPinfo Lite" database in MMDB format
 * (https://ipinfo.io/lite, CC BY-SA 4.0, attribution required). The app does not download it
 * and does not ship it; the user gets it from IPinfo with their own account and picks the file.
 * Any MaxMind-DB file whose records carry `country` / `country_code` (IPinfo) or
 * `country.iso_code` / `country.names.en` (GeoLite2 layout) works.
 *
 * The file is copied to app storage and memory-mapped; it is public data, not user data.
 */
@Singleton
class IpCountryDatabase @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val lock = Any()
    private var reader: MmdbReader? = null
    private var readerLoaded = false

    private val file: File
        get() = File(File(context.filesDir, DIRECTORY), FILE_NAME)

    /** Details of the installed database, or null when none is installed or it cannot be read. */
    fun info(): IpCountryDatabaseInfo? {
        val r = openReader() ?: return null
        return IpCountryDatabaseInfo(r.databaseType, r.buildEpochSeconds, file.length())
    }

    /** Country of [ip] (an IPv4 or IPv6 literal), or null without a database or a match. */
    fun lookup(ip: String): IpCountry? {
        val address = IpLiteral.parse(ip) ?: return null
        val r = openReader() ?: return null
        return try {
            countryOf(r.lookup(address))
        } catch (e: IOException) {
            Log.w(TAG, "Country database lookup failed: ${e.message}")
            null
        }
    }

    /**
     * Copies the file behind [uri] into app storage and makes it the database. The file is
     * checked before the old one is replaced; a file that is not a readable database is
     * refused and the old one stays.
     */
    suspend fun importFrom(uri: Uri): Result<IpCountryDatabaseInfo> = withContext(Dispatchers.IO) {
        val target = file
        val temp = File(target.parentFile, "$FILE_NAME.importing")
        try {
            target.parentFile?.mkdirs()
            val input = context.contentResolver.openInputStream(uri)
                ?: return@withContext Result.failure(IOException("Could not open the file"))
            input.use { source ->
                temp.outputStream().use { sink ->
                    val chunk = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = source.read(chunk)
                        if (n < 0) break
                        total += n
                        if (total > MAX_FILE_BYTES) throw IOException("File is larger than ${MAX_FILE_BYTES / (1024 * 1024)} MB")
                        sink.write(chunk, 0, n)
                    }
                }
            }
            val checked = map(temp) // throws MmdbFormatException when it is not a database
            val info = IpCountryDatabaseInfo(checked.databaseType, checked.buildEpochSeconds, temp.length())
            synchronized(lock) {
                if (!temp.renameTo(target)) throw IOException("Could not store the database")
                reader = null
                readerLoaded = false
            }
            Log.i(TAG, "Country database imported: type=${info.databaseType} bytes=${info.sizeBytes}")
            Result.success(info)
        } catch (e: Exception) {
            temp.delete()
            Log.w(TAG, "Country database import refused: ${e.message}")
            Result.failure(e)
        }
    }

    /** Deletes the imported database. */
    fun remove() {
        synchronized(lock) {
            file.delete()
            reader = null
            readerLoaded = false
        }
    }

    private fun openReader(): MmdbReader? = synchronized(lock) {
        if (!readerLoaded) {
            readerLoaded = true
            reader = try {
                if (file.isFile) map(file) else null
            } catch (e: Exception) {
                Log.w(TAG, "Country database cannot be read: ${e.message}")
                null
            }
        }
        reader
    }

    private fun map(source: File): MmdbReader {
        if (source.length() > Int.MAX_VALUE) throw IOException("File too large to map")
        FileInputStream(source).use { stream ->
            // The mapping stays valid after the stream is closed and after the file is replaced.
            return MmdbReader(stream.channel.map(FileChannel.MapMode.READ_ONLY, 0, source.length()))
        }
    }

    companion object {
        private const val TAG = "IpCountryDatabase"
        private const val DIRECTORY = "ipinfo"
        private const val FILE_NAME = "ip_country.mmdb"
        /** IPinfo Lite is about 42 MB (ipinfo.io/developers/ipinfo-lite-database, December 2026). */
        private const val MAX_FILE_BYTES = 256L * 1024 * 1024

        /** Pulls the country out of a record in IPinfo or GeoLite2 layout. */
        internal fun countryOf(record: Any?): IpCountry? {
            val map = record as? Map<*, *> ?: return null
            // IPinfo Lite: flat strings
            val flatCode = (map["country_code"] as? String)?.takeIf { it.isNotBlank() }
            val flatName = (map["country"] as? String)?.takeIf { it.isNotBlank() }
            if (flatCode != null || flatName != null) {
                return IpCountry(country = flatName?.take(64), countryCode = flatCode?.take(8))
            }
            // GeoLite2 layout: country { iso_code, names { en } }
            val nested = map["country"] as? Map<*, *> ?: return null
            val code = (nested["iso_code"] as? String)?.takeIf { it.isNotBlank() }
            val name = ((nested["names"] as? Map<*, *>)?.get("en") as? String)?.takeIf { it.isNotBlank() }
            if (code == null && name == null) return null
            return IpCountry(country = name?.take(64), countryCode = code?.take(8))
        }
    }
}
