package com.runpro.wear

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.Metric
import com.runpro.core.model.RunSettings
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.RunState
import com.runpro.core.recording.SensorStatistics
import com.runpro.core.recording.SmoothedValues
import com.runpro.core.recording.Totals
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdditionalDataFieldTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `every new field has a label and persists with its stable identifier`() {
        val legacy = "TIME,LAP_TIME,DISTANCE,CURRENT_PACE,AVERAGE_PACE;" +
            "LAP_PACE,HEART_RATE,HR_ZONE,PACE_ZONE"
        app.getSharedPreferences("data_screens", 0).edit().putString("pages", legacy).commit()
        assertEquals(DataField.LAP_PACE, DataScreenPreferences.load(app).pages[1][0])
        DataField.entries.chunked(
            DataScreens.MAX_PAGES * DataScreens.MAX_FIELDS
        ).forEach { fields ->
            val screens = DataScreens(fields.chunked(DataScreens.MAX_FIELDS))
            DataScreenPreferences.save(app, screens)
            assertEquals(screens, DataScreenPreferences.load(app))
            fields.forEach { assertFalse(app.getString(it.label).isBlank()) }
        }
        assertEquals(
            "Prev lap Avg power",
            app.getString(DataField.PREVIOUS_LAP_AVERAGE_POWER.label)
        )
    }

    @Test
    fun `additional fields format SI and imperial readings and leave unavailable scopes unknown`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val totals = Totals(
                statistics = mapOf(
                    Metric.SPEED to SensorStatistics(min = 2.0, max = 4.0, minPositive = 2.0),
                    Metric.ELEVATION to SensorStatistics(min = -20.0, max = 100.0)
                ),
                steps = 123.0
            )
            val state = RunState(
                totals = totals,
                split = totals,
                smoothing = SmoothedValues(power = mapOf(3 to 245.0))
            )
            assertEquals("14.4", fieldValue(DataField.MAX_SPEED, state))
            assertEquals("-20", fieldValue(DataField.MIN_ELEVATION, state))
            assertEquals("123", fieldValue(DataField.SPLIT_STEPS, state))
            assertEquals("245", fieldValue(DataField.POWER_3S, state))
            assertEquals(NO_VALUE, fieldValue(DataField.PREVIOUS_LAP_MAX_POWER, state))
            assertEquals(NO_VALUE, fieldValue(DataField.PACE_5S, state))
            assertEquals(NO_VALUE, fieldValue(DataField.STEPS, RunState()))
            val imperial = state.copy(
                workoutSettings = WorkoutSettings(runSettings = RunSettings(DisplayUnits.IMPERIAL))
            )
            assertEquals("8.9", fieldValue(DataField.MAX_SPEED, imperial))
            assertEquals("-66", fieldValue(DataField.SPLIT_MIN_ELEVATION, imperial))
            assertEquals("6:42", fieldValue(DataField.MIN_PACE, imperial))
        } finally {
            Locale.setDefault(previous)
        }
    }
}
