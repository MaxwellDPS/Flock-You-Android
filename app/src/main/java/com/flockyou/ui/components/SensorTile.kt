package com.flockyou.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * One tile of the Home "Sensors" grid (and similar summary grids): protocol hue square (or icon
 * tinted with the hue), sensor name and a one-line state such as "1 HIGH", "Clear · 41 networks"
 * or "Paused · device idle".
 *
 * State line colour:
 * - [threatLevel] set: the level's text colour (compared by meaning, not by colour alone: the
 *   state text names the level).
 * - otherwise [stateTone] WARNING / ERROR / PAUSED: that status colour.
 * - otherwise `onSurfaceVariant`.
 *
 * [advancedDetail] (raw counts, last pass time...) renders only in advanced mode, in the mono
 * data style. The whole tile is one button with a merged description "name, state" (see
 * [sensorTileDescription]); [spokenStateText] replaces the state in that description when the
 * drawn text is terse (the [SubsystemStatus] overload passes "Paused, device idle").
 * No animations.
 */
@Composable
fun SensorTile(
    name: String,
    hue: Color,
    stateText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    stateTone: StatusTone? = null,
    threatLevel: ThreatLevel? = null,
    icon: ImageVector? = null,
    advancedDetail: String? = null,
    enabled: Boolean = true,
    spokenStateText: String? = null
) {
    val advancedMode = LocalAdvancedMode.current
    val showDetail = advancedMode && !advancedDetail.isNullOrBlank()
    val emphasisTone = stateTone?.takeIf {
        it == StatusTone.WARNING || it == StatusTone.ERROR || it == StatusTone.PAUSED
    }
    val stateColor = when {
        threatLevel != null -> threatLevel.toTextColor()
        emphasisTone != null -> emphasisTone.color()
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    // Colour (hue square, state colour, Paused tone) is never the only carrier: the tile is one button read as
    // "<name>, <state>[, <detail>]", e.g. "Wi-Fi, Paused, device idle".
    val description = sensorTileDescription(name, spokenStateText ?: stateText, advancedDetail.takeIf { showDetail })

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = FlockTheme.sizes.rowMinHeight)
            .clip(FlockTheme.shapes.md)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = SENSOR_TILE_CLICK_LABEL,
                onClick = onClick
            )
            .semantics { contentDescription = description },
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Row(
            modifier = Modifier
                .clearAndSetSemantics { }
                .padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.sm)
                .then(if (enabled) Modifier else Modifier.alpha(FlockTheme.opacity.disabled)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = hue,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(FlockTheme.sizes.iconXs)
                        .clip(FlockTheme.shapes.xs)
                        .background(hue)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stateText,
                    style = MaterialTheme.typography.bodySmall,
                    color = stateColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (showDetail) {
                    Text(
                        text = advancedDetail.orEmpty(),
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Convenience overload for a tile driven by a [SubsystemStatus]: the state line is the
 * presentation label plus its detail (e.g. "Paused · device idle"), so the detail is never dropped.
 */
@Composable
fun SensorTile(
    name: String,
    hue: Color,
    status: SubsystemStatus,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    advancedDetail: String? = null,
    enabled: Boolean = true
) {
    // SubsystemStatus is a sealed class from the service layer and is not annotated, so the compiler treats this
    // parameter as unstable; the tile body below receives plain Strings and stays skippable.
    val presentation = status.presentation()
    SensorTile(
        name = name,
        hue = hue,
        stateText = presentation.oneLine(),
        onClick = onClick,
        modifier = modifier,
        stateTone = presentation.tone,
        icon = icon,
        advancedDetail = advancedDetail,
        enabled = enabled,
        spokenStateText = presentation.spoken()
    )
}

/** TalkBack action label of a tile: "Double-tap to open sensor". */
internal const val SENSOR_TILE_CLICK_LABEL = "open sensor"

/**
 * The spoken description of a [SensorTile]: "<name>, <state>[, <detail>]". The middle dot of the drawn state line
 * ("Paused · device idle") is read as a pause, so "Wi-Fi, Paused, device idle". [advancedDetail] is included only
 * when the tile shows it (advanced mode); a blank detail is left out.
 */
internal fun sensorTileDescription(name: String, stateText: String, advancedDetail: String?): String =
    listOfNotNull(name, spokenSeparators(stateText), advancedDetail?.takeIf { it.isNotBlank() }?.let(::spokenSeparators))
        .filter { it.isNotBlank() }
        .joinToString(", ")

/** Replaces the " · " separator used in drawn status lines with a spoken comma. */
internal fun spokenSeparators(text: String): String = text.replace(" · ", ", ").trim()

// ==================== PREVIEWS ====================

@Composable
private fun SensorGridPreviewContent() {
    val tiles: List<@Composable (Modifier) -> Unit> = listOf(
        { m ->
            SensorTile(
                "Cellular", DetectionProtocol.CELLULAR.toColor(), "1 HIGH", {}, m,
                threatLevel = ThreatLevel.HIGH, advancedDetail = "LTE 310-260 · cid 41022"
            )
        },
        { m ->
            SensorTile(
                "Bluetooth LE", DetectionProtocol.BLUETOOTH_LE.toColor(), "1 MEDIUM", {}, m,
                threatLevel = ThreatLevel.MEDIUM, advancedDetail = "23 devices · pass 12:04:31"
            )
        },
        { m ->
            SensorTile(
                "Wi-Fi", DetectionProtocol.WIFI.toColor(), "Clear · 41 networks", {}, m,
                stateTone = StatusTone.ACTIVE, advancedDetail = "41 APs · 3/4 scans used"
            )
        },
        { m ->
            SensorTile("Satellite", DetectionProtocol.SATELLITE.toColor(), "Clear", {}, m, stateTone = StatusTone.ACTIVE)
        },
        { m ->
            SensorTile("GNSS", DetectionProtocol.GNSS.toColor(), "Off", {}, m, stateTone = StatusTone.DISABLED)
        },
        { m ->
            SensorTile("Ultrasonic", DetectionProtocol.AUDIO.toColor(), "Clear", {}, m, stateTone = StatusTone.ACTIVE)
        },
        { m ->
            SensorTile(
                "RF (Flipper)", DetectionProtocol.RF.toColor(), "Not connected", {}, m,
                stateTone = StatusTone.INACTIVE
            )
        },
        { m ->
            SensorTile(
                "Service health", FlockTheme.colors.statusActive, "All running", {}, m,
                stateTone = StatusTone.ACTIVE, advancedDetail = "7/7 subsystems · uptime 3h 12m"
            )
        },
        { m ->
            SensorTile(
                "Wi-Fi", DetectionProtocol.WIFI.toColor(), SubsystemStatus.Paused("device idle"), {}, m,
                advancedDetail = "Last scan 12:01:10"
            )
        }
    )
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        tiles.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                row.forEach { tile -> tile(Modifier.weight(1f)) }
                if (row.size == 1) Box(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Preview(name = "Sensor tiles - dark", widthDp = 390)
@Composable
private fun SensorTilesDarkPreview() {
    FlockYouTheme { SensorGridPreviewContent() }
}

@Preview(name = "Sensor tiles - light", widthDp = 390)
@Composable
private fun SensorTilesLightPreview() {
    FlockYouTheme(darkTheme = false) { SensorGridPreviewContent() }
}

@Preview(name = "Sensor tiles - advanced", widthDp = 390)
@Composable
private fun SensorTilesAdvancedPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { SensorGridPreviewContent() } }
}

@Preview(name = "Sensor tiles - font scale 1.5", widthDp = 390, fontScale = 1.5f)
@Composable
private fun SensorTilesLargeFontPreview() {
    FlockYouTheme { SensorGridPreviewContent() }
}
