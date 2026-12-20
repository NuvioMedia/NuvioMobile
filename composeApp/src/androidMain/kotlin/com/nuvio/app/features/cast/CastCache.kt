package com.nuvio.app.features.cast

import android.content.Context
import android.os.StatFs
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Bounded cache for cast transcodes. Streaming proxies do not write to disk;
 * only compatibility transcodes produce files, and they are deleted as soon as
 * the cast session ends. Startup cleanup also removes stale files left behind
 * by a crash or process kill.
 */
internal object CastCache {
    private const val TAG = "CastCache"
    private const val MAX_BYTES = 1L * 1024L * 1024L * 1024L
    private val MAX_AGE_MS = TimeUnit.HOURS.toMillis(12)

    fun directory(context: Context): File =
        File(context.cacheDir, "cast").apply { mkdirs() }

    fun availableBytes(context: Context): Long {
        return try {
            StatFs(context.cacheDir.absolutePath).availableBytes
        } catch (_: Exception) {
            0L
        }
    }

    fun hasSpace(context: Context, requiredBytes: Long = 512L * 1024L * 1024L): Boolean =
        availableBytes(context) >= requiredBytes

    fun createOutput(context: Context): File {
        val dir = directory(context)
        return File(dir, "cast-${System.currentTimeMillis()}-${System.nanoTime()}.mp4")
    }

    fun cleanup(context: Context) {
        try {
            val dir = directory(context)
            val files = dir.listFiles()?.filter { it.isFile } ?: return
            val now = System.currentTimeMillis()
            files.filter { now - it.lastModified() > MAX_AGE_MS }.forEach { it.delete() }
            val remaining = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
            var total = remaining.sumOf { it.length() }
            for (file in remaining) {
                if (total <= MAX_BYTES) break
                total -= file.length()
                file.delete()
            }
        } catch (error: Exception) {
            Log.w(TAG, "cleanup failed", error)
        }
    }

    fun isOverLimit(file: File?): Boolean = file != null && file.length() > MAX_BYTES

    fun delete(file: File?) {
        if (file == null) return
        try {
            if (file.exists()) file.delete()
        } catch (error: Exception) {
            Log.w(TAG, "delete failed: ${file.name}", error)
        }
    }
}
