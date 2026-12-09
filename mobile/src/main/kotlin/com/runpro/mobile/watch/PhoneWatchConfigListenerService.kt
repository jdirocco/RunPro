package com.runpro.mobile.watch

import android.content.Context
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.WearableListenerService
import com.runpro.core.sync.WatchConfigSync
import com.runpro.core.sync.WatchConfigSyncProtocol

/**
 * Receives watch configuration updates (`DataClient` item at `/runpro/config/watch`, #224, ADR 0038).
 * Play services invokes [onDataChanged] on its own background thread; [PhoneWatchConfigSyncer] reconciles
 * via Last-Write-Wins and updates the observable state off the main thread (R6). Deleted items are ignored.
 */
class PhoneWatchConfigListenerService : WearableListenerService() {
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
            .map { PhoneWatchConfigSyncer.receive(context, it.dataItem.data ?: ByteArray(0)) }
    }
}
