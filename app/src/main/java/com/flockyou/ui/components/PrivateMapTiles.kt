package com.flockyou.ui.components

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.flockyou.config.NetworkConfig
import com.flockyou.data.NetworkSettingsRepository
import com.flockyou.network.TorAwareHttpClient
import com.flockyou.network.TorUnavailableException
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.MapTileProviderBasic
import org.osmdroid.tileprovider.modules.CantContinueException
import org.osmdroid.tileprovider.modules.IFilesystemCache
import org.osmdroid.tileprovider.modules.INetworkAvailablityCheck
import org.osmdroid.tileprovider.modules.MapTileDownloader
import org.osmdroid.tileprovider.modules.TileDownloader
import org.osmdroid.tileprovider.tilesource.BitmapTileSourceBase
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.views.MapView
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * Map tiles without leaking more than necessary.
 *
 * Every tile request tells the tile server the device's IP address and which area is being
 * looked at (at zoom 16 around a detection, roughly where the detection was). So:
 * - tiles are fetched through the same client the rest of the app uses for network access
 *   ([TorAwareHttpClient]): over the Tor SOCKS proxy (remote DNS) when the Tor setting is on;
 *   when Tor is on but unavailable nothing is loaded at all (fail closed);
 * - the User-Agent does not name this app;
 * - nothing is loaded until the user has seen, once, that tiles come from a third-party server.
 *
 * Callers must also check OemFeatureFlags.MAP_ENABLED before showing any map.
 */

/** Library identifier shared by many osmdroid apps; deliberately does not name this app. */
internal const val MAP_TILE_USER_AGENT = "osmdroid/6.1.18"

private const val TAG = "PrivateMapTiles"
private const val PREFS = "flockyou_prefs"
private const val PREF_MAP_TILE_NOTICE_ACK = "map_tile_notice_acknowledged"
private const val TOR_RECHECK_MS = 5_000L

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface MapTilesEntryPoint {
    fun torAwareHttpClient(): TorAwareHttpClient
    fun networkSettingsRepository(): NetworkSettingsRepository
}

/** How map tiles may be fetched right now. */
sealed interface MapTileAccess {
    object Checking : MapTileAccess
    data class Ready(val client: OkHttpClient, val viaTor: Boolean) : MapTileAccess
    data class TorUnavailable(val reason: String) : MapTileAccess
}

/**
 * The tile client for the current network settings, re-evaluated when the settings change and,
 * while Tor is required but unavailable, every few seconds (Orbot may be started meanwhile).
 */
@Composable
fun rememberMapTileAccess(): State<MapTileAccess> {
    val appContext = LocalContext.current.applicationContext
    val entryPoint = remember(appContext) {
        EntryPointAccessors.fromApplication(appContext, MapTilesEntryPoint::class.java)
    }
    return produceState<MapTileAccess>(MapTileAccess.Checking, entryPoint) {
        entryPoint.networkSettingsRepository().settings.distinctUntilChanged().collectLatest { settings ->
            while (true) {
                val access = withContext(Dispatchers.IO) {
                    try {
                        MapTileAccess.Ready(
                            entryPoint.torAwareHttpClient().getClientForSettings(settings),
                            viaTor = settings.useTorProxy
                        )
                    } catch (e: TorUnavailableException) {
                        MapTileAccess.TorUnavailable(e.message ?: "Tor is not available")
                    } catch (e: Exception) {
                        // Never fall back to a direct connection when Tor was asked for
                        if (settings.useTorProxy) {
                            MapTileAccess.TorUnavailable(e.message ?: "Tor is not available")
                        } else {
                            throw e
                        }
                    }
                }
                value = access
                if (access is MapTileAccess.Ready) break
                delay(TOR_RECHECK_MS)
            }
        }
    }
}

private fun mapNoticeAcknowledged(context: Context): Boolean =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PREF_MAP_TILE_NOTICE_ACK, false)

private fun acknowledgeMapNotice(context: Context) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .edit().putBoolean(PREF_MAP_TILE_NOTICE_ACK, true).apply()
}

/** Host name of the configured tile server, for the notice. */
private fun tileServerHost(): String =
    NetworkConfig.MAP_TILE_SERVERS.firstOrNull()
        ?.let { runCatching { java.net.URI(it).host }.getOrNull() }
        ?: "the map tile server"

/**
 * Shows [content] with a ready tile client only when map tiles may be fetched: after the
 * one-time third-party notice was acknowledged, and through Tor when the Tor setting is on.
 * Otherwise shows a placeholder and loads nothing.
 */
@Composable
fun PrivateMapGate(
    modifier: Modifier = Modifier,
    content: @Composable (client: OkHttpClient) -> Unit
) {
    val context = LocalContext.current
    var acknowledged by remember { mutableStateOf(mapNoticeAcknowledged(context)) }
    if (!acknowledged) {
        MapPlaceholder(
            modifier = modifier,
            icon = Icons.Default.Map,
            text = "Showing the map downloads tiles from ${tileServerHost()}. That server sees " +
                "your IP address (unless Tor is on) and which area you are viewing, which can " +
                "reveal where a detection happened.",
            actionLabel = "Load map",
            onAction = {
                acknowledgeMapNotice(context)
                acknowledged = true
            }
        )
        return
    }
    when (val access = rememberMapTileAccess().value) {
        MapTileAccess.Checking -> Box(modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(modifier = Modifier.semantics { contentDescription = "Loading map" })
        }
        is MapTileAccess.TorUnavailable -> MapPlaceholder(
            modifier = modifier,
            icon = Icons.Default.VpnLock,
            text = "Map hidden: Tor is enabled but not available, so no map tiles are " +
                "downloaded. Start Orbot to show the map."
        )
        is MapTileAccess.Ready -> content(access.client)
    }
}

@Composable
private fun MapPlaceholder(
    modifier: Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    actionLabel: String? = null,
    onAction: () -> Unit = {}
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (actionLabel != null) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

/**
 * A MapView whose tiles are downloaded only with [client] (never osmdroid's own
 * HttpURLConnection, which ignores the app's Tor setting).
 */
fun createPrivateMapView(context: Context, client: OkHttpClient, tileSource: ITileSource): MapView {
    Configuration.getInstance().apply {
        userAgentValue = MAP_TILE_USER_AGENT
        // Shared tile cache location (was set by the map screen before)
        osmdroidBasePath = context.getExternalFilesDir(null)
        osmdroidTileCache = context.getExternalFilesDir("tiles")
    }
    val provider = PrivateTileProvider(context, tileSource)
    provider.setTileDownloader(OkHttpTileDownloader(client))
    return MapView(context, provider).apply { setTileSource(tileSource) }
}

/** Tile provider whose network module uses a caller-supplied [TileDownloader]. */
private class PrivateTileProvider(context: Context, tileSource: ITileSource) :
    MapTileProviderBasic(context, tileSource) {

    // Assigned from the superclass constructor (createDownloaderProvider), so it must not have
    // an initializer, which would run afterwards and overwrite it.
    private lateinit var downloader: MapTileDownloader

    override fun createDownloaderProvider(
        networkAvailabilityCheck: INetworkAvailablityCheck?,
        tileSource: ITileSource?
    ): MapTileDownloader {
        val created = super.createDownloaderProvider(networkAvailabilityCheck, tileSource)
        // The default downloader must never run: until replaced it refuses every tile
        created.setTileDownloader(RefusingTileDownloader)
        downloader = created
        return created
    }

    fun setTileDownloader(tileDownloader: TileDownloader) {
        downloader.setTileDownloader(tileDownloader)
    }
}

private object RefusingTileDownloader : TileDownloader() {
    override fun downloadTile(
        pMapTileIndex: Long,
        pRedirectCount: Int,
        pTargetUrl: String?,
        pFilesystemCache: IFilesystemCache?,
        pTileSource: OnlineTileSourceBase?
    ): Drawable? = null
}

/** Downloads tiles with OkHttp: the app's proxy settings and a generic User-Agent. */
private class OkHttpTileDownloader(private val client: OkHttpClient) : TileDownloader() {
    override fun downloadTile(
        pMapTileIndex: Long,
        pRedirectCount: Int,
        pTargetUrl: String?,
        pFilesystemCache: IFilesystemCache?,
        pTileSource: OnlineTileSourceBase?
    ): Drawable? {
        if (pTargetUrl.isNullOrEmpty() || pTileSource == null) return null
        val request = try {
            Request.Builder()
                .url(pTargetUrl)
                .header("User-Agent", MAP_TILE_USER_AGENT)
                .build()
        } catch (e: IllegalArgumentException) {
            return null
        }
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val bytes = response.body?.bytes() ?: return null
                val expiration = computeExpirationTime(
                    response.header("Expires"),
                    response.header("Cache-Control"),
                    System.currentTimeMillis()
                )
                pFilesystemCache?.saveFile(pTileSource, pMapTileIndex, ByteArrayInputStream(bytes), expiration)
                pTileSource.getDrawable(ByteArrayInputStream(bytes))
            }
        } catch (e: BitmapTileSourceBase.LowMemoryException) {
            throw CantContinueException(e)
        } catch (e: IOException) {
            // Includes "Tor proxy refused": the tile is simply not shown
            Log.d(TAG, "Tile download failed: ${e.javaClass.simpleName}")
            null
        }
    }
}
