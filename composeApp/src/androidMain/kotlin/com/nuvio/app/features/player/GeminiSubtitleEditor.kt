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

internal suspend fun SubtitleEditor.translate(
    key: String,
    send: (suspend (Request) -> String)? = null,
    progress: suspend (Int) -> Unit,
): String {
    val lines = mutableListOf<String>()
    for (start in timeline.indices step 80) {
        currentCoroutineContext().ensureActive()
        val range = start until minOf(start + 80, timeline.size)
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
        val candidate = Json.parseToJsonElement(send?.invoke(request) ?: sendEditorRequest(request)).jsonObject
            .getValue("candidates").jsonArray.first().jsonObject
        require(candidate.getValue("finishReason").jsonPrimitive.content == "STOP")
        val text = candidate.getValue("content").jsonObject.getValue("parts").jsonArray
            .filterNot { it.jsonObject["thought"]?.jsonPrimitive?.booleanOrNull == true }
            .joinToString("") { it.jsonObject.getValue("text").jsonPrimitive.content }
        lines.addAll(validated(range, text))
        progress(lines.size)
    }
    return render(lines)
}

private suspend fun sendEditorRequest(request: Request): String = suspendCancellableCoroutine { continuation ->
    val call = editorClient.newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
        override fun onResponse(call: Call, response: Response) {
            continuation.resumeWith(runCatching {
                response.use {
                    check(it.isSuccessful)
                    val source = requireNotNull(it.body).source()
                    require(!source.request(512001L))
                    source.readUtf8()
                }
            })
        }
    })
}
