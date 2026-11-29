package com.runpro.wear.tile

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import com.runpro.core.recording.RunPhase
import com.runpro.wear.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RunTileTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `without a run the tile gets ready in RunPro`() {
        val layout = RunTile.layout(app, RunPhase.IDLE)

        assertEquals(listOf("RunPro", "Get ready"), texts(layout))
        val activity = launch(layout)
        assertEquals(app.packageName, activity.packageName)
        assertEquals(MainActivity::class.java.name, activity.className)
        assertEquals(RunTile.ACTION_GET_READY, extra(activity))
    }

    @Test
    fun `after a run the tile gets ready for the next one`() {
        assertEquals(RunTile.ACTION_GET_READY, extra(launch(RunTile.layout(app, RunPhase.STOPPED))))
    }

    @Test
    fun `during a warm-up or a run the tile goes back to it and never asks to get ready`() {
        mapOf(
            RunPhase.PREPARING to "Starting",
            RunPhase.RUNNING to "Recording",
            RunPhase.PAUSED to "Paused"
        ).forEach { (phase, status) ->
            val layout = RunTile.layout(app, phase)

            assertEquals(listOf(status, "Back to the run"), texts(layout))
            assertEquals(RunTile.ACTION_OPEN, extra(launch(layout)))
        }
    }

    @Test
    fun `the tile carries its resources version`() {
        val tile = RunTile.tile(app, RunPhase.IDLE)

        assertEquals(RunTile.RESOURCES_VERSION, tile.resourcesVersion)
        assertNotNull(tile.tileTimeline)
    }

    private fun elements(
        element: LayoutElementBuilders.LayoutElement
    ): List<LayoutElementBuilders.LayoutElement> = listOf(element) + when (element) {
        is LayoutElementBuilders.Box -> element.contents.flatMap(::elements)
        is LayoutElementBuilders.Column -> element.contents.flatMap(::elements)
        else -> emptyList()
    }

    private fun texts(layout: LayoutElementBuilders.LayoutElement): List<String> =
        elements(layout).filterIsInstance<LayoutElementBuilders.Text>().mapNotNull {
            it.text?.value
        }

    private fun launch(
        layout: LayoutElementBuilders.LayoutElement
    ): ActionBuilders.AndroidActivity {
        val clickable = elements(layout).filterIsInstance<LayoutElementBuilders.Box>()
            .mapNotNull { it.modifiers?.clickable }
            .single()
        val action = clickable.onClick as ActionBuilders.LaunchAction
        return requireNotNull(action.androidActivity)
    }

    private fun extra(activity: ActionBuilders.AndroidActivity): String? {
        val extra = activity.keyToExtraMapping[RunTile.EXTRA_ACTION]
        return (extra as? ActionBuilders.AndroidStringExtra)?.value
    }
}
