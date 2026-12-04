package com.jarvis.assistant.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.coroutines.coroutineContext

/**
 * Minimal Server-Sent-Events reader over OkHttp. Calls [onEvent] with (eventName, data)
 * for every event. Cancelling the coroutine cancels the HTTP call (barge-in support).
 */
suspend fun OkHttpClient.streamSse(request: Request, onEvent: (String?, String) -> Unit) = withContext(Dispatchers.IO) {
    val call: Call = newCall(request)
    val job = coroutineContext[kotlinx.coroutines.Job]
    val handle = job?.invokeOnCompletion { if (it != null) call.cancel() }
    try {
        call.execute().use { resp ->
            if (!resp.isSuccessful) {
                val body = resp.body?.string()?.take(600).orEmpty()
                throw LlmException(
                    "HTTP ${resp.code}: $body", retryable = resp.code == 429 || resp.code >= 500,
                    httpCode = resp.code, retryAfterSec = resp.header("retry-after")?.toDoubleOrNull(),
                )
            }
            val source = resp.body?.source() ?: throw LlmException("Empty response body")
            var event: String? = null
            val data = StringBuilder()
            while (true) {
                coroutineContext.ensureActive()
                val line = source.readUtf8Line() ?: break
                when {
                    line.isEmpty() -> {
                        if (data.isNotEmpty()) onEvent(event, data.toString())
                        event = null; data.setLength(0)
                    }
                    line.startsWith(":") -> Unit
                    line.startsWith("event:") -> event = line.substring(6).trim()
                    line.startsWith("data:") -> {
                        if (data.isNotEmpty()) data.append('\n')
                        data.append(line.substring(5).trimStart())
                    }
                }
            }
            if (data.isNotEmpty()) onEvent(event, data.toString())
        }
    } finally {
        handle?.dispose()
    }
}
