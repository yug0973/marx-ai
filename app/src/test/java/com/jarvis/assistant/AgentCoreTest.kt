package com.jarvis.assistant

import com.jarvis.assistant.agent.ConfirmationParser
import com.jarvis.assistant.agent.ConfirmationParser.Answer
import com.jarvis.assistant.agent.SentenceChunker
import com.jarvis.assistant.agent.tools.Risk
import com.jarvis.assistant.agent.tools.ToolValidator
import com.jarvis.assistant.agent.tools.spec
import com.jarvis.assistant.data.CallAction
import com.jarvis.assistant.data.CallMatch
import com.jarvis.assistant.data.CallRuleEntity
import com.jarvis.assistant.device.Contact
import com.jarvis.assistant.device.ContactResolver
import com.jarvis.assistant.llm.OfflineIntentParser
import com.jarvis.assistant.telecom.CallRuleEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class ToolValidatorTest {
    private val s = spec("whatsapp_send", "Sending", "desc", Risk.SENSITIVE) {
        text("recipient", "who", maxLength = 20)
        text("message", "what", maxLength = 50)
        choice("chat_type", "type", listOf("contact", "group"), required = false)
        int("count", "n", 1, 5, required = false)
    }

    private fun invalid(json: String) = ToolValidator.validate(s, json) is ToolValidator.Outcome.Invalid

    @Test fun acceptsValid() {
        val v = ToolValidator.validate(s, """{"recipient":"Rahul","message":"hi","chat_type":"group","count":2}""")
        assertTrue(v is ToolValidator.Outcome.Valid)
    }
    @Test fun rejectsUnknownKeys() = assertTrue(invalid("""{"recipient":"R","message":"m","shell":"rm -rf /"}"""))
    @Test fun rejectsMissingRequired() = assertTrue(invalid("""{"recipient":"R"}"""))
    @Test fun rejectsWrongType() = assertTrue(invalid("""{"recipient":"R","message":5}"""))
    @Test fun rejectsOutsideEnum() = assertTrue(invalid("""{"recipient":"R","message":"m","chat_type":"broadcast"}"""))
    @Test fun rejectsOutOfRange() = assertTrue(invalid("""{"recipient":"R","message":"m","count":99}"""))
    @Test fun rejectsTooLong() = assertTrue(invalid("""{"recipient":"${"x".repeat(21)}","message":"m"}"""))
    @Test fun rejectsStringNumber() = assertTrue(invalid("""{"recipient":"R","message":"m","count":"2"}"""))
    @Test fun rejectsNonObject() = assertTrue(invalid("""["a"]"""))
}

class ConfirmationParserTest {
    @Test fun yes() = listOf("yes", "Yes.", "haan", "haan ji", "bhej do", "send it", "ok jarvis", "हाँ").forEach { assertEquals(it, Answer.YES, ConfirmationParser.parse(it)) }
    @Test fun no() = listOf("no", "nahi", "cancel", "don't", "mat karo", "रुको").forEach { assertEquals(it, Answer.NO, ConfirmationParser.parse(it)) }
    @Test fun moreYes() = listOf("yes send it", "haan bhej do", "do it", "go ahead", "theek hai").forEach { assertEquals(it, Answer.YES, ConfirmationParser.parse(it)) }
    @Test fun moreNo() = listOf("do not", "no wait", "rehne do", "never mind").forEach { assertEquals(it, Answer.NO, ConfirmationParser.parse(it)) }
    @Test fun edits() = listOf("no, say 45 minutes instead", "send it to Priya instead of Rahul", "send it to priya", "call mom instead", "tell him I'm stuck in traffic").forEach {
        assertEquals(it, Answer.OTHER, ConfirmationParser.parse(it))
    }
}

class SentenceChunkerTest {
    @Test fun splitsAsTextStreams() {
        val out = mutableListOf<String>()
        val c = SentenceChunker { out += it }
        "Message sent. I've also set ".forEach { c.push(it.toString()) }
        "a reminder for tomorrow.".forEach { c.push(it.toString()) }
        c.flush()
        assertEquals(listOf("Message sent.", "I've also set a reminder for tomorrow."), out)
    }
}

class CallRuleEngineTest {
    private val rahul = Contact(1, "Rahul Verma", listOf("+919800000001"), starred = true)
    private val night = CallRuleEntity(id = 1, name = "Night", match = CallMatch.UNKNOWN, startMinute = 22 * 60, endMinute = 7 * 60, action = CallAction.REJECT_WITH_MESSAGE, priority = 1)
    private val family = CallRuleEntity(id = 2, name = "Family", match = CallMatch.STARRED, action = CallAction.AUTO_ANSWER, priority = 2)

    @Test fun overnightWindow() {
        val at23 = LocalDateTime.of(2026, 12, 3, 23, 0); val at12 = LocalDateTime.of(2026, 12, 3, 12, 0)
        assertEquals(CallAction.REJECT_WITH_MESSAGE, CallRuleEngine.evaluate(listOf(night, family), "+911234", null, at23).action)
        assertEquals(CallAction.ALLOW, CallRuleEngine.evaluate(listOf(night, family), "+911234", null, at12).action)
    }
    @Test fun starredAutoAnswer() =
        assertEquals(CallAction.AUTO_ANSWER, CallRuleEngine.evaluate(listOf(night, family), rahul.numbers[0], rahul, LocalDateTime.of(2026, 12, 3, 23, 0)).action)
    @Test fun disabledIgnored() =
        assertEquals(CallAction.ALLOW, CallRuleEngine.evaluate(listOf(family.copy(enabled = false)), rahul.numbers[0], rahul).action)
}

class ParsingTest {
    @Test fun offlineWhatsApp() {
        val (tool, args) = OfflineIntentParser.parse("Hey Jarvis, message Rahul on WhatsApp saying I'll reach in 20 minutes")!!
        assertEquals("whatsapp_send", tool)
        assertEquals("rahul", args["recipient"].toString().trim('"'))
    }
    @Test fun offlineHinglishCall() = assertEquals("phone_call", OfflineIntentParser.parse("papa ko call karo")!!.first)
    @Test fun offlineAlarm() {
        val (tool, args) = OfflineIntentParser.parse("set an alarm for 7 am")!!
        assertEquals("alarm_set", tool); assertEquals("7", args["hour"].toString())
    }
    @Test fun contactScoring() {
        assertTrue(ContactResolver.score("rahul", "Rahul Verma") > 0.9)
        assertTrue(ContactResolver.score("priya s", "Priya Sharma") >= 0.85)
        assertTrue(ContactResolver.score("dad", "Rahul Verma") < 0.55)
    }
}

class VoiceMatchingTest {
    @Test fun wakeWordVariants() = listOf("hey jarvis", "Hello Jarvis open youtube", "jervis", "हे जार्विस").forEach {
        org.junit.Assert.assertTrue(it, com.jarvis.assistant.voice.RecognizerWakeWord.containsWakeWord(it))
    }
    @Test fun greetedNearMisses() = listOf("hello travis", "Hey Javis", "ok jarvi").forEach {
        org.junit.Assert.assertTrue(it, com.jarvis.assistant.voice.RecognizerWakeWord.containsWakeWord(it))
    }
    @Test fun notWakeWord() = listOf("hey there", "service", "jar of jam", "harvest", "travis scott", "davis cup").forEach {
        org.junit.Assert.assertFalse(it, com.jarvis.assistant.voice.RecognizerWakeWord.containsWakeWord(it))
    }
    @Test fun maleVoices() {
        listOf("en-in-x-end-local", "en-gb-x-rjs-network", "hi-in-x-hid-local").forEach { org.junit.Assert.assertTrue(it, com.jarvis.assistant.voice.TtsEngine.isMale(it)) }
        listOf("en-in-x-ena-local", "en-us-x-sfg-local", "hi-in-x-hia-local").forEach { org.junit.Assert.assertFalse(it, com.jarvis.assistant.voice.TtsEngine.isMale(it)) }
    }
}

class AiVoiceTextTest {
    private val T = com.jarvis.assistant.voice.TtsEngine
    @Test fun splitKeepsChunksUnderLimit() {
        val text = "Opening WhatsApp now, then I'll find Rahul's chat, type your message about dinner tonight, and read it back to you before sending. " +
            "After that I'll set your alarm for six thirty tomorrow morning, and remind you about the meeting at ten."
        val parts = T.split(text, 195)
        org.junit.Assert.assertTrue(parts.size >= 2)
        parts.forEach { org.junit.Assert.assertTrue(it, it.length <= 195) }
        org.junit.Assert.assertEquals(text.replace(" ", ""), parts.joinToString("").replace(" ", ""))
    }
    @Test fun cleanRemovesDirectionsAndLinks() {
        org.junit.Assert.assertEquals("Done. See a link for more.", T.clean("**Done.** [cheerful] See https://x.com/a?b=1 for more.", forAi = true))
        org.junit.Assert.assertEquals("Step [1] done", T.clean("Step [1] done", forAi = false))
    }
    @Test fun parsesWav() {
        val pcm = ByteArray(8) { it.toByte() }
        fun le(v: Int, n: Int) = ByteArray(n) { i -> (v shr (8 * i)).toByte() }
        val wav = "RIFF".toByteArray() + le(36 + pcm.size, 4) + "WAVEfmt ".toByteArray() + le(16, 4) + le(1, 2) + le(1, 2) +
            le(24000, 4) + le(48000, 4) + le(2, 2) + le(16, 2) + "data".toByteArray() + le(-1, 4) + pcm // streamed: size unset
        val p = com.jarvis.assistant.voice.Wav.parse(wav)!!
        org.junit.Assert.assertEquals(24000, p.sampleRate)
        org.junit.Assert.assertEquals(1, p.channels)
        org.junit.Assert.assertEquals(8, p.length)
    }
}
