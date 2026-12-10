package com.runpro.wear

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.Cadence
import com.runpro.core.model.CadenceSample
import com.runpro.core.model.CalibrationAdvice
import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceCalibration
import com.runpro.core.model.DistanceSample
import com.runpro.core.model.LocationSample
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SourceId
import com.runpro.core.model.StopReason
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings
import com.runpro.wear.sync.WatchStorage
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #220: after Save the stopped run is reviewed for GPS calibration suggestions, which are kept for the runner (never
 * applied), then the run is sent; a failed review still sends it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchCalibrationAdviceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val events = mutableListOf<String>()
    private val advisor = WatchCalibrationAdvisor(
        app,
        requestSync = { events += "sync" },
        executor = { it.run() },
        main = Handler(Looper.getMainLooper())
    )

    @Before
    fun setup() {
        WatchStorage.journals(app).deleteRecursively()
        WatchStorage.journals(app).mkdirs()
        WorkoutPreferences.write(app, WorkoutSettings(), commit = true)
        CalibrationAdvicePreferences.save(app, CalibrationAdvice(), commit = true)
    }

    @Test
    fun `a saved outdoor run suggests the footpod factor, keeps it pending and sends the run`() {
        val id = RunId("outdoor-1")
        val journal = stoppedOutdoorRun(id)
        val before = Files.readAllBytes(journal)
        var reviewed: CalibrationAdvice? = null

        advisor.review(id) {
            events += "reviewed"
            reviewed = it
        }
        shadowOf(Looper.getMainLooper()).idle()

        val suggestion = checkNotNull(reviewed?.suggestionFor(FOOTPOD))
        assertEquals(1.042, suggestion.factor, 1e-9)
        assertEquals(id.value, suggestion.runId)
        assertEquals(reviewed, CalibrationAdvicePreferences.load(app))
        assertNotNull(reviewed.stride)
        // Never applied on its own; the journal is only read.
        assertEquals(
            1.0,
            WorkoutPreferences.load(app).runSettings.calibration.factorOf(FOOTPOD),
            0.0
        )
        assertArrayEquals(before, Files.readAllBytes(journal))
        assertEquals(listOf("sync", "reviewed"), events)
    }

    @Test
    fun `a missing journal is still synced and a matching saved factor is not suggested`() {
        advisor.review(RunId("missing")) { events += "reviewed" }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("sync"), events)

        WorkoutPreferences.write(
            app,
            WorkoutSettings(
                runSettings = RunSettings(calibration = DistanceCalibration().with(FOOTPOD, 1.04))
            ),
            commit = true
        )
        val id = RunId("outdoor-2")
        stoppedOutdoorRun(id)
        advisor.review(id)
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(CalibrationAdvicePreferences.load(app).suggestionFor(FOOTPOD))
        assertEquals(listOf("sync", "sync"), events)
    }

    /** 10 min outdoors at 3 m/s with accurate GPS, the footpod 4 % short, 170 steps/min. */
    private fun stoppedOutdoorRun(id: RunId) =
        WatchStorage.journals(app).toPath().resolve("${id.value}.journal").also { file ->
            JournalWriter.create(file).use { writer ->
                writer.append(JournalRecord.RunStarted(id, at(0), WorkoutSettings()))
                for (s in 0..600) {
                    writer.append(
                        JournalRecord.Samples(
                            listOf(
                                LocationSample(
                                    at(s),
                                    SourceId.HEALTH_SERVICES,
                                    0.0,
                                    3.0 * s / METERS_PER_DEGREE,
                                    Distance(4.0)
                                ),
                                DistanceSample(at(s), FOOTPOD, Distance(3.0 * s * 0.96)),
                                CadenceSample(at(s), FOOTPOD, Cadence(170.0))
                            )
                        )
                    )
                }
                writer.append(JournalRecord.Event(RunEvent.Stopped(at(601), StopReason.USER)))
            }
        }

    private fun at(seconds: Int) = Timestamp(
        1_000_000_000L * (100 + seconds),
        1_764_064_800_000L + seconds * 1000L
    )

    private companion object {
        val FOOTPOD = SourceId.ble("11:22:33:44:55:66")
        const val METERS_PER_DEGREE = 2 * Math.PI * 6_371_008.8 / 360
    }
}
