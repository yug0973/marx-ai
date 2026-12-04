package com.jarvis.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.jarvis.assistant.data.JarvisSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

/** A phone voice as shown in Settings. */
data class VoiceOption(val name: String, val label: String, val male: Boolean, val needsNetwork: Boolean)

/**
 * Speaks JARVIS's replies sentence by sentence, so speech starts while the model is still writing.
 *
 * Two voices:
 *  - An AI voice ([AiVoice], e.g. Groq Orpheus) when one is chosen and its key is saved. Sentences
 *    are joined into as few requests as the provider allows, the next chunk is generated while the
 *    current one plays, and audio plays in order through AudioTrack.
 *  - The phone's own engine (Google's when installed, since OEM engines often have only female
 *    voices). Used when no AI voice is set, for text the AI voice can't speak (Hindi on Orpheus),
 *    and for a while after the AI voice fails or runs out of free quota, so JARVIS never goes quiet.
 */
class TtsEngine(
    context: Context,
    private val aiVoiceFor: (JarvisSettings) -> AiVoice?,
    private val onQueueDrained: () -> Unit,
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
    /** Sentences accepted by [speak] and not yet finished playing. */
    private val pending = AtomicInteger(0)
    @Volatile private var ready = false
    private val backlog = mutableListOf<String>()
    @Volatile private var settings: JarvisSettings? = null
    @Volatile private var applied: JarvisSettings? = null

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking
    @Volatile var currentSentence: String = ""
        private set

    private val _aiStatus = MutableStateFlow<String?>(null)
    /** Why the AI voice isn't being used right now, if it should be. Shown in Settings. */
    val aiStatus: StateFlow<String?> = _aiStatus

    /** The phone engine in use, for display ("Google" / "System default"). */
    val engineName: String

    private val tts: TextToSpeech

    // ---- AI voice pipeline ----
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var texts = Channel<String>(Channel.UNLIMITED)
    private var clips = Channel<Clip>(1) // one chunk generated ahead of the one playing
    private var synthJob: Job? = null
    private var playJob: Job? = null
    /** Sentences currently inside the pipeline; while > 0 every sentence goes through it to keep order. */
    private val inPipeline = AtomicInteger(0)
    @Volatile private var aiPausedUntil = 0L
    @Volatile private var track: AudioTrack? = null
    private val phoneWaits = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    private sealed class Clip(val text: String, val count: Int) {
        class Audio(text: String, count: Int, val pcm: Pcm) : Clip(text, count)
        class Phone(text: String, count: Int) : Clip(text, count)
    }

    init {
        val google = runCatching { context.packageManager.getPackageInfo(GOOGLE_TTS, 0); true }.getOrDefault(false)
        engineName = if (google) "Google" else "System default"
        val listener = TextToSpeech.OnInitListener { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                settings?.let { apply(it) }
                logVoices()
                synchronized(backlog) { backlog.forEach { speak(it) }; backlog.clear() }
            }
        }
        tts = if (google) TextToSpeech(context, listener, GOOGLE_TTS) else TextToSpeech(context, listener)
        tts.setAudioAttributes(attrs)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) { _speaking.value = true; currentSentence = id.substringAfter('|') }
            override fun onDone(id: String) = utteranceEnded(id)
            @Deprecated("Deprecated in Java") override fun onError(id: String) = utteranceEnded(id)
            override fun onStop(id: String, interrupted: Boolean) = utteranceEnded(id)
        })
    }

    private fun utteranceEnded(id: String) {
        if (id.startsWith(PIPE)) phoneWaits.remove(id)?.complete(Unit) else finished(1)
    }

    private fun finished(n: Int) {
        if (n <= 0) return
        if (pending.addAndGet(-n) <= 0) {
            pending.set(0); _speaking.value = false; currentSentence = ""
            audio.abandonAudioFocusRequest(focus)
            onQueueDrained()
        }
    }

    /** Remembers [s] and applies it now, or as soon as the engine finishes starting. */
    fun configure(s: JarvisSettings) {
        settings = s
        if (ready) apply(s)
    }

    private fun apply(s: JarvisSettings) {
        val prev = applied
        // Re-applying language and voice for every sentence makes some engines reload and stutter.
        if (prev != null && prev.language == s.language && prev.speechRate == s.speechRate && prev.pitch == s.pitch && prev.ttsVoice == s.ttsVoice) return
        applied = s
        tts.language = Locale.forLanguageTag(s.language.ttsTag)
        tts.setSpeechRate(s.speechRate.coerceIn(0.5f, 2f))
        tts.setPitch(s.pitch.coerceIn(0.5f, 2f))
        val all = tts.voices.orEmpty()
        val chosen = all.firstOrNull { it.name == s.ttsVoice } ?: defaultVoice(all, s.language.ttsTag)
        chosen?.let { tts.voice = it }
    }

    /** Male voice for the language if one exists (installed before network), else whatever the engine picks. */
    private fun defaultVoice(all: Collection<Voice>, tag: String): Voice? {
        val inLang = all.filter { matches(it, tag) }
        return inLang.filter { isMale(it.name) }.minByOrNull { if (it.isNetworkConnectionRequired) 1 else 0 }
    }

    fun voices(tag: String): List<VoiceOption> = runCatching {
        tts.voices.orEmpty().filter { matches(it, tag) }
            .map { VoiceOption(it.name, label(it), isMale(it.name), it.isNetworkConnectionRequired) }
            .sortedWith(compareBy({ !it.male }, { it.needsNetwork }, { it.name }))
    }.getOrDefault(emptyList())

    /** Speaks a short sample in phone voice [voiceName] without changing the saved choice. */
    fun preview(voiceName: String, text: String) {
        if (!ready) return
        stop()
        val v = tts.voices.orEmpty().firstOrNull { it.name == voiceName } ?: return
        tts.voice = v
        applied = null
        pending.incrementAndGet()
        tts.speak(text, TextToSpeech.QUEUE_ADD, Bundle(), "${System.nanoTime()}|$text") // voice is captured here
        settings?.let { apply(it) } // back to the saved voice for later replies
    }

    /** Speaks a sample in an AI voice. Reports a failure through [aiStatus]. */
    fun previewAi(voice: AiVoice, voiceId: String, text: String) {
        stop()
        pending.incrementAndGet()
        audio.requestAudioFocus(focus)
        scope.launch {
            try {
                val pcm = Wav.parse(voice.synthesize(text, voiceId)) ?: throw AiVoiceException("unreadable audio")
                _aiStatus.value = null
                playPcm(pcm, text)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "preview failed", e)
                _aiStatus.value = "${voice.displayName} voice failed: ${describe(e)}"
            } finally {
                withContext(Dispatchers.Main) { finished(1) }
            }
        }.also { playJob = it }
    }

    fun speak(sentence: String) {
        val s = settings
        val ai = s?.let(aiVoiceFor)
        val clean = clean(sentence, forAi = ai != null)
        if (clean.isEmpty()) return
        if (ai != null || inPipeline.get() > 0) {
            if (pending.getAndIncrement() == 0) audio.requestAudioFocus(focus)
            inPipeline.incrementAndGet()
            ensurePipeline()
            texts.trySend(clean)
            return
        }
        if (!ready) { synchronized(backlog) { backlog += clean }; return }
        if (pending.getAndIncrement() == 0) audio.requestAudioFocus(focus)
        tts.speak(clean, TextToSpeech.QUEUE_ADD, Bundle(), "${System.nanoTime()}|$clean")
    }

    private fun ensurePipeline() {
        if (synthJob?.isActive == true && playJob?.isActive == true) return
        texts = Channel(Channel.UNLIMITED); clips = Channel(1)
        val inText = texts; val out = clips
        synthJob = scope.launch { synthesizeLoop(inText, out) }
        playJob = scope.launch { for (clip in out) playClip(clip) }
    }

    /** Joins queued sentences into chunks the AI voice accepts and turns each into audio (or a phone-voice fallback). */
    private suspend fun synthesizeLoop(inText: Channel<String>, out: Channel<Clip>) {
        var held: String? = null
        while (coroutineContext.isActive) {
            val first = held ?: inText.receiveCatching().getOrNull() ?: return
            held = null
            val s = settings
            val ai = s?.let(aiVoiceFor)
            val limit = (ai?.maxChars ?: 400) - 5
            val chunk = StringBuilder(first); var count = 1
            // On-device: speak each sentence as soon as it's ready; joining only delays the first words.
            if (ai != null && !ai.remote) {
                split(first, limit).let { pieces -> pieces.forEachIndexed { i, p -> out.send(render(p, if (i == pieces.lastIndex) 1 else 0, ai, s)) } }
                continue
            }
            // The model streams sentences a moment apart: wait briefly for the next one so short
            // sentences share a request (Groq's free tier allows about 10 a minute).
            while (true) {
                val next = inText.tryReceive().getOrNull()
                    ?: (if (ai != null && ai.remote && chunk.length < 120) withTimeoutOrNull(350) { inText.receiveCatching().getOrNull() } else null)
                    ?: break
                if (chunk.length + 1 + next.length > limit) { held = next; break }
                chunk.append(' ').append(next); count++
            }
            val pieces = split(chunk.toString(), limit)
            pieces.forEachIndexed { i, piece ->
                val n = if (i == pieces.lastIndex) count else 0
                out.send(render(piece, n, ai, s))
            }
        }
    }

    private suspend fun render(text: String, count: Int, ai: AiVoice?, s: JarvisSettings?): Clip {
        val usable = ai != null && System.currentTimeMillis() >= aiPausedUntil && (ai.speaksHindi || !DEVANAGARI.containsMatchIn(text))
        if (!usable) return Clip.Phone(text, count)
        return try {
            val wav = ai!!.synthesize(text, voiceIdFor(ai, s))
            val pcm = Wav.parse(wav) ?: throw AiVoiceException("unreadable audio")
            if (_aiStatus.value != null) _aiStatus.value = null
            Clip.Audio(text, count, pcm)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            onAiFailure(ai!!, e)
            Clip.Phone(text, count)
        }
    }

    private fun voiceIdFor(ai: AiVoice, s: JarvisSettings?): String =
        s?.aiVoice?.takeIf { id -> ai.voices.any { it.id == id } } ?: ai.voices.first().id

    private fun onAiFailure(ai: AiVoice, e: Exception) {
        val code = (e as? AiVoiceException)?.httpCode
        val msg = e.message.orEmpty()
        val retry = (e as? AiVoiceException)?.retryAfterSec
        val daily = msg.contains("per day", true) || msg.contains("TPD") || msg.contains("RPD")
        val pauseSec = when {
            code == 429 && daily -> maxOf(retry ?: 0.0, 3600.0)
            code == 429 -> (retry ?: 30.0).coerceIn(10.0, 3600.0)
            code == 401 || code == 403 -> 600.0
            code == 400 && msg.contains("terms", true) -> 3600.0
            else -> 20.0 // network trouble: try again soon
        }
        aiPausedUntil = System.currentTimeMillis() + (pauseSec * 1000).toLong()
        val until = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(aiPausedUntil))
        _aiStatus.value = "Using the phone voice until $until: ${ai.displayName} ${describe(e)}"
        Log.w(TAG, "AI voice failed (code=$code, pause=${pauseSec}s): $msg")
    }

    private fun describe(e: Exception): String {
        val x = e as? AiVoiceException
        val msg = e.message.orEmpty()
        return when {
            x?.httpCode == 429 -> "free voice limit reached."
            x?.httpCode == 401 || x?.httpCode == 403 -> "rejected the API key."
            x?.httpCode == 400 && msg.contains("terms", true) -> "needs its terms accepted once in the Groq console (Playground → Orpheus)."
            x?.httpCode != null -> "error ${x.httpCode}."
            else -> "couldn't be reached."
        }
    }

    private suspend fun playClip(clip: Clip) {
        try {
            when (clip) {
                is Clip.Audio -> playPcm(clip.pcm, clip.text)
                is Clip.Phone -> speakOnPhoneAndWait(clip.text)
            }
        } finally {
            // After a barge-in stop() has already reset the counters.
            if (clip.count > 0 && kotlinx.coroutines.currentCoroutineContext().isActive) {
                inPipeline.addAndGet(-clip.count)
                withContext(Dispatchers.Main) { finished(clip.count) }
            }
        }
    }

    private suspend fun playPcm(p: Pcm, text: String) = withContext(Dispatchers.IO) {
        val mask = if (p.channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val min = AudioTrack.getMinBufferSize(p.sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4096)
        val t = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(p.sampleRate).setChannelMask(mask).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(min * 4)
            .build()
        track = t
        try {
            val rate = settings?.speechRate ?: 1f
            if (rate != 1f) runCatching { t.playbackParams = PlaybackParams().setSpeed(rate.coerceIn(0.6f, 1.6f)) }
            currentSentence = text; _speaking.value = true
            t.play()
            var off = p.offset
            val end = p.offset + p.length
            while (off < end) {
                ensureActive()
                val w = t.write(p.data, off, minOf(min, end - off))
                if (w <= 0) break
                off += w
            }
            val frames = p.length / (2 * p.channels)
            var stuck = 0; var last = -1
            while (isActive && t.playbackHeadPosition < frames && stuck < 40) {
                delay(20)
                val pos = t.playbackHeadPosition
                if (pos == last) stuck++ else { stuck = 0; last = pos }
            }
        } finally {
            runCatching { t.pause(); t.flush(); t.stop() }
            t.release()
            if (track === t) track = null
        }
    }

    private suspend fun speakOnPhoneAndWait(text: String) {
        withTimeoutOrNull(3000) { while (!ready) delay(50) } ?: return
        settings?.let { s -> withContext(Dispatchers.Main) { apply(s) } }
        val id = "$PIPE${System.nanoTime()}|$text"
        val done = CompletableDeferred<Unit>()
        phoneWaits[id] = done
        try {
            tts.speak(text, TextToSpeech.QUEUE_ADD, Bundle(), id)
            withTimeoutOrNull(15_000L + text.length * 150L) { done.await() }
        } finally {
            phoneWaits.remove(id)
        }
    }

    /** Barge-in: stops speech at once and drops everything queued. */
    fun stop() {
        synchronized(backlog) { backlog.clear() }
        synthJob?.cancel(); playJob?.cancel()
        texts.close(); clips.close()
        track?.let { runCatching { it.pause(); it.flush() } }
        phoneWaits.values.forEach { it.complete(Unit) }; phoneWaits.clear()
        inPipeline.set(0)
        if (pending.get() > 0) tts.stop()
        pending.set(0); _speaking.value = false; currentSentence = ""
        audio.abandonAudioFocusRequest(focus)
    }

    val isIdle: Boolean get() = pending.get() == 0

    fun shutdown() { stop(); scope.cancel(); tts.shutdown() }

    private fun logVoices() = runCatching {
        Log.i(TAG, "engine=$engineName voices=" + tts.voices.orEmpty().map { it.name }
            .filter { it.startsWith("en-") || it.startsWith("hi-") }.sorted().joinToString())
    }

    companion object {
        private const val TAG = "JarvisTts"
        private const val PIPE = "p:"
        const val GOOGLE_TTS = "com.google.android.tts"
        private val DEVANAGARI = Regex("[\\u0900-\\u097F]")

        /** Google TTS voice IDs that are male (from Google's voice list). Matched by prefix. */
        private val MALE_IDS = listOf(
            "en-in-x-end", "en-in-x-ene",                 // en-IN
            "en-gb-x-gbd", "en-gb-x-rjs",                 // en-GB
            "en-us-x-iol", "en-us-x-iom", "en-us-x-tpd",  // en-US
            "en-au-x-aub", "en-au-x-aud",                 // en-AU
            "hi-in-x-hid", "hi-in-x-hie",                 // hi-IN
        )

        fun isMale(name: String) = MALE_IDS.any { name.startsWith(it) }

        /**
         * Text as it should be spoken: no markdown symbols, links read as "a link", and for AI
         * voices no square brackets (Orpheus would treat "[...]" as an acting direction).
         */
        fun clean(text: String, forAi: Boolean): String {
            var t = text.replace(Regex("https?://\\S+"), "a link")
                .replace(Regex("[*_#`>|~]"), "")
            if (forAi) t = t.replace(Regex("\\[[^\\]]*]"), "").replace('[', ' ').replace(']', ' ')
            return t.replace(Regex("\\s+"), " ").trim()
        }

        /** Splits [text] into pieces of at most [limit] characters at sentence, comma or word breaks. */
        fun split(text: String, limit: Int): List<String> {
            if (text.length <= limit) return listOf(text)
            val out = mutableListOf<String>()
            var rest = text
            while (rest.length > limit) {
                val window = rest.substring(0, limit)
                val cut = listOf(". ", "! ", "? ", "; ", ", ", " ").firstNotNullOfOrNull { sep ->
                    window.lastIndexOf(sep).takeIf { it > limit / 3 }?.let { it + sep.length }
                } ?: limit
                out += rest.substring(0, cut).trim()
                rest = rest.substring(cut).trim()
            }
            if (rest.isNotEmpty()) out += rest
            return out
        }

        private fun matches(v: Voice, tag: String): Boolean {
            val want = Locale.forLanguageTag(tag)
            return v.locale.language == want.language && (want.country.isEmpty() || v.locale.country == want.country)
        }

        private fun label(v: Voice): String {
            val region = v.locale.displayCountry.ifBlank { v.locale.displayLanguage }
            val id = v.name.substringAfter("-x-").substringBefore('-').uppercase()
            val gender = if (isMale(v.name)) "Male" else "Voice"
            return "$gender · $region · $id" + if (v.isNetworkConnectionRequired) " (online)" else ""
        }
    }
}
