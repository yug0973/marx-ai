package com.jarvis.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.jarvis.assistant.data.VoiceLanguage

/**
 * Android SpeechRecognizer wrapper. Prefers the on-device recognizer (private, low latency)
 * and falls back to the default (network) recognizer if the language isn't available on device.
 * The recognizer's own end-of-speech detection is the voice-activity detector. Main thread only.
 */
class SpeechToText(private val context: Context) {
    interface Listener {
        fun onReady() {}
        fun onPartial(text: String) {}
        fun onRms(level: Float) {}
        fun onFinal(text: String)
        fun onError(message: String, noSpeech: Boolean)
    }

    private var recognizer: SpeechRecognizer? = null
    private var triedFallback = false
    private var retriedBusy = false
    private var clientRetries = 0
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun isAvailable() = SpeechRecognizer.isRecognitionAvailable(context)

    fun start(language: VoiceLanguage, preferOnDevice: Boolean, listener: Listener) {
        cancel()
        triedFallback = false; retriedBusy = false; clientRetries = 0
        val session = ++sessions
        if (!preferOnDevice || !onDeviceAvailable()) { begin(language, false, listener); return }
        onDeviceInstalled[language.sttTag]?.let { begin(language, it, listener); return }
        // An on-device recognizer without the language pack listens but never returns words
        // (seen with en-IN on Samsung): check first, and use the standard recognizer if it's missing.
        checkOnDevice(language) { installed -> if (session == sessions) begin(language, installed, listener) }
    }

    private var sessions = 0
    /** Per language tag: whether the on-device model is installed (null = not checked yet). */
    private val onDeviceInstalled = HashMap<String, Boolean>()

    private fun checkOnDevice(language: VoiceLanguage, then: (Boolean) -> Unit) {
        val tag = language.sttTag
        if (Build.VERSION.SDK_INT < 33) { then(true); return }
        val checker = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull() ?: run { then(false); return }
        var answered = false
        fun answer(installed: Boolean) = main.post {
            if (answered) return@post
            answered = true; onDeviceInstalled[tag] = installed
            Log.i(TAG, "on-device model for $tag installed=$installed")
            if (!installed) runCatching { checker.triggerModelDownload(intent(language)) } // ready for next time
            main.postDelayed({ runCatching { checker.destroy() } }, 2000)
            then(installed)
        }
        runCatching {
            checker.checkRecognitionSupport(intent(language), java.util.concurrent.Executors.newSingleThreadExecutor(),
                object : android.speech.RecognitionSupportCallback {
                    override fun onSupportResult(support: android.speech.RecognitionSupport) {
                        answer(support.installedOnDeviceLanguages.any { it.equals(tag, true) })
                    }
                    override fun onError(error: Int) { answer(false) }
                })
        }.onFailure { answer(false) }
        main.postDelayed({ answer(false) }, 1500) // no answer: don't keep the user waiting
    }

    private fun onDeviceAvailable() = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    private fun begin(language: VoiceLanguage, onDevice: Boolean, listener: Listener) {
        val r = if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        // Every session must end in exactly one onFinal/onError, or JARVIS waits forever and never
        // re-arms "Hey Jarvis". Some recognizers (Google's on-device one on Samsung) close the mic
        // without calling back, so a watchdog ends the session itself, using what was heard so far.
        var done = false
        var lastPartial = ""
        lateinit var watchdog: Runnable
        lateinit var endUtterance: Runnable
        fun finish(block: () -> Unit) {
            if (done || recognizer !== r) return
            done = true; main.removeCallbacks(watchdog); main.removeCallbacks(endUtterance); block()
        }
        watchdog = Runnable {
            Log.i(TAG, "recognizer went quiet; ending session (heard so far: '$lastPartial')")
            finish {
                runCatching { r.cancel(); r.destroy() }; recognizer = null
                if (lastPartial.isNotBlank()) listener.onFinal(lastPartial) else listener.onError("I didn't catch that.", true)
            }
        }
        fun arm(ms: Long) { main.removeCallbacks(watchdog); if (!done) main.postDelayed(watchdog, ms) }
        // JARVIS decides when the sentence is over (the recognizer's own silence setting also
        // delays the start on this phone): ask for the final result, then fall back to the partial.
        endUtterance = Runnable { if (!done) { runCatching { r.stopListening() }; arm(FINAL_WAIT_MS) } }
        fun heardSpeech() { main.removeCallbacks(endUtterance); main.removeCallbacks(watchdog); if (!done) main.postDelayed(endUtterance, END_OF_SPEECH_MS) }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = listener.onReady()
            override fun onBeginningOfSpeech() = arm(NO_SPEECH_MS)
            override fun onRmsChanged(rmsdB: Float) = listener.onRms(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { if (lastPartial.isNotBlank()) heardSpeech() }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                if (done) return
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let {
                    lastPartial = it; listener.onPartial(it); heardSpeech()
                }
            }
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().ifBlank { lastPartial }
                finish { if (text.isBlank()) listener.onError("I didn't catch that.", true) else listener.onFinal(text) }
            }
            override fun onError(error: Int) {
                if (done || recognizer !== r) return
                Log.i(TAG, "recognizer error $error")
                val languageProblem = Build.VERSION.SDK_INT >= 31 &&
                    (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
                // 5 (client) and 11 (server disconnected): a previous session was still closing.
                if ((error == SpeechRecognizer.ERROR_CLIENT || error == ERROR_SERVER_DISCONNECTED) && clientRetries < 2 && lastPartial.isBlank()) {
                    // Usually a previous session still closing: start again shortly, same recognizer type.
                    done = true; main.removeCallbacks(watchdog); main.removeCallbacks(endUtterance)
                    clientRetries++; runCatching { r.destroy() }
                    main.postDelayed({ if (recognizer === r) begin(language, onDevice, listener) }, 600); return
                }
                if (onDevice && !triedFallback && (languageProblem || error == SpeechRecognizer.ERROR_CLIENT)) {
                    done = true; main.removeCallbacks(watchdog)
                    triedFallback = true; r.destroy(); begin(language, false, listener); return
                }
                if (!retriedBusy && (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_AUDIO)) {
                    // The mic may still be in use by the wake word for a moment: try once more.
                    done = true; main.removeCallbacks(watchdog)
                    retriedBusy = true; runCatching { r.destroy() }
                    main.postDelayed({ if (recognizer === r) begin(language, onDevice, listener) }, 400); return
                }
                if (lastPartial.isNotBlank() && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                    finish { listener.onFinal(lastPartial) }; return
                }
                if (lastPartial.isNotBlank() && error == ERROR_SERVER_DISCONNECTED) { finish { listener.onFinal(lastPartial) }; return }
                // A dropped connection with nothing heard is a quiet end, not something to show the user.
                val noSpeech = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                    error == ERROR_SERVER_DISCONNECTED
                finish { listener.onError(describe(error), noSpeech) }
            }
        })
        arm(NO_SPEECH_MS)
        runCatching { r.startListening(intent(language)) }.onFailure { e ->
            finish { listener.onError("Speech recognition couldn't start (${e.message}).", false) }
        }
    }

    private fun intent(language: VoiceLanguage) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.sttTag)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        // Int, not Long: Google's on-device service ignores a Long here and then ends the session
        // after ~5 s without calling back. It also uses this as the wait before speech starts, so
        // it is long; the end of the sentence is detected by JARVIS (END_OF_SPEECH_MS).
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 8000)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        if (language == com.jarvis.assistant.data.VoiceLanguage.HINGLISH && Build.VERSION.SDK_INT >= 34) {
            // Code-switching between English and Hindi mid-utterance, where the recognizer supports it.
            putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
            putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, arrayListOf("en-IN", "hi-IN"))
        }
    }

    fun stop() { recognizer?.stopListening() }

    fun cancel() {
        sessions++
        main.removeCallbacksAndMessages(null)
        recognizer?.let { runCatching { it.cancel(); it.destroy() } }
        recognizer = null
    }

    private fun describe(e: Int) = when (e) {
        SpeechRecognizer.ERROR_AUDIO -> "The microphone is busy."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition needs a connection for this language."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is missing."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy."
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, ERROR_SERVER_DISCONNECTED -> "I didn't catch that."
        else -> "Speech recognition error ($e)."
    }

    private companion object {
        const val TAG = "JarvisStt"
        const val ERROR_SERVER_DISCONNECTED = 11
        /** No speech at all by then: give up. */
        const val NO_SPEECH_MS = 8_000L
        /** No new words for this long: the sentence is over. */
        const val END_OF_SPEECH_MS = 1_300L
        /** After asking for the final result, how long to wait before using the last partial. */
        const val FINAL_WAIT_MS = 1_500L
    }
}
