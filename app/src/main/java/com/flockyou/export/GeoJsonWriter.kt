package com.flockyou.export

import com.flockyou.export.ExportEscaping.json
import com.flockyou.export.sweep.RouteSweepGenerator
import com.flockyou.export.sweep.RouteSweepReport

/**
 * GeoJSON (RFC 7946) FeatureCollection: a Point feature per located detection, a LineString
 * through them in time order, and a MultiPoint per possible follower. Coordinates are
 * [longitude, latitude]. Pure Kotlin.
 */
object GeoJsonWriter {

    fun write(report: RouteSweepReport): String {
        val features = ArrayList<String>()
        val followerIds = report.followers.flatMap { it.detectionIds }.toSet()

        report.entries.filter { it.hasPoint }.sortedBy { it.pointTimeMs }.forEach { e ->
            val d = e.detection
            val props = linkedMapOf<String, String>(
                "kind" to json("detection"),
                "id" to json(d.id),
                "name" to json(RouteSweepGenerator.labelOf(d)),
                "deviceType" to json(d.deviceType.name),
                "protocol" to json(d.protocol.name),
                "detectionMethod" to json(d.detectionMethod.name),
                "threatLevel" to json(d.threatLevel.name),
                "threatScore" to d.threatScore.toString(),
                "rssi" to d.rssi.toString(),
                // Null for a row key that is not a hardware address
                "macAddress" to (com.flockyou.data.model.DetectionAddress.deviceAddressOrNull(d.macAddress)?.let(::json) ?: "null"),
                "ssid" to (d.ssid?.let(::json) ?: "null"),
                "manufacturer" to (d.manufacturer?.let(::json) ?: "null"),
                "firstSeen" to json(ExportEscaping.isoUtc(d.timestamp)),
                "lastSeen" to json(ExportEscaping.isoUtc(d.lastSeenTimestamp)),
                "seenCount" to d.seenCount.toString(),
                "novelty" to json(e.novelty.name),
                "possibleFollower" to (d.id in followerIds).toString()
            )
            features += feature("Point", position(d.longitude!!, d.latitude!!), props)
        }

        if (report.trace.size >= 2) {
            features += feature(
                "LineString",
                report.trace.joinToString(",", "[", "]") { position(it.longitude, it.latitude) },
                linkedMapOf(
                    "kind" to json("trace"),
                    "note" to json("Detection locations joined in time order. Not a recorded GPS track."),
                    "start" to json(ExportEscaping.isoUtc(report.trace.first().timeMs)),
                    "end" to json(ExportEscaping.isoUtc(report.trace.last().timeMs))
                )
            )
        }

        report.followers.filter { it.points.isNotEmpty() }.forEach { f ->
            features += feature(
                "MultiPoint",
                f.points.joinToString(",", "[", "]") { position(it.longitude, it.latitude) },
                linkedMapOf(
                    "kind" to json("possibleFollower"),
                    "name" to json(f.label),
                    "identity" to json(f.identity),
                    "deviceType" to json(f.deviceType.name),
                    "threatLevel" to json(f.threatLevel.name),
                    "evidence" to f.evidence.joinToString(",", "[", "]") { json(it.name) },
                    "maxSeparationMeters" to ExportEscaping.coordinate(f.maxSeparationMeters),
                    "times" to f.points.joinToString(",", "[", "]") { json(ExportEscaping.isoUtc(it.timeMs)) },
                    "estimated" to f.points.joinToString(",", "[", "]") { it.estimated.toString() }
                )
            )
        }

        return buildString {
            append("{\"type\":\"FeatureCollection\",")
            append("\"name\":").append(json("Route sweep: ${report.window.label}")).append(',')
            append("\"windowStart\":").append(json(ExportEscaping.isoUtc(report.window.startMs))).append(',')
            append("\"windowEnd\":").append(json(ExportEscaping.isoUtc(report.window.endMs))).append(',')
            append("\"features\":[")
            if (features.isNotEmpty()) append('\n').append(features.joinToString(",\n")).append('\n')
            append("]}\n")
        }
    }

    private fun position(longitude: Double, latitude: Double): String =
        "[${ExportEscaping.coordinate(longitude)},${ExportEscaping.coordinate(latitude)}]"

    private fun feature(geometryType: String, coordinates: String, properties: Map<String, String>): String =
        "{\"type\":\"Feature\",\"geometry\":{\"type\":${json(geometryType)},\"coordinates\":$coordinates}," +
            "\"properties\":{" + properties.entries.joinToString(",") { "${json(it.key)}:${it.value}" } + "}}"
}
