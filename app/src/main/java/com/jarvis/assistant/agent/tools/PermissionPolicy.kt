package com.jarvis.assistant.agent.tools

import com.jarvis.assistant.permissions.CapabilityChecker

/**
 * Decides whether a validated tool call may run. Order of checks:
 *  1. capabilities (Android permissions, special accesses, roles) are present;
 *  2. a runaway guard limits how many SENSITIVE actions can run in a short window;
 *  3. SENSITIVE actions (and any call a tool flags) require confirmation (spoken "yes" or a tap);
 *     from a scheduled routine, confirmation is requested via notification.
 */
class PermissionPolicy(private val checker: CapabilityChecker) {

    sealed class Decision {
        data object Allow : Decision()
        data object NeedsConfirmation : Decision()
        data class Deny(val reason: String) : Decision()
    }

    private val sensitiveTimestamps = ArrayDeque<Long>()

    fun decide(spec: ToolSpec, origin: Origin, confirm: Boolean, now: Long = System.currentTimeMillis()): Decision {
        val missing = spec.capabilities.filterNot { checker.has(it) }
        if (missing.isNotEmpty()) {
            return Decision.Deny(
                "Missing access: ${missing.joinToString { it.title }}. " +
                    "Tell the user they can grant it on the Permissions screen."
            )
        }
        if (confirm) {
            while (sensitiveTimestamps.isNotEmpty() && now - sensitiveTimestamps.first() > WINDOW_MS) sensitiveTimestamps.removeFirst()
            if (sensitiveTimestamps.size >= MAX_SENSITIVE_PER_WINDOW) {
                return Decision.Deny("Safety limit: too many outgoing actions in a short time. Ask the user to retry in a minute.")
            }
            return Decision.NeedsConfirmation
        }
        return Decision.Allow
    }

    /** Called after a SENSITIVE action is confirmed and about to run. */
    fun recordSensitive(now: Long = System.currentTimeMillis()) { sensitiveTimestamps.addLast(now) }

    companion object {
        const val WINDOW_MS = 60_000L
        const val MAX_SENSITIVE_PER_WINDOW = 5
    }
}
