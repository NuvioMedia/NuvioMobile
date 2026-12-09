package com.nuvio.app.features.player

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import `is`.xyz.mpv.MPV
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal abstract class MpvSurfaceView(
    context: Context,
    private val vo: String,
    private val resizeSurfaceToVideo: Boolean = false,
) : FrameLayout(context) {
    private val mpvInstance = lazy { MPV(context) }
    val mpv by mpvInstance
    protected val mpvDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "NuvioLibmpv").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val mpvScope = CoroutineScope(SupervisorJob() + mpvDispatcher)
    protected val surfaceReady = CompletableDeferred<Unit>()
    protected val released = AtomicBoolean(false)
    private var destroyJob: Job? = null
    private var surfaceAttached = false
    @Volatile
    private var videoSurface: View? = null
    @Volatile
    private var videoAspectRatio = 0f
    @Volatile
    private var surfaceResizeMode = PlayerResizeMode.Fit

    init {
        clipChildren = true
        clipToPadding = true
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        updateVideoSurfaceLayout()
    }

    protected abstract fun initOptions()
    protected abstract fun observeProperties()

    fun initialize(configDir: String, cacheDir: String) {
        mpv.setConfigDir(configDir)
        mpv.setCacheDir(cacheDir)
        mpv.setOptionString("vo", vo)
        initOptions()
        mpv.setOptionString("force-window", "no")
        // Keep libmpv alive after an end-file error so UA fallback and manual retries can loadfile.
        mpv.setOptionString("idle", "yes")
        observeProperties()
        val surface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) createSurfaceView() else createTextureView()
        videoSurface = surface
        addView(
            surface,
            LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER),
        )
    }

    protected fun updateVideoDimensions(width: Int, height: Int) {
        if (!resizeSurfaceToVideo) return
        val aspectRatio = if (width > 0 && height > 0) width.toFloat() / height else 0f
        if (videoAspectRatio == aspectRatio) return
        videoAspectRatio = aspectRatio
        updateVideoSurfaceLayout()
    }

    protected fun updateSurfaceResizeMode(mode: PlayerResizeMode) {
        if (!resizeSurfaceToVideo || surfaceResizeMode == mode) return
        surfaceResizeMode = mode
        updateVideoSurfaceLayout()
    }

    private fun updateVideoSurfaceLayout() {
        if (!resizeSurfaceToVideo) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            post(::updateVideoSurfaceLayout)
            return
        }
        val surface = videoSurface ?: return
        val containerWidth = width
        val containerHeight = height
        if (containerWidth <= 0 || containerHeight <= 0) return

        val size = calculateVideoSurfaceSize(
            containerWidth = containerWidth,
            containerHeight = containerHeight,
            aspectRatio = videoAspectRatio,
            resizeMode = surfaceResizeMode,
        )
        val params = surface.layoutParams as? LayoutParams
            ?: LayoutParams(size.width, size.height, Gravity.CENTER)
        if (params.width == size.width && params.height == size.height && params.gravity == Gravity.CENTER) return
        params.width = size.width
        params.height = size.height
        params.gravity = Gravity.CENTER
        surface.layoutParams = params
    }

    protected fun executeMpv(block: () -> Unit) {
        if (released.get()) return
        mpvScope.launch {
            if (!released.get()) runCatching(block).onFailure(::logFailure)
        }
    }

    private fun attach(surface: Surface) = executeMpv {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.display.highestSupportedMode()?.refreshRate?.let { refreshRate ->
                surface.setFrameRate(refreshRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            }
        }
        mpv.attachSurface(surface)
        surfaceAttached = true
        mpv.setOptionString("force-window", "yes")
        mpv.setPropertyString("vo", vo)
        surfaceReady.complete(Unit)
    }

    private fun resize(width: Int, height: Int) = executeMpv {
        mpv.setPropertyString("android-surface-size", "${width}x$height")
    }

    private fun detach(releaseSurface: () -> Unit) {
        val job = destroyJob ?: mpvScope.launch { detachSurface() }
        job.invokeOnCompletion { releaseSurface() }
    }

    private fun detachSurface() {
        if (!surfaceAttached) return
        surfaceAttached = false
        runCatching {
            try {
                mpv.setPropertyString("vo", "null")
                mpv.setPropertyString("force-window", "no")
            } finally {
                mpv.detachSurface()
            }
        }.onFailure(::logFailure)
    }

    fun releaseMpv() {
        if (!released.compareAndSet(false, true)) return
        surfaceReady.cancel()
        destroyJob = mpvScope.launch {
            try {
                detachSurface()
                if (mpvInstance.isInitialized()) runCatching { mpv.close() }.onFailure(::logFailure)
            } finally {
                mpvDispatcher.close()
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createSurfaceView() = SurfaceView(context).apply {
        holder.addCallback(object : SurfaceHolder.Callback {
            private lateinit var layer: SurfaceControl
            private lateinit var output: Surface

            override fun surfaceCreated(holder: SurfaceHolder) {
                val frame = holder.surfaceFrame
                layer = SurfaceControl.Builder()
                    .setName("MPV video")
                    .setParent(surfaceControl)
                    .setBufferSize(frame.width(), frame.height())
                    .build()
                output = Surface(layer)
                SurfaceControl.Transaction().use {
                    it.setLayer(layer, 1).setVisibility(layer, true).apply()
                }
                attach(output)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                SurfaceControl.Transaction().use { it.setBufferSize(layer, width, height).apply() }
                resize(width, height)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                val oldLayer = layer
                val oldOutput = output
                SurfaceControl.Transaction().use { it.reparent(oldLayer, null).apply() }
                detach {
                    oldOutput.release()
                    oldLayer.release()
                }
            }
        })
    }

    private fun createTextureView() = TextureView(context).apply {
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            private lateinit var output: Surface

            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                output = Surface(texture)
                attach(output)
                resize(width, height)
            }

            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
                resize(width, height)
            }

            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                val oldOutput = output
                detach {
                    oldOutput.release()
                    texture.release()
                }
                return false
            }

            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
        }
    }

    private fun logFailure(error: Throwable) {
        Log.w("MpvSurfaceView", "libmpv operation failed", error)
    }
}

internal data class VideoSurfaceSize(val width: Int, val height: Int)

internal fun calculateVideoSurfaceSize(
    containerWidth: Int,
    containerHeight: Int,
    aspectRatio: Float,
    resizeMode: PlayerResizeMode,
): VideoSurfaceSize {
    val width = containerWidth.coerceAtLeast(0)
    val height = containerHeight.coerceAtLeast(0)
    if (width == 0 || height == 0 || !aspectRatio.isFinite() || aspectRatio <= 0f) {
        return VideoSurfaceSize(width, height)
    }

    val fitHeight = min(width / aspectRatio, height.toFloat())
    val fillHeight = max(width / aspectRatio, height.toFloat())
    val targetHeight = when (resizeMode) {
        PlayerResizeMode.Fit -> fitHeight
        PlayerResizeMode.Fill -> fillHeight
        PlayerResizeMode.Zoom -> fitHeight + (fillHeight - fitHeight) * 0.5f
    }
    return VideoSurfaceSize(
        width = (targetHeight * aspectRatio).roundToInt().coerceAtLeast(1),
        height = targetHeight.roundToInt().coerceAtLeast(1),
    )
}
