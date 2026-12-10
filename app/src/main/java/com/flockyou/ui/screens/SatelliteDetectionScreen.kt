@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.flockyou.ui.screens

import androidx.compose.animation.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.flockyou.monitoring.GnssSatelliteMonitor
import com.flockyou.monitoring.GnssSatelliteMonitor.*
import com.flockyou.monitoring.SatelliteDetectionHeuristics
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.monitoring.SatelliteMonitor.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

/**
 * Standalone Satellite Detection Screen
 *
 * Full-featured satellite monitoring page with:
 * - Connection status and details
 * - Anomaly detection and alerts
 * - Technical specifications
 * - Network coverage information
 * - Detection rules and heuristics
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SatelliteDetectionScreen(
    viewModel: MainViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()

    val satelliteState = uiState.satelliteState
    val satelliteAnomalies = viewModel.getFilteredSatelliteAnomalies()
    val satelliteStatus = uiState.satelliteStatus
    val isScanning = uiState.isScanning

    // GNSS satellite monitoring data
    val gnssStatus = uiState.gnssStatus
    val gnssSatellites = uiState.gnssSatellites
    val gnssAnomalies = viewModel.getFilteredGnssAnomalies()
    val gnssEvents = uiState.gnssEvents
    val gnssMeasurements = uiState.gnssMeasurements

    val tabs = listOf("Status", "GNSS", "Anomalies", "Coverage", "Rules")

    // Pager state for swipe navigation between tabs
    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { tabs.size }
    )
    val coroutineScope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Satellite Monitoring")
                            Spacer(modifier = Modifier.width(8.dp))
                            ExperimentalBadge()
                        }
                        Text(
                            text = "NTN & Direct-to-Cell detection",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {}
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Scrollable tab row with swipe support (5 tabs)
            ScrollableTabRow(
                selectedTabIndex = pagerState.currentPage,
                edgePadding = 8.dp
            ) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = pagerState.currentPage == index,
                        onClick = {
                            if (pagerState.currentPage != index && !pagerState.isScrollInProgress) {
                                coroutineScope.launch {
                                    pagerState.animateScrollToPage(index)
                                }
                            }
                        },
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = when (index) {
                                        0 -> Icons.Outlined.Satellite
                                        1 -> Icons.Default.GpsFixed
                                        2 -> Icons.Default.Warning
                                        3 -> Icons.Default.Map
                                        else -> Icons.Default.Checklist
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(title)
                                when (index) {
                                    1 -> if (gnssAnomalies.isNotEmpty()) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Badge(
                                            containerColor = MaterialTheme.colorScheme.error
                                        ) { Text(gnssAnomalies.size.toString()) }
                                    }
                                    2 -> if (satelliteAnomalies.isNotEmpty()) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Badge(
                                            containerColor = MaterialTheme.colorScheme.error
                                        ) { Text(satelliteAnomalies.size.toString()) }
                                    }
                                }
                            }
                        }
                    )
                }
            }

            // Scanning status banner
            if (!isScanning) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.tertiaryContainer
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Start scanning to monitor satellite connections",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }

            // Swipeable HorizontalPager for tab content
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                when (page) {
                    0 -> SatelliteStatusContent(
                        satelliteState = satelliteState,
                        satelliteStatus = satelliteStatus,
                        isScanning = isScanning
                    )
                    1 -> GnssStatusContent(
                        gnssStatus = gnssStatus,
                        gnssSatellites = gnssSatellites,
                        gnssAnomalies = gnssAnomalies,
                        gnssEvents = gnssEvents,
                        gnssMeasurements = gnssMeasurements,
                        isScanning = isScanning
                    )
                    2 -> SatelliteAnomaliesContent(
                        anomalies = satelliteAnomalies,
                        onClear = { viewModel.clearSatelliteHistory() }
                    )
                    3 -> SatelliteCoverageContent()
                    4 -> SatelliteRulesContent()
                }
            }
        }
    }
}

@Composable
private fun SatelliteStatusContent(
    satelliteState: SatelliteConnectionState?,
    satelliteStatus: com.flockyou.service.SubsystemStatus,
    isScanning: Boolean
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Main connection status card
        item {
            SatelliteMainConnectionCard(
                state = satelliteState,
                status = satelliteStatus,
                isScanning = isScanning
            )
        }

        // Technical details when connected
        if (satelliteState?.isConnected == true) {
            item {
                SatelliteFullTechnicalCard(state = satelliteState)
            }

            item {
                SatelliteCapabilitiesCard(capabilities = satelliteState.capabilities)
            }

            // Comprehensive API data card
            item {
                SatelliteApiDataCard(state = satelliteState)
            }
        }

        // Always show API support status
        item {
            SatelliteApiSupportCard(
                state = satelliteState,
                isScanning = isScanning
            )
        }

        // Device support card
        item {
            SatelliteDeviceSupportCard()
        }

        // Info card
        item {
            SatelliteDetectionInfoCard()
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun GnssStatusContent(
    gnssStatus: GnssEnvironmentStatus?,
    gnssSatellites: List<SatelliteInfo>,
    gnssAnomalies: List<GnssAnomaly>,
    gnssEvents: List<GnssEvent>,
    gnssMeasurements: GnssMeasurementData?,
    isScanning: Boolean
) {
    val dateFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Main GNSS status card
        item {
            GnssMainStatusCard(
                gnssStatus = gnssStatus,
                isScanning = isScanning
            )
        }

        // Satellite constellation breakdown
        if (gnssStatus != null && gnssStatus.constellationCounts.isNotEmpty()) {
            item {
                GnssConstellationCard(gnssStatus = gnssStatus)
            }
        }

        // Individual satellites
        if (gnssSatellites.isNotEmpty()) {
            item {
                Text(
                    text = "VISIBLE SATELLITES (${gnssSatellites.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            itemsIndexed(
                items = gnssSatellites.sortedByDescending { it.cn0DbHz },
                key = { index, satellite -> "${satellite.constellation.code}${satellite.svid}_$index" }
            ) { _, satellite ->
                GnssSatelliteCard(satellite = satellite)
            }
        }

        // GNSS Anomalies
        if (gnssAnomalies.isNotEmpty()) {
            item {
                Text(
                    text = "GNSS ANOMALIES (${gnssAnomalies.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            items(
                items = gnssAnomalies.sortedByDescending { it.timestamp },
                key = { it.id }
            ) { anomaly ->
                GnssAnomalyCard(anomaly = anomaly, dateFormat = dateFormat)
            }
        }

        // Raw measurements
        if (gnssMeasurements != null) {
            item {
                GnssMeasurementsCard(measurements = gnssMeasurements)
            }
        }

        // Recent events
        if (gnssEvents.isNotEmpty()) {
            item {
                Text(
                    text = "RECENT EVENTS",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            items(
                items = gnssEvents.take(10),
                key = { it.id }
            ) { event ->
                GnssEventCard(event = event, dateFormat = dateFormat)
            }
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

/**
 * Experimental feature badge displayed on advanced/beta screens
 */
@Composable
private fun ExperimentalBadge() {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer
    ) {
        Text(
            text = "BETA",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
