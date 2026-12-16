package com.flockyou.ui

import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.entries
import org.junit.Assert.assertTrue

/**
 * "No data lost" checks for technical panels converted from key/value rows to visual groups.
 *
 * Values are compared after [norm]: every "nothing here" spelling ("—" of an empty row, "none", "[]", "null", "")
 * is the same, and a boolean row's "true" / "yes" is a flag chip's "Yes" (likewise false / no / No).
 */
object TechContract {

    fun norm(value: String?): String = when (val t = value?.trim().orEmpty()) {
        "", "—", "none", "None", "[]", "null" -> ""
        "true", "yes", "Yes" -> "Yes"
        "false", "no", "No" -> "No"
        else -> t
    }

    /** The old row [label] -> [value] is shown by [groups]. */
    fun assertRow(groups: List<TechGroup>, label: String, value: String?) {
        val entries = groups.entries()
        val same = entries.filter { it.first == label }
        assertTrue(
            "row '$label' = '$value' missing; '$label' entries: ${same.map { it.second }}; labels: ${entries.map { it.first }}",
            same.any { norm(it.second) == norm(value) }
        )
    }

    fun assertRows(groups: List<TechGroup>, rows: List<Pair<String, String?>>) {
        rows.forEach { (label, value) -> assertRow(groups, label, value) }
    }

    /**
     * An old numbered row (e.g. "Execution 2") whose value is now one line of the list block [listLabel]; the line's
     * position in the list is the number.
     */
    fun assertLine(groups: List<TechGroup>, listLabel: String, index: Int, line: String) {
        val list = groups.entries().firstOrNull { it.first == listLabel }
        assertTrue("list '$listLabel' missing", list != null)
        val lines = list!!.second.split("\n")
        assertTrue("'$listLabel' line ${index + 1} is not '$line': $lines", lines.getOrNull(index) == line)
    }
}
