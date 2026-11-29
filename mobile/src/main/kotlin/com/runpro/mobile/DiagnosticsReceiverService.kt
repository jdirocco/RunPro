package com.runpro.mobile

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.runpro.core.sync.DiagnosticsInbox
import com.runpro.core.sync.DiagnosticsProtocol
import com.runpro.core.sync.DiagnosticsSink
import com.runpro.core.sync.DiagnosticsTarget
import com.runpro.core.sync.SyncChannel
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/**
 * Receives a diagnostics bundle from the watch (**Export logs**, #20) and saves it in the phone's
 * downloads, `Download/RunPro/<name>.zip`, so the owner can attach it to a field report. The bundle is
 * published only after its SHA-256 matched the offer ([DiagnosticsInbox]). No permission is needed: the
 * app writes its own MediaStore download. Play services calls it on a background thread.
 */
class DiagnosticsReceiverService : WearableListenerService() {
    @Suppress("TooGenericExceptionCaught")
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        if (channel.path != DiagnosticsProtocol.CHANNEL_PATH) return
        val client = Wearable.getChannelClient(this)
        try {
            val input = await(client.getInputStream(channel))
            val output = await(client.getOutputStream(channel))
            val outcome = DiagnosticsInbox(Downloads(contentResolver)).receive(
                object : SyncChannel {
                    override val input: InputStream = input
                    override val output: OutputStream = output
                    override fun close() = Unit
                }
            )
            Log.i(TAG, "diagnostics from ${channel.nodeId}: $outcome")
            output.close()
        } catch (e: Exception) {
            // The watch shows a failure; the owner exports again.
            Log.w(TAG, "diagnostics transfer failed", e)
        } finally {
            client.close(channel)
        }
    }

    private fun <T> await(task: Task<T>): T = Tasks.await(task, CALL_TIMEOUT_S, TimeUnit.SECONDS)

    /** A pending MediaStore download, made visible by [DiagnosticsTarget.commit]. */
    private class Downloads(private val resolver: ContentResolver) : DiagnosticsSink {
        override fun open(name: String): DiagnosticsTarget {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("cannot create $name in the downloads")
            val output = resolver.openOutputStream(uri)
                ?: throw IOException("cannot write $name").also { resolver.delete(uri, null, null) }
            return Target(resolver, uri, name, output)
        }
    }

    private class Target(
        private val resolver: ContentResolver,
        private val uri: Uri,
        private val name: String,
        override val output: OutputStream
    ) : DiagnosticsTarget {
        override fun commit(): String {
            val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(uri, published, null, null) !=
                1
            ) {
                throw IOException("cannot publish $name")
            }
            return "$FOLDER/$name"
        }

        override fun abort() {
            runCatching { output.close() }
            runCatching { resolver.delete(uri, null, null) }
        }
    }

    private companion object {
        const val TAG = "DiagnosticsReceiver"
        const val CALL_TIMEOUT_S = 30L
        val FOLDER = "${Environment.DIRECTORY_DOWNLOADS}/RunPro"
    }
}
