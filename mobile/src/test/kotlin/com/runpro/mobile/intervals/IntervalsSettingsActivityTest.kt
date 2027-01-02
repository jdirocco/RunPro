package com.runpro.mobile.intervals

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.Parcel
import android.view.WindowManager
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.runpro.core.sync.intervals.IntervalsCredentialsStore
import com.runpro.mobile.R
import com.runpro.mobile.export.ExportRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class IntervalsSettingsActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context = RuntimeEnvironment.getApplication()
    private val store get() = IntervalsCredentialsStore(IntervalsExport.stateDir(context))
    private val registration get() = ExportRegistry.registrations.single {
        it.id == "intervals-icu"
    }

    @Before fun prepare() {
        IntervalsExport.stateDir(context).toFile().deleteRecursively()
    }

    @After fun cleanup() {
        IntervalsExport.stateDir(context).toFile().deleteRecursively()
    }

    @Test fun `credentials activity is private and all file backups and transfers are excluded`() {
        val activity = context.packageManager.getActivityInfo(
            ComponentName(context, IntervalsSettingsActivity::class.java),
            0
        )
        assertFalse(activity.exported)
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        fun exclusions(resource: Int): Int {
            var count = 0
            context.resources.getXml(resource).use { xml ->
                while (xml.next() != XmlPullParser.END_DOCUMENT) {
                    if (xml.eventType == XmlPullParser.START_TAG && xml.name == "exclude") {
                        val allFiles = xml.getAttributeValue(null, "domain") == "file" &&
                            xml.getAttributeValue(null, "path") == "."
                        if (allFiles) count++
                    }
                }
            }
            return count
        }
        assertEquals(1, exclusions(R.xml.backup_rules))
        assertEquals(2, exclusions(R.xml.data_extraction_rules))
    }

    @Test fun `save credentials without state or intent leaks then disconnect on shared worker`() {
        val controller = Robolectric.buildActivity(IntervalsSettingsActivity::class.java).setup()
        compose.waitForIdle()
        runBlocking { registration.onWorker {} }
        compose.waitForIdle()
        compose.onNodeWithTag("intervals_save").assertIsNotEnabled()
        compose.onNodeWithTag("intervals_athlete").performTextInput("123")
        compose.onNodeWithTag("intervals_key").performTextInput("test-private-key")
        val state = Bundle()
        controller.pause().saveInstanceState(state).resume()
        compose.waitForIdle()
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(state)
            assertFalse(String(parcel.marshall(), Charsets.UTF_16LE).contains("test-private-key"))
        } finally {
            parcel.recycle()
        }
        assertFalse(controller.get().intent.toString().contains("test-private-key"))
        assertTrue(
            controller.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        )
        compose.onNodeWithTag("intervals_save").performClick()
        compose.waitUntil(5_000) { store.read() != null }
        assertEquals("123", store.read()!!.athleteId)
        assertEquals("test-private-key", store.read()!!.apiKey)
        controller.destroy()
        runBlocking { registration.run(context) { it.setAutoUpload(true) } }
        val next = Robolectric.buildActivity(IntervalsSettingsActivity::class.java).setup()
        runBlocking { registration.onWorker {} }
        compose.waitForIdle()
        compose.onNodeWithTag("intervals_disconnect").performClick()
        compose.waitUntil(5_000) { store.read() == null }
        runBlocking { registration.onWorker {} }
        assertNull(store.read())
        assertFalse(runBlocking { registration.run(context) { it.configuration().autoUpload } })
        next.destroy()
    }
}
