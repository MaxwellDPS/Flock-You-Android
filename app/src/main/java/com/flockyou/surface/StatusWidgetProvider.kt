package com.flockyou.surface

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.flockyou.MainActivity
import com.flockyou.R
import com.flockyou.scanner.flipper.FlipperAlertManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Home-screen widget: scanning state, highest threat level and number of detections in the
 * recent window, the last detection, and a start / stop button. Tapping it opens the app.
 *
 * Classic AppWidgetProvider + RemoteViews (no Glance dependency). Declared in the `:scanning`
 * process, where the state is; see [SurfaceUpdater]. What is shown is decided by
 * [WidgetStateMapper], including discreet mode and the app-lock rule.
 */
open class StatusWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        render(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle?
    ) {
        render(context)
    }

    private fun render(context: Context) {
        SurfaceUpdater.ensureStarted(context)
        // Keep the process alive until the views are pushed
        val pending = goAsync()
        scope.launch {
            try {
                SurfaceUpdater.renderNow(context)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}

/** The 2x1 variant: level, state and the button. */
class CompactStatusWidgetProvider : StatusWidgetProvider()

/** Builds the widget RemoteViews and pushes them to every placed widget. */
internal object SurfaceViews {
    private const val TAG = "SurfaceViews"
    private const val REQUEST_OPEN = 0x5701
    const val REQUEST_OPEN_FROM_TILE = 0x5704
    private const val REQUEST_START = 0x5702
    private const val REQUEST_STOP = 0x5703

    private val providers = listOf(
        StatusWidgetProvider::class.java to R.layout.widget_status,
        CompactStatusWidgetProvider::class.java to R.layout.widget_status_compact
    )

    /**
     * Push [state] to all widgets. AppWidgetManager accepts updates from any process of the
     * package, which the emergency wipe relies on.
     */
    fun pushAll(context: Context, state: WidgetUiState) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        for ((provider, layout) in providers) {
            try {
                val component = ComponentName(context, provider)
                if (manager.getAppWidgetIds(component).isEmpty()) continue
                manager.updateAppWidget(component, build(context, state, layout))
            } catch (e: Exception) {
                Log.e(TAG, "Widget update failed for ${provider.simpleName}", e)
            }
        }
    }

    /** After an emergency wipe the widget must look like it does on a fresh install. */
    fun pushBlank(context: Context) = pushAll(context, WidgetStateMapper.blank())

    private fun build(context: Context, state: WidgetUiState, layout: Int): RemoteViews {
        val compact = layout == R.layout.widget_status_compact
        val views = RemoteViews(context.packageName, layout)

        // The real app name only where the widget is allowed to say what it is
        val title = if (state.neutralIcon) state.title else appLabel(context) ?: state.title
        views.setTextViewText(R.id.widget_title, title)
        views.setImageViewResource(
            R.id.widget_icon,
            if (state.neutralIcon) R.drawable.ic_surface_neutral else R.drawable.ic_shield
        )
        views.setTextViewText(R.id.widget_status, state.status)
        views.setTextViewText(R.id.widget_level, state.level)
        views.setTextColor(R.id.widget_level, ContextCompat.getColor(context, toneColor(state.tone)))
        views.setTextViewText(R.id.widget_toggle, state.toggleLabel)
        if (!compact) {
            views.setTextViewText(R.id.widget_count, state.count)
            views.setTextViewText(R.id.widget_last, state.last ?: "")
            views.setViewVisibility(R.id.widget_last, if (state.last == null) View.GONE else View.VISIBLE)
        }

        views.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context, state.deepLinkDetectionId))
        views.setOnClickPendingIntent(
            R.id.widget_toggle,
            if (state.toggleStarts) startScanIntent(context) else stopScanIntent(context)
        )
        return views
    }

    private fun appLabel(context: Context): String? = try {
        context.applicationInfo.loadLabel(context.packageManager).toString()
    } catch (e: Exception) {
        null
    }

    // Level is text: use the threat scale's text colours (AA on the widget surface), not the
    // accent colours meant for graphics.
    private fun toneColor(tone: SurfaceTone): Int = when (tone) {
        SurfaceTone.CRITICAL -> R.color.threat_critical_text
        SurfaceTone.HIGH -> R.color.threat_high_text
        SurfaceTone.MEDIUM -> R.color.threat_medium_text
        SurfaceTone.LOW -> R.color.threat_low_text
        SurfaceTone.INFO -> R.color.threat_info_text
        SurfaceTone.CLEAR -> R.color.status_active
        SurfaceTone.NEUTRAL -> R.color.md_theme_dark_onSurface
    }

    /**
     * Opens the app, on the detail sheet of [detectionId] when given. Same extra the alert
     * notification uses; MainActivity treats it as a lookup key only (DeepLink.kt).
     */
    fun openAppIntent(context: Context, detectionId: String?, requestCode: Int = REQUEST_OPEN): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (detectionId != null) putExtra(FlipperAlertManager.EXTRA_DETECTION_ID, detectionId)
        }
        // FLAG_UPDATE_CURRENT replaces the extras, so a stale detection id never lingers
        return PendingIntent.getActivity(
            // One PendingIntent per caller: sharing one would overwrite the other's extras
            context, requestCode, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    fun startScanIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, REQUEST_START, ScanControlActivity.intent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun stopScanIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQUEST_STOP,
        Intent(context, SurfaceActionReceiver::class.java).setAction(SurfaceActionReceiver.ACTION_STOP_SCAN),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
}
