package com.nuvio.app.core.network

import com.nuvio.app.core.build.AppVersionConfig
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.annotations.SupabaseInternal
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.functions.Functions
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.realtime.websocket.KtorRealtimeWebsocketFactory
import io.github.jan.supabase.storage.Storage
import io.github.jan.supabase.supabaseJson
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.http.HttpHeaders
import io.ktor.http.takeFrom
import io.ktor.serialization.kotlinx.KotlinxWebsocketSerializationConverter
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.time.Duration.Companion.seconds

object SupabaseProvider {
    private val clientLock = SynchronizedObject()
    private var cachedClient: SupabaseClient? = null
    private val rateLimitCoordinator = BackendRateLimitCoordinator()

    @OptIn(SupabaseInternal::class)
    val client: SupabaseClient
        get() = synchronized(clientLock) {
            cachedClient ?: createClient().also { cachedClient = it }
        }

    @OptIn(SupabaseInternal::class)
    private fun createClient(engine: HttpClientEngine? = null): SupabaseClient {
        val configuration = ServerConfigurationRepository.active.value
        require(configuration.isSecure) { "The account backend requires HTTPS" }
        val userAgent = "NuvioMobile/${AppVersionConfig.VERSION_NAME.ifBlank { "dev" }}"
        lateinit var client: SupabaseClient
        client = createSupabaseClient(
            supabaseUrl = configuration.backendUrl,
            supabaseKey = configuration.publishableKey,
        ) {
            httpEngine = engine
            httpConfig {
                followRedirects = false
                install(BackendRateLimitPlugin) {
                    coordinator = rateLimitCoordinator
                }
                install(HttpRequestRetry) {
                    retryOnExceptionIf(maxRetries = 1) { request, cause ->
                        isSafeBackendRetryRequest(
                            method = request.method.value,
                            encodedPath = request.url.build().encodedPath,
                        ) && SupabaseEndpointConfig.shouldRetryWithFallback(
                            requestUrl = request.url.buildString(),
                            cause = cause,
                        )
                    }
                    retryIf(maxRetries = 1) { request, response ->
                        val safeToRetry = isSafeBackendRetryRequest(
                            method = request.method.value,
                            encodedPath = request.url.encodedPath,
                        )
                        val retryableResponse = isRetryableBackendResponse(response.status.value)
                        val fallbackEligible = SupabaseEndpointConfig.shouldRetryWithFallback(
                            requestUrl = request.url.toString(),
                            statusCode = response.status.value,
                        )
                        safeToRetry && (retryableResponse || fallbackEligible)
                    }
                    modifyRequest { request ->
                        val retryResponse = response
                        val retryCause = cause
                        val shouldUseFallback = when {
                            retryResponse != null && shouldApplyBackendCooldown(
                                retryResponse.status.value,
                                retryResponse.headers[HttpHeaders.RetryAfter],
                            ) -> false
                            retryResponse != null -> SupabaseEndpointConfig.shouldRetryWithFallback(
                                requestUrl = request.url.buildString(),
                                statusCode = retryResponse.status.value,
                            )
                            retryCause != null -> SupabaseEndpointConfig.shouldRetryWithFallback(
                                requestUrl = request.url.buildString(),
                                cause = retryCause,
                            )
                            else -> false
                        }
                        if (shouldUseFallback) {
                            SupabaseEndpointConfig.fallbackUrlFor(request.url.buildString())?.let { fallbackUrl ->
                                request.url.takeFrom(fallbackUrl)
                            }
                        }
                    }
                    delayMillis(respectRetryAfterHeader = false) { retryCount ->
                        val retryResponse = response
                        if (retryResponse != null && isRetryableBackendResponse(retryResponse.status.value)) {
                            backendRetryDelayMillis(
                                retryCount = retryCount,
                                retryAfterHeader = retryResponse.headers[HttpHeaders.RetryAfter],
                            )
                        } else {
                            100L
                        }
                    }
                }
                defaultRequest {
                    headers.append(HttpHeaders.UserAgent, userAgent)
                }
                install(WebSockets) {
                    contentConverter = KotlinxWebsocketSerializationConverter(supabaseJson)
                }
            }
            install(Auth)
            install(Postgrest)
            install(Functions)
            install(Storage)
            install(Realtime) {
                customUrl = SupabaseEndpointConfig.realtimeUrl(configuration.backendUrl)
                reconnectDelay = 3.seconds
                websocketFactory = RealtimeSocketFactory { url ->
                    KtorRealtimeWebsocketFactory(client.httpClient.httpClient).create(url)
                }
            }
        }
        return client
    }

    suspend fun reset() = resetWithEngine(null)

    /** An explicitly supplied engine is owned by the caller. */
    internal suspend fun resetWithEngine(engine: HttpClientEngine?) {
        val previous = synchronized(clientLock) {
            cachedClient.also {
                cachedClient = engine?.let(::createClient)
                rateLimitCoordinator.clear()
            }
        }
        previous?.close()
    }
}
