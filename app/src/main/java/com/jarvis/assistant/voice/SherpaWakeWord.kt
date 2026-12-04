package com.jarvis.assistant.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File

/**
 * Keyless, always-on wake word: a small keyword-spotting model (sherpa-onnx, 3.3M parameters)
 * listens to JARVIS's own microphone stream for "Hey / Hello / Hi / OK Jarvis".
 *
 * Unlike the phone's speech recognizer it never stops between phrases, works in any app and
 * with the screen off (from the microphone foreground service), and sends no audio anywhere:
 * only a detection event leaves this class.
 */
class SherpaWakeWord(
    private val context: Context,
    private val sensitivity: Float,
    private val onDetected: () -> Unit,
    private val onError: (String) -> Unit,
) : WakeWordEngine {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    /** Each start gets a number; a loop whose number is no longer current exits, even if it was slow to stop. */
    @Volatile private var generation = 0
    private var thread: Thread? = null

    override fun start(): Boolean {
        if (running) return true
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onError("Microphone permission is needed for \"Hey Jarvis\".")
            return false
        }
        running = true
        val gen = ++generation
        thread = Thread({ synchronized(LOOP_LOCK) { if (gen == generation) loop(gen) } }, "jarvis-wake").apply { priority = Thread.MAX_PRIORITY - 1; start() }
        return true
    }

    @SuppressLint("MissingPermission") // checked in start()
    private fun loop(gen: Int) {
        fun live() = running && gen == generation
        val kws = try { spotter(context, sensitivity) } catch (e: Throwable) {
            Log.e(TAG, "model failed to load", e); if (gen == generation) running = false
            main.post { onError("The wake-word model couldn't load (${e.message}).") }; return
        }
        val stream = kws.createStream("")
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE))
        } catch (e: Exception) { null }
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            rec?.release(); stream.release(); if (gen == generation) running = false
            main.post { onError("The microphone is busy, so \"Hey Jarvis\" can't listen right now.") }; return
        }
        val buf = ShortArray(RATE / 10) // 100 ms
        val samples = FloatArray(buf.size)
        var lastFire = 0L
        // Debug builds only: the last few seconds of audio can be saved to check what the detector heard.
        val debuggable = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val ring = FloatArray(RATE * 60); var ringPos = 0
        val dumpRequest = File(context.filesDir, "wake-dump.request")
        var peak = 0f; var sumSq = 0.0; var count = 0; var lastLevelLog = System.currentTimeMillis()
        try {
            rec.startRecording()
            Log.i(TAG, "listening (threshold=${threshold(sensitivity)})")
            while (live()) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) { if (n < 0) { Log.w(TAG, "read error $n"); Thread.sleep(200) }; continue }
                for (i in 0 until n) samples[i] = buf[i] / 32768f
                if (debuggable) {
                    for (i in 0 until n) {
                        val v = samples[i]; ring[ringPos] = v; ringPos = (ringPos + 1) % ring.size
                        val a = kotlin.math.abs(v); if (a > peak) peak = a; sumSq += v * v
                    }
                    count += n
                    val now = System.currentTimeMillis()
                    if (now - lastLevelLog > 5000) {
                        Log.d(TAG, "level peak=%.3f rms=%.4f".format(peak, kotlin.math.sqrt(sumSq / count.coerceAtLeast(1))))
                        peak = 0f; sumSq = 0.0; count = 0; lastLevelLog = now
                    }
                    if (dumpRequest.exists()) {
                        dumpRequest.delete()
                        val ordered = FloatArray(ring.size) { ring[(ringPos + it) % ring.size] }
                        File(context.filesDir, "wake-dump.wav").writeBytes(DeviceVoice.wav(ordered, RATE))
                        Log.i(TAG, "saved the last ${ring.size / RATE}s of audio")
                    }
                }
                stream.acceptWaveform(if (n == buf.size) samples else samples.copyOf(n), RATE)
                while (kws.isReady(stream)) kws.decode(stream)
                val hit = kws.getResult(stream).keyword
                if (hit.isNotBlank()) {
                    kws.reset(stream)
                    val now = System.currentTimeMillis()
                    if (now - lastFire > 1500) {
                        lastFire = now
                        Log.i(TAG, "wake word heard: $hit")
                        main.post { if (live()) onDetected() }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "wake loop stopped", e)
        } finally {
            runCatching { rec.stop() }; rec.release(); stream.release()
        }
    }

    override fun stop() {
        running = false; generation++
        thread?.let { if (it !== Thread.currentThread()) runCatching { it.join(500) } }
        thread = null
    }

    override fun release() = stop()

    companion object {
        private const val TAG = "JarvisWake"
        private const val RATE = 16_000
        /** One wake loop at a time in the whole app: they share the model and the microphone. */
        private val LOOP_LOCK = Any()
        @Volatile private var cached: Pair<Float, KeywordSpotter>? = null

        /**
         * Lower threshold = fires more easily. Sensitivity 0.3..0.9 maps to about 0.20..0.06; the
         * default 0.6 gives 0.12. Tuned on real recordings from the owner's phone: at 0.2 their
         * "Hey Jarvis" sat right on the edge, at 0.12 it fires and 16 minutes of background talk
         * caused no false trigger.
         */
        fun threshold(sensitivity: Float) = (0.27f - sensitivity.coerceIn(0.3f, 0.9f) / 4f).coerceIn(0.06f, 0.25f)

        /** The model is loaded once and kept: restarting the wake word (after every reply) stays instant. */
        @Synchronized
        private fun spotter(context: Context, sensitivity: Float): KeywordSpotter {
            cached?.let { (s, k) -> if (s == sensitivity) return k else k.release() }
            fun f(name: String) = extract(context, "kws/$name").absolutePath
            val config = KeywordSpotterConfig().apply {
                featConfig = FeatureConfig().apply { sampleRate = RATE; featureDim = 80 }
                modelConfig = OnlineModelConfig().apply {
                    transducer = OnlineTransducerModelConfig().apply {
                        encoder = f("encoder.onnx"); decoder = f("decoder.onnx"); joiner = f("joiner.onnx")
                    }
                    tokens = f("tokens.txt")
                    modelType = "" // read from the model file
                    numThreads = 2
                    provider = "cpu"
                }
                keywordsFile = f("keywords.txt")
                keywordsScore = 1.8f
                keywordsThreshold = threshold(sensitivity)
                maxActivePaths = 4
                numTrailingBlanks = 1
            }
            return KeywordSpotter(null, config).also { cached = sensitivity to it }
        }

        /** Runs 16 kHz audio through the detector and returns the phrases it fired on (for self-tests). */
        fun spot(context: Context, sensitivity: Float, audio16k: FloatArray): List<String> {
            val kws = spotter(context, sensitivity)
            val hits = mutableListOf<String>()
            val stream = kws.createStream("")
            try {
                var i = 0
                while (i < audio16k.size) {
                    val end = minOf(i + RATE / 10, audio16k.size)
                    stream.acceptWaveform(audio16k.copyOfRange(i, end), RATE); i = end
                    while (kws.isReady(stream)) kws.decode(stream)
                    kws.getResult(stream).keyword.takeIf { it.isNotBlank() }?.let { hits += it; kws.reset(stream) }
                }
            } finally { stream.release() }
            return hits
        }

        /** Copies an asset to app storage once (the engine reads real files). */
        fun extract(context: Context, path: String): File {
            val out = File(context.filesDir, path)
            val size = runCatching { context.assets.openFd(path).use { it.length } }.getOrDefault(-1L)
            if (out.exists() && (size < 0 || out.length() == size)) return out
            out.parentFile?.mkdirs()
            val tmp = File(out.path + ".part")
            context.assets.open(path).use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
            tmp.renameTo(out)
            return out
        }
    }
}
