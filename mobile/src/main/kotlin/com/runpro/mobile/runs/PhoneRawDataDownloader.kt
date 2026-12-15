package com.runpro.mobile.runs

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.runpro.core.sync.FitRunSummary
import com.runpro.core.sync.PhoneLink
import com.runpro.core.sync.RawDataClient
import com.runpro.core.sync.RawDataKind
import com.runpro.core.sync.RawDataProtocol
import com.runpro.core.sync.RawDataSink
import com.runpro.core.sync.SyncChannel
import com.runpro.core.sync.WatchUpdateRequiredException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

/**
 * Pulls per-run raw IMU and runpod files on demand from the paired watch over Wearable Data Layer
 * ([RawDataProtocol.CHANNEL_PATH]) and stores them in `Download/RunPro`.
 */
internal object PhoneRawDataDownloader {
    private const val CALL_TIMEOUT_S = 30L
    private const val TRANSFER_TIMEOUT_S = 120L

    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "runpro-raw-download").apply { isDaemon = true }
    }

    @Volatile
    internal var dispatcher: CoroutineDispatcher = worker.asCoroutineDispatcher()

    @Volatile
    internal var linkFactory: (Context) -> PhoneLink = ::DataLayerWatchLink

    fun download(
        context: Context,
        fitFileName: String,
        summary: FitRunSummary,
        kind: RawDataKind
    ): RawDataClient.Outcome {
        val runId = fitFileName.removeSuffix(".fit")
        if (!RawDataProtocol.isValidRunId(runId)) {
            return RawDataClient.Outcome.Failed("Invalid run id")
        }
        val files = PhoneRunFiles(context)
        val sink = RawDataSink { receivedKind, watchFileName ->
            val displayName = PhoneRunFiles.rawExportName(fitFileName, summary, watchFileName)
            files.openRawDownload(displayName, receivedKind)
        }
        return RawDataClient.fetch(
            linkFactory(context.applicationContext),
            runId,
            setOf(kind),
            sink
        )
    }

    private class DataLayerWatchLink(context: Context) : PhoneLink {
        private val capabilities = Wearable.getCapabilityClient(context)
        private val nodes = Wearable.getNodeClient(context)
        private val channels = Wearable.getChannelClient(context)

        override fun open(): SyncChannel? {
            val capable = await(
                capabilities.getCapability(
                    RawDataProtocol.WATCH_RAW_DATA_CAPABILITY,
                    CapabilityClient.FILTER_REACHABLE
                )
            ).nodes
            val node = capable.firstOrNull { it.isNearby } ?: capable.firstOrNull()
            if (node == null) {
                val connected = await(nodes.connectedNodes)
                if (connected.isNotEmpty()) throw WatchUpdateRequiredException()
                return null
            }
            val channel = await(channels.openChannel(node.id, RawDataProtocol.CHANNEL_PATH))
            return try {
                DataLayerChannel(
                    channel,
                    await(channels.getInputStream(channel)),
                    await(channels.getOutputStream(channel))
                )
            } catch (error: IOException) {
                channels.close(channel)
                throw error
            }
        }

        private inner class DataLayerChannel(
            private val channel: ChannelClient.Channel,
            override val input: InputStream,
            override val output: OutputStream
        ) : SyncChannel {
            private val deadline = worker.schedule(
                { close() },
                TRANSFER_TIMEOUT_S,
                TimeUnit.SECONDS
            )

            override fun close() {
                deadline.cancel(false)
                channels.close(channel)
            }
        }

        private fun <T> await(task: Task<T>): T = try {
            Tasks.await(task, CALL_TIMEOUT_S, TimeUnit.SECONDS)
        } catch (error: ExecutionException) {
            throw IOException("Data Layer call failed", error.cause ?: error)
        } catch (error: TimeoutException) {
            throw IOException("Data Layer call timed out", error)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Interrupted", error)
        }
    }
}
