@file:Suppress("UnusedPrivateMember")

package com.runpro.wear

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import com.runpro.core.model.DisplayTheme
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProTheme

internal data class EditorPreview(val fields: List<DataField>, val theme: DisplayTheme)

/** Includes the six-cell grid supported by DataGrid, beyond the editor's current five-field limit. */
internal class EditorPreviewProvider : PreviewParameterProvider<EditorPreview> {
    private val fields = listOf(
        DataField.TIME,
        DataField.LAP_TIME,
        DataField.PREVIOUS_LAP_TIME,
        DataField.SPLIT_TIME,
        DataField.HEART_RATE,
        DataField.CURRENT_PACE
    )
    override val values = DisplayTheme.entries.asSequence().flatMap { theme ->
        (1..fields.size).asSequence().map { EditorPreview(fields.take(it), theme) }
    }
}

@Preview(device = "id:wearos_small_round", showBackground = true)
@Composable
private fun EditorLayoutPreview(
    @PreviewParameter(EditorPreviewProvider::class) preview: EditorPreview
) {
    RunProTheme(preview.theme) {
        RunProScaffold {
            DataScreenPageEditor(preview.fields, 0, 1, {}, {}, {})
        }
    }
}

@Preview(device = "id:wearos_small_round", showBackground = true)
@Composable
private fun InteractiveEditorDarkPreview() = InteractiveEditorPreview(DisplayTheme.DARK)

@Preview(device = "id:wearos_small_round", showBackground = true)
@Composable
private fun InteractiveEditorLightPreview() = InteractiveEditorPreview(DisplayTheme.LIGHT)

/** Interactive preview: select a page, tap cells, choose metrics, then manage fields and pages. */
@Composable
private fun InteractiveEditorPreview(theme: DisplayTheme) {
    var screens by remember { mutableStateOf(DataScreens.DEFAULT) }
    DataScreenEditor(screens, { screens = it }, {}, theme)
}
