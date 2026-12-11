package com.runpro.core.journal

import com.runpro.core.model.RunEvent
import com.runpro.core.model.StopReason
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The startup status (#202) answers what the full read answers about the run id and the stop, for intact,
 * cut and damaged journals, without decoding the samples of a long run.
 */
class JournalStatusTest {
    private val bytes = journalBytes(everyRecord)

    @Test
    fun `an intact journal has the run id, start time and stop of the full read`() {
        assertEquals(
            JournalStatus(RUN_ID, isStopped = true, startedAtMillis = at(0).wallClockMillis),
            status(bytes)
        )
        assertEquals(expected(bytes), status(bytes))
        val running = journalBytes(listOf(started(), samples(hr(1, 140))))
        assertEquals(
            JournalStatus(RUN_ID, isStopped = false, startedAtMillis = at(0).wallClockMillis),
            status(running)
        )
    }

    @Test
    fun `a journal cut at any byte has the status of its full read`() {
        for (length in 0..bytes.size) {
            val cut = bytes.copyOf(length)
            assertEquals(expected(cut), status(cut), "cut at $length")
        }
    }

    @Test
    fun `any single damaged byte gives the status of the full read`() {
        for (position in JournalFormat.HEADER_SIZE until bytes.size) {
            val damaged = bytes.copyOf()
            damaged[position] = (damaged[position].toInt() xor 0xff).toByte()
            assertEquals(expected(damaged), status(damaged), "byte $position")
        }
    }

    @Test
    fun `skipped records, a zero-filled tail and an absurd length match the full read`() {
        val stopped = event(RunEvent.Stopped(at(60), StopReason.USER))
        val invalidStop = frame(byteArrayOf(0x42, 0x04, 0x0a, 0x00, 0x10, 99))
        val unknown = frame(byteArrayOf(0x78, 0x01))
        val absurd = ByteBuffer.allocate(JournalFormat.RECORD_HEADER_SIZE)
            .putInt(Int.MAX_VALUE)
            .putInt(0)
            .array()
        listOf(
            journalBytes(listOf(started())) + invalidStop,
            journalBytes(listOf(started())) + unknown + frame(JournalCodec.encode(stopped)),
            bytes + ByteArray(4096),
            journalBytes(listOf(started())) + absurd + frame(JournalCodec.encode(stopped))
        ).forEach { journal -> assertEquals(expected(journal), status(journal)) }
    }

    @Test
    fun `a stopped two hour run is stopped`() {
        val records = buildList {
            add(started())
            for (second in 1..7_200) {
                add(samples(hr(second, 140), hr(second, 141, WATCH)))
                if (second % 5 == 0) add(JournalRecord.Checkpoint(at(second)))
            }
            add(event(RunEvent.Stopped(at(7_201), StopReason.USER)))
        }
        assertEquals(
            JournalStatus(RUN_ID, isStopped = true, startedAtMillis = at(0).wallClockMillis),
            status(journalBytes(records))
        )
    }

    @Test
    fun `files that are not journals are rejected like the full read`() {
        assertFailsWith<JournalFormatException> { status("{\"type\":\"trace\"}".toByteArray()) }
        val newer = bytes.copyOf()
        ByteBuffer.wrap(newer).putInt(JournalFormat.MAGIC.size, JournalFormat.VERSION + 1)
        assertFailsWith<JournalFormatException> { status(newer) }
    }

    private fun status(journal: ByteArray) = JournalReader.status(ByteArrayInputStream(journal))

    private fun expected(journal: ByteArray): JournalStatus =
        JournalReader.read(ByteArrayInputStream(journal)).let {
            JournalStatus(it.runId, it.isStopped, it.startedAtMillis)
        }

    private fun frame(payload: ByteArray): ByteArray {
        val crc = CRC32().apply { update(payload) }.value.toInt()
        return ByteBuffer.allocate(JournalFormat.RECORD_HEADER_SIZE + payload.size)
            .putInt(payload.size)
            .putInt(crc)
            .put(payload)
            .array()
    }
}
