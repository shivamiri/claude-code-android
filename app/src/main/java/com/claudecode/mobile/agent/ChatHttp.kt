package com.claudecode.mobile.agent

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.json.JSONObject
import java.io.IOException

/** Shared HTTP / SSE helpers for all API kinds. */
internal object ChatHttp {

    val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    /** String value that treats JSON null as "". */
    fun JSONObject.str(name: String): String = if (isNull(name)) "" else optString(name, "")

    fun Request.Builder.urlChecked(url: String): Request.Builder = try {
        url(url)
    } catch (e: IllegalArgumentException) {
        throw ChatApiException("Endpoint URL galat hai. Settings mein URL check karo.")
    }

    /** Sends the request. Throws [ChatApiException] for HTTP errors and [IOException] for network errors. */
    fun call(http: OkHttpClient, request: Request): Response {
        val response = http.newCall(request).execute()
        if (!response.isSuccessful) {
            val body = try {
                response.body?.string().orEmpty()
            } catch (e: Exception) {
                ""
            }
            val code = response.code
            val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
            response.close()
            throw ChatApiException(friendlyError(code, body), code, retryAfter)
        }
        return response
    }

    /** Reads text from a non-streaming JSON response body. */
    fun Response.jsonBody(): JSONObject {
        val text = use { it.body?.string().orEmpty() }
        return try {
            JSONObject(text)
        } catch (e: Exception) {
            throw ChatApiException("Server ne galat jawab bheja (JSON nahi tha).")
        }
    }

    /** Reads an SSE stream. Calls [onEvent] for every JSON `data:` payload. */
    fun readSse(body: ResponseBody, onEvent: (JSONObject) -> Unit) {
        val source = body.source()
        val data = StringBuilder()
        fun flush() {
            if (data.isEmpty()) return
            val payload = data.toString()
            data.clear()
            if (payload == "[DONE]") return
            val json = try {
                JSONObject(payload)
            } catch (e: Exception) {
                return
            }
            onEvent(json)
        }
        while (true) {
            val line = source.readUtf8Line() ?: break
            when {
                line.isEmpty() -> flush()
                line.startsWith("data:") -> {
                    val chunk = line.removePrefix("data:").trim()
                    if (chunk == "[DONE]") {
                        flush()
                    } else {
                        if (data.isNotEmpty()) data.append('\n')
                        data.append(chunk)
                    }
                }
                else -> Unit // "event:", "id:", comments
            }
        }
        flush()
    }

    fun friendlyError(code: Int, body: String): String {
        val apiMessage = extractMessage(body)
        if (!apiMessage.isNullOrBlank() && code == 400 && apiMessage.lowercase().contains("api key")) {
            return "API key galat hai ya band hai. Settings mein key check karo.\n$apiMessage"
        }
        val base = when (code) {
            400 -> "Request galat thi."
            401 -> "API key galat hai ya band hai. Settings mein key check karo."
            403 -> "Is key ko is model ka access nahi hai."
            404 -> "Model ya endpoint galat lagta hai. Settings mein check karo."
            413 -> "Chat bahut lambi ho gayi. New chat shuru karo."
            429 -> "Rate limit lag gaya. Thodi der baad try karo."
            500, 502, 503, 529 -> "Server abhi busy hai. Thodi der baad try karo."
            else -> "API error (HTTP $code)."
        }
        return if (!apiMessage.isNullOrBlank()) "$base\n$apiMessage" else base
    }

    private fun extractMessage(body: String): String? {
        return try {
            val json = JSONObject(body)
            when (val error = json.opt("error")) {
                is JSONObject -> error.str("message").ifBlank { null }
                is String -> error.ifBlank { null }
                else -> json.str("message").ifBlank { null }
            }
        } catch (e: Exception) {
            null
        }
    }
}
