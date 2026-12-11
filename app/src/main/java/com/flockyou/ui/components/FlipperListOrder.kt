package com.flockyou.ui.components

/**
 * Stable display order for the device picker: addresses keep the position at which
 * they were first seen, new addresses are appended, addresses no longer present are
 * dropped, and duplicates are removed. The scanner re-sorts by RSSI on every
 * advertisement; rendering that order directly made rows jump under the user's finger.
 */
fun mergeFirstSeenOrder(previousOrder: List<String>, currentAddresses: List<String>): List<String> {
    val present = currentAddresses.toSet()
    val result = LinkedHashSet<String>()
    previousOrder.filterTo(result) { it in present }
    result.addAll(currentAddresses)
    return result.toList()
}
