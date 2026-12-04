package com.jarvis.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Keyless wake word: keeps the phone's *on-device* speech recognizer running and fires when a
 * partial result contains "Jarvis". Used when no Picovoice key is set.
 *
 * Trade-offs, shown to the user in Settings: it uses noticeably more battery than Porcupine,
 * and it only runs when the phone offers on-device recognition (Android 12+ with offline
 * speech models), so microphone audio never streams to a server while JARVIS waits.
 */
class RecognizerWakeWord(
    private val context: Context,
    private val onDetected: () -> Unit,
    private val onError: (String) -> Unit,
) : WakeWordEngine {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var running = false
    private var failures = 0
    override val sharesRecognizer = true
    /** Restarts the recognizer if it goes quiet without calling back (seen after screen-off on some phones). */
    private val watchdog = Runnable {
        Log.d(TAG, "session ended silently, restarting")
        recognizer?.let { runCatching { it.destroy() } }; recognizer = null // its late errors are now stale
        restart(0)
    }

    override fun start(): Boolean {
        if (!isSupported(context)) {
            onError("This phone has no on-device speech recognition, so the keyless wake word can't run. Add a Picovoice key instead.")
            return false
        }
        if (running) return true
        running = true; failures = 0
        main.post { listen() }
        return true
    }

    /** Starts a session; reuses the current recognizer when [fresh] is false (saves ~0.5 s of binding). */
    private fun listen(fresh: Boolean = true) {
        if (!running || Build.VERSION.SDK_INT < 31) return
        val current = recognizer
        if (!fresh && current != null) {
            runCatching { current.startListening(intent()); kick(START_MS) }.onFailure { restart(400) }
            return
        }
        recognizer?.let { runCatching { it.destroy() } }
        val r = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }
            .getOrElse { Log.w(TAG, "create failed", it); restart(1500); return }
        recognizer = r
        // Segmented (continuous) sessions were tried: Google's on-device service still ends them
        // after a few seconds of silence, so plain sessions restarted back to back work best.
        val live = LIVE_MS
        r.setRecognitionListener(object : RecognitionListener {
            /** Callbacks from a recognizer that has already been replaced are ignored. */
            fun stale() = !running || recognizer !== r
            override fun onPartialResults(partial: Bundle?) { if (stale()) return; kick(live); check(partial) }
            override fun onResults(results: Bundle?) { if (stale()) return; if (!check(results)) restart(0, fresh = false) }
            override fun onSegmentResults(segmentResults: Bundle) { if (stale()) return; kick(live); check(segmentResults) }
            override fun onEndOfSegmentedSession() { if (stale()) return; Log.d(TAG, "segmented session ended"); restart(50) }
            override fun onError(error: Int) {
                if (stale()) return
                val fatal = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
                    error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                if (fatal) { running = false; onError("On-device recognition isn't available for English (error $error)."); return }
                val quiet = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                // Busy / client errors happen when another recognizer (JARVIS's own STT, Google
                // Assistant) just let go of the mic: retry quickly rather than backing off.
                val transient = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT ||
                    error == ERROR_SERVER_DISCONNECTED
                failures = if (quiet) 0 else failures + 1
                Log.d(TAG, "recognizer error $error (failures=$failures)")
                if (quiet) { restart(0, fresh = false); return }
                restart(when {
                    transient -> 400
                    else -> (300L * (1 shl failures.coerceAtMost(3))).coerceAtMost(2400)
                })
            }
            override fun onReadyForSpeech(params: Bundle?) { if (stale()) return; if (failures > 0) Log.i(TAG, "listening again"); failures = 0; kick(live) }
            override fun onBeginningOfSpeech() { if (!stale()) kick(live) }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { if (!stale()) kick(live) }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        runCatching { r.startListening(intent()); kick(START_MS) }.onFailure { Log.w(TAG, "start failed", it); restart(1500) }
    }

    private fun intent(): Intent {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS.toInt())
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS.toInt())
        if (Build.VERSION.SDK_INT >= 33) {
            // Tells the recognizer to expect the name, so "Jarvis" isn't heard as "service" or "Travis".
            intent.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, arrayListOf("Jarvis", "Hey Jarvis", "Hello Jarvis", "Ok Jarvis"))
        }
        return intent
    }

    /** (Re)arms the watchdog: [START_MS] until the session is ready, then [LIVE_MS] as a periodic refresh. */
    private fun kick(ms: Long) {
        main.removeCallbacks(watchdog)
        if (running) main.postDelayed(watchdog, ms)
    }

    private fun check(bundle: Bundle?): Boolean {
        if (!running) return false
        val heard = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
        if (heard.none { containsWakeWord(it) }) return false
        Log.i(TAG, "wake word heard: ${heard.firstOrNull()}")
        stop()
        onDetected()
        return true
    }

    private fun restart(delayMs: Long, fresh: Boolean = true) {
        if (!running) return
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ listen(fresh) }, delayMs)
    }

    override fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        recognizer?.let { r -> runCatching { r.cancel(); r.destroy() } }
        recognizer = null
    }

    override fun release() = stop()

    companion object {
        private const val TAG = "JarvisWake"
        /** A session that isn't ready by then is stuck. */
        private const val START_MS = 8_000L
        /**
         * Google's on-device recognizer closes the mic after about 5 s of silence *without calling
         * back* (seen on Samsung / Android 15), which used to leave the wake word deaf. A session
         * that has heard nothing for this long is replaced at once.
         */
        /**
         * How long a session keeps the mic open in silence. Must be an Int extra: Google's service
         * ignores a Long and falls back to about 5 s. Long sessions mean fewer restart gaps.
         */
        private const val SILENCE_MS = 15_000L
        /**
         * The service sometimes ends a quiet session after 5-10 s without calling back. A session
         * that has heard no speech for this long is replaced (about 0.5 s without the mic), so the
         * wake word is never deaf for longer than that. Speech resets the timer, so it never cuts
         * anyone off.
         */
        private const val LIVE_MS = 5_500L
        private const val ERROR_SERVER_DISCONNECTED = 11
        /** The name, and how recognizers commonly mis-hear it. */
        private val WAKE = Regex("""\b(jarvis|jarvish|jervis|jarvas|jarwis|jarviz|jarves|jarvees|jaarvis|jar vis)\b|जार्विस|जारविस|जरविस""", RegexOption.IGNORE_CASE)
        /** Near-misses that only count straight after a greeting, so ordinary speech doesn't trigger. */
        private val GREETED = Regex("""\b(hey|hello|hi|helo|hallo|ok|okay)\s+(travis|javis|jarvi|charvis|chavis|harvis)\b""", RegexOption.IGNORE_CASE)

        fun containsWakeWord(text: String) = WAKE.containsMatchIn(text) || GREETED.containsMatchIn(text)

        fun isSupported(context: Context) =
            Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    }
}
