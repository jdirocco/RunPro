package com.runpro.core.fit

import com.runpro.tools.replay.SyntheticTraces
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * Watch history (#172) only needs the file id, session and laps of each FIT file; the summary decode must
 * give exactly those, without the per-second records and the run events, and still refuse a damaged file.
 */
class FitSummaryDecodeTest {
    @Test
    fun `summary decode keeps file id, session and laps and drops records and events`(
        @TempDir dir: Path
    ) {
        val bytes = exportedRun(dir)
        val full = FitDecoder.decode(bytes)

        val summary = FitDecoder.decodeSummary(bytes)

        assertTrue(full.records.isNotEmpty())
        assertTrue(full.events.isNotEmpty())
        assertEquals(emptyList(), summary.records)
        assertEquals(emptyList(), summary.events)
        assertEquals(emptyList(), summary.devices)
        assertEquals(full.fileType, summary.fileType)
        assertEquals(full.timeCreatedMillis, summary.timeCreatedMillis)
        assertEquals(full.runId, summary.runId)
        assertEquals(full.session, summary.session)
        assertEquals(full.sessionCount, summary.sessionCount)
        assertEquals(full.laps, summary.laps)
        assertEquals(full.activityTimerSeconds, summary.activityTimerSeconds)
    }

    @Test
    fun `summary decode refuses a file with a damaged byte or a cut end`(@TempDir dir: Path) {
        val bytes = exportedRun(dir)
        val flipped = bytes.copyOf().also {
            it[it.size / 2] =
                (it[it.size / 2].toInt() xor 1).toByte()
        }
        val cut = bytes.copyOf(bytes.size - 100)

        assertFailsWith<FitFormatException> { FitDecoder.decodeSummary(flipped) }
        assertFailsWith<FitFormatException> { FitDecoder.decodeSummary(cut) }
        assertFailsWith<FitFormatException> { FitDecoder.decodeSummary(byteArrayOf(0, 1, 2, 3)) }
    }

    private fun exportedRun(dir: Path): ByteArray {
        val journal = dir.resolve("easy.journal")
        recordJournal(
            SyntheticTraces.easyRun(),
            listOf(lap(600.0), pause(900.0), resume(930.0), lap(1200.0), stop(1800.0)),
            journal
        )
        return Files.readAllBytes(FitExporter.export(journal, dir.resolve("easy.fit")).fit)
    }
}
