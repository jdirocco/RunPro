package com.runpro.wear

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.runpro.core.journal.JournalReader
import com.runpro.core.journal.JournalRecord
import com.runpro.core.journal.JournalWriter
import com.runpro.core.model.Distance
import com.runpro.core.model.DistanceCalibration
import com.runpro.core.model.DistanceSample
import com.runpro.core.model.RunEvent
import com.runpro.core.model.RunId
import com.runpro.core.model.RunMode
import com.runpro.core.model.RunSettings
import com.runpro.core.model.SourceId
import com.runpro.core.model.StopReason
import com.runpro.core.model.Timestamp
import com.runpro.core.model.WorkoutSettings
import com.runpro.core.recording.CalibrationResult
import com.runpro.wear.sync.WatchStorage
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #219: "Calibrate and save" appends the calibration to the stopped run's journal, saves the corrected factor of
 * the run's source, and only then asks for the phone sync (R3: the phone gets the calibrated run).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchCalibrationTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val events = mutableListOf<String>()
    private val calibration = WatchCalibration(
        app,
        requestSync = { events += "sync" },
        executor = { it.run() },
        main = Handler(Looper.getMainLooper())
    )

    @Before
    fun setup() {
        WatchStorage.journals(app).deleteRecursively()
        WatchStorage.journals(app).mkdirs()
        WorkoutPreferences.save(
            app,
            WorkoutSettings(
                runSettings = RunSettings(
                    runMode = RunMode.INDOOR,
                    calibration = DistanceCalibration().with(SourceId.HEALTH_SERVICES, 1.02)
                )
            )
        )
    }

    @Test
    fun `the run is calibrated, the watch factor corrected, then the run is sent`() {
        val id = RunId("indoor-1")
        val journal = stoppedIndoorRun(id, meters = 2_000.0)
        val prefix = Files.readAllBytes(journal)
        var result: CalibrationResult? = null

        calibration.calibrate(id, Distance(2_100.0)) {
            events += "saved"
            result = it
        }
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(
            JournalRecord.DistanceCalibrated(2_100.0, 1.05),
            JournalReader.read(journal).distanceCalibration
        )
        assertArrayEquals(prefix, Files.readAllBytes(journal).copyOf(prefix.size))
        // The run used no factor (it started uncalibrated) and read 5 % short: 1.05 for the next runs.
        val saved = WorkoutPreferences.load(app).runSettings
        assertEquals(1.05, saved.calibration.factorOf(SourceId.HEALTH_SERVICES), 1e-9)
        assertEquals(RunMode.INDOOR, saved.runMode)
        assertEquals(SourceId.HEALTH_SERVICES, result?.source)
        assertEquals(listOf("sync", "saved"), events)
    }

    @Test
    fun `a run that cannot be calibrated is still sent as recorded`() {
        val id = RunId("indoor-2")
        val journal = stoppedIndoorRun(id, meters = 2_000.0)
        val before = Files.readAllBytes(journal)

        calibration.calibrate(id, Distance(9_000.0)) { events += "saved" }
        calibration.calibrate(RunId("missing"), Distance(2_000.0)) { events += "saved" }
        shadowOf(Looper.getMainLooper()).idle()

        assertArrayEquals(before, Files.readAllBytes(journal))
        assertNull(JournalReader.read(journal).distanceCalibration)
        val saved = WorkoutPreferences.load(app).runSettings.calibration
        assertEquals(1.02, saved.factorOf(SourceId.HEALTH_SERVICES), 1e-9)
        assertEquals(listOf("sync", "sync"), events)
    }

    private fun stoppedIndoorRun(id: RunId, meters: Double) =
        WatchStorage.journals(app).toPath().resolve("${id.value}.journal").also { file ->
            JournalWriter.create(file).use { writer ->
                writer.append(
                    JournalRecord.RunStarted(
                        id,
                        at(0),
                        WorkoutSettings(runSettings = RunSettings(runMode = RunMode.INDOOR))
                    )
                )
                for (s in 0..600) {
                    writer.append(
                        JournalRecord.Samples(
                            listOf(
                                DistanceSample(
                                    at(s),
                                    SourceId.HEALTH_SERVICES,
                                    Distance(meters * s / 600)
                                )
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
}
