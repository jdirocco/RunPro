package com.runpro.mobile.export

import android.content.Context
import android.os.Looper
import com.runpro.core.sync.export.ExportConfiguration
import com.runpro.core.sync.export.ExportDestination
import com.runpro.core.sync.export.ExportResult
import com.runpro.core.sync.export.ExportRunState
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExportRegistryTest {
    private val original = ExportRegistry.registrations
    private val context: Context = RuntimeEnvironment.getApplication()

    @After fun restore() {
        ExportRegistry.registrations = original
    }

    @Test
    fun `factory failure and rate limit cannot cancel another automatic destination`() =
        runBlocking {
            val called = AtomicInteger()
            ExportRegistry.registrations = listOf(
                ExportRegistration("broken", "Broken", create = { throw IOException("offline") }),
                ExportRegistration("limited", "Limited", create = {
                    Fake("limited") { ExportResult.Deferred("rate limit") }
                }),
                ExportRegistration("healthy", "Healthy", create = {
                    assertFalse(Looper.getMainLooper().isCurrentThread)
                    Fake("healthy") {
                        called.incrementAndGet()
                        ExportResult.Complete()
                    }
                })
            )
            withTimeout(5_000) {
                ExportRegistry.scheduleAutoUpload(context, Path.of("unused.fit")).joinAll()
            }
            assertEquals(1, called.get())
        }

    @Test
    fun `manual and automatic work serialize across a suspended provider call`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val registration = ExportRegistration("fake", "Fake", create = {
            Fake("fake") {
                assertFalse(Looper.getMainLooper().isCurrentThread)
                if (calls.incrementAndGet() == 1) {
                    entered.complete(Unit)
                    release.await()
                } else {
                    secondEntered.complete(Unit)
                }
                ExportResult.Complete()
            }
        })
        ExportRegistry.registrations = listOf(registration)
        withTimeout(5_000) {
            val manual =
                async { registration.run(context) { it.uploadFile(Path.of("unused.fit")) } }
            entered.await()
            val automatic = ExportRegistry.scheduleAutoUpload(context, Path.of("unused.fit"))
            try {
                assertNull(withTimeoutOrNull(100) { secondEntered.await() })
            } finally {
                release.complete(Unit)
            }
            manual.await()
            automatic.joinAll()
            assertEquals(2, calls.get())
        }
    }

    private class Fake(override val id: String, val send: suspend () -> ExportResult) :
        ExportDestination {
        override fun configuration() = ExportConfiguration(true, true, true)
        override fun setAutoUpload(enabled: Boolean) = Unit
        override fun runState(file: Path) = ExportRunState()
        override suspend fun uploadFile(file: Path) = send()
        override suspend fun uploadPending() = listOf(send())
    }
}
