package com.runpro.mobile.watch

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.runpro.core.model.DataScreens
import com.runpro.core.model.DisplayTheme
import com.runpro.core.model.DisplayUnits
import com.runpro.core.model.ImuMode
import com.runpro.core.model.SourcePreference
import com.runpro.core.model.SourcePriorities
import com.runpro.core.sync.ConfigOrigin
import com.runpro.core.sync.WatchConfig
import com.runpro.mobile.R
import kotlin.math.roundToInt

private val NavCardShape = RoundedCornerShape(12.dp)

internal enum class WatchSection {
    PROFILE_ZONES,
    RUN_ALERTS,
    DATA_SCREENS,
    SENSOR_PRIORITIES,
    DISPLAY_ADVANCED
}

/** Top-level Watch (`Orologio`) tab on `:mobile` (#224, ADR 0038). */
@Composable
internal fun WatchTabScreen(onTogglePhoneTheme: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val uiState by PhoneWatchConfigSyncer.state.collectAsState()
    var section by rememberSaveable { mutableStateOf<WatchSection?>(null) }

    LaunchedEffect(Unit) {
        PhoneWatchConfigSyncer.loadSaved(context)
        PhoneWatchConfigSyncer.refresh(context)
    }

    val syncVersion = uiState.syncState.last?.updatedAtEpochMillis
    val activeSection = section
    if (activeSection == null) {
        WatchOverviewScreen(
            uiState = uiState,
            onRefresh = { PhoneWatchConfigSyncer.refresh(context) },
            onSelectSection = { section = it },
            onTogglePhoneTheme = onTogglePhoneTheme,
            modifier = modifier
        )
    } else {
        WatchSectionContent(
            section = activeSection,
            uiState = uiState,
            syncVersion = syncVersion,
            onUpdate = { transform -> PhoneWatchConfigSyncer.updateConfig(context, transform) },
            onBack = { section = null },
            modifier = modifier
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun WatchSectionContent(
    section: WatchSection,
    uiState: PhoneWatchConfigUiState,
    syncVersion: Long?,
    onUpdate: ((WatchConfig) -> WatchConfig) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (section) {
        WatchSection.PROFILE_ZONES -> ProfileAndZonesScreen(
            settings = uiState.config.runSettings,
            syncVersion = syncVersion,
            awaitingWatch = uiState.awaitingWatch,
            onSaveProfile = { profile ->
                onUpdate { current ->
                    current.copy(runSettings = current.runSettings.copy(profile = profile))
                }
            },
            onChangeHrZoneMethod = { method ->
                onUpdate { current ->
                    current.copy(runSettings = current.runSettings.copy(hrZoneMethod = method))
                }
            },
            onBack = onBack
        )

        WatchSection.RUN_ALERTS -> RunAndAlertsScreen(
            config = uiState.config,
            syncVersion = syncVersion,
            awaitingWatch = uiState.awaitingWatch,
            onUpdate = onUpdate,
            onBack = onBack
        )

        WatchSection.DATA_SCREENS -> PhoneDataScreensScreen(onBack = onBack, modifier = modifier)

        WatchSection.SENSOR_PRIORITIES -> SensorPrioritiesScreen(
            priorities = uiState.config.runSettings.sourcePriorities,
            awaitingWatch = uiState.awaitingWatch,
            onUpdate = { priorities ->
                onUpdate { current ->
                    current.copy(
                        runSettings = current.runSettings.copy(sourcePriorities = priorities)
                    )
                }
            },
            onBack = onBack
        )

        WatchSection.DISPLAY_ADVANCED -> DisplayAndAdvancedScreen(
            config = uiState.config,
            awaitingWatch = uiState.awaitingWatch,
            onUpdate = onUpdate,
            onBack = onBack
        )
    }
}

@Composable
private fun WatchOverviewScreen(
    uiState: PhoneWatchConfigUiState,
    onRefresh: () -> Unit,
    onSelectSection: (WatchSection) -> Unit,
    onTogglePhoneTheme: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = stringResource(R.string.phone_watch_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold
        )

        WatchConnectionCard(uiState = uiState, onRefresh = onRefresh)
        val config = uiState.config
        SectionNavigationCard(
            stringResource(R.string.watch_section_profile),
            profileSectionSummary(config),
            "watch-nav-profile"
        ) { onSelectSection(WatchSection.PROFILE_ZONES) }
        SectionNavigationCard(
            stringResource(R.string.watch_section_run_alerts),
            runAlertsSectionSummary(config),
            "watch-nav-run-alerts"
        ) { onSelectSection(WatchSection.RUN_ALERTS) }
        val pageCount = config.dataScreens.pages.size
        SectionNavigationCard(
            stringResource(R.string.screens_title),
            pluralStringResource(
                R.plurals.screens_summary,
                pageCount,
                pageCount,
                DataScreens.MAX_PAGES
            ),
            "watch-nav-data-screens"
        ) { onSelectSection(WatchSection.DATA_SCREENS) }
        SectionNavigationCard(
            stringResource(R.string.watch_section_sensor_priorities),
            sensorPrioritiesSummary(config.runSettings.sourcePriorities),
            "watch-nav-priorities"
        ) { onSelectSection(WatchSection.SENSOR_PRIORITIES) }
        SectionNavigationCard(
            stringResource(R.string.watch_section_display_advanced),
            displayAdvancedSummary(config),
            "watch-nav-display"
        ) { onSelectSection(WatchSection.DISPLAY_ADVANCED) }

        WatchSectionCard(title = stringResource(R.string.watch_phone_theme_title)) {
            OutlinedButton(
                onClick = onTogglePhoneTheme,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.phone_toggle_theme))
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun WatchConnectionCard(uiState: PhoneWatchConfigUiState, onRefresh: () -> Unit) {
    WatchSectionCard(
        title = stringResource(R.string.watch_status_card_title),
        modifier = Modifier.testTag("watch-status-card")
    ) {
        Text(
            text = reachabilityLabel(uiState),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.testTag("watch-reachability")
        )
        SyncStatusDetails(uiState)
        uiState.syncError?.let { syncError ->
            WatchNoticeBanner(
                text = stringResource(R.string.watch_sync_error, syncError),
                isError = true
            )
        }
        Button(
            onClick = onRefresh,
            enabled = !uiState.syncing,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("watch-sync-button")
        ) {
            Text(
                stringResource(
                    if (uiState.syncing) R.string.watch_syncing else R.string.watch_sync_now
                )
            )
        }
    }
}

@Composable
private fun SyncStatusDetails(uiState: PhoneWatchConfigUiState) {
    val last = uiState.syncState.last
    if (last == null) {
        WatchNoticeBanner(stringResource(R.string.watch_awaiting_bootstrap))
        return
    }
    val origin = stringResource(
        if (last.origin == ConfigOrigin.WATCH) {
            R.string.watch_origin_watch
        } else {
            R.string.watch_origin_phone
        }
    )
    Text(
        text = stringResource(
            R.string.watch_last_sync,
            formatSyncTimestamp(last.updatedAtEpochMillis),
            origin
        ),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.testTag("watch-last-sync")
    )
    Text(
        text = stringResource(
            if (uiState.hasPendingPush) {
                R.string.watch_sync_pending
            } else {
                R.string.watch_sync_up_to_date
            }
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("watch-sync-state")
    )
}

@Composable
private fun reachabilityLabel(uiState: PhoneWatchConfigUiState): String =
    when (uiState.connectionStatus) {
        WatchConnectionStatus.CHECKING -> stringResource(R.string.watch_status_checking)

        WatchConnectionStatus.CONNECTED -> {
            val primary = uiState.connectedNodes.firstOrNull { it.isNearby }
                ?: uiState.connectedNodes.firstOrNull()
            val names = uiState.connectedNodes.joinToString(", ") { it.displayName }
            if (primary?.isNearby == true) {
                stringResource(R.string.watch_status_connected_nearby, names)
            } else {
                stringResource(R.string.watch_status_connected, names)
            }
        }

        WatchConnectionStatus.DISCONNECTED -> stringResource(R.string.watch_status_disconnected)

        WatchConnectionStatus.ERROR -> stringResource(R.string.watch_status_error)

        WatchConnectionStatus.UNKNOWN -> stringResource(R.string.watch_status_unknown)
    }

@Composable
private fun SectionNavigationCard(
    title: String,
    summary: String,
    testTag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, NavCardShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, NavCardShape)
            .clickable(onClick = onClick)
            .testTag(testTag)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = "›",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun profileSectionSummary(config: WatchConfig): String {
    val profile = config.runSettings.profile
    val units = config.runSettings.units
    val parts = buildList {
        profile.maxHeartRate?.let { add("Max $it bpm") }
        profile.lactateThresholdHeartRate?.let { add("LTHR $it bpm") }
        profile.thresholdPace?.let { add("${formatPace(it, units)} ${paceUnitLabel(units)}") }
    }
    return if (parts.isEmpty()) {
        stringResource(R.string.watch_section_profile_summary_empty)
    } else {
        parts.joinToString(" · ")
    }
}

@Composable
private fun runAlertsSectionSummary(config: WatchConfig): String {
    val settings = config.runSettings
    val units = stringResource(
        if (settings.units == DisplayUnits.METRIC) {
            R.string.watch_units_metric
        } else {
            R.string.watch_units_imperial
        }
    )
    val autoLap = config.autoLapMeters?.let {
        stringResource(R.string.watch_auto_lap_meters, it.roundToInt())
    } ?: stringResource(R.string.watch_auto_lap_off)
    return "$units · ${stringResource(R.string.watch_auto_lap_label)}: $autoLap"
}

@Composable
private fun sensorPrioritiesSummary(priorities: SourcePriorities): String {
    val externalCount = SourcePriorities.CONFIGURABLE_METRICS.count { metric ->
        priorities.preferenceFor(metric) == SourcePreference.EXTERNAL_FIRST
    }
    return pluralStringResource(
        R.plurals.watch_section_sensor_priorities_summary,
        externalCount,
        externalCount,
        SourcePriorities.CONFIGURABLE_METRICS.size
    )
}

@Composable
private fun displayAdvancedSummary(config: WatchConfig): String {
    val theme = stringResource(
        if (config.runSettings.theme == DisplayTheme.DARK) {
            R.string.watch_theme_dark
        } else {
            R.string.watch_theme_light
        }
    )
    val imu = stringResource(
        when (config.imuMode) {
            ImuMode.OFF -> R.string.watch_imu_off
            ImuMode.ACCELEROMETER -> R.string.watch_imu_accel
            ImuMode.ACCELEROMETER_AND_GYROSCOPE -> R.string.watch_imu_accel_gyro
        }
    )
    return "$theme · IMU: $imu"
}
