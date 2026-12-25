package com.flockyou.ui.components

/**
 * Test tags for UiAutomator / Compose UI tests and the Macrobenchmark module.
 *
 * The root of the activity content sets `testTagsAsResourceId = true` (MainActivity), so every tag
 * below is also exposed as a view resource id: UiAutomator finds it with `By.res("fy_home")`.
 *
 * The strings are a stable contract. The benchmark module hard-codes them, so do not rename a value
 * without changing it there too. Apply them with `Modifier.testTag(UiTestTags.HOME)`.
 */
object UiTestTags {
    /** The app bottom navigation bar (FlockBottomBar). */
    const val BOTTOM_BAR = "fy_bottom_bar"

    /** Bottom bar item: Home. */
    const val TAB_HOME = "fy_tab_home"

    /** Bottom bar item: Detections. */
    const val TAB_DETECTIONS = "fy_tab_detections"

    /** Bottom bar item: Nearby. */
    const val TAB_NEARBY = "fy_tab_nearby"

    /** Bottom bar item: Map (absent when the OEM map flag is off). */
    const val TAB_MAP = "fy_tab_map"

    /** The Home tab's scrolling list. */
    const val HOME = "fy_home"

    /** The Detections tab's LazyColumn. */
    const val DETECTIONS_LIST = "fy_detections_list"

    /** Detections top bar: opens the Linked patterns screen. */
    const val LINKED_PATTERNS_ACTION = "fy_linked_patterns_action"

    /** The list of the Linked patterns screen. */
    const val LINKED_PATTERNS_LIST = "fy_linked_patterns_list"

    /** The scrolling content of one linked pattern. */
    const val LINKED_PATTERN_DETAIL = "fy_linked_pattern_detail"

    /** The osmdroid map container on the Map tab. */
    const val MAP_VIEW = "fy_map_view"

    /** Prefix of every detection row tag; match rows with a prefix / regex on this. */
    const val DETECTION_ROW_PREFIX = "fy_detection_row"

    /** Tag of the Detections list row for detection [id]: "fy_detection_row_<id>". */
    fun detectionRow(id: String): String = "${DETECTION_ROW_PREFIX}_$id"
}
