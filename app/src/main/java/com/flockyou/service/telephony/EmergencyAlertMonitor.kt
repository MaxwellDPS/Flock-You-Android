package com.flockyou.service.telephony

import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellularAnomaly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A received cell-broadcast alert, reduced to what the analysis needs. */
data class ReceivedAlert(
    val id: Long,
    /** MCC+MNC digits the alert was received on, as stored by the platform; may be null. */
    val plmn: String?,
    /** 3GPP message identifier (e.g. 4370 = presidential / national alert). */
    val serviceCategory: Int?,
    val body: String?,
    val receivedTimeMs: Long
)

/**
 * Pure judgement of whether a received emergency alert looks forged.
 *
 * Cell broadcast has no authentication at all: any transmitter a phone camps on can show an
 * alert (demonstrated against LTE by Lee et al., "This is Your President Speaking", MobiSys
 * 2019). An alert on its own therefore says nothing. What can be judged is the context it
 * arrived in, so every signal here is contextual and an ordinary alert on a normal network
 * scores zero and is ignored.
 */
object EmergencyAlertAnalysis {

    data class Assessment(
        /** Null: nothing unusual, raise nothing. */
        val severity: ThreatLevel?,
        val score: Int,
        val factors: List<String>
    )

    /** 3GPP TS 23.041 message identifiers for the "cannot be opted out" national alert class. */
    private val NATIONAL_ALERT_IDS = setOf(4370, 4383)

    private val URL_OR_PHONE = Regex(
        """(?i)(https?://|www\.|\b[a-z0-9-]+\.(com|net|org|info|xyz|top|ly|io|co)\b|\+?\d[\d\s().-]{8,}\d)"""
    )

    fun assess(
        alert: ReceivedAlert,
        servingPlmn: String?,
        homePlmn: String?,
        servingIs2g: Boolean,
        servingCellTrusted: Boolean?,
        corroboratedBy: String?
    ): Assessment {
        var score = 0
        val factors = mutableListOf<String>()

        if (NetworkScanAnalysis.isTestPlmn(alert.plmn)) {
            score += 3
            factors += "Alert was broadcast by a test network identifier (${alert.plmn})"
        } else if (!alert.plmn.isNullOrBlank() && servingPlmn != null &&
            alert.plmn != servingPlmn && alert.plmn != homePlmn
        ) {
            // Shared-RAN and roaming partners make this plausible on real networks: a factor, not proof.
            score += 2
            factors += "Alert came from network ${alert.plmn}, not the one the phone is registered on ($servingPlmn)"
        }

        if (corroboratedBy != null) {
            score += 2
            factors += "Arrived within minutes of: $corroboratedBy"
        }
        if (servingIs2g) {
            score += 1
            factors += "Received while on 2G"
        }
        if (servingCellTrusted == false) {
            score += 1
            factors += "Received on a cell this phone has not seen before"
        }
        val body = alert.body.orEmpty()
        if (URL_OR_PHONE.containsMatchIn(body)) {
            score += 1
            factors += "Alert text contains a link or phone number"
        }
        if (alert.serviceCategory in NATIONAL_ALERT_IDS) {
            score += 1
            factors += "National-level alert class (cannot be switched off; rare in practice)"
        }

        val severity = when {
            score >= 5 -> ThreatLevel.HIGH
            score >= 3 -> ThreatLevel.MEDIUM
            score == 2 -> ThreatLevel.LOW
            else -> null
        }
        return Assessment(severity, score, factors)
    }
}

/**
 * Watches the platform's cell-broadcast history for new emergency alerts and runs
 * [EmergencyAlertAnalysis] on each.
 *
 * How the alerts are obtained: the emergency alert broadcast itself
 * (`android.provider.action.SMS_EMERGENCY_CB_RECEIVED`) is sent only to the device's
 * configured cell-broadcast receiver package, so holding RECEIVE_EMERGENCY_BROADCAST is not
 * enough to be delivered it. The history provider is readable instead:
 * `Telephony.CellBroadcasts.MESSAGE_HISTORY_URI` = `content://cellbroadcasts/history`
 * (`@SystemApi`, Android 11+, needs `android.permission.READ_CELL_BROADCASTS`). The URI and
 * column names are literals because the class is not in the public SDK; they were NOT
 * checked against stubs here. Any failure (no permission, provider absent, unknown columns)
 * disables the feature silently.
 *
 * Alert text is read only to test it for a link/number and is never stored by this class
 * beyond a short excerpt in the anomaly's technical details.
 */
internal class EmergencyAlertMonitor(
    private val context: Context,
    private val host: OemTelephonyHost,
    private val homePlmn: () -> String?,
    private val corroboration: CorroborationTracker,
    private val emit: (CellularAnomaly) -> Unit
) {
    private var observer: ContentObserver? = null
    private var debounceJob: Job? = null
    @Volatile private var lastSeenId: Long = -1L
    @Volatile private var disabled = false

    fun isAvailable(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            ContextCompat.checkSelfPermission(context, PERMISSION_READ_CELL_BROADCASTS) ==
            PackageManager.PERMISSION_GRANTED

    fun start(scope: CoroutineScope): Boolean {
        if (!isAvailable() || observer != null) return false
        return try {
            val created = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    // Several rows/updates arrive per alert (received, displayed): settle first.
                    debounceJob?.cancel()
                    debounceJob = scope.launch {
                        delay(DEBOUNCE_MS)
                        poll(baselineOnly = false)
                    }
                }
            }
            context.contentResolver.registerContentObserver(BASE_URI, true, created)
            observer = created
            // Anything already in the history predates this session and must not alert.
            scope.launch { poll(baselineOnly = true) }
            true
        } catch (e: SecurityException) {
            Log.d(TAG, "Cell broadcast observer not permitted: ${e.message}")
            false
        } catch (t: Throwable) {
            Log.d(TAG, "Cell broadcast observer unavailable: ${t.message}")
            false
        }
    }

    fun stop() {
        debounceJob?.cancel()
        debounceJob = null
        observer?.let {
            try {
                context.contentResolver.unregisterContentObserver(it)
            } catch (t: Throwable) {
                Log.d(TAG, "unregister: ${t.message}")
            }
        }
        observer = null
    }

    private suspend fun poll(baselineOnly: Boolean) {
        if (disabled) return
        try {
            val alerts = withContext(Dispatchers.IO) { queryRecent() }
            val newest = alerts.maxOfOrNull { it.id } ?: -1L
            if (baselineOnly || lastSeenId < 0) {
                if (lastSeenId < 0 && !baselineOnly) {
                    // Baseline never ran (first query failed transiently): treat only rows
                    // received in the last couple of minutes as new.
                    val cutoff = System.currentTimeMillis() - 2 * 60_000L
                    alerts.filter { it.receivedTimeMs >= cutoff }.forEach { evaluate(it) }
                }
                lastSeenId = maxOf(lastSeenId, newest, 0L)
                return
            }
            val fresh = alerts.filter { it.id > lastSeenId }.sortedBy { it.id }
            lastSeenId = maxOf(lastSeenId, newest)
            fresh.forEach { evaluate(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            Log.d(TAG, "Cell broadcast history not readable; disabling: ${e.message}")
            disabled = true
        } catch (t: Throwable) {
            Log.d(TAG, "Cell broadcast history query failed: ${t.message}")
        }
    }

    private fun evaluate(alert: ReceivedAlert) {
        val serving = host.servingCell()
        val assessment = EmergencyAlertAnalysis.assess(
            alert = alert,
            servingPlmn = serving?.plmn,
            homePlmn = homePlmn(),
            servingIs2g = serving?.is2g ?: false,
            servingCellTrusted = serving?.isTrusted,
            corroboratedBy = corroboration.describe(AnomalyType.SUSPICIOUS_EMERGENCY_ALERT)
        )
        val severity = assessment.severity
        if (severity == null) {
            host.addTimelineNote("🚨 Emergency alert received", "Nothing unusual about how it arrived.")
            return
        }
        val excerpt = alert.body.orEmpty().replace(Regex("\\s+"), " ").take(BODY_EXCERPT_CHARS)
        emit(
            host.buildOemAnomaly(
                type = AnomalyType.SUSPICIOUS_EMERGENCY_ALERT,
                severity = severity,
                description = "An emergency alert arrived in circumstances that fit a forged broadcast: " +
                    assessment.factors.joinToString("; ") + ". Emergency alerts are not authenticated, " +
                    "so treat any instructions or links in it with caution and check an official source.",
                technicalDetails = "Alert network: ${alert.plmn ?: "unknown"}\n" +
                    "Message identifier: ${alert.serviceCategory ?: "unknown"}\n" +
                    "Suspicion score: ${assessment.score}\n" +
                    "Text (excerpt): $excerpt",
                factors = assessment.factors
            )
        )
    }

    private fun queryRecent(): List<ReceivedAlert> {
        val cursor: Cursor = context.contentResolver.query(
            HISTORY_URI, null, null, null, "$COL_RECEIVED_TIME DESC"
        ) ?: return emptyList()
        cursor.use { c ->
            val idIdx = c.getColumnIndex(COL_ID)
            if (idIdx < 0) return emptyList()
            val plmnIdx = c.getColumnIndex(COL_PLMN)
            val catIdx = c.getColumnIndex(COL_SERVICE_CATEGORY)
            val bodyIdx = c.getColumnIndex(COL_BODY)
            val timeIdx = c.getColumnIndex(COL_RECEIVED_TIME)
            val out = ArrayList<ReceivedAlert>()
            while (c.moveToNext() && out.size < MAX_ROWS) {
                out += ReceivedAlert(
                    id = c.getLong(idIdx),
                    plmn = if (plmnIdx >= 0 && !c.isNull(plmnIdx)) c.getString(plmnIdx) else null,
                    serviceCategory = if (catIdx >= 0 && !c.isNull(catIdx)) c.getInt(catIdx) else null,
                    body = if (bodyIdx >= 0 && !c.isNull(bodyIdx)) c.getString(bodyIdx) else null,
                    receivedTimeMs = if (timeIdx >= 0 && !c.isNull(timeIdx)) c.getLong(timeIdx) else 0L
                )
            }
            return out
        }
    }

    companion object {
        private const val TAG = "EmergencyAlertMonitor"
        const val PERMISSION_READ_CELL_BROADCASTS = "android.permission.READ_CELL_BROADCASTS"

        // android.provider.Telephony.CellBroadcasts (@SystemApi)
        private val BASE_URI: Uri = Uri.parse("content://cellbroadcasts")
        private val HISTORY_URI: Uri = Uri.parse("content://cellbroadcasts/history")
        private const val COL_ID = "_id"
        private const val COL_PLMN = "plmn"
        private const val COL_SERVICE_CATEGORY = "service_category"
        private const val COL_BODY = "body"
        private const val COL_RECEIVED_TIME = "received_time"

        private const val DEBOUNCE_MS = 3_000L
        private const val MAX_ROWS = 25
        private const val BODY_EXCERPT_CHARS = 160
    }
}
