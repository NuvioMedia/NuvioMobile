package com.nuvio.app.features.cast

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface UnifiedCastState {
    data object Idle : UnifiedCastState
    data object Scanning : UnifiedCastState
    data class DevicesFound(val devices: List<UnifiedCastDevice>) : UnifiedCastState
    data object NoDevices : UnifiedCastState
    data class Connecting(val device: UnifiedCastDevice, val progress: Float? = null) : UnifiedCastState
    data class Casting(val device: UnifiedCastDevice, val proxyUrl: String) : UnifiedCastState
    data class Error(
        val failure: CastFailure,
        val deviceName: String? = null,
        val detail: String? = null,
    ) : UnifiedCastState
}

object UnifiedCastRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow<UnifiedCastState>(UnifiedCastState.Idle)
    val state: StateFlow<UnifiedCastState> = _state.asStateFlow()

    private val _devices = MutableStateFlow<List<UnifiedCastDevice>>(emptyList())
    val devices: StateFlow<List<UnifiedCastDevice>> = _devices.asStateFlow()

    private var scanJob: Job? = null
    private var castJob: Job? = null

    private var currentDevice: UnifiedCastDevice? = null
    val activeDevice: UnifiedCastDevice? get() = currentDevice
    private var currentProxyUrl: String? = null
    var isPaused = false
        private set
    var volume: Float = 1.0f
        private set

    fun startScan() {
        scanJob?.cancel()
        _state.value = UnifiedCastState.Scanning
        scanJob = scope.launch {
            try {
                val dlnaDeferred = async(Dispatchers.IO) {
                    try { DlnaCastPlatform.scanDevices(4000) } catch (_: Exception) { DlnaScanResult.Success(emptyList()) }
                }
                val castDeferred = async(Dispatchers.IO) {
                    try { ChromecastPlatform.scanDevices(4000) } catch (_: Exception) { emptyList<UnifiedCastDevice>() }
                }
                val dialDeferred = async(Dispatchers.IO) {
                    try { DialPlatform.scanDevices(3000) } catch (_: Exception) { emptyList<UnifiedCastDevice>() }
                }
                val airPlayDeferred = async(Dispatchers.IO) {
                    try { AirPlayPlatform.scanDevices(3000) } catch (_: Exception) { emptyList<UnifiedCastDevice>() }
                }
                val dlnaResult = dlnaDeferred.await()
                val castDevices = castDeferred.await()
                val dialDevices = dialDeferred.await()
                val airPlayDevices = airPlayDeferred.await()

                val dlnaUnified = when (dlnaResult) {
                    is DlnaScanResult.Success -> dlnaResult.devices.map { d ->
                        UnifiedCastDevice(
                            id = d.id,
                            name = d.friendlyName,
                            protocol = CastProtocol.DLNA,
                            dlnaDevice = d,
                            ipAddress = d.ipAddress
                        )
                    }
                    else -> emptyList()
                }
                val allUnsorted = castDevices + airPlayDevices + dialDevices + dlnaUnified
                val priority = mapOf(CastProtocol.CHROMECAST to 0, CastProtocol.AIRPLAY to 1, CastProtocol.DIAL to 2, CastProtocol.DLNA to 3)
                val all = allUnsorted.sortedBy { priority[it.protocol] ?: 99 }.distinctBy { it.id }
                _devices.value = all
                _state.value = if (all.isEmpty()) UnifiedCastState.NoDevices else UnifiedCastState.DevicesFound(all)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = UnifiedCastState.Error(CastFailure.ScanFailed, detail = e.message)
            }
        }
    }

    fun castToDevice(device: UnifiedCastDevice, dlnaRequest: DlnaCastRequest, chromecastPoster: String? = null) {
        castJob?.cancel()
        if (!isCastableSource(dlnaRequest.sourceUrl)) {
            clearActiveCast()
            _state.value = UnifiedCastState.Error(CastFailure.InvalidSource)
            return
        }
        castJob = scope.launch {
            try {
                _state.value = UnifiedCastState.Connecting(device)
                val proxy = withContext(Dispatchers.IO) {
                    DlnaCastPlatform.prepareProxyUrl(dlnaRequest) { progress ->
                        _state.value = UnifiedCastState.Connecting(device, progress)
                    }
                }
                if (proxy.url.isBlank()) {
                    clearActiveCast()
                    _state.value = UnifiedCastState.Error(CastFailure.InvalidSource)
                    return@launch
                }
                val castRequest = if (proxy.mimeType == dlnaRequest.mimeType) {
                    dlnaRequest
                } else {
                    dlnaRequest.copy(mimeType = proxy.mimeType)
                }

                val success = withContext(Dispatchers.Main) {
                    when (device.protocol) {
                        CastProtocol.DLNA -> {
                            val d = device.dlnaDevice ?: return@withContext false
                            DlnaCastPlatform.castToDevice(d, castRequest, proxy.url)
                        }
                        CastProtocol.CHROMECAST -> {
                            val req = ChromecastMediaRequest(
                                proxyUrl = proxy.url,
                                title = castRequest.title,
                                subtitle = castRequest.subtitle,
                                subtitleUrl = castRequest.subtitleUrl,
                                subtitleName = castRequest.subtitleName,
                                subtitleLanguage = castRequest.subtitleLanguage ?: "en",
                                subtitles = castRequest.subtitles,
                                selectedSubtitleIndex = castRequest.selectedSubtitleIndex,
                                mimeType = proxy.mimeType,
                                durationMs = castRequest.durationMs,
                                startPositionMs = castRequest.startPositionMs,
                                posterUrl = chromecastPoster ?: castRequest.posterUrl,
                            )
                            ChromecastPlatform.castToDevice(device, req)
                        }
                        CastProtocol.DIAL -> {
                            val d = device.dlnaDevice
                            if (d != null) DlnaCastPlatform.castToDevice(d, castRequest, proxy.url) else false
                        }
                        CastProtocol.AIRPLAY -> false
                    }
                }

                if (!success) {
                    clearActiveCast()
                    _state.value = UnifiedCastState.Error(CastFailure.SendFailed, device.name)
                    return@launch
                }
                currentDevice = device
                currentProxyUrl = proxy.url
                _state.value = UnifiedCastState.Casting(device, proxy.url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: CastPlatformException) {
                clearActiveCast()
                _state.value = UnifiedCastState.Error(e.failure, detail = e.cause?.message)
            } catch (e: Exception) {
                clearActiveCast()
                _state.value = UnifiedCastState.Error(CastFailure.Unknown, detail = e.message)
            }
        }
    }

    private fun clearActiveCast() {
        currentDevice = null
        currentProxyUrl = null
        isPaused = false
        try {
            DlnaCastPlatform.stopProxy()
        } catch (_: Exception) {
            // The session may already be gone; cleanup is best-effort.
        }
    }

    private fun isCastableSource(rawUrl: String): Boolean {
        val url = rawUrl.trim()
        return url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
    }

    fun pause() {
        val dev = currentDevice ?: return
        scope.launch {
            when (dev.protocol) {
                CastProtocol.DLNA -> dev.dlnaDevice?.let { DlnaCastPlatform.pausePlayback(it) }
                CastProtocol.CHROMECAST -> ChromecastPlatform.pause()
                CastProtocol.DIAL -> dev.dlnaDevice?.let { DlnaCastPlatform.pausePlayback(it) }
                CastProtocol.AIRPLAY -> {} // stub
            }
            isPaused = true
        }
    }

    fun resume() {
        val dev = currentDevice ?: return
        scope.launch {
            when (dev.protocol) {
                CastProtocol.DLNA -> dev.dlnaDevice?.let { DlnaCastPlatform.resumePlayback(it) }
                CastProtocol.CHROMECAST -> ChromecastPlatform.resume()
                CastProtocol.DIAL -> dev.dlnaDevice?.let { DlnaCastPlatform.resumePlayback(it) }
                CastProtocol.AIRPLAY -> {}
            }
            isPaused = false
        }
    }

    fun seek(positionMs: Long) {
        val dev = currentDevice ?: return
        scope.launch {
            when (dev.protocol) {
                CastProtocol.DLNA -> dev.dlnaDevice?.let { DlnaCastPlatform.seekPlayback(it, positionMs) }
                CastProtocol.CHROMECAST -> ChromecastPlatform.seek(positionMs)
                CastProtocol.DIAL -> dev.dlnaDevice?.let { DlnaCastPlatform.seekPlayback(it, positionMs) }
                CastProtocol.AIRPLAY -> {}
            }
        }
    }

    fun stop() {
        castJob?.cancel()
        val dev = currentDevice
        // Immediate UI - X works instantly
        clearActiveCast()
        _state.value = UnifiedCastState.Idle
        scope.launch(Dispatchers.IO) {
            try {
                when (dev?.protocol) {
                    CastProtocol.DLNA -> dev.dlnaDevice?.let { DlnaCastPlatform.stopPlayback(it) }
                    CastProtocol.CHROMECAST -> ChromecastPlatform.stop()
                    CastProtocol.DIAL -> dev.dlnaDevice?.let { DlnaCastPlatform.stopPlayback(it) }
                    CastProtocol.AIRPLAY -> {}
                    else -> {}
                }
            } catch (_: Exception) {}
            try {
                when (dev?.protocol) {
                    CastProtocol.DLNA -> DlnaCastPlatform.stopProxy()
                    CastProtocol.CHROMECAST -> {
                        ChromecastPlatform.disconnect()
                        DlnaCastPlatform.stopProxy()
                    }
                    CastProtocol.DIAL -> DlnaCastPlatform.stopProxy()
                    else -> DlnaCastPlatform.stopProxy()
                }
            } catch (_: Exception) {}
        }
    }

    suspend fun getPosition(): Long? {
        val dev = currentDevice ?: return null
        return when (dev.protocol) {
            CastProtocol.DLNA -> dev.dlnaDevice?.let { DlnaCastPlatform.getPositionInfo(it) }
            CastProtocol.CHROMECAST -> ChromecastPlatform.getPosition()
            CastProtocol.DIAL -> dev.dlnaDevice?.let { DlnaCastPlatform.getPositionInfo(it) }
            CastProtocol.AIRPLAY -> null
        }
    }

    suspend fun getIsPlaying(): Boolean? {
        val dev = currentDevice ?: return null
        return when (dev.protocol) {
            CastProtocol.DLNA -> dev.dlnaDevice?.let { DlnaCastPlatform.isPlaying(it) }
            CastProtocol.CHROMECAST -> ChromecastPlatform.getIsPlaying()
            CastProtocol.DIAL -> dev.dlnaDevice?.let { DlnaCastPlatform.isPlaying(it) }
            CastProtocol.AIRPLAY -> null
        }
    }

    fun markConnectionLost() {
        stop()
        _state.value = UnifiedCastState.Error(CastFailure.ConnectionLost)
    }

    fun setVolume(volumeFraction: Float) {
        val dev = currentDevice ?: return
        val clamped = volumeFraction.coerceIn(0f, 1f)
        volume = clamped
        scope.launch(Dispatchers.IO) {
            when (dev.protocol) {
                CastProtocol.CHROMECAST -> ChromecastPlatform.setVolume(clamped)
                CastProtocol.DLNA -> dev.dlnaDevice?.let { DlnaCastPlatform.setVolume(it, (clamped * 100).toInt()) }
                else -> {}
            }
        }
    }

    fun setActiveSubtitleTrack(trackId: Long?) {
        val dev = currentDevice ?: return
        scope.launch(Dispatchers.IO) {
            when (dev.protocol) {
                CastProtocol.CHROMECAST -> ChromecastPlatform.setActiveTrack(trackId)
                else -> {}
            }
        }
    }

    // Capability sniffing - checks GetProtocolInfo for DLNA, assumes modern for Cast
    suspend fun getCapabilities(device: UnifiedCastDevice): DeviceCapabilities = withContext(Dispatchers.IO) {
        when (device.protocol) {
            CastProtocol.CHROMECAST -> DeviceCapabilities(supportsHevc = true, supportsAv1 = true, supportsHls = true, supportsMkv = true)
            CastProtocol.AIRPLAY -> DeviceCapabilities(supportsHevc = true, supportsAv1 = false, supportsHls = true)
            CastProtocol.DIAL -> DeviceCapabilities(supportsHevc = false, supportsAv1 = false, supportsMkv = false)
            CastProtocol.DLNA -> {
                // Old Samsung DLNA typically only mp4/avc/aac, try GetProtocolInfo
                try {
                    val d = device.dlnaDevice ?: return@withContext DeviceCapabilities()
                    // Conservative: assume DLNA without hevc/av1
                    val isSamsungOld = d.modelName?.contains("Samsung", ignoreCase = true) == true || d.locationUrl.contains("smp_")
                    if (isSamsungOld) DeviceCapabilities(supportsHevc = false, supportsAv1 = false, supportsMkv = false)
                    else DeviceCapabilities(supportsHevc = false, supportsAv1 = false, supportsMkv = true)
                } catch (_: Exception) { DeviceCapabilities() }
            }
        }
    }

    // WOL placeholder - send magic packet to TV MAC if known (future: store MAC from discovery)
    fun wakeOnLan(macAddress: String, broadcastIp: String = "255.255.255.255") {
        // Stub for universal WOL - magic packet 6x 0xFF + 16x MAC
        // Will be implemented with DatagramSocket to 9/UDP when MAC is discovered via ARP
    }

    fun reset() {
        _devices.value = emptyList()
        _state.value = UnifiedCastState.Idle
    }
}
