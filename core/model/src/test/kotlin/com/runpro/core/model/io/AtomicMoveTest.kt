package com.runpro.core.model.io

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class AtomicMoveTest {
    private val dir: Path = createTempDirectory("atomic-move")

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    @Test
    fun `replaces the target with the temp file`() {
        val temp = dir.resolve("a.tmp").apply { writeText("new") }
        val target = dir.resolve("a").apply { writeText("old") }

        moveAtomically(temp, target)

        assertEquals("new", target.readText())
        assertFalse(temp.exists())
    }

    @Test
    fun `creates a missing target`() {
        val temp = dir.resolve("b.tmp").apply { writeText("first") }
        val target = dir.resolve("b")

        moveAtomically(temp, target)

        assertEquals("first", target.readText())
    }

    @Test
    fun `falls back to a plain replace when the file system cannot rename atomically`() {
        val temp = dir.resolve("c.tmp").apply { writeText("new") }
        val target = dir.resolve("c").apply { writeText("old") }

        moveAtomically(temp, target) { from, _ ->
            throw AtomicMoveNotSupportedException(from.toString(), null, "no atomic rename")
        }

        assertEquals("new", target.readText())
        assertFalse(temp.exists())
    }

    @Test
    fun `other failures reach the caller and leave the temp file`() {
        val temp = dir.resolve("d.tmp").apply { writeText("new") }
        val target = dir.resolve("missing-dir").resolve("d")

        assertFailsWith<java.io.IOException> { moveAtomically(temp, target) }
        assertEquals("new", Files.readString(temp))
    }
}
