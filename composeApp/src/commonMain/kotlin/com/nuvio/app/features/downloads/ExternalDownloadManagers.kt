package com.nuvio.app.features.downloads

internal sealed interface AbdmPingResult {
    data class Success(val detail: String) : AbdmPingResult

    data class Failure(val detail: String?) : AbdmPingResult
}

/**
 * Platform bridge for handing a URL to a third-party download manager and for
 * talking to AB Download Manager's local REST server.
 *
 * External managers receive the URL only: their Android entry points have no way
 * to carry request headers, so protected links must fall back to the built-in engine.
 */
internal expect object ExternalDownloadManagers {
    fun isAvailable(engine: DownloadEngine): Boolean

    fun launch(engine: DownloadEngine, url: String, fileName: String?): Boolean

    suspend fun pingAbdm(baseUrl: String, apiKey: String): AbdmPingResult
}
