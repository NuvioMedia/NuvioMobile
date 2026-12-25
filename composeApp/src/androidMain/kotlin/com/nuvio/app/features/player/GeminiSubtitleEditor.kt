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

private class EditorHttpException(val code: Int) : IOException("Gemini HTTP $code")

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
        val candidate = Json.parseToJsonElement(raw).jsonObject
            .getValue("candidates").jsonArray.first().jsonObject
        val finishReason = candidate.getValue("finishReason").jsonPrimitive.content
        val batchLines = runCatching {
            require(finishReason == "STOP")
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
                if (range.count() > 10 && (finishReason == "MAX_TOKENS" || error is IllegalArgumentException)) {
                    val mid = range.first + range.count() / 2
                    translateRange(range.first until mid)
                    translateRange(mid..range.last)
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

private suspend fun sendEditorRequestWithRetry(request: Request): String {
    var delayMs = 1_500L
    repeat(3) { attempt ->
        try {
            return sendEditorRequest(request)
        } catch (error: CancellationException) {
            throw error
        } catch (error: EditorHttpException) {
            if (error.code != 429 && error.code !in 500..599) throw error
            if (attempt == 2) throw error
        } catch (error: IOException) {
            if (attempt == 2) throw error
        }
        delay(delayMs)
        delayMs *= 2
    }
    return sendEditorRequest(request)
}

private suspend fun sendEditorRequest(request: Request): String = suspendCancellableCoroutine { continuation ->
    val call = editorClient.newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
        override fun onResponse(call: Call, response: Response) {
            continuation.resumeWith(runCatching {
                response.use {
                    if (!it.isSuccessful) throw EditorHttpException(it.code)
                    val source = requireNotNull(it.body).source()
                    require(!source.request(512001L))
                    source.readUtf8()
                }
            })
        }
    })
}
