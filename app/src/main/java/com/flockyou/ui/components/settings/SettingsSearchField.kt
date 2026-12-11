package com.flockyou.ui.components.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * Single-line search field for the Settings hub: leading search icon, trailing clear button while there is a
 * query, IME action Search (closes the keyboard; results filter as the user types).
 *
 * The caller owns [query] and does the filtering outside composition (e.g. in its ViewModel or a
 * `remember(query)` derived list), never per recomposition of each row.
 */
@Composable
fun SettingsSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Search settings"
) {
    val focusManager = LocalFocusManager.current
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = {
            Text(
                text = placeholder,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = Icons.Default.Clear,
                        contentDescription = "Clear search",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            null
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        shape = FlockTheme.shapes.full,
        textStyle = MaterialTheme.typography.bodyLarge
    )
}

/**
 * Small centred footer at the end of a settings page, e.g.
 * "Flock You 2.4 · OEM build · all processing stays on this phone".
 */
@Composable
fun SettingsFooter(
    text: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.xl)
    )
}

// ==================== PREVIEWS ====================

@Composable
private fun SettingsSearchGallery() {
    var empty by remember { mutableStateOf("") }
    var filled by remember { mutableStateOf("wipe") }
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
    ) {
        SettingsSearchField(query = empty, onQueryChange = { empty = it })
        SettingsSearchField(query = filled, onQueryChange = { filled = it })
        SettingsFooter(text = "Flock You 2.4 · OEM build · all processing stays on this phone")
    }
}

@Preview(name = "Settings search - dark")
@Composable
private fun SettingsSearchDarkPreview() {
    FlockYouTheme { SettingsSearchGallery() }
}

@Preview(name = "Settings search - light")
@Composable
private fun SettingsSearchLightPreview() {
    FlockYouTheme(darkTheme = false) { SettingsSearchGallery() }
}

@Preview(name = "Settings search - font scale 1.5", fontScale = 1.5f)
@Composable
private fun SettingsSearchLargeFontPreview() {
    FlockYouTheme { SettingsSearchGallery() }
}
