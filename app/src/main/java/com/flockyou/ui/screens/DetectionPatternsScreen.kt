package com.flockyou.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.PatternType
import com.flockyou.ui.components.OuiLookupViewModel
import com.flockyou.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetectionPatternsScreen(
    onNavigateBack: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(0) }
    val tabs = listOf("SSID Patterns", "BLE Patterns", "MAC Prefixes", "Raven UUIDs")
    
    Scaffold(
        topBar = {
            TopAppBar(
                title = { 
                    Column {
                        Text("Detection Patterns")
                        Text(
                            text = "What we're scanning for",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Summary card
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        PatternCountBox(
                            count = DetectionPatterns.ssidPatterns.size,
                            label = "SSIDs"
                        )
                        PatternCountBox(
                            count = DetectionPatterns.bleNamePatterns.size,
                            label = "BLE Names"
                        )
                        PatternCountBox(
                            count = DetectionPatterns.macPrefixes.size,
                            label = "MAC OUIs"
                        )
                        PatternCountBox(
                            count = DetectionPatterns.ravenServiceUuids.size,
                            label = "Raven UUIDs"
                        )
                    }
                }
            }
            
            // Tabs
            ScrollableTabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = { Text(title) }
                    )
                }
            }
            
            // Content based on selected tab
            when (selectedTab) {
                0 -> SsidPatternsList()
                1 -> BlePatternsList()
                2 -> MacPrefixesList()
                3 -> RavenUuidsList()
            }
        }
    }
}

@Composable
fun PatternCountBox(count: Int, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun SsidPatternsList() {
    val keyedSsidPatterns = remember {
        withUniqueKeys(DetectionPatterns.ssidPatterns, "ssid") { it.pattern }
    }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(
            items = keyedSsidPatterns,
            key = { it.first },
            contentType = { "ssid_pattern" }
        ) { (_, pattern) ->
            PatternCard(
                title = pattern.pattern.removePrefix("(?i)^").removeSuffix(".*").removeSuffix("[_-]?"),
                subtitle = pattern.description,
                type = "SSID Regex",
                deviceType = pattern.deviceType,
                threatScore = pattern.threatScore,
                manufacturer = pattern.manufacturer
            )
        }
    }
}

@Composable
fun BlePatternsList() {
    val keyedBlePatterns = remember {
        withUniqueKeys(DetectionPatterns.bleNamePatterns, "ble") { it.pattern }
    }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(
            items = keyedBlePatterns,
            key = { it.first },
            contentType = { "ble_pattern" }
        ) { (_, pattern) ->
            PatternCard(
                title = pattern.pattern.removePrefix("(?i)^").removeSuffix(".*").removeSuffix("[_-]?"),
                subtitle = pattern.description,
                type = "BLE Name Regex",
                deviceType = pattern.deviceType,
                threatScore = pattern.threatScore,
                manufacturer = pattern.manufacturer
            )
        }
    }
}

@Composable
fun MacPrefixesList(
    ouiLookupViewModel: OuiLookupViewModel = hiltViewModel()
) {
    // Observe OUI lookup results for reactivity
    val lookupResults by ouiLookupViewModel.lookupResults.collectAsStateWithLifecycle()
    val keyedMacPrefixes = remember {
        withUniqueKeys(DetectionPatterns.macPrefixes, "mac") { it.prefix }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(
            items = keyedMacPrefixes,
            key = { it.first },
            contentType = { "mac_prefix" }
        ) { (_, prefix) ->
            // Trigger OUI lookup for this prefix
            LaunchedEffect(prefix.prefix) {
                ouiLookupViewModel.lookupManufacturer(prefix.prefix)
            }

            // Use pattern-defined manufacturer, or fallback to OUI database lookup
            val resolvedManufacturer = prefix.manufacturer
                ?: ouiLookupViewModel.getCachedManufacturer(prefix.prefix)

            PatternCard(
                title = prefix.prefix,
                subtitle = prefix.description,
                type = "MAC OUI",
                deviceType = prefix.deviceType,
                threatScore = prefix.threatScore,
                manufacturer = resolvedManufacturer
            )
        }
    }
}

@Composable
fun RavenUuidsList() {
    val keyedRavenUuids = remember {
        withUniqueKeys(DetectionPatterns.ravenServiceUuids, "raven") { it.uuid.toString() }
    }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "raven_header", contentType = "raven_header") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Mic,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Raven Acoustic Sensors",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Raven devices (by Flock Safety / SoundThinking) are gunshot detection sensors " +
                            "that continuously record audio. They've been expanded to also detect 'human distress' (screaming). " +
                            "Detection requires matching 2+ of these service UUIDs.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        
        items(
            items = keyedRavenUuids,
            key = { it.first },
            contentType = { "raven_uuid" }
        ) { (_, service) ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = service.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = service.uuid.toString(),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = service.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Data exposed: ${service.dataExposed}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                    Text(
                        text = "Firmware: ${service.firmwareVersions.joinToString(", ")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
fun PatternCard(
    title: String,
    subtitle: String,
    type: String,
    deviceType: DeviceType,
    threatScore: Int,
    manufacturer: String?
) {
    val threatColor = when {
        threatScore >= 90 -> ThreatCritical
        threatScore >= 75 -> ThreatHigh
        threatScore >= 50 -> ThreatMedium
        threatScore >= 25 -> ThreatLow
        else -> ThreatInfo
    }
    
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    manufacturer?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
                
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Threat score badge
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = threatColor.copy(alpha = 0.2f)
                    ) {
                        Text(
                            text = "$threatScore%",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = threatColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    
                    // Type badge
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = type,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
            
            Spacer(modifier = Modifier.height(8.dp))
            
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            
            Spacer(modifier = Modifier.height(4.dp))
            
            Text(
                text = "Detects: ${deviceType.name.replace("_", " ")}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

/**
 * Pairs each entry with a stable lazy-list key of the form "<section>_<key>". Built-in
 * pattern tables may repeat a pattern string; a repeat gets a "#n" suffix so every row
 * is kept (no row is dropped) and LazyColumn never sees a duplicate key.
 */
private fun <T> withUniqueKeys(
    entries: List<T>,
    section: String,
    keyOf: (T) -> String
): List<Pair<String, T>> {
    val seen = HashMap<String, Int>(entries.size)
    return entries.map { entry ->
        val base = "${section}_${keyOf(entry)}"
        val n = seen[base] ?: 0
        seen[base] = n + 1
        (if (n == 0) base else "$base#$n") to entry
    }
}
