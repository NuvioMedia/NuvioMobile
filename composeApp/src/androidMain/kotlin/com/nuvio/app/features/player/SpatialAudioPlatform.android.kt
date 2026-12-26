package com.nuvio.app.features.player

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaCodecList
import android.media.Spatializer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.util.Locale

private const val SPATIAL_AUDIO_TAG = "NuvioSpatialAudio"
private const val MIME_AUDIO_AC3 = "audio/ac3"
private const val MIME_AUDIO_E_AC3 = "audio/eac3"
private const val MIME_AUDIO_E_AC3_JOC = "audio/eac3-joc"
private const val GUARD_PREFS_NAME = "nuvio_dolby_decoder_guard"
private const val KEY_PROBE_ACTIVE = "dolby_probe_active"
private const val KEY_PROBE_STARTED_AT_MS = "dolby_probe_started_at_ms"
private const val KEY_PROBE_DECODER = "dolby_probe_decoder"
private const val KEY_FAILED = "dolby_decoder_failed"
private const val KEY_FAIL_REASON = "dolby_decoder_fail_reason"
private const val KEY_FAIL_BUILD_FINGERPRINT = "dolby_decoder_fail_build_fp"
private const val AUDIO_ROUTING_DEBOUNCE_MS = 500L

internal data class LiveAudioRoutingState(
    val isBluetooth: Boolean,
    val isSpatializerSupported: Boolean,
    val isSpatializerAvailable: Boolean,
    val isSpatializerEnabled: Boolean,
) {
    val isSpatializerActive: Boolean
        get() = isSpatializerSupported && isSpatializerAvailable && isSpatializerEnabled
}

private data class CachedDolbyCapabilities(
    val decoderNames: List<String>,
    val supportsAtmosJoc: Boolean,
)

private val KNOWN_PROBLEMATIC_PIXEL_DEVICES = setOf(
    "oriole", "raven", "bluejay", // Pixel 6 / 6 Pro / 6a
    "panther", "cheetah", "lynx", "felix", // Pixel 7 / 7 Pro / 7a / Fold
    "shiba", "husky", "akita", // Pixel 8 / 8 Pro / 8a
    "tokay", "caiman", "komodo", "comet", "tegu", // Pixel 9 series
)

internal actual object SpatialAudioPlatform {
    @Volatile
    private var cachedDolbyCapabilities: CachedDolbyCapabilities? = null

    @Volatile
    private var startupCheckCompleted = false

    private fun guardPrefs(context: Context? = PlayerSettingsStorage.applicationContext()): SharedPreferences? =
        context?.getSharedPreferences(GUARD_PREFS_NAME, Context.MODE_PRIVATE)

    private fun inspectDolbyDecoders(): CachedDolbyCapabilities {
        cachedDolbyCapabilities?.let { return it }
        val names = linkedSetOf<String>()
        var supportsJoc = false
        runCatching {
            val codecInfos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            for (info in codecInfos) {
                if (info.isEncoder) continue
                val name = info.name ?: continue
                if (!name.contains("dolby", ignoreCase = true)) continue
                val types = info.supportedTypes ?: continue
                var matchesDolbyAudio = false
                for (type in types) {
                    if (
                        type.equals(MIME_AUDIO_AC3, ignoreCase = true) ||
                        type.equals(MIME_AUDIO_E_AC3, ignoreCase = true) ||
                        type.equals(MIME_AUDIO_E_AC3_JOC, ignoreCase = true)
                    ) {
                        matchesDolbyAudio = true
                    }
                    if (type.equals(MIME_AUDIO_E_AC3_JOC, ignoreCase = true)) {
                        supportsJoc = true
                    }
                }
                if (matchesDolbyAudio) {
                    names.add(name)
                }
            }
        }.onFailure { err ->
            Log.w(SPATIAL_AUDIO_TAG, "Failed to query MediaCodecList for Dolby decoders", err)
        }
        return CachedDolbyCapabilities(
            decoderNames = names.toList(),
            supportsAtmosJoc = supportsJoc,
        ).also { cachedDolbyCapabilities = it }
    }

    internal fun isKnownProblematicDolbyDevice(): Boolean {
        val manufacturer = Build.MANUFACTURER.orEmpty().lowercase(Locale.US)
        val model = Build.MODEL.orEmpty().lowercase(Locale.US)
        val device = Build.DEVICE.orEmpty().lowercase(Locale.US)
        if (device in KNOWN_PROBLEMATIC_PIXEL_DEVICES) return true
        if (manufacturer == "google") {
            if (
                model.startsWith("pixel 6") ||
                model.startsWith("pixel 7") ||
                model.startsWith("pixel 8") ||
                model.startsWith("pixel 9") ||
                model.startsWith("pixel fold")
            ) {
                return true
            }
        }
        return false
    }

    private fun clearFailureIfSystemUpdated(prefs: SharedPreferences) {
        if (!prefs.getBoolean(KEY_FAILED, false)) return
        val recordedFp = prefs.getString(KEY_FAIL_BUILD_FINGERPRINT, null)
        val currentFp = Build.FINGERPRINT.orEmpty()
        if (!recordedFp.isNullOrBlank() && currentFp.isNotBlank() && recordedFp != currentFp) {
            Log.i(SPATIAL_AUDIO_TAG, "OS fingerprint changed; clearing previous Dolby decoder failure")
            prefs.edit()
                .putBoolean(KEY_FAILED, false)
                .remove(KEY_FAIL_REASON)
                .remove(KEY_FAIL_BUILD_FINGERPRINT)
                .apply()
        }
    }

    @SuppressLint("ApplySharedPref")
    actual fun checkPreviousCrashOnStartup() {
        if (startupCheckCompleted) return
        val context = PlayerSettingsStorage.applicationContext() ?: return
        val prefs = guardPrefs(context) ?: return
        startupCheckCompleted = true

        clearFailureIfSystemUpdated(prefs)

        if (!prefs.getBoolean(KEY_PROBE_ACTIVE, false)) return

        val probeStartedAtMs = prefs.getLong(KEY_PROBE_STARTED_AT_MS, 0L)
        val probeDecoder = prefs.getString(KEY_PROBE_DECODER, null)

        // Always clear the active probe flag synchronously so we don't loop.
        prefs.edit()
            .putBoolean(KEY_PROBE_ACTIVE, false)
            .remove(KEY_PROBE_STARTED_AT_MS)
            .remove(KEY_PROBE_DECODER)
            .commit()

        val confirmedCrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val reasons = activityManager?.getHistoricalProcessExitReasons(context.packageName, 0, 5).orEmpty()
                reasons.any { exitInfo ->
                    val isCrashReason = exitInfo.reason == ApplicationExitInfo.REASON_CRASH ||
                        exitInfo.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                        exitInfo.reason == ApplicationExitInfo.REASON_ANR
                    isCrashReason && exitInfo.timestamp >= (probeStartedAtMs - 2_000L)
                }
            }.getOrDefault(true)
        } else {
            true
        }

        if (confirmedCrash) {
            val reason = "Native crash (${probeDecoder ?: "system Dolby decoder"})"
            Log.w(SPATIAL_AUDIO_TAG, "Detected previous crash while using system Dolby decoder: $reason")
            prefs.edit()
                .putBoolean(KEY_FAILED, true)
                .putString(KEY_FAIL_REASON, reason)
                .putString(KEY_FAIL_BUILD_FINGERPRINT, Build.FINGERPRINT.orEmpty())
                .commit()
        } else {
            Log.i(SPATIAL_AUDIO_TAG, "Previous Dolby probe ended without a crash exit reason; ignoring")
        }
    }

    @SuppressLint("ApplySharedPref")
    actual fun markDolbyProbeStarted(decoderName: String?) {
        val prefs = guardPrefs() ?: return
        prefs.edit()
            .putBoolean(KEY_PROBE_ACTIVE, true)
            .putLong(KEY_PROBE_STARTED_AT_MS, System.currentTimeMillis())
            .putString(KEY_PROBE_DECODER, decoderName)
            .commit()
    }

    actual fun markDolbyProbeSucceeded() {
        val prefs = guardPrefs() ?: return
        if (!prefs.getBoolean(KEY_PROBE_ACTIVE, false)) return
        prefs.edit()
            .putBoolean(KEY_PROBE_ACTIVE, false)
            .remove(KEY_PROBE_STARTED_AT_MS)
            .remove(KEY_PROBE_DECODER)
            .apply()
    }

    @SuppressLint("ApplySharedPref")
    actual fun recordDolbyDecoderFailure(reason: String) {
        val prefs = guardPrefs() ?: return
        Log.w(SPATIAL_AUDIO_TAG, "Recording system Dolby decoder failure: $reason")
        prefs.edit()
            .putBoolean(KEY_PROBE_ACTIVE, false)
            .remove(KEY_PROBE_STARTED_AT_MS)
            .remove(KEY_PROBE_DECODER)
            .putBoolean(KEY_FAILED, true)
            .putString(KEY_FAIL_REASON, reason)
            .putString(KEY_FAIL_BUILD_FINGERPRINT, Build.FINGERPRINT.orEmpty())
            .commit()
    }

    @SuppressLint("ApplySharedPref")
    actual fun resetDolbyDecoderFailure() {
        val prefs = guardPrefs() ?: return
        Log.i(SPATIAL_AUDIO_TAG, "Resetting recorded system Dolby decoder failure")
        prefs.edit()
            .putBoolean(KEY_PROBE_ACTIVE, false)
            .remove(KEY_PROBE_STARTED_AT_MS)
            .remove(KEY_PROBE_DECODER)
            .putBoolean(KEY_FAILED, false)
            .remove(KEY_FAIL_REASON)
            .remove(KEY_FAIL_BUILD_FINGERPRINT)
            .commit()
    }

    actual fun defaultUseSystemDolbyDecoders(): Boolean {
        checkPreviousCrashOnStartup()
        val caps = inspectDolbyDecoders()
        return caps.decoderNames.isNotEmpty() && !isKnownProblematicDolbyDevice()
    }

    actual fun getSystemDolbyStatus(): SystemDolbyDecoderStatus {
        checkPreviousCrashOnStartup()
        val context = PlayerSettingsStorage.applicationContext()
        val caps = inspectDolbyDecoders()
        val prefs = guardPrefs(context)
        if (prefs != null) clearFailureIfSystemUpdated(prefs)
        val failReason = if (prefs?.getBoolean(KEY_FAILED, false) == true) {
            prefs.getString(KEY_FAIL_REASON, null)?.takeIf { it.isNotBlank() } ?: "Decoder failed"
        } else {
            null
        }
        val spatialSnapshot = context?.readLiveAudioRoutingState()
        return SystemDolbyDecoderStatus(
            isSupported = caps.decoderNames.isNotEmpty(),
            supportsAtmosJoc = caps.supportsAtmosJoc,
            decoderNames = caps.decoderNames,
            isKnownProblematicDevice = isKnownProblematicDolbyDevice(),
            isSpatializerSupported = spatialSnapshot?.isSpatializerSupported ?: false,
            isSpatializerAvailable = spatialSnapshot?.isSpatializerAvailable ?: false,
            isSpatializerEnabled = spatialSnapshot?.isSpatializerEnabled ?: false,
            autoDisabledReason = failReason,
        )
    }
}

internal fun Context.readLiveAudioRoutingState(): LiveAudioRoutingState {
    val isBluetooth = isMediaOutputBluetooth()
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        return LiveAudioRoutingState(
            isBluetooth = isBluetooth,
            isSpatializerSupported = false,
            isSpatializerAvailable = false,
            isSpatializerEnabled = false,
        )
    }
    val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    return runCatching {
        val spatializer = audioManager?.spatializer
        if (spatializer == null) {
            LiveAudioRoutingState(
                isBluetooth = isBluetooth,
                isSpatializerSupported = false,
                isSpatializerAvailable = false,
                isSpatializerEnabled = false,
            )
        } else {
            val supported = spatializer.immersiveAudioLevel != Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE
            LiveAudioRoutingState(
                isBluetooth = isBluetooth,
                isSpatializerSupported = supported,
                isSpatializerAvailable = supported && spatializer.isAvailable,
                isSpatializerEnabled = supported && spatializer.isEnabled,
            )
        }
    }.getOrElse {
        LiveAudioRoutingState(
            isBluetooth = isBluetooth,
            isSpatializerSupported = false,
            isSpatializerAvailable = false,
            isSpatializerEnabled = false,
        )
    }
}

@Composable
internal fun rememberLiveAudioRoutingState(context: Context): LiveAudioRoutingState {
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    var routingState by remember(context) {
        mutableStateOf(context.readLiveAudioRoutingState())
    }

    DisposableEffect(context, audioManager) {
        if (audioManager == null) return@DisposableEffect onDispose {}
        val handler = Handler(Looper.getMainLooper())
        val refresh = Runnable {
            val updated = context.readLiveAudioRoutingState()
            if (updated != routingState) {
                Log.i(
                    SPATIAL_AUDIO_TAG,
                    "Live audio routing changed: bt=${updated.isBluetooth}, " +
                        "spatialSupported=${updated.isSpatializerSupported}, " +
                        "spatialAvailable=${updated.isSpatializerAvailable}, " +
                        "spatialEnabled=${updated.isSpatializerEnabled}",
                )
                routingState = updated
            }
        }
        val scheduleRefresh = {
            handler.removeCallbacks(refresh)
            handler.postDelayed(refresh, AUDIO_ROUTING_DEBOUNCE_MS)
        }

        val deviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                scheduleRefresh()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                scheduleRefresh()
            }
        }
        audioManager.registerAudioDeviceCallback(deviceCallback, handler)

        var spatializerListener: Any? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val listener = object : Spatializer.OnSpatializerStateChangedListener {
                    override fun onSpatializerEnabledChanged(spat: Spatializer, enabled: Boolean) {
                        scheduleRefresh()
                    }

                    override fun onSpatializerAvailableChanged(spat: Spatializer, available: Boolean) {
                        scheduleRefresh()
                    }
                }
                audioManager.spatializer.addOnSpatializerStateChangedListener(context.mainExecutor, listener)
                spatializerListener = listener
            }
        }

        onDispose {
            handler.removeCallbacks(refresh)
            audioManager.unregisterAudioDeviceCallback(deviceCallback)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                (spatializerListener as? Spatializer.OnSpatializerStateChangedListener)?.let { listener ->
                    runCatching {
                        audioManager.spatializer.removeOnSpatializerStateChangedListener(listener)
                    }
                }
            }
        }
    }

    return routingState
}
