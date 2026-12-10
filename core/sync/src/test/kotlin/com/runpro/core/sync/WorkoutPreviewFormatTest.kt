package com.runpro.core.sync

import com.runpro.core.model.Pace
import com.runpro.core.model.UserProfile
import com.runpro.core.model.workout.ResolvedTarget
import com.runpro.core.model.workout.StepTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Phone editor preview (#226): targets resolved against the synced profile, and imported text kept verbatim. */
class WorkoutPreviewFormatTest {
    private val profile = UserProfile(maxHeartRate = 190, thresholdPace = Pace(300.0))

    @Test
    fun `resolved targets read as bpm and pace bounds`() {
        val format = { target: StepTarget ->
            WorkoutSummaryFormatter.formatResolved(target.resolve(profile))
        }
        assertEquals("133–170 bpm", format(StepTarget.HeartRateZone(3, 4)))
        assertEquals("≥ 171 bpm", format(StepTarget.HeartRateZone(5)))
        assertEquals("5:18–5:42 /km", format(StepTarget.PaceZone(3)))
        assertEquals("≥ 6:27 /km", format(StepTarget.PaceZone(1)))
        assertEquals("≤ 4:57 /km", format(StepTarget.PaceZone(5)))
        assertEquals(StepTarget.MISSING_LTHR, format(StepTarget.HeartRatePercentLthr(90.0, 95.0)))
        assertEquals(
            "—",
            WorkoutSummaryFormatter.formatResolved(ResolvedTarget.PaceBounds(null, null))
        )
        assertEquals("1:01:01", WorkoutSummaryFormatter.formatDuration(3661))
        assertEquals("1.50 km", WorkoutSummaryFormatter.formatDistance(1500.0))
    }

    @Test
    fun `shared text is kept verbatim with its fallback name, valid or not`() {
        val parsed = WorkoutImporter.import(SharedWorkoutInput.Text("- 10m", "Easy"))
        assertEquals(
            ImportedText("- 10m", "Easy"),
            assertIs<WorkoutImportResult.Parsed>(parsed).text
        )
        val failed = WorkoutImporter.import(
            SharedWorkoutInput.Bytes("- 10m 250W".toByteArray(), "text/plain", "power.txt")
        )
        assertEquals(
            ImportedText("- 10m 250W", "power"),
            assertIs<WorkoutImportResult.Failed>(failed).text
        )
    }
}
