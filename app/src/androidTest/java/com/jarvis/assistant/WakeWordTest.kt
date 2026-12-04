package com.jarvis.assistant

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jarvis.assistant.voice.DeviceVoice
import com.jarvis.assistant.voice.SherpaWakeWord
import com.jarvis.assistant.voice.Wav
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Speaks phrases with the on-device voice and checks the wake-word detector on the real phone. */
@RunWith(AndroidJUnit4::class)
class WakeWordTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val voice = DeviceVoice(ctx)

    private fun say(text: String): FloatArray = runBlocking {
        val p = Wav.parse(voice.synthesize(text, DeviceVoice.ALAN))!!
        val n = p.length / 2
        val src = FloatArray(n) { i -> ((p.data[p.offset + 2 * i].toInt() and 0xff) or (p.data[p.offset + 2 * i + 1].toInt() shl 8)).toShort() / 32768f }
        // Resample to 16 kHz, with half a second of silence either side.
        val ratio = p.sampleRate / 16000.0
        val out = FloatArray((n / ratio).toInt())
        for (i in out.indices) { val x = i * ratio; val j = x.toInt().coerceAtMost(n - 2); out[i] = src[j] + (src[j + 1] - src[j]) * (x - j).toFloat() }
        FloatArray(8000) + out + FloatArray(8000)
    }

    @Test fun firesOnNameOnly() {
        val results = listOf("Hey Marx", "Hello Marx, what time is it?", "Hey there, what time is it?", "I parked the car near the service station.")
            .associateWith { SherpaWakeWord.spot(ctx, 0.6f, say(it)) }
        results.forEach { (k, v) -> Log.i("WakeWordTest", "'$k' -> $v") }
        assertTrue("missed: ${results}", results["Hey Marx"]!!.isNotEmpty() && results["Hello Marx, what time is it?"]!!.isNotEmpty())
        assertTrue("false alarm: ${results}", results["Hey there, what time is it?"]!!.isEmpty() && results["I parked the car near the service station."]!!.isEmpty())
    }
}
