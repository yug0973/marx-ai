package com.jarvis.assistant.voice

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Neural voices that run entirely on the phone (Piper models on sherpa-onnx): no internet, no
 * account, no usage limit. English uses "Alan" (British male); Hindi (Devanagari) text uses
 * "Rohan" (Hindi male). Models ship in the APK under assets/tts and are loaded on first use.
 */
class DeviceVoice(private val context: Context) : AiVoice {
    override val id = "device"
    override val displayName = "On-device"
    override val maxChars = 300
    override val speaksHindi = true
    override val remote = false
    override val voices = listOf(
        AiVoiceOption(ALAN, "Alan · British, calm", true),
    )

    private val lock = Mutex()
    private val loaded = HashMap<String, OfflineTts>()

    override suspend fun synthesize(text: String, voice: String): ByteArray = withContext(Dispatchers.Default) {
        val model = if (DEVANAGARI.containsMatchIn(text)) ROHAN else ALAN
        lock.withLock {
            val tts = loaded.getOrPut(model) { load(model) }
            val started = System.currentTimeMillis()
            val audio = tts.generate(text, 0, 1.0f)
            val ms = System.currentTimeMillis() - started
            val secs = audio.samples.size / audio.sampleRate.toFloat()
            Log.d(TAG, "$model: ${text.length} chars -> %.1fs audio in ${ms}ms".format(secs))
            if (audio.samples.isEmpty()) throw AiVoiceException("no audio produced")
            wav(audio.samples, audio.sampleRate)
        }
    }

    /** Loads the voice now (about a second) so the first reply doesn't wait for it. */
    suspend fun warmUp() = runCatching { synthesize("Ready.", ALAN) }.onFailure { Log.w(TAG, "warm-up failed", it) }

    private fun load(model: String): OfflineTts {
        val started = System.currentTimeMillis()
        val config = OfflineTtsConfig().apply {
            this.model = OfflineTtsModelConfig().apply {
                vits = OfflineTtsVitsModelConfig().apply {
                    this.model = extract("$model.onnx").absolutePath
                    tokens = extract("$model-tokens.txt").absolutePath
                    dataDir = espeakDir().absolutePath
                }
                numThreads = THREADS
                provider = "cpu"
                debug = false
            }
        }
        // No AssetManager: with one, sherpa-onnx can't find espeak's data and produces no audio.
        return OfflineTts(null, config).also {
            Log.i(TAG, "loaded $model in ${System.currentTimeMillis() - started}ms (rate ${it.sampleRate()})")
        }
    }

    /** Copies a model file out of the APK once (the engine reads real files), then reuses it. */
    private fun extract(name: String): File {
        val out = File(context.filesDir, "tts/$name")
        val size = context.assets.openFd("tts/$name").use { it.length }
        if (out.length() == size) return out
        out.parentFile?.mkdirs()
        val tmp = File(out.path + ".part")
        context.assets.open("tts/$name").use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
        tmp.renameTo(out)
        return out
    }

    /** espeak-ng's pronunciation data must be real files: copied out of the APK once. */
    private fun espeakDir(): File {
        val dir = File(context.filesDir, "espeak-ng-data")
        val marker = File(dir, ".complete-v2")
        if (marker.exists()) return dir
        dir.deleteRecursively()
        val files = context.assets.open("tts/espeak-files.txt").bufferedReader().readLines().filter { it.isNotBlank() }
        for (rel in files) {
            val out = File(context.filesDir, rel)
            out.parentFile?.mkdirs()
            context.assets.open("tts/$rel").use { input -> out.outputStream().use { input.copyTo(it) } }
        }
        marker.writeText("ok")
        return dir
    }

    companion object {
        private const val TAG = "JarvisDeviceVoice"
        const val ALAN = "alan"
        private const val ROHAN = "rohan"
        private val THREADS = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        private val DEVANAGARI = Regex("[\\u0900-\\u097F]")

        /** Float samples in -1..1 to a 16-bit mono WAV, so on-device audio uses the same player as the cloud voices. */
        fun wav(samples: FloatArray, rate: Int): ByteArray {
            val data = samples.size * 2
            val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
            b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            b.put("data".toByteArray()).putInt(data)
            for (f in samples) b.putShort((f.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            return b.array()
        }
    }
}
