package com.nuvio.app.features.plugins.cloudstream

import android.util.Log
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.extractorApis
import com.lagradost.cloudstream3.utils.loadExtractor

private const val TAG = "ExtExtractorRegistry"

/**
 * Registry of loaded extractors from external extensions.
 * Bridges NuvioTV's extractor management with the CloudStream library's
 * global [extractorApis] list and [loadExtractor] function.
 */
object ExternalExtractorRegistry {

    private val extractorLock = Any()
    private val missingExtractorDomains = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private var installed = false

    fun registerExtractor(extractor: ExtractorApi) {
        synchronized(extractorLock) {
            registerExtractorLocked(extractor)
        }
    }

    fun addToGlobal(extractor: ExtractorApi) {
        synchronized(extractorLock) {
            extractorApis.add(extractor)
        }
    }

    private fun registerExtractorLocked(extractor: ExtractorApi) {
        // Avoid duplicates by mainUrl
        if (extractorApis.any { it.mainUrl == extractor.mainUrl }) return
        extractorApis.add(extractor)
        Log.d(TAG, "Registered extractor: ${extractor.name} (${extractor.mainUrl})")
    }

    fun registerAll(extractorList: List<ExtractorApi>) {
        synchronized(extractorLock) {
            extractorList.forEach { registerExtractorLocked(it) }
        }
    }

    fun clear() {
        missingExtractorDomains.clear()
    }

    /**
     * Try to resolve a URL using the library's loadExtractor.
     * The library's loadExtractor iterates through the global extractorApis list
     * which includes both built-in library extractors and extension-provided ones.
     */
    suspend fun resolveExtractor(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val result = loadExtractor(url, referer, subtitleCallback, callback)
            if (!result) {
                val domain = try {
                    java.net.URI(url).host ?: url
                } catch (_: Exception) {
                    url
                }
                if (missingExtractorDomains.add(domain)) {
                    Log.w(TAG, "No extractor registered for domain: $domain (url: $url)")
                }
            }
            result
        } catch (e: Exception) {
            Log.e(TAG, "loadExtractor error for ${url.take(80)}: ${e.message}", e)
            false
        } catch (e: Error) {
            Log.e(TAG, "loadExtractor linkage error for ${url.take(80)}: ${e.message}", e)
            false
        }
    }

    /**
     * Install this registry. The library's loadExtractor function uses the global
     * extractorApis list directly, so no delegate setup is needed.
     * This method ensures the library's built-in extractors are available.
     */
    fun installGlobal() {
        synchronized(extractorLock) {
            if (installed) return
            installed = true
            Log.d(TAG, "installGlobal: library extractorApis has ${extractorApis.size} built-in extractors")
        }
    }

    fun getMissingExtractorDomains(): Set<String> = synchronized(missingExtractorDomains) {
        missingExtractorDomains.toSet()
    }
}

