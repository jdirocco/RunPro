package com.runpro.core.ble

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProcessExitTest {
    @Test
    fun `only exits strictly newer than the cursor are returned oldest first`() {
        val old = exit(1)
        val logged = exit(2)
        val crash = exit(3)
        val otherProcess = exit(3).copy(reason = 6)
        val newest = exit(4)
        assertEquals(
            listOf(crash, otherProcess, newest),
            ProcessExit.newSince(listOf(newest, logged, crash, old, otherProcess), 2)
        )
        assertTrue(ProcessExit.newSince(emptyList(), 0).isEmpty())
        assertTrue(ProcessExit.newSince(listOf(old, logged), 2).isEmpty())
    }

    @Test
    fun `line includes UTC exit time reason description importance and sampled memory in kB`() {
        assertEquals(
            "previous process exit 2026-12-12T12:47:13Z reason=PACKAGE_UPDATED " +
                "(installPackageLI) importance=100 pss=1234kB rss=5678kB",
            ProcessExit(WALL, 16, 100, "installPackageLI", 1234, 5678).format()
        )
    }

    @Test
    fun `subreason from description is retained and embedded line breaks are removed`() {
        assertEquals(
            "previous process exit 2026-12-12T12:47:13.123Z reason=OTHER " +
                "([TOO MANY CACHED] first second third fourth) importance=400",
            ProcessExit(
                WALL + 123,
                13,
                400,
                "[TOO MANY CACHED] first\r\nsecond\nthird\rfourth"
            ).format()
        )
    }

    @Test
    fun `absent description and unsampled memory are omitted and unknown reason keeps its code`() {
        assertEquals(
            "previous process exit 2026-12-12T12:47:13Z reason=UNKNOWN(99) importance=100",
            ProcessExit(WALL, 99, 100, null).format()
        )
        assertEquals(
            "previous process exit 2026-12-12T12:47:13Z reason=LOW_MEMORY importance=400 rss=42kB",
            ProcessExit(WALL, 3, 400, "  ", pssKb = 0, rssKb = 42).format()
        )
    }

    @Test
    fun `all public Android exit reasons have stable readable names`() {
        val names = listOf(
            "UNKNOWN", "EXIT_SELF", "SIGNALED", "LOW_MEMORY", "CRASH", "CRASH_NATIVE", "ANR",
            "INITIALIZATION_FAILURE", "PERMISSION_CHANGE", "EXCESSIVE_RESOURCE_USAGE",
            "USER_REQUESTED", "USER_STOPPED", "DEPENDENCY_DIED", "OTHER", "FREEZER",
            "PACKAGE_STATE_CHANGE", "PACKAGE_UPDATED"
        )
        names.forEachIndexed { reason, name ->
            val line = exit(WALL).copy(reason = reason).format()
            assertTrue(line.contains("reason=$name importance="))
        }
    }

    private fun exit(time: Long) = ProcessExit(time, 4, 100, null)

    private companion object {
        const val WALL = 1_797_079_633_000L
    }
}
