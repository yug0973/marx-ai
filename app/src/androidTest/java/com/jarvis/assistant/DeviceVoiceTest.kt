package com.jarvis.assistant

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jarvis.assistant.voice.DeviceVoice
import com.jarvis.assistant.voice.Wav
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the on-device neural voice on a real phone and checks it is fast enough to talk with. */
@RunWith(AndroidJUnit4::class)
class DeviceVoiceTest {
    private val voice = DeviceVoice(InstrumentationRegistry.getInstrumentation().targetContext)

    private fun timed(text: String): Pair<Float, Long> = runBlocking {
        val t = System.currentTimeMillis()
        val pcm = Wav.parse(voice.synthesize(text, DeviceVoice.ALAN))
        assertNotNull(pcm); pcm!!
        val audioSec = pcm.length / 2f / pcm.sampleRate
        audioSec to (System.currentTimeMillis() - t)
    }

    @Test fun englishAndHindi() {
        timed("Ready.") // first call loads the model
        val (en, enMs) = timed("Good evening. I've opened WhatsApp and your message to Rahul is ready to send.")
        val (hi, hiMs) = timed("नमस्ते, मैं जार्विस हूँ। आपका अलार्म सुबह छह बजे के लिए लगा दिया है।")
        Log.i("DeviceVoiceTest", "english %.1fs audio in %dms (x%.1f realtime), hindi %.1fs in %dms".format(en, enMs, en * 1000 / enMs, hi, hiMs))
        assertTrue("english audio too short: $en", en > 2f)
        assertTrue("hindi audio too short: $hi", hi > 2f)
        assertTrue("english too slow to speak live: $enMs ms for $en s", enMs < en * 1000)
    }
}
