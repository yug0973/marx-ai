package com.jarvis.assistant.agent

/** Splits streamed LLM text into sentences so TTS can start speaking before the reply is complete. */
class SentenceChunker(private val emit: (String) -> Unit) {
    private val buf = StringBuilder()
    private val boundary = Regex("""[.!?।]+["')\]]?\s|\n""")

    fun push(delta: String) {
        buf.append(delta)
        while (true) {
            val m = boundary.find(buf) ?: break
            val end = m.range.last + 1
            val sentence = buf.substring(0, end).trim()
            buf.delete(0, end)
            if (sentence.isNotEmpty()) emit(sentence)
        }
        // Avoid a long silence on run-on text.
        if (buf.length > 220) {
            val cut = buf.lastIndexOf(", ").takeIf { it > 60 } ?: buf.length
            emit(buf.substring(0, cut).trim()); buf.delete(0, cut)
        }
    }

    fun flush() {
        val rest = buf.toString().trim()
        buf.setLength(0)
        if (rest.isNotEmpty()) emit(rest)
    }
}
