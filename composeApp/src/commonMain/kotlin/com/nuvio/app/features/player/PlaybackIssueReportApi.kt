package com.nuvio.app.features.player

import com.nuvio.app.core.build.appUserAgent
import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.core.network.readBoundedResponseBody
import io.ktor.client.HttpClient
import io.ktor.client.request.accept
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val reportApi by lazy { PlaybackIssueReportApi(PlaybackReportConfig.BASE_URL, createApiHttpClient()) }

internal suspend fun submitPlaybackIssueReport(report: PlaybackIssueReportRequestDto): Result<String> =
    withContext(Dispatchers.Default) { reportApi.submit(report) }

@Serializable
private data class PlaybackIssueReportResponseDto(
    val reportId: String? = null,
    val id: String? = null,
)

internal class PlaybackIssueReportApi(private val baseUrl: String, private val client: HttpClient) {
    private val json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = true
    }

    suspend fun submit(report: PlaybackIssueReportRequestDto): Result<String> {
        val endpoint = reportEndpoint() ?: return failure("Playback report endpoint is not configured")
        return try {
            client.preparePost(endpoint) {
                header(HttpHeaders.UserAgent, appUserAgent)
                accept(ContentType.Application.Json)
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(report))
            }.execute { response ->
                if (!response.status.isSuccess()) {
                    return@execute failure("Playback report upload failed: HTTP ${response.status.value}")
                }
                val body = readBoundedResponseBody(response.bodyAsChannel(), response.contentLength(), maxBytes = 16_384)
                val result = json.decodeFromString<PlaybackIssueReportResponseDto>(body)
                val id = result.reportId?.trim()?.takeIf { it.isNotBlank() }
                    ?: result.id?.trim()?.takeIf { it.isNotBlank() }
                    ?: return@execute failure("Playback report upload failed: missing report id")
                Result.success(id)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Transport and parser exception messages may contain URLs or response data.
            failure("Playback report upload failed")
        }
    }

    private fun reportEndpoint(): String? {
        val base = baseUrl.trim().trimEnd('/')
        if (base.substringAfter("://", "").substringBefore('/').isBlank()) return null
        if (base.any { it.isWhitespace() || it in "?#\\@" }) return null
        val url = runCatching { Url(base) }.getOrNull() ?: return null
        if (url.host.isBlank() || url.user != null || url.password != null) return null
        val loopback = url.host in setOf("localhost", "127.0.0.1", "[::1]", "::1")
        if (url.protocol != URLProtocol.HTTPS && !(url.protocol == URLProtocol.HTTP && loopback)) return null
        return "$base/api/playback-reports"
    }

    private fun failure(message: String) = Result.failure<String>(IllegalStateException(message))
}
