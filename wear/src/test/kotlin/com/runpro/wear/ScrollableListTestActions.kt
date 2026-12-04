package com.runpro.wear

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode

/** Scroll setup lists; numeric and single-page editors still use their fixed page controls. */
internal fun SemanticsNodeInteractionsProvider.browseTo(
    label: String,
    substring: Boolean = false
): SemanticsNodeInteraction {
    val lists = onAllNodesWithTag("scrolling-list")
    if (lists.fetchSemanticsNodes().isEmpty()) return pageTo(label, substring)
    val list = onNode(hasScrollAction())
    list.performScrollToNode(hasText(label, substring = substring))
    val matches = onAllNodes(hasText(label, substring = substring))
    val clickable = matches.filter(hasClickAction())
    return if (clickable.fetchSemanticsNodes().isNotEmpty()) {
        clickable.onFirst()
    } else {
        matches.onFirst()
    }
}
