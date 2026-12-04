package com.jarvis.assistant.voice

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** A neural voice served by an AI provider. Returns WAV audio for one chunk of text. */
interface AiVoice {
    val id: String
    val displayName: String
    /** Longest text one request accepts. */
    val maxChars: Int
    /** Whether this voice can speak Hindi (Devanagari) text. */
    val speaksHindi: Boolean
    val voices: List<AiVoiceOption>
    /** Over the network (requests are batched and rate-limited) rather than on the phone. */
    val remote: Boolean get() = true
    suspend fun synthesize(text: String, voice: String): ByteArray
}

data class AiVoiceOption(val id: String, val label: String, val male: Boolean)

/** Why a request failed, so the caller knows how long to fall back to the phone voice. */
class AiVoiceException(message: String, val httpCode: Int? = null, val retryAfterSec: Double? = null) : IOException(message)

private val JSON = "application/json".toMediaType()

private suspend fun postForAudio(http: OkHttpClient, url: String, key: String, body: String): ByteArray = withContext(Dispatchers.IO) {
    val req = Request.Builder().url(url)
        .header("Authorization", "Bearer $key")
        .post(body.toRequestBody(JSON))
        .build()
    http.newCall(req).execute().use { r ->
        if (!r.isSuccessful) {
            val retry = r.header("retry-after")?.toDoubleOrNull()
            val detail = runCatching { r.body?.string()?.take(300) }.getOrNull().orEmpty()
            throw AiVoiceException("HTTP ${r.code}: $detail", r.code, retry)
        }
        val bytes = r.body?.bytes() ?: throw AiVoiceException("empty audio")
        if (bytes.size < 64) throw AiVoiceException("audio too short")
        bytes
    }
}

/**
 * Groq's Orpheus voices (English only, 200 characters a request). Uses the Groq key the user
 * already saved for the chat model. Free tier limits are low (about 10 requests a minute and a
 * small daily allowance), so [TtsEngine] joins sentences into as few requests as it can and
 * switches to the phone voice when Groq says the limit is reached.
 */
class GroqVoice(private val http: OkHttpClient, private val apiKey: () -> String?) : AiVoice {
    override val id = "groq"
    override val displayName = "Groq Orpheus"
    override val maxChars = 200
    override val speaksHindi = false
    override val voices = listOf(
        AiVoiceOption("troy", "Troy · deep, calm", true),
        AiVoiceOption("daniel", "Daniel · clear, steady", true),
        AiVoiceOption("austin", "Austin · warm, casual", true),
        AiVoiceOption("hannah", "Hannah", false),
        AiVoiceOption("diana", "Diana", false),
        AiVoiceOption("autumn", "Autumn", false),
    )

    override suspend fun synthesize(text: String, voice: String): ByteArray {
        val key = apiKey() ?: throw AiVoiceException("no Groq key")
        val body = buildJsonObject {
            put("model", "canopylabs/orpheus-v1-english")
            put("voice", voice.ifBlank { "troy" })
            put("input", text.take(maxChars))
            put("response_format", "wav")
        }.toString()
        return postForAudio(http, "https://api.groq.com/openai/v1/audio/speech", key, body)
    }
}

/** OpenAI's speech model. Speaks Hindi as well as English, and allows long inputs. */
class OpenAiVoice(private val http: OkHttpClient, private val apiKey: () -> String?) : AiVoice {
    override val id = "openai"
    override val displayName = "OpenAI"
    override val maxChars = 1500
    override val speaksHindi = true
    override val voices = listOf(
        AiVoiceOption("onyx", "Onyx · deep", true),
        AiVoiceOption("ash", "Ash · clear", true),
        AiVoiceOption("echo", "Echo · even", true),
        AiVoiceOption("verse", "Verse · expressive", true),
        AiVoiceOption("sage", "Sage", false),
        AiVoiceOption("nova", "Nova", false),
    )

    override suspend fun synthesize(text: String, voice: String): ByteArray {
        val key = apiKey() ?: throw AiVoiceException("no OpenAI key")
        val body = buildJsonObject {
            put("model", "gpt-4o-mini-tts")
            put("voice", voice.ifBlank { "onyx" })
            put("input", text.take(maxChars))
            put("instructions", "Speak like a composed, confident personal assistant: natural pace, warm and clear, not theatrical.")
            put("response_format", "wav")
        }.toString()
        return postForAudio(http, "https://api.openai.com/v1/audio/speech", key, body)
    }
}

/** 16-bit PCM WAV parsed for AudioTrack. Tolerates streamed headers whose sizes are left unset. */
data class Pcm(val sampleRate: Int, val channels: Int, val data: ByteArray, val offset: Int, val length: Int)

object Wav {
    fun parse(b: ByteArray): Pcm? {
        if (b.size < 44 || String(b, 0, 4, Charsets.US_ASCII) != "RIFF" || String(b, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        var p = 12
        var rate = 0; var ch = 0; var bits = 0
        while (p + 8 <= b.size) {
            val tag = String(b, p, 4, Charsets.US_ASCII)
            val size = le32(b, p + 4)
            val body = p + 8
            if (tag == "fmt ") {
                ch = le16(b, body + 2); rate = le32(b, body + 4); bits = le16(b, body + 14)
            } else if (tag == "data") {
                if (rate <= 0 || ch <= 0 || bits != 16) return null
                val avail = b.size - body
                val len = if (size <= 0 || size > avail) avail else size
                return Pcm(rate, ch, b, body, len - len % (2 * ch))
            }
            if (size < 0 || body + size > b.size) return null
            p = body + size + (size and 1)
        }
        return null
    }

    private fun le16(b: ByteArray, i: Int) = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8)
    private fun le32(b: ByteArray, i: Int) = le16(b, i) or (le16(b, i + 2) shl 16)
}
