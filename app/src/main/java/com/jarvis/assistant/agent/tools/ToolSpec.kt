package com.jarvis.assistant.agent.tools

import com.jarvis.assistant.permissions.Capability
import kotlinx.serialization.json.JsonObject

/**
 * How dangerous a tool is. The policy layer – never the LLM – decides whether a call
 * may run, needs spoken confirmation, or is refused.
 */
enum class Risk {
    /** Reads data only (notifications, call log, calendar). */
    READ_ONLY,
    /** Visible, easily reversible local change (open an app, set an alarm, change volume). */
    LOW,
    /** Acts on the outside world on the user's behalf (send a message, place a call, share location). Always confirmed. */
    SENSITIVE,
}

/** Strictly typed parameter description. Used both to build the JSON schema sent to the LLM and to validate what it sends back. */
sealed class ParamType {
    data class Text(val maxLength: Int = 500, val allowed: List<String>? = null) : ParamType()
    data class Integer(val min: Long, val max: Long) : ParamType()
    data object Bool : ParamType()
    data class TextList(val maxItems: Int = 10, val maxLength: Int = 100) : ParamType()
}

data class Param(
    val name: String,
    val description: String,
    val type: ParamType,
    val required: Boolean = true,
)

data class ToolSpec(
    val name: String,
    val description: String,
    val params: List<Param>,
    val risk: Risk,
    val capabilities: Set<Capability> = emptySet(),
    /** Short human label shown while executing, e.g. "Sending WhatsApp message". */
    val label: String,
) {
    init {
        require(name.matches(Regex("^[a-z][a-z0-9_]{2,48}$"))) { "Invalid tool name $name" }
    }
}

enum class ResultStatus {
    /** Done, and Marx observed evidence that it worked. */
    VERIFIED,
    /** The request was handed to Android/another app, but the outcome could not be observed. */
    UNVERIFIED,
    /** More information is needed from the user (e.g. which "Rahul"). */
    NEEDS_INPUT,
    FAILED,
    DENIED,
}

data class ToolResult(
    val status: ResultStatus,
    /** Plain-language summary fed back to the LLM and written to the Activity log. */
    val message: String,
    val data: JsonObject? = null,
    /** Optional JPEG screenshot shown to the model (vision); never logged or stored. */
    val image: ByteArray? = null,
) {
    companion object {
        fun verified(msg: String, data: JsonObject? = null, image: ByteArray? = null) = ToolResult(ResultStatus.VERIFIED, msg, data, image)
        fun unverified(msg: String, data: JsonObject? = null) = ToolResult(ResultStatus.UNVERIFIED, msg, data)
        fun needsInput(msg: String, data: JsonObject? = null) = ToolResult(ResultStatus.NEEDS_INPUT, msg, data)
        fun failed(msg: String) = ToolResult(ResultStatus.FAILED, msg)
        fun denied(msg: String) = ToolResult(ResultStatus.DENIED, msg)
    }
}

/** Where a request came from. Scheduled routines can never execute SENSITIVE actions without a human tap. */
enum class Origin { VOICE, TEXT, ROUTINE }

interface Tool {
    val spec: ToolSpec

    /**
     * Text spoken/shown before a SENSITIVE action runs, e.g. `I'll send Rahul: "I'm busy." Should I send it?`.
     * May resolve contacts so the preview names the exact recipient. Return a [ToolResult] via
     * [PreviewOutcome.Blocked] if the call cannot proceed (ambiguous contact etc.).
     */
    suspend fun preview(args: ToolArgs, ctx: ToolContext): PreviewOutcome =
        PreviewOutcome.Ready("Should I ${spec.label.lowercase()}?")

    /** Whether this particular call must be confirmed. Defaults to "always, for SENSITIVE tools". */
    fun needsConfirmation(args: ToolArgs): Boolean = spec.risk == Risk.SENSITIVE

    suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult
}

sealed class PreviewOutcome {
    data class Ready(val confirmationPrompt: String, val resolvedArgs: ToolArgs? = null) : PreviewOutcome()
    data class Blocked(val result: ToolResult) : PreviewOutcome()
}
