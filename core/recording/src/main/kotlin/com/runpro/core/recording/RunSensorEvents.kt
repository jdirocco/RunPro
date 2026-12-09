package com.runpro.core.recording

import com.runpro.core.journal.JournalRecord
import com.runpro.core.model.Metric
import com.runpro.core.model.RunEvent
import com.runpro.core.model.SensorEvent
import com.runpro.core.model.SourceId

/**
 * The journaled sensor events that belong to the run (#207): every connection report, and the GPS fix changes
 * that matter for the run's location. The fix changes of a backup location source while another source holds
 * LOCATION with a fix are left out: fused location flaps between lost and acquired for the whole run while
 * Health Services delivers the track. The journal keeps them all (R1, R2); only the export leaves them out.
 *
 * A fix change is kept when, at its time, nobody holds LOCATION yet, its source holds it (a takeover is dated
 * back to the stale window, ADR 0024), or the holder has lost its own fix (a backup's fix is then the way
 * back); and when its source lost LOCATION in the switches journaled right before it, since a fix change is
 * journaled after the switches it causes.
 */
internal fun runSensorEvents(records: List<JournalRecord>): List<SensorEvent> {
    val filter = FixChangeFilter(records)
    return records.mapNotNull(filter::next)
}

private class FixChangeFilter(records: List<JournalRecord>) {
    // Run events are journaled in time order, so the LOCATION switches are a timeline of its holder.
    private val switches = records.mapNotNull {
        (it as? JournalRecord.Event)?.event as? RunEvent.SourceSwitched
    }.filter { it.metric == Metric.LOCATION }
    private val previousHolders = mutableSetOf<SourceId>()
    private val withoutFix = mutableSetOf<SourceId>()

    /** The run sensor event of [record], if it is one; records must come in journal order. */
    fun next(record: JournalRecord): SensorEvent? {
        when (record) {
            is JournalRecord.Event -> {
                val event = record.event
                if (event !is RunEvent.SourceSwitched) {
                    previousHolders.clear()
                } else if (event.metric == Metric.LOCATION) {
                    event.from?.let(previousHolders::add)
                }
            }

            is JournalRecord.Sensor -> return sensor(record.event)

            is JournalRecord.Checkpoint -> previousHolders.clear()

            // Samples (a switch's backfill among them) and IMU batches leave the holders as they are.
            is JournalRecord.RunStarted, is JournalRecord.Samples, is JournalRecord.Imu,
            is JournalRecord.DistanceCalibrated -> Unit
        }
        return null
    }

    private fun sensor(event: SensorEvent): SensorEvent? {
        val kept = when (event) {
            is SensorEvent.GpsLost, is SensorEvent.GpsAcquired -> isRunFixChange(event)
            is SensorEvent.Connected, is SensorEvent.Disconnected -> true
        }
        when (event) {
            is SensorEvent.GpsLost -> withoutFix += event.source
            is SensorEvent.GpsAcquired -> withoutFix -= event.source
            else -> Unit
        }
        previousHolders.clear()
        return event.takeIf { kept }
    }

    private fun isRunFixChange(event: SensorEvent): Boolean {
        val holder = switches.lastOrNull { it.time <= event.time }?.to
        return holder == null || event.source == holder || event.source in previousHolders ||
            holder in withoutFix
    }
}
