package com.flockyou.ui.screens.settings

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flockyou.adsb.history.AircraftPhotoFetcher
import com.flockyou.adsb.history.AircraftPhotoResult
import com.flockyou.ui.theme.FlockTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** The picture of one aircraft on a sheet. */
sealed class AircraftPhotoUi {
    data object Loading : AircraftPhotoUi()
    class Shown(val image: ImageBitmap, val credit: String) : AircraftPhotoUi()
    data class Message(val text: String) : AircraftPhotoUi()
}

/** Wording of the picture button and its outcomes (unit tested). */
object AircraftPhotoText {
    const val BUTTON = "Load picture"
    const val NOTE =
        "Asks planespotters.net and hexdb.io for a picture of this aircraft. They see the aircraft address and " +
            "your network address (the Tor exit when Tor is on). Nothing is loaded until you tap, and the picture is not saved."

    fun credit(result: AircraftPhotoResult.Found): String =
        "Picture from ${result.source.site}" + if (result.viaTor) ", loaded over Tor" else ""

    fun message(result: AircraftPhotoResult): String = when (result) {
        is AircraftPhotoResult.Found -> "The picture could not be shown."
        AircraftPhotoResult.NoPicture -> "Neither site has a picture of this aircraft."
        AircraftPhotoResult.Refused ->
            "planespotters.net asked for a browser check and hexdb.io has no picture. Open Planespotters in the browser instead."
        is AircraftPhotoResult.TorUnavailable -> "Tor is on but not available, so nothing was sent. ${result.reason}."
        is AircraftPhotoResult.Failed -> "The picture could not be loaded (${result.reason})."
    }
}

@HiltViewModel
class AircraftPhotoViewModel @Inject constructor(private val fetcher: AircraftPhotoFetcher) : ViewModel() {
    private val _photos = MutableStateFlow<Map<String, AircraftPhotoUi>>(emptyMap())
    /** By aircraft address; an aircraft without an entry was not asked for. Memory only. */
    val photos: StateFlow<Map<String, AircraftPhotoUi>> = _photos

    /** The user tapped "Load picture" for this aircraft. */
    fun load(icaoHex: String) {
        val key = icaoHex.uppercase()
        if (_photos.value[key] is AircraftPhotoUi.Loading || _photos.value[key] is AircraftPhotoUi.Shown) return
        _photos.update { it + (key to AircraftPhotoUi.Loading) }
        viewModelScope.launch {
            val result = fetcher.fetch(key)
            val ui = if (result is AircraftPhotoResult.Found) {
                val bitmap = withContext(Dispatchers.Default) { decode(result.image) }
                if (bitmap != null) AircraftPhotoUi.Shown(bitmap, AircraftPhotoText.credit(result))
                else AircraftPhotoUi.Message(AircraftPhotoText.message(result))
            } else {
                AircraftPhotoUi.Message(AircraftPhotoText.message(result))
            }
            // Keep a few pictures at most: each is a decoded bitmap
            _photos.update { old -> (old - key).entries.toList().takeLast(MAX_KEPT - 1).associate { it.key to it.value } + (key to ui) }
        }
    }

    /** Decoded at a size for the sheet; the file is untrusted, so bounds are read first. */
    private fun decode(bytes: ByteArray): ImageBitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_EDGE_PX || bounds.outHeight / sample > MAX_EDGE_PX) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    }.getOrNull()

    private companion object {
        const val MAX_EDGE_PX = 1_600
        const val MAX_KEPT = 4
    }
}

/**
 * "Load picture" for one aircraft, under the lookup links. Nothing is requested until the
 * button is tapped ([AircraftPhotoFetcher]).
 */
@Composable
fun AircraftPhotoSection(icaoHex: String, modifier: Modifier = Modifier, viewModel: AircraftPhotoViewModel = hiltViewModel()) {
    val photos by viewModel.photos.collectAsStateWithLifecycle()
    val spacing = FlockTheme.spacing
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
        when (val photo = photos[icaoHex.uppercase()]) {
            null -> {
                OutlinedButton(onClick = { viewModel.load(icaoHex) }) {
                    Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                    Text(" " + AircraftPhotoText.BUTTON)
                }
                Text(AircraftPhotoText.NOTE, style = MaterialTheme.typography.bodySmall, color = muted)
            }
            AircraftPhotoUi.Loading -> Row(
                horizontalArrangement = Arrangement.spacedBy(spacing.sm), verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(FlockTheme.sizes.iconSm), strokeWidth = 2.dp)
                Text("Loading picture", style = MaterialTheme.typography.bodySmall, color = muted)
            }
            is AircraftPhotoUi.Shown -> {
                Image(
                    bitmap = photo.image,
                    contentDescription = "Picture of aircraft $icaoHex",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).clip(RoundedCornerShape(8.dp))
                )
                Text(
                    photo.credit + ". The photographer is named on the site.",
                    style = MaterialTheme.typography.bodySmall, color = muted
                )
            }
            is AircraftPhotoUi.Message -> Text(photo.text, style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
}
