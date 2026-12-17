package com.pathfinder.vpn.feature.diagnostics

/** A snapshot of displayable evidence. Only these fields are written to the export. */
internal data class ReadinessReport(val title: String, val summary: String, val sections: List<ReportSection>) {
    fun export(): String = buildString {
        appendLine(title)
        appendLine(summary)
        for (section in sections) {
            appendLine()
            appendLine(section.title)
            section.rows.forEach { (key, value) -> appendLine("$key — $value") }
            section.note?.let { appendLine(it) }
        }
    }
}

internal data class ReportSection(val title: String, val rows: List<Pair<String, String>>, val note: String? = null)

/** Partial platform comparison only. See CMVP 5253, Security Policy table of tested environments. */
internal fun samsungKernelCandidate(model: String, soc: String, kernel: String): Boolean =
    model.startsWith("SM-S911") && soc.equals("SM8550", ignoreCase = true) && kernel.startsWith("5.15.")
