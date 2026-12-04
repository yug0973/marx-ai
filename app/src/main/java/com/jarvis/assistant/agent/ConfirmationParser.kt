package com.jarvis.assistant.agent

/**
 * Interprets a reply to "Should I send it?" in English, Hindi (Devanagari) and Hinglish.
 *
 * Deliberately strict: a reply counts as YES/NO only if *every* word is confirmation
 * vocabulary. "Send it to Priya instead" therefore is not a yes; it goes back to the
 * model as an edit, so nothing is ever sent to the wrong person on a partial match.
 */
object ConfirmationParser {
    enum class Answer { YES, NO, OTHER }

    private val filler = setOf("please", "jarvis", "now", "bhai", "yaar", "plz", "abhi")
    private val yesWords = setOf(
        "yes", "yeah", "yep", "yup", "ya", "sure", "ok", "okay", "go", "ahead", "do", "it", "send", "confirm", "confirmed", "call",
        "correct", "right", "fine", "haan", "han", "haa", "ha", "ji", "theek", "thik", "hai", "bhej", "bhejo", "kar", "karo", "chalo",
        "हाँ", "हां", "जी", "ठीक", "है", "भेज", "दो", "कर",
    )
    private val noWords = setOf(
        "no", "nope", "nah", "cancel", "stop", "don't", "dont", "do", "not", "never", "mind", "nevermind", "wait",
        "nahi", "nahin", "na", "mat", "karo", "rehne", "de", "do", "ruko", "नहीं", "मत", "रुको", "रहने", "दो",
    )
    private val yesStarters = setOf("yes", "yeah", "yep", "yup", "ya", "sure", "ok", "okay", "go", "do", "send", "confirm", "confirmed", "call",
        "correct", "right", "fine", "haan", "han", "haa", "ha", "ji", "theek", "thik", "bhej", "bhejo", "kar", "karo", "chalo", "हाँ", "हां", "जी", "ठीक", "भेज", "कर")
    private val noStarters = setOf("no", "nope", "nah", "cancel", "stop", "don't", "dont", "do", "never", "nevermind", "wait",
        "nahi", "nahin", "na", "mat", "rehne", "ruko", "नहीं", "मत", "रुको", "रहने")

    fun parse(text: String): Answer {
        val words = text.lowercase()
            .replace(Regex("""[^\p{L}\p{M}\s']"""), " ")
            .split(Regex("""\s+""")).filter { it.isNotBlank() && it !in filler }
        if (words.isEmpty() || words.size > 6) return Answer.OTHER
        if (words.first() in noStarters && words.all { it in noWords } && !(words.size == 2 && words == listOf("do", "it"))) {
            // "do" alone / "do it" are yes; "do not" is no.
            if (words.contains("not") || words.first() != "do") return Answer.NO
        }
        if (words.first() in yesStarters && words.all { it in yesWords }) return Answer.YES
        return Answer.OTHER
    }
}
