package com.runpro.wear.sync

import android.app.Application
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.time.Duration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncWakeLockTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `sync holds CPU awake during the pass and releases it on success`() {
        lateinit var lock: PowerManager.WakeLock
        withSyncWakeLock(app) {
            lock = checkNotNull(ShadowPowerManager.getLatestWakeLock())
            assertTrue(lock.isHeld)
        }
        assertFalse(lock.isHeld)
    }

    @Test
    fun `failed sync releases its wake lock`() {
        assertThrows(IOException::class.java) {
            withSyncWakeLock(app) { throw IOException("phone unavailable") }
        }
        assertFalse(checkNotNull(ShadowPowerManager.getLatestWakeLock()).isHeld)
    }

    @Test
    fun `a stalled pass cannot hold the CPU awake beyond ten minutes`() {
        withSyncWakeLock(app) {
            val lock = checkNotNull(ShadowPowerManager.getLatestWakeLock())
            assertTrue(lock.isHeld)
            ShadowSystemClock.advanceBy(Duration.ofMinutes(10).plusMillis(1))
            assertFalse(lock.isHeld)
        }
    }
}
