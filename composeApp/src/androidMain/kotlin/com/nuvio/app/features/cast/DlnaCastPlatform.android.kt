package com.nuvio.app.features.cast

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.io.File
import java.net.URL
import java.util.concurrent.TimeUnit

internal actual object DlnaCastPlatform {
    private const val TAG = "DlnaCastPlatform"
    private const val SSDP_ADDRESS = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val SSDP_MX = 3

    private var appContext: Context? = null
    private var activeServer: CastHttpProxyServer? = null
    private var activeLocalFile: File? = null

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    actual suspend fun scanDevices(timeoutMs: Int): DlnaScanResult = withContext(Dispatchers.IO) {
        val locations = mutableSetOf<String>()
        var multicastLock: WifiManager.MulticastLock? = null
        var socket: MulticastSocket? = null
        try {
            try {
                val wifi = appContext?.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                multicastLock = wifi?.createMulticastLock("nuvio_dlna_scan")
                multicastLock?.setReferenceCounted(true)
                multicastLock?.acquire()
            } catch (e: Exception) {
                Log.w(TAG, "MulticastLock acquire failed: ${e.message}")
            }

            socket = MulticastSocket(null).apply {
                reuseAddress = true
                soTimeout = timeoutMs
                timeToLive = 2
            }
            socket.bind(java.net.InetSocketAddress(0))

            val stTargets = listOf(
                "urn:schemas-upnp-org:device:MediaRenderer:1",
                "urn:schemas-upnp-org:service:AVTransport:1",
                "ssdp:all"
            )

            val group = InetAddress.getByName(SSDP_ADDRESS)
            for (st in stTargets) {
                val msg = buildString {
                    append("M-SEARCH * HTTP/1.1\r\n")
                    append("HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n")
                    append("MAN: \"ssdp:discover\"\r\n")
                    append("MX: $SSDP_MX\r\n")
                    append("ST: $st\r\n")
                    append("\r\n")
                }
                val bytes = msg.toByteArray(Charsets.UTF_8)
                val packet = DatagramPacket(bytes, bytes.size, group, SSDP_PORT)
                try {
                    socket.send(packet)
                    Log.d(TAG, "Sent M-SEARCH ST=$st")
                } catch (e: Exception) {
                    Log.w(TAG, "Send failed ST=$st: ${e.message}")
                }
                try { Thread.sleep(150) } catch (_: Exception) {}
            }

            val buffer = ByteArray(8192)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val remaining = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(100)
                socket.soTimeout = remaining.coerceAtMost(1000)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (e: java.net.SocketTimeoutException) {
                    continue
                } catch (e: Exception) {
                    Log.w(TAG, "Receive error: ${e.message}")
                    break
                }
                val response = String(packet.data, 0, packet.length, Charsets.UTF_8)
                val location = parseLocationHeader(response)
                if (location != null && location.isNotBlank()) {
                    val normalized = location.trim()
                    if (normalized.startsWith("http", ignoreCase = true)) {
                        if (locations.add(normalized)) {
                            Log.i(TAG, "Discovered LOCATION: $normalized")
                        }
                    }
                }
            }

            Log.i(TAG, "SSDP discovery finished, found ${locations.size} locations")

            if (locations.isEmpty()) {
                return@withContext DlnaScanResult.Success(emptyList())
            }

            val client = httpClient

            val devices = coroutineScope {
                locations.map { location ->
                    async(Dispatchers.IO) {
                        try {
                            val req = Request.Builder().url(location).get().build()
                            val resp = client.newCall(req).execute()
                            if (!resp.isSuccessful) {
                                Log.w(TAG, "GET $location failed ${resp.code}")
                                return@async null
                            }
                            val xml = resp.body?.string() ?: return@async null
                            val parsed = DlnaSoap.parseDeviceDescription(xml, location) ?: run {
                                Log.w(TAG, "Parse failed for $location")
                                return@async null
                            }
                            val ip = try { URL(location).host } catch (_: Exception) { null }
                            val device = DlnaDevice(
                                id = parsed.udn,
                                friendlyName = parsed.friendlyName,
                                modelName = parsed.modelName,
                                manufacturer = parsed.manufacturer,
                                locationUrl = location,
                                controlUrl = parsed.controlUrl,
                                eventSubUrl = parsed.eventSubUrl,
                                avTransportServiceType = parsed.serviceType,
                                ipAddress = ip,
                                renderingControlUrl = parsed.renderingControlUrl,
                            )
                            Log.i(TAG, "Parsed device: ${device.friendlyName} control=${device.controlUrl}")
                            device
                        } catch (e: Exception) {
                            Log.w(TAG, "Error fetching $location: ${e.message}")
                            null
                        }
                    }
                }.awaitAll().filterNotNull()
            }

            val distinct = devices.distinctBy { it.id }
            DlnaScanResult.Success(distinct)
        } catch (e: Exception) {
            Log.e(TAG, "scanDevices error", e)
            DlnaScanResult.Failure(e.message ?: "Scan error")
        } finally {
            try { socket?.close() } catch (_: Exception) {}
            try { multicastLock?.release() } catch (_: Exception) {}
        }
    }

    private fun parseLocationHeader(response: String): String? {
        val lines = response.split("\r\n", "\n")
        for (line in lines) {
            if (line.startsWith("LOCATION:", ignoreCase = true) || line.startsWith("Location:", ignoreCase = true)) {
                return line.substringAfter(":").trim()
            }
        }
        val regex = Regex("(?i)LOCATION:\\s*(\\S+)")
        return regex.find(response)?.groupValues?.getOrNull(1)?.trim()
    }

    /**
     * Builds a LAN URL for the TV. The phone forwards headers and Range requests,
     * and optionally prepares a bounded H.264/AAC compatibility transcode.
     */
    actual suspend fun prepareProxyUrl(
        request: DlnaCastRequest,
        onProgress: (Float) -> Unit,
    ): CastProxyInfo = withContext(Dispatchers.IO) {
        stopProxy()
        val context = appContext ?: throw CastPlatformException(CastFailure.Unknown)
        CastCache.cleanup(context)
        val localIp = getLocalIpAddress()
            ?: throw CastPlatformException(CastFailure.NoWifi)

        val transcoded = CastTranscoder.shouldTranscode(request)
        if (transcoded && !CastCache.hasSpace(context)) {
            throw CastPlatformException(CastFailure.NoSpace)
        }
        val localFile = if (transcoded) {
            onProgress(0f)
            CastTranscoder.transcode(context, request, onProgress)
                ?: throw CastPlatformException(CastFailure.TranscodeFailed)
        } else {
            null
        }
        val mimeType = if (localFile != null) "video/mp4" else request.mimeType
        val subtitleHeaders = buildMap {
            request.subtitleUrl?.let { put(it, request.subtitleHeaders) }
        }
        val server = CastHttpProxyServer(
            sourceUrl = request.sourceUrl,
            sourceHeaders = request.sourceHeaders,
            mimeType = mimeType,
            localFile = localFile,
            subtitleHeaders = subtitleHeaders,
        )
        if (!server.startProxy()) {
            CastCache.delete(localFile)
            throw CastPlatformException(CastFailure.ProxyFailed)
        }
        activeServer = server
        activeLocalFile = localFile
        val url = server.videoUrl(localIp)
        Log.i(TAG, "Cast proxy ready: transcoded=$transcoded url=$url")
        CastProxyInfo(url = url, mimeType = mimeType, transcoded = localFile != null)
    }

    actual suspend fun castToDevice(device: DlnaDevice, request: DlnaCastRequest, proxyUrl: String): Boolean = withContext(Dispatchers.IO) {
        // For universal mode, proxyUrl == sourceUrl (direct)
        val directUrl = proxyUrl.ifBlank { request.sourceUrl }
        val mime = request.mimeType.ifBlank { "video/mp4" }
        val didl = DlnaSoap.buildDidlMetadata(
            title = request.title.ifBlank { "Nuvio Cast" },
            proxyUrl = directUrl,
            mimeType = mime,
            duration = request.durationMs?.let { DlnaSoap.formatDurationMs(it) }
        )
        val setUriBody = DlnaSoap.buildSetAvTransportUriBody(uri = directUrl, metadata = didl)
        val playBody = DlnaSoap.buildPlayBody()

        val client = httpClient

        val setReq = Request.Builder()
            .url(device.controlUrl)
            .post(setUriBody.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
            .header("Content-Type", "text/xml; charset=\"utf-8\"")
            .header("SOAPACTION", "\"${device.avTransportServiceType}#SetAVTransportURI\"")
            .build()

        Log.i(TAG, "POST SetAVTransportURI to ${device.controlUrl} uri=$directUrl")
        val setResp = client.newCall(setReq).execute()
        val setBody = setResp.body?.string() ?: ""
        Log.i(TAG, "SetAVTransportURI response ${setResp.code} body=${setBody.take(500)}")
        if (!setResp.isSuccessful) {
            Log.e(TAG, "SetAVTransportURI failed ${setResp.code}")
            return@withContext false
        }

        try { Thread.sleep(300) } catch (_: Exception) {}

        val playReq = Request.Builder()
            .url(device.controlUrl)
            .post(playBody.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
            .header("Content-Type", "text/xml; charset=\"utf-8\"")
            .header("SOAPACTION", "\"${device.avTransportServiceType}#Play\"")
            .build()

        Log.i(TAG, "POST Play to ${device.controlUrl}")
        val playResp = client.newCall(playReq).execute()
        val playBodyResp = playResp.body?.string() ?: ""
        Log.i(TAG, "Play response ${playResp.code} body=${playBodyResp.take(500)}")
        if (!playResp.isSuccessful) {
            return@withContext false
        }

        // Some TVs start at 0:00 after Play, so resume needs an explicit seek.
        if (request.startPositionMs > 1_000L) {
            val target = DlnaSoap.formatDurationMs(request.startPositionMs)
            val seekReq = Request.Builder()
                .url(device.controlUrl)
                .post(DlnaSoap.buildSeekBody(target = target).toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
                .header("Content-Type", "text/xml; charset=\"utf-8\"")
                .header("SOAPACTION", "\"${device.avTransportServiceType}#Seek\"")
                .build()
            try {
                val seekResp = client.newCall(seekReq).execute()
                Log.i(TAG, "Seek $target response ${seekResp.code}")
            } catch (e: Exception) {
                // The cast already started; a failed seek must not hide the video.
                Log.w(TAG, "start-position seek failed: ${e.message}")
            }
        }
        return@withContext true
    }

    actual suspend fun stopPlayback(device: DlnaDevice): Boolean = withContext(Dispatchers.IO) {
        return@withContext try {
            val client = httpClient
            val body = DlnaSoap.buildStopBody()
            val req = Request.Builder()
                .url(device.controlUrl)
                .post(body.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
                .header("Content-Type", "text/xml; charset=\"utf-8\"")
                .header("SOAPACTION", "\"${device.avTransportServiceType}#Stop\"")
                .build()
            val resp = client.newCall(req).execute()
            Log.i(TAG, "Stop response ${resp.code}")
            resp.isSuccessful
        } catch (e: Exception) {
            Log.w(TAG, "stopPlayback failed: ${e.message}")
            false
        }
    }

    actual suspend fun pausePlayback(device: DlnaDevice): Boolean = withContext(Dispatchers.IO) {
        return@withContext try {
            val client = httpClient
            val body = DlnaSoap.buildPauseBody()
            val req = Request.Builder()
                .url(device.controlUrl)
                .post(body.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
                .header("Content-Type", "text/xml; charset=\"utf-8\"")
                .header("SOAPACTION", "\"${device.avTransportServiceType}#Pause\"")
                .build()
            val resp = client.newCall(req).execute()
            Log.i(TAG, "Pause response ${resp.code}")
            resp.isSuccessful
        } catch (e: Exception) {
            Log.w(TAG, "pause failed: ${e.message}")
            false
        }
    }

    actual suspend fun resumePlayback(device: DlnaDevice): Boolean = withContext(Dispatchers.IO) {
        return@withContext try {
            val client = httpClient
            val body = DlnaSoap.buildPlayBody()
            val req = Request.Builder()
                .url(device.controlUrl)
                .post(body.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
                .header("Content-Type", "text/xml; charset=\"utf-8\"")
                .header("SOAPACTION", "\"${device.avTransportServiceType}#Play\"")
                .build()
            val resp = client.newCall(req).execute()
            Log.i(TAG, "Resume Play response ${resp.code}")
            resp.isSuccessful
        } catch (e: Exception) {
            Log.w(TAG, "resume failed: ${e.message}")
            false
        }
    }

    actual suspend fun getPositionInfo(device: DlnaDevice): Long? = withContext(Dispatchers.IO) {
        return@withContext try {
            val client = httpClient
            val body = DlnaSoap.buildGetPositionInfoBody()
            val req = Request.Builder()
                .url(device.controlUrl)
                .post(body.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
                .header("Content-Type", "text/xml; charset=\"utf-8\"")
                .header("SOAPACTION", "\"${device.avTransportServiceType}#GetPositionInfo\"")
                .build()
            val resp = client.newCall(req).execute()
            val xml = resp.body?.string() ?: return@withContext null
            DlnaSoap.parsePositionInfo(xml)
        } catch (e: Exception) {
            Log.w(TAG, "getPositionInfo failed: ${e.message}")
            null
        }
    }

    actual suspend fun isPlaying(device: DlnaDevice): Boolean? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(device.controlUrl)
                .post(DlnaSoap.buildGetTransportInfoBody().toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
                .header("Content-Type", "text/xml; charset=\"utf-8\"")
                .header("SOAPACTION", "\"${device.avTransportServiceType}#GetTransportInfo\"")
                .build()
            val resp = httpClient.newCall(req).execute()
            if (!resp.isSuccessful) return@withContext null
            DlnaSoap.parseTransportPlaying(resp.body?.string().orEmpty())
        } catch (error: Exception) {
            Log.w(TAG, "getTransportInfo failed: ${error.message}")
            null
        }
    }

    actual suspend fun seekPlayback(device: DlnaDevice, positionMs: Long): Boolean = withContext(Dispatchers.IO) {
        return@withContext try {
            val client = httpClient
            val target = DlnaSoap.formatDurationMs(positionMs)
            val body = DlnaSoap.buildSeekBody(target = target)
            val req = Request.Builder()
                .url(device.controlUrl)
                .post(body.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
                .header("Content-Type", "text/xml; charset=\"utf-8\"")
                .header("SOAPACTION", "\"${device.avTransportServiceType}#Seek\"")
                .build()
            val resp = client.newCall(req).execute()
            Log.i(TAG, "Seek $target response ${resp.code}")
            resp.isSuccessful
        } catch (e: Exception) {
            Log.w(TAG, "seek failed: ${e.message}")
            false
        }
    }

    actual suspend fun setVolume(device: DlnaDevice, volumePercent: Int): Boolean = withContext(Dispatchers.IO) {
        val renderingUrl = device.renderingControlUrl ?: return@withContext false
        return@withContext try {
            val client = httpClient
            val body = DlnaSoap.buildSetVolumeBody(desiredVolume = volumePercent.coerceIn(0, 100))
            val req = Request.Builder()
                .url(renderingUrl)
                .post(body.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
                .header("Content-Type", "text/xml; charset=\"utf-8\"")
                .header("SOAPACTION", "\"urn:schemas-upnp-org:service:RenderingControl:1#SetVolume\"")
                .build()
            val resp = client.newCall(req).execute()
            Log.i(TAG, "SetVolume $volumePercent response ${resp.code}")
            resp.isSuccessful
        } catch (e: Exception) {
            Log.w(TAG, "setVolume failed: ${e.message}")
            false
        }
    }

    actual suspend fun getLocalIpAddress(): String? = withContext(Dispatchers.IO) {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val intf = interfaces.nextElement()
                if (!intf.isUp || intf.isLoopback || intf.name.contains("rmnet", ignoreCase = true)) continue
                val addrs = intf.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr.isLoopbackAddress) continue
                    val host = addr.hostAddress ?: continue
                    if (host.contains(":")) continue
                    if (host.startsWith("10.") || host.startsWith("192.168.") || host.startsWith("172.")) {
                        Log.i(TAG, "Local IP candidate $host from ${intf.name}")
                        return@withContext host
                    }
                }
            }
            val wifi = appContext?.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wifi?.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                val ip = String.format(
                    "%d.%d.%d.%d",
                    ipInt and 0xff,
                    ipInt shr 8 and 0xff,
                    ipInt shr 16 and 0xff,
                    ipInt shr 24 and 0xff
                )
                if (ip != "0.0.0.0") {
                    Log.i(TAG, "Local IP from WifiManager: $ip")
                    return@withContext ip
                }
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "getLocalIpAddress failed: ${e.message}")
            null
        }
    }

    actual fun stopProxy() {
        try {
            activeServer?.stopProxy()
        } catch (error: Exception) {
            Log.w(TAG, "stopProxy failed: ${error.message}")
        }
        activeServer = null
        CastCache.delete(activeLocalFile)
        activeLocalFile = null
    }
}
