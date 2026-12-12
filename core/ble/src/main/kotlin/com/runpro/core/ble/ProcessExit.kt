package com.runpro.core.ble

import java.time.Instant

/** Platform-neutral snapshot of an Android historical process exit, for the sensor log (#260). */
data class ProcessExit(
    val timestampMillis: Long,
    val reason: Int,
    val importance: Int,
    val description: String?,
    val pssKb: Long = 0,
    val rssKb: Long = 0
) {
    fun format(): String = buildString {
        append("previous process exit ${Instant.ofEpochMilli(timestampMillis)}")
        append(" reason=${REASONS.getOrNull(reason) ?: "UNKNOWN($reason)"}")
        // Android's public description includes the subreason name when available.
        val detail = description?.replace("\r\n", " ")?.replace('\n', ' ')?.replace('\r', ' ')
        if (!detail.isNullOrBlank()) append(" ($detail)")
        append(" importance=$importance")
        if (pssKb > 0) append(" pss=${pssKb}kB")
        if (rssKb > 0) append(" rss=${rssKb}kB")
    }

    companion object {
        /** Keep equal-timestamp exits together; never advance the cursor past an unwritten batch. */
        fun newSince(exits: List<ProcessExit>, lastLoggedMillis: Long): List<ProcessExit> =
            exits.filter { it.timestampMillis > lastLoggedMillis }.sortedBy { it.timestampMillis }

        // ApplicationExitInfo's public reason codes, in numeric order (API 30–37).
        private val REASONS = listOf(
            "UNKNOWN", "EXIT_SELF", "SIGNALED", "LOW_MEMORY", "CRASH", "CRASH_NATIVE", "ANR",
            "INITIALIZATION_FAILURE", "PERMISSION_CHANGE", "EXCESSIVE_RESOURCE_USAGE",
            "USER_REQUESTED", "USER_STOPPED", "DEPENDENCY_DIED", "OTHER", "FREEZER",
            "PACKAGE_STATE_CHANGE", "PACKAGE_UPDATED"
        )
    }
}
