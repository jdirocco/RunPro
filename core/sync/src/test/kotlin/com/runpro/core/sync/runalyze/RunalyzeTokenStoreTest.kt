package com.runpro.core.sync.runalyze

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class RunalyzeTokenStoreTest {
    @Test
    fun `credentials redact token in toString`() {
        val secret = "runalyze-super-secret-token-12345"
        val creds = RunalyzeCredentials(secret)
        assertFalse(creds.toString().contains(secret))
        assertTrue(creds.toString().contains("configured=true"))
        assertTrue(RunalyzeCredentials("   ").toString().contains("configured=false"))
    }

    @Test
    fun `file token store saves trims reloads restricts permissions and clears`(
        @TempDir temp: Path
    ) {
        val stateDir = temp.resolve("runalyze")
        val store = FileRunalyzeTokenStore(stateDir)
        assertNull(store.read())

        store.save(RunalyzeCredentials("  secret-api-token  "))
        assertEquals("secret-api-token", store.read()?.token)

        val tokenFile = stateDir.resolve("token.json")
        assertTrue(Files.isRegularFile(tokenFile))
        try {
            val perms = Files.getPosixFilePermissions(tokenFile)
            assertEquals("rw-------", PosixFilePermissions.toString(perms))
        } catch (_: UnsupportedOperationException) {
            // Non-POSIX filesystem.
        }

        // Reload from fresh store instance.
        assertEquals("secret-api-token", FileRunalyzeTokenStore(stateDir).read()?.token)

        store.clear()
        assertNull(store.read())
        assertFalse(Files.exists(tokenFile))
    }

    @Test
    fun `blank token is rejected and corrupt file reads as null`(@TempDir temp: Path) {
        val stateDir = temp.resolve("runalyze")
        val store = FileRunalyzeTokenStore(stateDir)
        assertFailsWith<IllegalArgumentException> { store.save(RunalyzeCredentials("   ")) }

        Files.createDirectories(stateDir)
        Files.writeString(stateDir.resolve("token.json"), "not valid json")
        assertNull(store.read())

        Files.writeString(stateDir.resolve("token.json"), """{"token":"   "}""")
        assertNull(store.read())
    }
}
