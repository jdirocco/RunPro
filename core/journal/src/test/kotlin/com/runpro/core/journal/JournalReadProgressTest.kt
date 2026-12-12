package com.runpro.core.journal

import java.io.ByteArrayInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Recovery progress (#250) comes from sparse byte offsets of the read, never one call per record (R6). */
class JournalReadProgressTest {
    private val bytes = journalBytes(
        listOf(started()) + (1..20_000).map { samples(hr(it, 140)) }
    )

    @Test
    fun `a long read reports rising offsets at most once per step and ends at the valid length`() {
        val reports = mutableListOf<Long>()
        val contents = JournalReader.read(ByteArrayInputStream(bytes)) { reports += it }
        assertEquals(read(bytes), contents)
        assertEquals(contents.validLength, reports.last())
        assertTrue(contents.records.size > 10 * reports.size, "${reports.size} reports")
        assertTrue(reports.size <= contents.validLength / JournalReader.PROGRESS_STEP_BYTES + 1)
        reports.zipWithNext().forEach { (before, after) -> assertTrue(after > before) }
        reports.dropLast(1).zipWithNext().forEach { (before, after) ->
            assertTrue(after - before >= JournalReader.PROGRESS_STEP_BYTES)
        }
    }

    @Test
    fun `a cut or empty journal still ends its progress at what was read`() {
        val cut = bytes.copyOf(bytes.size - 3)
        val reports = mutableListOf<Long>()
        val contents = JournalReader.read(ByteArrayInputStream(cut)) { reports += it }
        assertEquals(JournalEnd.Truncated, contents.end)
        assertEquals(contents.validLength, reports.last())

        val header = mutableListOf<Long>()
        JournalReader.read(ByteArrayInputStream(bytes.copyOf(2))) { header += it }
        assertEquals(listOf(0L), header)
    }

    @Test
    fun `cancelling a read throws promptly before finishing the journal`() {
        var calls = 0
        assertFailsWith<JournalReadCancelledException> {
            JournalReader.read(
                ByteArrayInputStream(bytes),
                cancelled = { ++calls > 100 }
            )
        }
        assertTrue(calls < 200)
    }
}
