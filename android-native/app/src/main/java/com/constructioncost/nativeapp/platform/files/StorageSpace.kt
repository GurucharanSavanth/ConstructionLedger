package com.constructioncost.nativeapp.platform.files

import android.content.Context
import android.os.StatFs
import android.os.storage.StorageManager
import java.io.File

internal fun availablePrivateBytes(context: Context, directory: File): Long {
    val storage = checkNotNull(context.getSystemService(StorageManager::class.java)) { "Private storage capacity is unavailable" }
    // Recovery staging and originals must fit without reclaiming any cached user input.
    return minOf(storage.getAllocatableBytes(storage.getUuidForPath(directory)), StatFs(directory.path).availableBytes)
}

// Asking StorageManager is slow (about 36 ms a time on the test emulator), so a read with many files asks once
// and then follows the disk with StatFs.
internal fun privateSpaceGauge(context: Context, directory: File): () -> Long {
    val freeAtStart = StatFs(directory.path).availableBytes
    val budget = availablePrivateBytes(context, directory)
    return { remainingPrivateBytes(budget, freeAtStart, StatFs(directory.path).availableBytes) }
}

// Space used since the start comes out of the budget, so the system's reserve stays untouched.
internal fun remainingPrivateBytes(budget: Long, freeAtStart: Long, freeNow: Long): Long =
    minOf(freeNow, budget - maxOf(0L, freeAtStart - freeNow))
