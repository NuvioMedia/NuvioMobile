package com.nuvio.app.features.cast

import android.content.Context
import android.os.Looper
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/**
 * Compatibility transcode for TVs that cannot decode the source directly.
 *
 * The output is H.264/AAC MP4 in a bounded cache folder. A source that already
 * looks compatible is never transcoded, so ordinary MP4/H.264 casting stays
 * instant and does not touch the disk.
 */
internal object CastTranscoder {
    private const val TAG = "CastTranscoder"

    fun shouldTranscode(request: DlnaCastRequest): Boolean {
        if (!CastSettingsRepository.uiState.value.transcodeEnabled) {
            return false
        }
        val url = request.sourceUrl.lowercase()
        val hint = request.codecHint.orEmpty().lowercase()
        val text = "$url $hint"
        val containerNeedsTranscode = listOf(".mkv", ".avi", ".ts", ".wmv", ".flv", ".webm")
            .any { url.substringBefore('?').substringBefore('#').endsWith(it) }
        val codecNeedsTranscode = Regex(
            "\\b(hevc|h265|x265|dts|truehd|atmos|av1|vp9|mpeg2)\\b",
        ).containsMatchIn(text)
        return containerNeedsTranscode || codecNeedsTranscode ||
            request.mimeType.contains("matroska", ignoreCase = true)
    }

    suspend fun transcode(
        context: Context,
        request: DlnaCastRequest,
        onProgress: (Float) -> Unit,
    ): File? {
        CastCache.cleanup(context)
        val sourceProxy = CastHttpProxyServer(
            sourceUrl = request.sourceUrl,
            sourceHeaders = request.sourceHeaders,
            mimeType = request.mimeType,
        )
        if (!sourceProxy.startProxy()) {
            return null
        }
        val output = CastCache.createOutput(context)
        return try {
            transcodeFromUrl(
                context = context,
                sourceUrl = sourceProxy.localVideoUrl(),
                output = output,
                onProgress = onProgress,
            )
        } finally {
            sourceProxy.stopProxy()
            if (!output.exists() || output.length() <= 0L) {
                CastCache.delete(output)
            }
        }
    }

    private suspend fun transcodeFromUrl(
        context: Context,
        sourceUrl: String,
        output: File,
        onProgress: (Float) -> Unit,
    ): File? = withContext(Dispatchers.Main) {
        CastCache.delete(output)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            suspendCancellableCoroutine { continuation ->
                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setLooper(Looper.getMainLooper())
                    .build()
                val progressHolder = ProgressHolder()
                val progressJob = scope.launch {
                    while (continuation.isActive) {
                        if (CastCache.isOverLimit(output)) {
                            Log.w(TAG, "transcode exceeded the cache limit")
                            transformer.cancel()
                            CastCache.delete(output)
                            if (continuation.isActive) {
                                continuation.resume(null)
                            }
                            return@launch
                        }
                        val state = transformer.getProgress(progressHolder)
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            onProgress(progressHolder.progress.coerceIn(0, 100) / 100f)
                        }
                        delay(500)
                    }
                }
                transformer.addListener(
                    object : Transformer.Listener {
                        override fun onCompleted(
                            composition: androidx.media3.transformer.Composition,
                            exportResult: androidx.media3.transformer.ExportResult,
                        ) {
                            onProgress(1f)
                            progressJob.cancel()
                            if (continuation.isActive) {
                                continuation.resume(output)
                            }
                        }

                        override fun onError(
                            composition: androidx.media3.transformer.Composition,
                            exportResult: androidx.media3.transformer.ExportResult,
                            exportException: androidx.media3.transformer.ExportException,
                        ) {
                            Log.e(TAG, "transcode failed: ${exportException.message}", exportException)
                            progressJob.cancel()
                            CastCache.delete(output)
                            if (continuation.isActive) {
                                continuation.resume(null)
                            }
                        }
                    },
                )
                continuation.invokeOnCancellation {
                    progressJob.cancel()
                    transformer.cancel()
                    CastCache.delete(output)
                }
                transformer.start(MediaItem.fromUri(sourceUrl), output.absolutePath)
            }
        } catch (error: Exception) {
            Log.e(TAG, "transcode crashed", error)
            CastCache.delete(output)
            null
        } finally {
            scope.cancel()
        }
    }
}
