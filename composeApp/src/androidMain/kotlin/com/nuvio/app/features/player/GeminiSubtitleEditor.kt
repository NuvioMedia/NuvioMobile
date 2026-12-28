package com.nuvio.app.features.player

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private val editorClient by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(120, TimeUnit.SECONDS)
        .readTimeout(110, TimeUnit.SECONDS).build()
}

private const val modelEndpoint = "https://generativelanguage.googleapis.com/v1beta/models/"
private const val schema = """{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"INTEGER"},"text":{"type":"STRING"}},"required":["id","text"]}}"""
private const val glossarySchema = """{"type":"ARRAY","items":{"type":"OBJECT","properties":{"src":{"type":"STRING"},"ar":{"type":"STRING"}},"required":["src","ar"]}}"""

internal class EditorHttpException(
    val code: Int,
    val detail: String = "",
    val retryAfterMs: Long = 0L,
) : IOException(
    if (detail.isBlank()) "Gemini HTTP $code" else "Gemini HTTP $code: $detail",
)

internal suspend fun SubtitleEditor.translate(
    key: String,
    send: (suspend (Request) -> String)? = null,
    progress: suspend (Int) -> Unit,
): String {
    val lines = mutableListOf<String>()

    suspend fun translateRange(range: IntRange) {
        currentCoroutineContext().ensureActive()
        val input = batch(range, lines)
        val body = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    addJsonObject {
                        put("text", editorPrompt + "\nكل صف هو رقم وبداية ونهاية ونص. أعد لكل صف من المسار الأول كائناً يحوي id الأصلي وtext العربي فقط بالترتيب نفسه. السياق السابق للاتساق فقط.")
                    }
                }
            }
            putJsonArray("contents") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") { addJsonObject { put("text", input) } }
                }
            }
            putJsonObject("generationConfig") {
                put("responseMimeType", "application/json")
                put("responseSchema", Json.parseToJsonElement(schema))
                put("maxOutputTokens", 8192)
            }
        }
        val request = Request.Builder().url(modelEndpoint + "gemini-flash-latest:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val raw = send?.invoke(request) ?: sendEditorRequestWithRetry(request)
        val root = Json.parseToJsonElement(raw).jsonObject
        val candidate = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
        val finishReason = candidate?.get("finishReason")?.jsonPrimitive?.contentOrNull.orEmpty()
        val safetyBlocked = candidate == null ||
            finishReason in setOf("SAFETY", "RECITATION", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII")
        val batchLines = runCatching {
            require(candidate != null && finishReason == "STOP")
            val text = candidate.getValue("content").jsonObject.getValue("parts").jsonArray
                .filterNot { it.jsonObject["thought"]?.jsonPrimitive?.booleanOrNull == true }
                .joinToString("") { it.jsonObject.getValue("text").jsonPrimitive.content }
            validated(range, text)
        }
        batchLines.fold(
            onSuccess = { translated ->
                lines.addAll(translated)
                progress(lines.size)
            },
            onFailure = { error ->
                if (error is CancellationException) throw error
                if (range.count() > 10 && (safetyBlocked || finishReason == "MAX_TOKENS" || error is IllegalArgumentException)) {
                    val mid = range.first + range.count() / 2
                    translateRange(range.first until mid)
                    translateRange(mid..range.last)
                } else if (safetyBlocked && range.count() <= 10) {
                    // Preserve original cues for tiny safety-blocked slices so the whole season does not abort.
                    for (id in range) {
                        lines += timeline[id].text.replace("\r\n", "\n").trim().ifBlank { "…" }
                    }
                    progress(lines.size)
                } else {
                    throw error
                }
            },
        )
    }

    for (start in timeline.indices step 80) {
        val range = start until minOf(start + 80, timeline.size)
        translateRange(range)
    }
    return render(lines)
}

internal suspend fun extractGlossaryMemory(
    key: String,
    title: String,
    existingTerms: String,
    sourceLines: List<String>,
    translatedSrt: String,
    send: (suspend (Request) -> String)? = null,
): String {
    if (key.isBlank()) return existingTerms
    val parsed = runCatching { PlayerSubtitleCueParser.parse(translatedSrt, "ep.ar.srt") }.getOrNull().orEmpty()
    if (parsed.isEmpty()) return existingTerms
    val properNounPattern = Regex("""\b[A-Z][a-z]{2,}\b""")
    val pairIndices = buildList {
        val count = minOf(sourceLines.size, parsed.size)
        for (i in 0 until count) {
            if (properNounPattern.containsMatchIn(sourceLines[i])) add(i)
        }
        val step = maxOf(1, count / 45)
        for (i in 0 until count step step) {
            if (i !in this) add(i)
        }
    }.distinct().sorted().take(90)
    if (pairIndices.isEmpty()) return existingTerms
    val samples = buildString {
        for (i in pairIndices) {
            val src = sourceLines[i].replace("\n", " ").trim().take(120)
            val ar = parsed[i].text.replace("\n", " ").trim().take(120)
            if (src.isNotBlank() && ar.isNotBlank()) {
                val line = "$src => $ar\n"
                if (length + line.length > 10_000) break
                append(line)
            }
        }
    }
    if (samples.isBlank()) return existingTerms
    return try {
        currentCoroutineContext().ensureActive()
        val body = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    addJsonObject {
                        put(
                            "text",
                            "أنت محرر معجم مسلسلات. استخرج فقط أهم أسماء الشخصيات والألقاب والأماكن والمصطلحات المتكررة من العينات التالية لتوحيدها في الحلقات القادمة. التزم بالأسماء الموجودة في existingGlossary إن وُجدت، ولا تضف جملاً عادية. أعد مصفوفة JSON فيها src و ar بحد أقصى 25 عنصراً.",
                        )
                    }
                }
            }
            putJsonArray("contents") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        addJsonObject {
                            put(
                                "text",
                                buildJsonObject {
                                    put("title", title.take(120))
                                    if (existingTerms.isNotBlank()) put("existingGlossary", existingTerms.take(1500))
                                    put("samples", samples)
                                }.toString(),
                            )
                        }
                    }
                }
            }
            putJsonObject("generationConfig") {
                put("responseMimeType", "application/json")
                put("responseSchema", Json.parseToJsonElement(glossarySchema))
                put("maxOutputTokens", 1024)
            }
        }
        val request = Request.Builder().url(modelEndpoint + "gemini-flash-latest:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val raw = send?.invoke(request) ?: sendEditorRequestWithRetry(request)
        val root = Json.parseToJsonElement(raw).jsonObject
        val candidate = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject ?: return existingTerms
        val jsonText = candidate["content"]?.jsonObject?.get("parts")?.jsonArray
            ?.filterNot { it.jsonObject["thought"]?.jsonPrimitive?.booleanOrNull == true }
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            .orEmpty()
        if (jsonText.isBlank()) return existingTerms
        val entries = Json.parseToJsonElement(jsonText).jsonArray.mapNotNull { el ->
            val obj = el.jsonObject
            val src = obj["src"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val ar = obj["ar"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (src.isBlank() || ar.isBlank() || src.length > 60 || ar.length > 80) null else "$src -> $ar"
        }.take(25).joinToString("\n")
        if (entries.isBlank()) existingTerms else mergeGlossaryTerms(existingTerms, entries)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        existingTerms
    }
}

private suspend fun sendEditorRequestWithRetry(request: Request): String {
    val rateLimitBackoffs = longArrayOf(5_000L, 12_000L, 25_000L, 45_000L)
    var rateLimitAttempt = 0
    var transientAttempt = 0
    var transientDelayMs = 1_500L
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            return sendEditorRequest(request)
        } catch (error: CancellationException) {
            throw error
        } catch (error: EditorHttpException) {
            if (error.code == 429) {
                if (rateLimitAttempt >= rateLimitBackoffs.size) throw error
                val waitMs = maxOf(error.retryAfterMs, rateLimitBackoffs[rateLimitAttempt++]).coerceIn(1_000L, 60_000L)
                delay(waitMs)
            } else if (error.code in 500..599) {
                if (transientAttempt++ >= 3) throw error
                delay(transientDelayMs)
                transientDelayMs *= 2
            } else {
                throw error
            }
        } catch (error: IOException) {
            if (transientAttempt++ >= 3) throw error
            delay(transientDelayMs)
            transientDelayMs *= 2
        }
    }
}

private suspend fun sendEditorRequest(request: Request): String = suspendCancellableCoroutine { continuation ->
    val call = editorClient.newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
        override fun onResponse(call: Call, response: Response) {
            continuation.resumeWith(runCatching {
                response.use {
                    val source = requireNotNull(it.body).source()
                    if (!it.isSuccessful) {
                        val retryAfterMs = it.header("Retry-After")?.trim()?.toLongOrNull()
                            ?.let { sec -> (sec * 1000L).coerceIn(1_000L, 60_000L) } ?: 0L
                        val preview = runCatching {
                            source.request(16_384L)
                            val err = source.readUtf8()
                            Json.parseToJsonElement(err).jsonObject["error"]?.jsonObject
                                ?.let { e -> e["status"]?.jsonPrimitive?.contentOrNull ?: e["message"]?.jsonPrimitive?.contentOrNull }
                                .orEmpty()
                        }.getOrDefault("")
                        throw EditorHttpException(it.code, preview.take(120), retryAfterMs)
                    }
                    require(!source.request(2_097_153L))
                    source.readUtf8()
                }
            })
        }
    })
}
