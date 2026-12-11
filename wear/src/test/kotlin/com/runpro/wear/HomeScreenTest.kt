package com.runpro.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import com.runpro.core.model.DisplayTheme
import com.runpro.core.recording.service.RunPermission
import com.runpro.core.recording.service.ServicePermissions
import com.runpro.wear.theme.RunProScaffold
import com.runpro.wear.theme.RunProTheme
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w212dp-h212dp")
class HomeScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `english home radial labels clear the center Play button and stay in bounds`() {
        setHome(setupPending = false)
        assertLabelsDisplayed("Free run", "Workouts", "Sensors", "History", "Settings")
        assertWedgesClearStartAndStayInBounds(screenSide = 212.dp)
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)
    }

    @Test
    @Config(sdk = [34], qualifiers = "it-w212dp-h212dp")
    fun `italian home radial labels clear the center Play button on Galaxy Watch 5 Pro size`() {
        setHome(setupPending = false)
        assertItalianLabelsDisplayed()
        assertWedgesClearStartAndStayInBounds(screenSide = 212.dp)
    }

    @Test
    @Config(sdk = [34], qualifiers = "it-w192dp-h192dp")
    fun `italian home radial labels and setup dot never overlap on a 192dp round watch`() {
        setHome(setupPending = true)
        assertItalianLabelsDisplayed()
        assertWedgesClearStartAndStayInBounds(screenSide = 192.dp, checkSetupDot = true)
    }

    @Test
    @Config(sdk = [34], qualifiers = "it-w227dp-h227dp")
    fun `italian home radial labels clear the center Play button on a 227dp round watch`() {
        setHome(setupPending = true)
        assertItalianLabelsDisplayed()
        assertWedgesClearStartAndStayInBounds(screenSide = 227.dp, checkSetupDot = true)
    }

    @Test
    @Config(sdk = [34], qualifiers = "it-w212dp-h212dp")
    fun `tapping each radial label lands on its own wedge and not on the center Play button`() {
        var freeRun = 0
        var workouts = 0
        var sensors = 0
        var history = 0
        var settings = 0
        var setup = 0
        setHome(
            setupPending = true,
            freeRun = { freeRun++ },
            openWorkouts = { workouts++ },
            openSensors = { sensors++ },
            openHistory = { history++ },
            openSettings = { settings++ },
            openSetup = { setup++ }
        )

        compose.onNodeWithTag("home-workout").performTouchInput { click() }
        compose.onNodeWithTag("home-sensors").performTouchInput { click() }
        compose.onNodeWithTag("home-history").performTouchInput { click() }
        compose.onNodeWithTag("home-settings").performTouchInput { click() }
        compose.onNodeWithTag("home-start").performTouchInput { click() }
        compose.onNodeWithTag("home-setup").performTouchInput { click() }

        assertEquals(
            listOf(1, 1, 1, 1, 1, 1),
            listOf(workouts, sensors, history, settings, freeRun, setup)
        )
    }

    @Test
    fun `home screen previews compose cleanly in dark and light themes`() {
        var theme by mutableStateOf(DisplayTheme.DARK)
        var pendingExports by mutableStateOf(0)
        compose.setContent { PreviewHomeScreen(theme, setupPending = true, pendingExports) }
        DisplayTheme.entries.forEach { current ->
            theme = current
            pendingExports = 0
            assertLabelsDisplayed("Free run", "Workouts", "Sensors", "History", "Settings")
            compose.onNodeWithTag("home-setup").assertIsDisplayed()
            compose.onNodeWithTag("home-finalizing").assertDoesNotExist()
            pendingExports = 1
            compose.onNodeWithTag("home-finalizing").assertIsDisplayed()
        }
    }

    @Test
    fun `missing POST_NOTIFICATIONS flags setup pending and warns about Ongoing Activity`() {
        val grantedWithoutNotifications =
            RunPermission.entries.toSet() - RunPermission.NOTIFICATIONS
        val setup = SetupState(
            readiness = ServicePermissions.readiness(grantedWithoutNotifications),
            advice = emptyList(),
            backgroundLocationSkipped = false
        )
        assertTrue(setup.readiness.canStart)
        assertTrue(setupPending(setup))
        assertFalse(
            setupPending(
                setup.copy(readiness = ServicePermissions.readiness(RunPermission.entries.toSet()))
            )
        )

        var askedForeground = 0
        val actions = SetupActions(
            askForeground = { askedForeground++ },
            askBackgroundLocation = {},
            skipBackgroundLocation = {},
            confirmSleepingApps = {},
            command = {}
        )
        compose.setContent {
            RunProTheme(DisplayTheme.DARK) {
                RunProScaffold {
                    HomeHost(setup, actions)
                }
            }
        }

        compose.onNodeWithTag("home-setup").assertIsDisplayed().performClick()
        compose.browseTo(
            "Notifications are off: Wear OS Ongoing Activity cannot keep the run in the " +
                "foreground and the watch may return to the watch face."
        ).assertIsDisplayed()
        compose.browseTo(
            "Notifications, for Wear OS Ongoing Activity to keep the run in the foreground"
        ).assertIsDisplayed()
        compose.browseTo("Allow").performClick()
        assertEquals(1, askedForeground)
    }

    @Test
    fun `english home finalizing indicator is non-blocking, stays in bounds and opens history`() {
        var freeRun = 0
        var history = 0
        setHome(
            setupPending = true,
            pendingExports = 1,
            freeRun = { freeRun++ },
            openHistory = { history++ }
        )

        compose.onNodeWithTag("home-finalizing").assertIsDisplayed()
        compose.onNodeWithTag(
            "home-finalizing-progress",
            useUnmergedTree = true
        ).assertIsDisplayed()
        compose.onNodeWithText("Finalizing run…", useUnmergedTree = true).assertIsDisplayed()
        assertWedgesClearStartAndStayInBounds(
            screenSide = 212.dp,
            checkSetupDot = true,
            checkFinalizingPill = true
        )
        compose.onAllNodes(hasScrollAction()).assertCountEquals(0)

        compose.onNodeWithTag("home-finalizing").performClick()
        compose.onNodeWithTag("home-start").performTouchInput { click() }
        assertEquals(1, history)
        assertEquals(1, freeRun)
    }

    @Test
    fun `english home finalizing indicator pluralizes for multiple pending runs`() {
        setHome(setupPending = false, pendingExports = 2)
        compose.onNodeWithText("Finalizing 2 runs…", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "it-w212dp-h212dp")
    fun `italian home finalizing indicator stays in bounds on Galaxy Watch 5 Pro size`() {
        setHome(setupPending = true, pendingExports = 1)
        assertItalianLabelsDisplayed()
        compose.onNodeWithText(
            "Salvataggio corsa in corso…",
            useUnmergedTree = true
        ).assertIsDisplayed()
        assertWedgesClearStartAndStayInBounds(
            screenSide = 212.dp,
            checkSetupDot = true,
            checkFinalizingPill = true
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "it-w192dp-h192dp")
    fun `italian home finalizing indicator stays in bounds on a 192dp round watch`() {
        setHome(setupPending = true, pendingExports = 1)
        assertItalianLabelsDisplayed()
        compose.onNodeWithText(
            "Salvataggio corsa in corso…",
            useUnmergedTree = true
        ).assertIsDisplayed()
        assertWedgesClearStartAndStayInBounds(
            screenSide = 192.dp,
            checkSetupDot = true,
            checkFinalizingPill = true
        )
    }

    @Test
    fun `home host reflects SetupState pendingExports and hides pill when zero`() {
        val granted = ServicePermissions.readiness(RunPermission.entries.toSet())
        var pending by mutableStateOf(0)
        val actions = SetupActions({}, {}, {}, {}, {})
        compose.setContent {
            RunProTheme(DisplayTheme.DARK) {
                RunProScaffold {
                    HomeHost(
                        SetupState(
                            readiness = granted,
                            advice = emptyList(),
                            backgroundLocationSkipped = false,
                            pendingExports = pending
                        ),
                        actions
                    )
                }
            }
        }
        compose.onNodeWithTag("home-finalizing").assertDoesNotExist()
        pending = 1
        compose.onNodeWithTag("home-finalizing").assertIsDisplayed()
    }

    private fun setHome(
        setupPending: Boolean,
        pendingExports: Int = 0,
        freeRun: () -> Unit = {},
        openWorkouts: () -> Unit = {},
        openSensors: () -> Unit = {},
        openHistory: () -> Unit = {},
        openSettings: () -> Unit = {},
        openSetup: () -> Unit = {}
    ) {
        val actions = SetupActions(
            askForeground = {},
            askBackgroundLocation = {},
            skipBackgroundLocation = {},
            confirmSleepingApps = {},
            command = {},
            openHistory = openHistory,
            openSettings = openSettings,
            openSensors = openSensors
        )
        compose.setContent {
            RunProTheme(DisplayTheme.DARK) {
                RunProScaffold {
                    HomeScreen(
                        setupPending = setupPending,
                        actions = actions,
                        freeRun = freeRun,
                        openWorkouts = openWorkouts,
                        openSetup = openSetup,
                        pendingExports = pendingExports
                    )
                }
            }
        }
    }

    private fun assertItalianLabelsDisplayed() = assertLabelsDisplayed(
        "Corsa libera",
        "Allenamenti",
        "Sensori",
        "Cronologia",
        "Impostazioni"
    )

    private fun assertLabelsDisplayed(vararg labels: String) {
        labels.forEach { label ->
            compose.onNodeWithText(label).assertIsDisplayed()
        }
    }

    private fun assertWedgesClearStartAndStayInBounds(
        screenSide: Dp,
        checkSetupDot: Boolean = false,
        checkFinalizingPill: Boolean = false
    ) {
        val start = compose.onNodeWithTag("home-start")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()
        assertInBounds("home-start", start, screenSide)

        val wedgeTags = listOf("home-workout", "home-sensors", "home-history", "home-settings")
        val wedges = wedgeTags.associateWith { tag ->
            compose.onNodeWithTag(tag)
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        }

        wedges.forEach { (tag, rect) ->
            assertInBounds(tag, rect, screenSide)
            assertDisjoint(tag, rect, "home-start", start)
        }
        val entries = wedges.entries.toList()
        entries.forEachIndexed { i, (tagA, rectA) ->
            entries.drop(i + 1).forEach { (tagB, rectB) ->
                assertDisjoint(tagA, rectA, tagB, rectB)
            }
        }
        val setupDot = if (checkSetupDot) {
            compose.onNodeWithTag("home-setup").getUnclippedBoundsInRoot().also { dot ->
                assertInBounds("home-setup", dot, screenSide)
                assertDisjoint("home-setup", dot, "home-start", start)
                wedges.forEach { (tag, rect) ->
                    assertDisjoint("home-setup", dot, tag, rect)
                }
            }
        } else {
            null
        }
        if (checkFinalizingPill) {
            val pill = compose.onNodeWithTag("home-finalizing").getUnclippedBoundsInRoot()
            assertInBounds("home-finalizing", pill, screenSide)
            assertDisjoint("home-finalizing", pill, "home-start", start)
            wedges.forEach { (tag, rect) ->
                assertDisjoint("home-finalizing", pill, tag, rect)
            }
            if (setupDot != null) {
                assertDisjoint("home-finalizing", pill, "home-setup", setupDot)
            }
        }
    }

    private fun assertInBounds(tag: String, rect: DpRect, screenSide: Dp) {
        assertTrue("$tag left clipped: $rect", rect.left >= 0.dp)
        assertTrue("$tag top clipped: $rect", rect.top >= 0.dp)
        assertTrue("$tag right clipped: $rect (screen=$screenSide)", rect.right <= screenSide)
        assertTrue("$tag bottom clipped: $rect (screen=$screenSide)", rect.bottom <= screenSide)
        val radius = screenSide.value / 2f
        val corners = listOf(
            rect.left.value to rect.top.value,
            rect.right.value to rect.top.value,
            rect.left.value to rect.bottom.value,
            rect.right.value to rect.bottom.value
        )
        corners.forEach { (x, y) ->
            val distance = hypot(x - radius, y - radius)
            assertTrue(
                "$tag corner ($x, $y) outside round screen (dist=$distance, r=$radius): $rect",
                distance <= radius
            )
        }
    }

    private fun assertDisjoint(tagA: String, a: DpRect, tagB: String, b: DpRect) {
        val separated = a.right <= b.left || b.right <= a.left ||
            a.bottom <= b.top || b.bottom <= a.top
        assertTrue("$tagA ($a) must not overlap $tagB ($b)", separated)
    }
}
