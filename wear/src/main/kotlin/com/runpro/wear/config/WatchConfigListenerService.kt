package com.runpro.wear.config

import android.content.Context
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.WearableListenerService
import com.runpro.core.sync.WatchConfigSync
import com.runpro.core.sync.WatchConfigSyncProtocol

/**
 * Receives the phone's watch configuration (`DataClient` item at `/runpro/config/watch`, #223, ADR 0038).
 * Play services calls [onDataChanged] on its own background thread, where [WatchConfigSyncer] persists the
 * snapshot (R6); during a run it is only kept pending, so the run keeps its Start snapshot (R1, R2, R4).
 * Deleted items are ignored: the watch keeps its settings.
 */
class WatchConfigListenerService : WearableListenerService() {
    override fun onDataChanged(dataEvents: DataEventBuffer) {
        applyDataEvents(applicationContext, dataEvents)
    }

    internal companion object {
        fun applyDataEvents(
            context: Context,
            events: Iterable<DataEvent>
        ): List<WatchConfigSync.Outcome> = events
            .filter {
                it.type == DataEvent.TYPE_CHANGED &&
                    it.dataItem.uri.path == WatchConfigSyncProtocol.PATH
            }
            .map { WatchConfigSyncer.receive(context, it.dataItem.data ?: ByteArray(0)) }
    }
}
