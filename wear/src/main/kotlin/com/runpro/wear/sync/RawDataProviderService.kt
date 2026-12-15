package com.runpro.wear.sync

import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.runpro.core.ble.RunpodStream
import com.runpro.core.sync.RawDataProtocol
import com.runpro.core.sync.RawDataServer
import com.runpro.core.sync.SyncChannel
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/**
 * Serves per-run raw IMU and runpod stream segments to the phone companion on demand over
 * [RawDataProtocol.CHANNEL_PATH]. Watch files are only read, never modified or deleted.
 */
class RawDataProviderService : WearableListenerService() {
    @Suppress("TooGenericExceptionCaught")
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        if (channel.path != RawDataProtocol.CHANNEL_PATH) return
        val client = Wearable.getChannelClient(this)
        try {
            withSyncWakeLock(this) {
                val input = await(client.getInputStream(channel))
                val output = await(client.getOutputStream(channel))
                val server = RawDataServer(
                    imuDir = WatchStorage.imu(this).toPath(),
                    runpodDir = WatchStorage.runpod(this).toPath(),
                    runpodSegments = RunpodStream::segments
                )
                val result = server.serve(
                    object : SyncChannel {
                        override val input: InputStream = input
                        override val output: OutputStream = output
                        override fun close() = Unit
                    }
                )
                Log.i(TAG, "raw data to ${channel.nodeId}: $result")
                output.close()
            }
        } catch (error: Exception) {
            Log.w(TAG, "raw data transfer failed", error)
        } finally {
            client.close(channel)
        }
    }

    private fun <T> await(task: Task<T>): T = Tasks.await(task, CALL_TIMEOUT_S, TimeUnit.SECONDS)

    private companion object {
        const val TAG = "RawDataProvider"
        const val CALL_TIMEOUT_S = 30L
    }
}
