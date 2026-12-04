package com.jarvis.assistant.voice

import ai.picovoice.porcupine.PorcupineException
import ai.picovoice.porcupine.PorcupineManager
import android.content.Context
import android.util.Log

interface WakeWordEngine {
    fun start(): Boolean
    fun stop()
    fun release()
    /** True when the engine runs Android's speech recognizer, which can't share the mic with speech or STT. */
    val sharesRecognizer: Boolean get() = false
}

/**
 * On-device wake word with Picovoice Porcupine: audio never leaves the phone and nothing is
 * recorded; only a detection event is produced. Needs a custom "Hey Marx" model: Porcupine
 * has no built-in "Marx" keyword, so it is used only when `hey-marx_android.ppn` (made in
 * Picovoice Console) is in assets. Requires a free Picovoice AccessKey.
 */
class PorcupineWakeWord(
    private val context: Context,
    private val accessKey: String,
    private val sensitivity: Float,
    private val onDetected: () -> Unit,
    private val onError: (String) -> Unit,
) : WakeWordEngine {
    private var manager: PorcupineManager? = null
    private var running = false

    private fun build(): PorcupineManager {
        val b = PorcupineManager.Builder().setAccessKey(accessKey).setSensitivity(sensitivity.coerceIn(0.1f, 0.95f))
        b.setKeywordPath(CUSTOM_MODEL)
        b.setErrorCallback { e -> onError(e.message ?: "wake word error") }
        return b.build(context) { _ -> onDetected() }
    }

    override fun start(): Boolean {
        if (running) return true
        return try {
            if (manager == null) manager = build()
            manager!!.start(); running = true; true
        } catch (e: PorcupineException) {
            Log.w("WakeWord", "Porcupine start failed", e); onError(e.message ?: "Porcupine failed to start"); false
        }
    }

    override fun stop() {
        if (!running) return
        runCatching { manager?.stop() }; running = false
    }

    override fun release() {
        stop(); runCatching { manager?.delete() }; manager = null
    }

    companion object {
        const val CUSTOM_MODEL = "hey-marx_android.ppn"
        fun hasCustomModel(context: Context) = runCatching { context.assets.list("")?.contains(CUSTOM_MODEL) == true }.getOrDefault(false)
    }
}
