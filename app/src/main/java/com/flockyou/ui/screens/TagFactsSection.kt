package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.handler.TagAdvert
import com.flockyou.detection.handler.TagFacts
import com.flockyou.locate.LocateGuidance
import com.flockyou.locate.TagIdentity
import com.flockyou.service.SeenDevice
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.theme.FlockTheme

/** One labelled line of the "What the tag says" section. */
internal data class TagFactRow(val label: String, val value: String)

/** The section as drawn; the same builder feeds the detection page, the nearby list and the locate screen. */
internal data class TagFactsModel(val rows: List<TagFactRow>, val freshness: String?)

internal fun tagFactRows(facts: TagFacts, identity: TagIdentity?, ranking: String?): List<TagFactRow> = buildList {
    fun row(label: String, value: String?) { if (!value.isNullOrBlank()) add(TagFactRow(label, value)) }
    row("What it is", facts.kind.label)
    row("Tag or phone", when (facts.kind) {
        TagFacts.Kind.FMDN_TAG -> "Tag, going by its Bluetooth flags"
        TagFacts.Kind.FMDN_PHONE, TagFacts.Kind.SAMSUNG_LOST_PHONE -> "Phone, not a tag"
        else -> if (facts.kind.isTag == true) "Tag" else null
    })
    row("Owner", facts.owner?.label)
    row("Network connection", facts.appleDeviceOnline?.let { if (it) "Online" else "Offline" })
    row("Battery", facts.battery?.label?.replaceFirstChar { it.uppercase() })
    row("Finding network", facts.network)
    row("Unwanted-tracking protection", facts.protectionMode?.let { if (it) "On" else "Off" })
    row("Accepts connections", facts.isConnectable?.let { if (it) "Yes" else "No" })
    row("Can be made to ring", LocateGuidance.ringSupport(facts))
    row("Maker, by its own account", identity?.manufacturer)
    row("Model, by its own account", identity?.model)
    row("Ranking", ranking)
}

/** Why the tag ranks as it does. [level] and [following] are null / false for a device without a detection. */
internal fun tagRankingNote(facts: TagFacts, level: ThreatLevel?, following: Boolean): String? {
    val notes = buildList {
        when (facts.owner) {
            TagFacts.Owner.NEARBY -> add(
                when {
                    following -> "Its owner's device is nearby, but the tag has followed you, so it is not held at low. " +
                        "The owner may be the person following."
                    level != null && level.severity > ThreatLevel.LOW.severity ->
                        "Its owner's device is nearby now, which alone would rank low. The level stays where an " +
                            "earlier sighting put it."
                    else -> "Ranked low while its owner's device is nearby. That ends if the tag follows you or is left behind."
                }
            )
            TagFacts.Owner.AWAY -> if (facts.kind.isTag != false) {
                add("Ranked a little higher because it is away from its owner, as a planted tag would be.")
            }
            TagFacts.Owner.SEEN_RECENTLY, null -> Unit
        }
        if (facts.isUnusualTag) add(
            "Ranked a little higher because it accepts no connections. Tags sold for this network do, so it may be " +
                "home-made or altered. This is a hint, not proof."
        )
        if (facts.kind == TagFacts.Kind.SAMSUNG_LOST_PHONE) add("Ranked low because it is someone's phone, not a tag.")
    }
    return notes.joinToString(" ").ifEmpty { null }
}

/** From the newest advert text stored with [detection]; null when the row is not a tag's. */
internal fun tagFactsModel(
    detection: Detection,
    identities: Map<String, TagIdentity>,
    formatTime: (Long) -> String
): TagFactsModel? {
    val advert = TagAdvert.fromRawData(detection.rawData) ?: return null
    val facts = TagFacts.of(advert) ?: return null
    val addresses = listOfNotNull(detection.macAddress) + MatchedPatterns.parse(detection.previousAddresses)
    val identity = addresses.firstNotNullOfOrNull { identities[it.trim().uppercase()] }
    val ranking = tagRankingNote(
        facts, detection.threatLevel, detection.detectionMethod == DetectionMethod.TRACKER_FOLLOWING
    )
    return TagFactsModel(
        tagFactRows(facts, identity, ranking),
        advert.heardAtMs?.let { "From its broadcast of ${formatTime(it)}. This may have changed since." }
            ?: "From its first broadcast, ${formatTime(detection.timestamp)}. This may have changed since."
    )
}

/** From the live advert of a nearby device, with or without a detection; null when it is not a tag. */
internal fun tagFactsModel(device: SeenDevice, identities: Map<String, TagIdentity>, formatTime: (Long) -> String): TagFactsModel? {
    if (!device.type.equals("BLE", ignoreCase = true)) return null
    val facts = TagFacts.of(
        TagAdvert(
            macAddress = device.id,
            manufacturerData = device.manufacturerData,
            serviceData16 = device.serviceData16.orEmpty(),
            serviceUuids16 = TagAdvert.shortUuids(device.serviceUuids),
            isConnectable = device.isConnectable,
            advertiseFlags = device.advertiseFlags,
            heardAtMs = device.lastSeen
        )
    ) ?: return null
    return TagFactsModel(
        tagFactRows(facts, identities[device.id.uppercase()], tagRankingNote(facts, null, following = false)),
        "Live, last heard ${formatTime(device.lastSeen)}"
    )
}

@Composable
internal fun TagFactsSection(model: TagFactsModel, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
        Text(
            text = "What the tag says",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() }
        )
        model.freshness?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        model.rows.forEach { KeyValueRow(label = it.label, value = it.value, mono = false) }
    }
}
