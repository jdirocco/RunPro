package com.runpro.mobile.guide

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.runpro.mobile.R

private val CardShape = RoundedCornerShape(12.dp)
private val CodeShape = RoundedCornerShape(8.dp)

private data class TutorialStep(
    @param:StringRes val titleRes: Int,
    @param:StringRes val bodyRes: Int,
    @param:DrawableRes val iconRes: Int
)

private val TutorialSteps = listOf(
    TutorialStep(
        titleRes = R.string.guide_tutorial_step1_title,
        bodyRes = R.string.guide_tutorial_step1_body,
        iconRes = R.drawable.ic_nav_watch
    ),
    TutorialStep(
        titleRes = R.string.guide_tutorial_step2_title,
        bodyRes = R.string.guide_tutorial_step2_body,
        iconRes = R.drawable.ic_nav_runs
    ),
    TutorialStep(
        titleRes = R.string.guide_tutorial_step3_title,
        bodyRes = R.string.guide_tutorial_step3_body,
        iconRes = R.drawable.ic_nav_workouts
    ),
    TutorialStep(
        titleRes = R.string.guide_tutorial_step4_title,
        bodyRes = R.string.guide_tutorial_step4_body,
        iconRes = R.drawable.ic_nav_watch
    )
)

@Composable
internal fun TutorialDialog(step: Int, onStepChange: (Int) -> Unit, onFinish: () -> Unit) {
    val safeStep = step.coerceIn(0, TutorialSteps.lastIndex)

    Dialog(
        onDismissRequest = onFinish,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardShape)
                .testTag("tutorial_dialog"),
            shape = CardShape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface
        ) {
            TutorialCardContent(
                stepIndex = safeStep,
                onStepChange = onStepChange,
                onFinish = onFinish
            )
        }
    }
}

@Composable
private fun TutorialCardContent(stepIndex: Int, onStepChange: (Int) -> Unit, onFinish: () -> Unit) {
    val current = TutorialSteps[stepIndex]
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        TutorialHeader(
            stepIndex = stepIndex,
            totalSteps = TutorialSteps.size,
            onSkip = onFinish
        )
        StepProgressSegments(
            currentStep = stepIndex,
            totalSteps = TutorialSteps.size
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                painter = painterResource(current.iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
            Text(
                text = stringResource(current.titleRes),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("tutorial_step_title")
            )
        }
        Text(
            text = stringResource(current.bodyRes),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("tutorial_step_body")
        )
        TutorialActions(
            isFirst = stepIndex == 0,
            isLast = stepIndex == TutorialSteps.lastIndex,
            onBack = { onStepChange(stepIndex - 1) },
            onNext = { onStepChange(stepIndex + 1) },
            onDone = onFinish
        )
    }
}

@Composable
private fun TutorialHeader(stepIndex: Int, totalSteps: Int, onSkip: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(
                R.string.guide_tutorial_step_indicator,
                stepIndex + 1,
                totalSteps
            ),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag("tutorial_step_indicator")
        )
        TextButton(
            onClick = onSkip,
            modifier = Modifier.testTag("tutorial_skip_button")
        ) {
            Text(text = stringResource(R.string.guide_tutorial_skip))
        }
    }
}

@Composable
private fun StepProgressSegments(currentStep: Int, totalSteps: Int) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        repeat(totalSteps) { index ->
            val color = if (index <= currentStep) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(4.dp)
                    .background(color, RoundedCornerShape(2.dp))
            )
        }
    }
}

@Composable
private fun TutorialActions(
    isFirst: Boolean,
    isLast: Boolean,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onDone: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!isFirst) {
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier.testTag("tutorial_back_button")
            ) {
                Text(text = stringResource(R.string.guide_tutorial_back))
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        if (isLast) {
            Button(
                onClick = onDone,
                modifier = Modifier.testTag("tutorial_done_button")
            ) {
                Text(text = stringResource(R.string.guide_tutorial_done))
            }
        } else {
            Button(
                onClick = onNext,
                modifier = Modifier.testTag("tutorial_next_button")
            ) {
                Text(text = stringResource(R.string.guide_tutorial_next))
            }
        }
    }
}

@Composable
internal fun GuideDialog(onDismiss: () -> Unit, onReplayTutorial: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .testTag("guide_dialog"),
            containerColor = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            topBar = { GuideTopBar(onDismiss = onDismiss) }
        ) { padding ->
            GuideContent(
                onReplayTutorial = onReplayTutorial,
                modifier = Modifier.padding(padding)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GuideTopBar(onDismiss: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.guide_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
            },
            actions = {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("guide_close_button")
                ) {
                    Text(text = stringResource(R.string.guide_close))
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                titleContentColor = MaterialTheme.colorScheme.onSurface,
                actionIconContentColor = MaterialTheme.colorScheme.onSurface
            )
        )
        HorizontalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant
        )
    }
}

@Composable
private fun GuideContent(onReplayTutorial: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        GuideCard(title = stringResource(R.string.guide_replay_tutorial)) {
            Text(
                text = stringResource(R.string.guide_replay_tutorial_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onReplayTutorial,
                modifier = Modifier.testTag("guide_replay_tutorial_button")
            ) {
                Text(text = stringResource(R.string.guide_replay_tutorial))
            }
        }
        GuideCard(title = stringResource(R.string.guide_sync_title)) {
            GuideBullet(R.string.guide_sync_tip_runs)
            GuideBullet(R.string.guide_sync_tip_workouts)
            GuideBullet(R.string.guide_sync_tip_watch)
            GuideBullet(R.string.guide_sync_tip_battery)
        }
        GuideCard(title = stringResource(R.string.guide_syntax_title)) {
            GuideBullet(R.string.guide_syntax_structure)
            GuideBullet(R.string.guide_syntax_steps)
            GuideBullet(R.string.guide_syntax_end)
            GuideBullet(R.string.guide_syntax_targets)
            Text(
                text = stringResource(R.string.guide_syntax_example_label),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, CodeShape)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CodeShape)
                    .padding(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.guide_syntax_example),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun GuideCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow, CardShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardShape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        content()
    }
}

@Composable
private fun GuideBullet(@StringRes textRes: Int) {
    Text(
        text = stringResource(textRes),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
