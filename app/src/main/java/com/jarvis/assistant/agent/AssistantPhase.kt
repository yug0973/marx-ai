package com.jarvis.assistant.agent

/** What Marx is doing right now. Drives the orb animation, status text and notification. */
sealed class AssistantPhase(val label: String) {
    data object Idle : AssistantPhase("Ready")
    data object WakeWordListening : AssistantPhase("Say \"Hey Marx\"")
    data class Listening(val partial: String = "") : AssistantPhase("Listening")
    data object Thinking : AssistantPhase("Thinking")
    data class Executing(val action: String) : AssistantPhase(action)
    data class AwaitingConfirmation(val prompt: String) : AssistantPhase("Waiting for your confirmation")
    data class Speaking(val text: String = "") : AssistantPhase("Speaking")
    data class Error(val message: String) : AssistantPhase("Something went wrong")
}
