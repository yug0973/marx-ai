package com.jarvis.assistant.voice

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.jarvis.assistant.AppContainer
import com.jarvis.assistant.agent.AssistantPhase
import com.jarvis.assistant.agent.SpeechSink
import com.jarvis.assistant.agent.tools.Origin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow

/**
 * Owns the microphone and speaker. One mic user at a time:
 *   idle → wake word (Porcupine) → detection → STT → agent → TTS (wake word re-armed for barge-in)
 *   → optional follow-up listen (confirmations / questions) → wake word.
 * Works without the foreground service too (push-to-talk while the app is open).
 */
class VoiceSessionManager(private val c: AppContainer) : SpeechSink {
    private val main = Handler(Looper.getMainLooper())
    private val stt = SpeechToText(c.app)
    private val groqVoice = GroqVoice(c.http) { c.secrets.get(com.jarvis.assistant.data.SecureStore.GROQ) }
    private val openAiVoice = OpenAiVoice(c.http) { c.secrets.get(com.jarvis.assistant.data.SecureStore.OPENAI) }
    private val deviceVoice = DeviceVoice(c.app)
    private val tts = TtsEngine(c.app, ::aiVoiceFor) { main.post { onSpeechDrained() } }

    init {
        // Load the on-device voice in the background so the first reply isn't delayed.
        if (aiVoiceFor(c.settings.current) === deviceVoice) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { deviceVoice.warmUp() }
        }
    }

    /** The AI voice the settings ask for, if its key is saved; null means the phone voice. */
    fun aiVoiceFor(s: com.jarvis.assistant.data.JarvisSettings): AiVoice? {
        val groq = c.secrets.has(com.jarvis.assistant.data.SecureStore.GROQ)
        val openai = c.secrets.has(com.jarvis.assistant.data.SecureStore.OPENAI)
        return when (s.voiceEngine) {
            "phone" -> null
            "device" -> deviceVoice
            "groq" -> groqVoice.takeIf { groq }
            "openai" -> openAiVoice.takeIf { openai }
            // Auto: the on-device neural voice. Works offline, has no usage limit, speaks English and Hindi.
            else -> deviceVoice
        }
    }

    /** AI voices that can be chosen in Settings (provider, whether its key is saved). */
    fun aiVoiceProviders(): List<Pair<AiVoice, Boolean>> = listOf(
        deviceVoice to true,
        groqVoice to c.secrets.has(com.jarvis.assistant.data.SecureStore.GROQ),
        openAiVoice to c.secrets.has(com.jarvis.assistant.data.SecureStore.OPENAI),
    )
    val aiVoiceStatus: StateFlow<String?> get() = tts.aiStatus
    fun previewAiVoice(provider: String, voiceId: String, sample: String) = main.post {
        val v = when (provider) { "openai" -> openAiVoice; "groq" -> groqVoice; else -> deviceVoice }
        tts.configure(c.settings.current); tts.previewAi(v, voiceId, sample)
    }
    private val beeper by lazy { runCatching { ToneGenerator(AudioManager.STREAM_SYSTEM, 35) }.getOrNull() }

    private var wakeWord: WakeWordEngine? = null
    private var lastInputWasVoice = false
    private var listenAfterSpeech = false
    private var inCall = false
    private var listening = false

    private val _level = MutableStateFlow(0f)
    /** 0..1 microphone level for the waveform. */
    val level: StateFlow<Float> = _level
    val speaking: StateFlow<Boolean> get() = tts.speaking

    fun attachWakeWord(engine: WakeWordEngine?) {
        main.post {
            wakeWord?.release(); wakeWord = engine; _wakeProblem.value = null
            if (engine != null && !listening && !inCall) { engine.start(); idlePhase() }
        }
    }

    private val _wakeProblem = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** Why "Hey Jarvis" is not running, if it should be. Shown on Home and in Settings. */
    val wakeProblem: kotlinx.coroutines.flow.StateFlow<String?> = _wakeProblem
    fun reportWakeWordProblem(message: String?) { _wakeProblem.value = message }

    fun onWakeWord() = main.post {
        // Ignore our own voice saying "Jarvis".
        if (tts.speaking.value && tts.currentSentence.contains("jarvis", ignoreCase = true)) return@post
        startListening(fromWakeWord = true)
    }

    /** Push-to-talk, wake word, tile, assist gesture, or follow-up. */
    fun startListening(fromWakeWord: Boolean = false) = main.post {
        if (inCall) return@post
        if (ContextCompat.checkSelfPermission(c.app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            c.agent.setPhase(AssistantPhase.Error("Microphone permission is needed. Grant it on the Permissions screen."))
            main.postDelayed({ idlePhase() }, 2500); return@post
        }
        // Barge-in: stop speaking and stop generating.
        if (tts.speaking.value || c.agent.phase.value is AssistantPhase.Thinking) { tts.stop(); c.agent.interrupt() }
        val sharedMic = wakeWord?.sharesRecognizer == true
        wakeWord?.stop()
        listening = true
        if (fromWakeWord) beeper?.startTone(ToneGenerator.TONE_PROP_ACK, 120)
        c.agent.setPhase(AssistantPhase.Listening())
        // The keyless wake word uses the same speech recognizer: give it a moment to let go of
        // the microphone, or the new session fails with "recognizer busy".
        if (sharedMic) main.postDelayed({ if (listening) beginStt() }, 350) else beginStt()
    }

    private fun beginStt() {
        stt.start(c.settings.current.language, c.settings.current.onDeviceStt, object : SpeechToText.Listener {
            override fun onPartial(text: String) = c.agent.setPhase(AssistantPhase.Listening(text))
            override fun onRms(level: Float) { _level.value = _level.value * 0.6f + level * 0.4f }
            override fun onFinal(text: String) {
                android.util.Log.i("JarvisVoice", "heard: $text")
                listening = false; _level.value = 0f
                lastInputWasVoice = true
                c.agent.submit(text, Origin.VOICE)
                rearmWakeWord()
            }
            override fun onError(message: String, noSpeech: Boolean) {
                android.util.Log.i("JarvisVoice", "speech error: $message (noSpeech=$noSpeech)")
                listening = false; _level.value = 0f
                if (!noSpeech) { c.agent.setPhase(AssistantPhase.Error(message)); main.postDelayed({ idlePhase() }, 2500) } else idlePhase()
                rearmWakeWord()
            }
        })
    }

    fun stopListening() = main.post { stt.stop() }


    fun cancelAll() = main.post {
        stt.cancel(); tts.stop(); listening = false; _level.value = 0f
        c.agent.interrupt(); rearmWakeWord()
    }

    /** Text typed in the Conversation screen. */
    fun submitTyped(text: String) {
        lastInputWasVoice = false
        main.post { tts.stop() }
        c.agent.submit(text, Origin.TEXT)
    }

    /** Spoken announcements that don't come from the agent (incoming calls). */
    fun announce(text: String, listenAfter: Boolean) = main.post {
        if (inCall && !listenAfter) return@post
        lastInputWasVoice = true
        if (wakeWord?.sharesRecognizer == true) wakeWord?.stop()
        tts.configure(c.settings.current)
        tts.speak(text)
        listenAfterSpeech = listenAfter
    }

    fun onCallStateChanged(state: Int) = main.post {
        when (state) {
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                // Release the mic during calls: privacy, and Android blocks capture anyway.
                inCall = true; stt.cancel(); tts.stop(); wakeWord?.stop(); listening = false; idlePhase()
            }
            TelephonyManager.CALL_STATE_IDLE -> { inCall = false; rearmWakeWord() }
            TelephonyManager.CALL_STATE_RINGING -> { /* announcement is handled by CallCoordinator */ }
        }
    }

    // ---- SpeechSink (called by the agent from a background thread) ----

    override fun onSentence(sentence: String) {
        val s = c.settings.current
        if (!lastInputWasVoice && !s.speakTypedReplies) return
        main.post {
            // The keyless wake word would hear JARVIS's own voice and fight it for audio focus:
            // pause it while speaking and start it again once speech ends.
            if (wakeWord?.sharesRecognizer == true) wakeWord?.stop()
            tts.configure(s)
            tts.speak(sentence)
            c.agent.setPhase(AssistantPhase.Speaking(sentence))
        }
    }

    override fun onTurnComplete(expectsReply: Boolean) {
        main.post {
            listenAfterSpeech = expectsReply && lastInputWasVoice && c.settings.current.followUpListening
            if (tts.isIdle) onSpeechDrained()
        }
    }

    private fun onSpeechDrained() {
        if (listening) return
        if (listenAfterSpeech && !inCall) {
            listenAfterSpeech = false
            main.postDelayed({ startListening() }, 250)
        } else { idlePhase(); rearmWakeWord() }
    }

    private fun rearmWakeWord() = main.post {
        val w = wakeWord ?: return@post
        if (listening || inCall) return@post
        if (w.sharesRecognizer && !tts.isIdle) return@post // re-armed when speech ends
        w.start()
    }

    private fun idlePhase() {
        val p = c.agent.phase.value
        if (p is AssistantPhase.AwaitingConfirmation || p is AssistantPhase.Thinking || p is AssistantPhase.Executing) return
        if (p is AssistantPhase.Speaking && !tts.isIdle) return
        c.agent.setPhase(if (wakeWord != null) AssistantPhase.WakeWordListening else AssistantPhase.Idle)
    }

    fun ttsVoices() = tts.voices(c.settings.current.language.ttsTag)
    val ttsEngine: String get() = tts.engineName
    fun previewVoice(name: String, sample: String) = main.post { tts.configure(c.settings.current); tts.preview(name, sample) }
}
