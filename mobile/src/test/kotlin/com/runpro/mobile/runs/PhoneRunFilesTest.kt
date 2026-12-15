package com.runpro.mobile.runs

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.runpro.core.sync.FitRunSummary
import com.runpro.core.sync.RawDataKind
import com.runpro.mobile.FitReceiverService
import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class PhoneRunFilesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val files = PhoneRunFiles(context)
    private val original = byteArrayOf(1, 2, 3, 4, 5)

    @Before
    fun prepare() {
        // Robolectric changes cache roots between test sandboxes; refresh FileProvider's path cache.
        FileProvider().attachInfo(
            context,
            context.packageManager.resolveContentProvider("${context.packageName}.runs", 0)!!
        )
        FitReceiverService.runs(context).deleteRecursively()
        FitReceiverService.runs(context).mkdirs()
        files.file("one.fit").writeBytes(original)
    }

    @Test
    fun `download publishes exact bytes in RunPro downloads without storage permission`() {
        val provider = DownloadsProvider(File(context.cacheDir, "download.fit"))
        provider.attachInfo(
            context,
            ProviderInfo().apply {
                authority = "media"
                exported = true
            }
        )
        ShadowContentResolver.registerProviderInternal("media", provider)
        val summary =
            FitRunSummary(startedAtEpochMillis = 1_800_000_000_000, workoutName = "Easy / Run")
        files.download("one.fit", summary)
        assertArrayEquals(original, provider.target.readBytes())
        assertArrayEquals(original, files.file("one.fit").readBytes())
        assertEquals(
            "Download/RunPro",
            provider.inserted.getAsString(MediaStore.MediaColumns.RELATIVE_PATH)
        )
        assertEquals(1, provider.inserted.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        assertEquals(0, provider.updated.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        assertTrue(
            provider.inserted.getAsString(
                MediaStore.MediaColumns.DISPLAY_NAME
            ).endsWith("_Easy_Run_one.fit")
        )
        assertFalse(provider.deleted)
        val permissions = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
            .requestedPermissions.orEmpty()
        assertFalse(permissions.any { "EXTERNAL_STORAGE" in it })
    }

    @Test
    fun `failed publish or missing source removes pending download and keeps local run`() {
        val provider = DownloadsProvider(File(context.cacheDir, "failed.fit"))
        provider.attachInfo(
            context,
            ProviderInfo().apply {
                authority = "media"
                exported = true
            }
        )
        ShadowContentResolver.registerProviderInternal("media", provider)
        provider.publish = false
        assertThrows(IOException::class.java) { files.download("one.fit", FitRunSummary()) }
        assertTrue(provider.deleted)
        assertArrayEquals(original, files.file("one.fit").readBytes())
        provider.deleted = false
        assertThrows(IOException::class.java) { files.download("gone.fit", FitRunSummary()) }
        assertTrue(provider.deleted)
    }

    @Test
    fun `share grants only temporary read access to independent FIT copy`() {
        val intent = files.share("one.fit", FitRunSummary(workoutName = "../Intervals"))
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals(PhoneRunFiles.FIT_MIME, intent.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        val uri = requireNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        assertEquals("content", uri.scheme)
        assertEquals("${context.packageName}.runs", uri.authority)
        assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)
        assertTrue(files.delete(setOf("one.fit")).isEmpty())
        context.contentResolver.openInputStream(uri)!!.use {
            assertArrayEquals(original, it.readBytes())
        }
        val info = context.packageManager.resolveContentProvider(uri.authority!!, 0)!!
        assertFalse(info.exported)
        assertTrue(info.grantUriPermissions)
    }

    @Test
    fun `delete affects selected phone files only and refuses paths outside run storage`() {
        val unselected = files.file("two.fit").apply { writeBytes(original) }
        val watch = File(context.filesDir, "journals/watch.journal").apply {
            parentFile!!.mkdirs()
            writeBytes(original)
        }
        assertTrue(files.delete(setOf("one.fit", "gone.fit")).isEmpty())
        assertFalse(files.file("one.fit").exists())
        assertTrue(unselected.exists())
        assertArrayEquals(original, watch.readBytes())
        assertThrows(IllegalArgumentException::class.java) { files.delete(setOf("../watch.fit")) }
        assertThrows(IllegalArgumentException::class.java) {
            files.share("/private.fit", FitRunSummary())
        }
    }

    @Test
    fun `rawExportName preserves segment index and openRawDownload publishes or aborts cleanly`() {
        val summary = FitRunSummary(
            startedAtEpochMillis = 1_800_000_000_000,
            workoutName = "Easy Run"
        )
        assertTrue(
            PhoneRunFiles.rawExportName("abc-123.fit", summary, "abc-123.imu")
                .endsWith("_Easy_Run_abc-123.imu")
        )
        assertTrue(
            PhoneRunFiles.rawExportName("abc-123.fit", summary, "abc-123.2.imu")
                .endsWith("_Easy_Run_abc-123.2.imu")
        )
        assertTrue(
            PhoneRunFiles.rawExportName("abc-123.fit", summary, "abc-123.runpod.jsonl.gz")
                .endsWith("_Easy_Run_abc-123.runpod.jsonl.gz")
        )
        assertTrue(
            PhoneRunFiles.rawExportName("abc-123.fit", summary, "abc-123.2.runpod.jsonl.gz")
                .endsWith("_Easy_Run_abc-123.2.runpod.jsonl.gz")
        )

        val provider = DownloadsProvider(File(context.cacheDir, "raw-download.bin"))
        provider.attachInfo(
            context,
            ProviderInfo().apply {
                authority = "media"
                exported = true
            }
        )
        ShadowContentResolver.registerProviderInternal("media", provider)
        val target = files.openRawDownload("run.imu", RawDataKind.IMU)
        val payload = byteArrayOf(9, 8, 7, 6)
        target.output.use { it.write(payload) }
        assertEquals("Download/RunPro/run.imu", target.commit())
        assertArrayEquals(payload, provider.target.readBytes())
        assertEquals(0, provider.updated.getAsInteger(MediaStore.MediaColumns.IS_PENDING))

        val aborted = files.openRawDownload("aborted.runpod.jsonl.gz", RawDataKind.RUNPOD)
        aborted.abort()
        assertTrue(provider.deleted)
    }

    class DownloadsProvider(val target: File) : ContentProvider() {
        var inserted = ContentValues()
        var updated = ContentValues()
        var publish = true
        var deleted = false
        override fun onCreate(): Boolean = true
        override fun getType(uri: Uri): String = PhoneRunFiles.FIT_MIME
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            inserted = ContentValues(values)
            return Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "222")
        }
        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int {
            updated = ContentValues(values)
            return if (publish) 1 else 0
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            deleted = true
            target.delete()
            return 1
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(
                target,
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE or
                    ParcelFileDescriptor.MODE_TRUNCATE
            )
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? = null
    }
}
