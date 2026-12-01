package com.runpro.wear

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick

/** Navigate the public arrow controls, so screen tests exercise the same pages as the watch. */
internal fun SemanticsNodeInteractionsProvider.pageTo(
    label: String,
    substring: Boolean = false
): SemanticsNodeInteraction {
    repeat(40) {
        val matches = onAllNodes(hasText(label, substring = substring))
        if (matches.fetchSemanticsNodes().isNotEmpty()) {
            val clickable = matches.filter(hasClickAction())
            return if (clickable.fetchSemanticsNodes().isNotEmpty()) {
                clickable.onFirst()
            } else {
                matches.onFirst()
            }
        }
        onNodeWithTag("next-page").performClick()
    }
    error("No page contains '$label'")
}
