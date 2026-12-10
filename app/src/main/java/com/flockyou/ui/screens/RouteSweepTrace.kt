package com.flockyou.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.flockyou.data.model.ThreatLevel
import com.flockyou.export.sweep.RouteSweepReport
import com.flockyou.export.sweep.TraceProjection
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme

/**
 * The trace of detection points, drawn locally from the coordinates alone (same projection as
 * the HTML report's SVG). It deliberately uses no map tiles: showing a trip must not make tile
 * requests that reveal where the user has been.
 */
@Composable
fun RouteSweepTrace(report: RouteSweepReport, modifier: Modifier = Modifier) {
    val lineColor = MaterialTheme.colorScheme.primary
    val followerColor = MaterialTheme.colorScheme.onSurface
    val outline = MaterialTheme.colorScheme.surface
    // toColor() is composable, so resolve the colours here, outside the draw scope.
    val threatColors = ThreatLevel.values().associateWith { it.toColor() }
    val points = remember(report) {
        report.trace.map { it.latitude to it.longitude } +
            report.followers.flatMap { f -> f.points.map { it.latitude to it.longitude } }
    }
    val description = "Trace of ${report.trace.size} detection points joined in time order, north up, " +
        "${report.followers.size} possible followers marked with squares"

    val inset = FlockTheme.spacing.lg

    // The dp literals below are drawing geometry (stroke widths, marker radii), not layout spacing.
    Canvas(modifier = modifier.semantics { contentDescription = description }) {
        val padding = inset.toPx()
        val projection = TraceProjection.fit(points, size.width.toDouble(), size.height.toDouble(), padding.toDouble())
        fun at(latitude: Double, longitude: Double): Offset {
            val (x, y) = projection.project(latitude, longitude)
            return Offset(x.toFloat(), y.toFloat())
        }

        if (report.trace.size >= 2) {
            val path = Path()
            report.trace.forEachIndexed { index, p ->
                val o = at(p.latitude, p.longitude)
                if (index == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
            }
            drawPath(
                path,
                color = lineColor.copy(alpha = 0.7f),
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }

        val square = 14.dp.toPx()
        report.followers.forEach { follower ->
            follower.points.forEach { p ->
                val o = at(p.latitude, p.longitude)
                drawRect(
                    color = followerColor,
                    topLeft = Offset(o.x - square / 2, o.y - square / 2),
                    size = Size(square, square),
                    style = Stroke(width = 1.5.dp.toPx())
                )
            }
        }

        report.trace.forEach { p ->
            val o = at(p.latitude, p.longitude)
            drawCircle(color = outline, radius = 5.5.dp.toPx(), center = o)
            drawCircle(color = threatColors.getValue(p.threatLevel), radius = 4.dp.toPx(), center = o)
        }
    }
}
