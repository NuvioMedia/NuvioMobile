package com.nuvio.app.features.downloads

internal actual object ExternalDownloadManagers {
    actual fun isAvailable(engine: DownloadEngine): Boolean =
        engine == DownloadEngine.BuiltIn

    actual fun launch(engine: DownloadEngine, url: String, fileName: String?): Boolean = false

    actual suspend fun pingAbdm(baseUrl: String, apiKey: String): AbdmPingResult =
        AbdmPingResult.Failure("AB Download Manager integration is Android-only")
}
