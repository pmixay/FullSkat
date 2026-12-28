package com.fullskat.phone

import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.Job

/**
 * Keeps the phone's processor on until this job ends, for [maxMs] at most. A foreground service alone does not do that:
 * with the screen off the phone sleeps between two Bluetooth packets, and opening the watch's sound, recognising the
 * words or waiting for the answer would stand still until something else wakes it.
 */
internal fun Job.keepAwake(context: Context, maxMs: Long): Job {
    val lock = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FullSkat:watch")
    lock.setReferenceCounted(false) // released after its time ran out: no error
    lock.acquire(maxMs)
    invokeOnCompletion { lock.release() }
    return this
}
