package com.runpro.mobile.workouts

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.runpro.core.model.workout.WorkoutCompletions
import com.runpro.core.model.workout.WorkoutParseError
import com.runpro.core.model.workout.WorkoutParseResult
import com.runpro.core.model.workout.WorkoutSnippet
import com.runpro.core.model.workout.WorkoutSyntax
import com.runpro.core.model.workout.WorkoutTextParser
import com.runpro.mobile.R

private val EditorShape = RoundedCornerShape(8.dp)
private const val DARK_LUMINANCE = 0.5f

/**
 * Native workout text editor (#226): line numbers, live highlighting with error lines, caret completions,
 * quick-insert blocks, live validation with tappable errors, and the expanded preview.
 */
@Composable
internal fun WorkoutEditorScreen(
    controller: WorkoutsController,
    editor: WorkoutsController.Editor,
    preview: @Composable (WorkoutParseResult.Success) -> Unit,
    modifier: Modifier = Modifier
) {
    val value = editor.value
    val result =
        remember(value.text) { WorkoutTextParser.parse(value.text, id = editor.session.id) }
    val errors = (result as? WorkoutParseResult.Failure)?.errors.orEmpty()
    val focus = remember { FocusRequester() }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        EditorHeader(controller, editor, (result as? WorkoutParseResult.Success)?.workout?.name)
        controller.message?.let { StatusText(it) }
        SnippetBar(value, controller::edit)
        CompletionBar(value, controller::edit)
        EditorField(value, errors.map { it.line }.toSet(), focus, controller::edit)
        Validation(errors) { line ->
            WorkoutSyntax.lines(value.text).getOrNull(line - 1)?.let {
                controller.edit(value.copy(selection = TextRange(it.start, it.end)))
                focus.requestFocus()
            }
        }
        if (result is WorkoutParseResult.Success) preview(result)
    }
}

@Composable
private fun EditorHeader(
    controller: WorkoutsController,
    editor: WorkoutsController.Editor,
    name: String?
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(onClick = controller::closeEditor) {
            Text(stringResource(R.string.workouts_back))
        }
        Text(
            name.orEmpty(),
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1
        )
    }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedButton(onClick = controller::save, enabled = !editor.saved) {
            Text(
                stringResource(
                    if (editor.saved) R.string.workouts_saved else R.string.workouts_save
                )
            )
        }
        Button(onClick = controller::send, enabled = name != null) {
            Text(stringResource(R.string.workouts_send_to_watch))
        }
    }
}

@Composable
private fun SnippetBar(value: TextFieldValue, onEdit: (TextFieldValue) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SNIPPETS.forEach { (snippet, label) ->
            OutlinedButton(
                onClick = {
                    val edit = WorkoutSnippet.insert(value.text, value.selection.end, snippet)
                    onEdit(TextFieldValue(edit.applyTo(value.text), TextRange(edit.caret)))
                },
                modifier = Modifier.focusProperties { canFocus = false }
            ) { Text(stringResource(label)) }
        }
    }
}

private val SNIPPETS = listOf(
    WorkoutSnippet.WARMUP to R.string.workouts_insert_warmup,
    WorkoutSnippet.REPEAT to R.string.workouts_insert_repeat,
    WorkoutSnippet.COOLDOWN to R.string.workouts_insert_cooldown
)

@Composable
private fun CompletionBar(value: TextFieldValue, onEdit: (TextFieldValue) -> Unit) {
    var showAll by remember(value.text, value.selection) { mutableStateOf(false) }
    val context = if (value.selection.collapsed) {
        WorkoutCompletions.context(value.text, value.selection.end)
    } else {
        null
    }
    if (context == null) return
    val choices = WorkoutCompletions.suggestions(context, showAll)
    Row(
        Modifier.fillMaxWidth().horizontalScroll(
            rememberScrollState()
        ).testTag("workout_completions"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        choices.forEach { choice ->
            SuggestionChip(
                onClick = {
                    val edit = WorkoutCompletions.edit(value.text, context, choice)
                    onEdit(TextFieldValue(edit.applyTo(value.text), TextRange(edit.caret)))
                },
                label = { Text(choice, fontFamily = FontFamily.Monospace) },
                modifier = Modifier.focusProperties { canFocus = false }
            )
        }
        if (!showAll) {
            TextButton(
                onClick = { showAll = true },
                modifier = Modifier.focusProperties {
                    canFocus =
                        false
                }
            ) {
                Text(stringResource(R.string.workouts_completions_all))
            }
        }
    }
}

@Composable
private fun EditorField(
    value: TextFieldValue,
    errorLines: Set<Int>,
    focus: FocusRequester,
    onEdit: (TextFieldValue) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val colors = if (scheme.background.luminance() <
        DARK_LUMINANCE
    ) {
        SyntaxColors.DARK
    } else {
        SyntaxColors.LIGHT
    }
    val style = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        color = scheme.onSurface
    )
    val label = stringResource(R.string.workouts_editor_label)
    val transformation =
        remember(errorLines, colors) { WorkoutHighlightTransformation(errorLines, colors) }
    Row(Modifier.fillMaxWidth().border(1.dp, scheme.outline, EditorShape).padding(8.dp)) {
        Text(
            gutter(WorkoutSyntax.lines(value.text).size, errorLines, colors),
            Modifier.padding(end = 8.dp),
            style = style.copy(textAlign = TextAlign.End, color = colors.bullet)
        )
        BoxWithConstraints(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
            BasicTextField(
                value = value,
                onValueChange = onEdit,
                textStyle = style,
                visualTransformation = transformation,
                cursorBrush = SolidColor(scheme.primary),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii
                ),
                modifier = Modifier
                    .widthIn(min = maxWidth)
                    .heightIn(min = 220.dp)
                    .focusRequester(focus)
                    .testTag("workout_editor")
                    .semantics { contentDescription = label }
            )
        }
    }
}

private fun gutter(lines: Int, errorLines: Set<Int>, colors: SyntaxColors): AnnotatedString =
    buildAnnotatedString {
        for (number in 1..lines) {
            if (number > 1) append('\n')
            if (number in errorLines) {
                pushStyle(SpanStyle(color = colors.unknown, fontWeight = FontWeight.Bold))
                append(number.toString())
                pop()
            } else {
                append(number.toString())
            }
        }
    }

@Composable
private fun Validation(errors: List<WorkoutParseError>, onJump: (Int) -> Unit) {
    if (errors.isEmpty()) {
        Text(
            stringResource(R.string.workouts_valid),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.bodyLarge
        )
        return
    }
    errors.forEach { error ->
        Text(
            stringResource(R.string.workouts_error_line, error.line, error.message),
            Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp)
                .clickable { onJump(error.line) }
                .padding(vertical = 8.dp)
                .testTag("workout_error"),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyLarge
        )
    }
}
