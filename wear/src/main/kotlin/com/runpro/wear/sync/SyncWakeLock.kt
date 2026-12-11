package com.runpro.wear.sync

import android.content.Context
import android.os.PowerManager

private const val SYNC_WAKE_TIMEOUT_MILLIS = 10 * 60 * 1000L

/** Keep immediate post-save export running after the summary/service leaves the foreground (#243). */
internal fun <T> withSyncWakeLock(context: Context, pass: () -> T): T {
    val power = context.getSystemService(PowerManager::class.java)
    val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RunPro:PhoneSync")
    lock.setReferenceCounted(false)
    lock.acquire(SYNC_WAKE_TIMEOUT_MILLIS)
    return try {
        pass()
    } finally {
        if (lock.isHeld) lock.release()
    }
}
