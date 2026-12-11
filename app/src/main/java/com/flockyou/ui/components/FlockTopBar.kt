package com.flockyou.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * The app's standard top bar: M3 [TopAppBar] with the default window insets (correct under
 * edge-to-edge), `background` container that turns `surface` when content scrolls under it,
 * optional back button, optional protocol [hue] square before the title, optional one-line
 * [subtitle] under the title (e.g. Nearby's live count), and trailing [actions].
 *
 * - Home style: `FlockTopBar("Flock You", actions = { IconButton(...) { Settings } })`
 * - Sensor style: `FlockTopBar("Cellular", onBack = ..., hue = CELLULAR.toColor(), actions = { Switch(...) })`
 *
 * Accessibility: the title is a heading; the back button is a 48dp icon button labelled "Back". Icon buttons
 * passed in [actions] must carry their own verb-phrase contentDescription ("Settings", "More options").
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlockTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    hue: Color? = null,
    subtitle: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null
) {
    TopAppBar(
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                if (hue != null) {
                    // Decorative protocol hue: the title names the protocol.
                    Box(
                        modifier = Modifier
                            .size(FlockTheme.sizes.iconXs)
                            .clip(FlockTheme.shapes.xs)
                            .background(hue)
                    )
                }
                Column {
                    // The screen title is the first heading TalkBack's heading navigation lands on.
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.headingSemantics()
                    )
                    if (subtitle != null) {
                        CompositionLocalProvider(
                            LocalTextStyle provides MaterialTheme.typography.bodySmall,
                            LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant
                        ) {
                            subtitle()
                        }
                    }
                }
            }
        },
        modifier = modifier,
        navigationIcon = {
            if (onBack != null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.sizeIn(
                        minWidth = FlockTheme.sizes.touchTarget,
                        minHeight = FlockTheme.sizes.touchTarget
                    )
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back"
                    )
                }
            }
        },
        actions = actions,
        windowInsets = TopAppBarDefaults.windowInsets,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onBackground,
            navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
            actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
        ),
        scrollBehavior = scrollBehavior
    )
}

// ==================== PREVIEWS ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TopBarPreviewContent() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(bottom = FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        FlockTopBar(
            title = "Flock You",
            actions = {
                IconButton(onClick = {}) {
                    Icon(imageVector = Icons.Default.Settings, contentDescription = "Settings")
                }
            }
        )
        FlockTopBar(
            title = "Cellular",
            onBack = {},
            hue = DetectionProtocol.CELLULAR.toColor(),
            actions = {
                Switch(
                    checked = true,
                    onCheckedChange = {},
                    modifier = Modifier
                        .padding(end = FlockTheme.spacing.sm)
                        .semantics { contentDescription = "Cellular detection on" }
                )
            }
        )
        FlockTopBar(
            title = "A sensor screen with a very long title that must ellipsize",
            onBack = {},
            hue = DetectionProtocol.WIFI.toColor()
        )
    }
}

@Preview(name = "Top bar - dark", widthDp = 390)
@Composable
private fun FlockTopBarDarkPreview() {
    FlockYouTheme { TopBarPreviewContent() }
}

@Preview(name = "Top bar - light", widthDp = 390)
@Composable
private fun FlockTopBarLightPreview() {
    FlockYouTheme(darkTheme = false) { TopBarPreviewContent() }
}
