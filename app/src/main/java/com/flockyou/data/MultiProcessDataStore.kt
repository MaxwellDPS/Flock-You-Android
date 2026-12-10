package com.flockyou.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.MultiProcessDataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.preferencesDataStoreFile
import okio.buffer
import okio.sink
import okio.source
import java.io.InputStream
import java.io.OutputStream
import kotlin.properties.ReadOnlyProperty
import kotlin.reflect.KProperty

/**
 * Drop-in replacement for `preferencesDataStore(name = ...)` that is safe to use from
 * more than one process.
 *
 * The app runs in two processes: the UI process and the `:scanning` service process.
 * The stock `preferencesDataStore` delegate is single-process: each process caches the
 * file and never notices the other's writes, so a setting changed in the UI (disable the
 * microphone, enable ephemeral mode, stop storing location, ...) did not reach the running
 * service until its process happened to restart.
 *
 * This delegate builds the store with [MultiProcessDataStoreFactory], which coordinates
 * readers and writers across processes and invalidates caches when the file changes.
 * It reads and writes the same `files/datastore/<name>.preferences_pb` file in the same
 * format, so existing settings carry over unchanged.
 *
 * IMPORTANT: a given file must be opened through this delegate everywhere. Opening the
 * same file with the single-process `preferencesDataStore` elsewhere defeats the
 * coordination and can lose writes.
 */
fun multiProcessPreferencesDataStore(
    name: String
): ReadOnlyProperty<Context, DataStore<Preferences>> = MultiProcessPreferencesDataStoreDelegate(name)

private class MultiProcessPreferencesDataStoreDelegate(
    private val name: String
) : ReadOnlyProperty<Context, DataStore<Preferences>> {

    private val lock = Any()

    @Volatile
    private var instance: DataStore<Preferences>? = null

    override fun getValue(thisRef: Context, property: KProperty<*>): DataStore<Preferences> {
        return instance ?: synchronized(lock) {
            instance ?: run {
                val appContext = thisRef.applicationContext
                MultiProcessDataStoreFactory.create(
                    serializer = StreamPreferencesSerializer,
                    produceFile = { appContext.preferencesDataStoreFile(name) }
                ).also { instance = it }
            }
        }
    }
}

/**
 * Adapts the library's okio-based [PreferencesSerializer] to the stream-based
 * [Serializer] that [MultiProcessDataStoreFactory] expects. Same on-disk format.
 */
private object StreamPreferencesSerializer : Serializer<Preferences> {
    override val defaultValue: Preferences
        get() = PreferencesSerializer.defaultValue

    override suspend fun readFrom(input: InputStream): Preferences =
        PreferencesSerializer.readFrom(input.source().buffer())

    override suspend fun writeTo(t: Preferences, output: OutputStream) {
        val sink = output.sink().buffer()
        PreferencesSerializer.writeTo(t, sink)
        // Flush only: DataStore owns the underlying stream and closes/syncs it itself.
        sink.flush()
    }
}
