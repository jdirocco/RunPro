package com.runpro.mobile.runs

import androidx.compose.runtime.Composable
import com.runpro.core.sync.strava.StravaRunStatus
import com.runpro.mobile.strava.StravaScreen

/** Uniform UI slots; built-in services retain their existing account and permission controls. */
internal interface DestinationUi {
    @Composable fun Settings()

    @Composable fun ServiceBadge()

    @Composable fun RunBadge(run: StravaRunStatus)

    @Composable fun RunAction(run: StravaRunStatus, place: String)

    @Composable fun RunHint(run: StravaRunStatus)
    fun refresh(runs: List<StravaRunStatus>)
}

internal class BuiltinDestinationUi(private val screen: StravaScreen, private val id: String) :
    DestinationUi {
    @Composable override fun Settings() {
        if (id == "strava") StravaSection(screen) else HealthSection(screen.health)
    }

    @Composable override fun ServiceBadge() {
        if (id == "strava") {
            screen.state?.let { StravaBadge(it) }
        } else {
            screen.health.availability?.let { HealthBadge(it, screen.health.granted) }
        }
    }

    @Composable override fun RunBadge(run: StravaRunStatus) {
        if (id == "strava") {
            StravaRunBadge(run)
        } else {
            HealthRunBadge(run.fileName in screen.state?.healthExported.orEmpty())
        }
    }

    @Composable override fun RunAction(run: StravaRunStatus, place: String) {
        if (id == "strava") {
            if (place == "detail" || run.activityUrl != null || screen.state?.connected == true) {
                StravaRunButton(screen, run, place)
            }
        } else if (run.fileName !in screen.state?.healthExported.orEmpty() &&
            (place == "detail" || screen.health.available)
        ) {
            HealthRunButton(screen, run, place)
        }
    }

    @Composable override fun RunHint(run: StravaRunStatus) {
        BuiltinRunHint(screen, run, id)
    }
    override fun refresh(runs: List<StravaRunStatus>) = Unit
}
