package com.jarvis.assistant.agent

import android.util.Log
import com.jarvis.assistant.AppContainer
import com.jarvis.assistant.agent.tools.Origin
import com.jarvis.assistant.agent.tools.PermissionPolicy
import com.jarvis.assistant.agent.tools.PreviewOutcome
import com.jarvis.assistant.agent.tools.ResultStatus
import com.jarvis.assistant.agent.tools.Risk
import com.jarvis.assistant.agent.tools.Tool
import com.jarvis.assistant.agent.tools.ToolArgs
import com.jarvis.assistant.agent.tools.ToolContext
import com.jarvis.assistant.agent.tools.ToolResult
import com.jarvis.assistant.agent.tools.ToolValidator
import com.jarvis.assistant.data.ActivityEntity
import com.jarvis.assistant.data.ConversationEntity
import com.jarvis.assistant.llm.AssistantMessage
import com.jarvis.assistant.llm.ChatItem
import com.jarvis.assistant.llm.LlmException
import com.jarvis.assistant.llm.LlmProvider
import com.jarvis.assistant.llm.LlmRequest
import com.jarvis.assistant.llm.LlmResponse
import com.jarvis.assistant.llm.OfflineProvider
import com.jarvis.assistant.llm.StopReason
import com.jarvis.assistant.llm.ToolCall
import com.jarvis.assistant.llm.ToolResultItem
import com.jarvis.assistant.llm.ToolResults
import com.jarvis.assistant.llm.UserMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Receives what JARVIS says. Implemented by the voice layer (TTS) and the UI. */
interface SpeechSink {
    fun onSentence(sentence: String)
    fun onTurnComplete(expectsReply: Boolean)
}

/**
 * The agent loop:
 *   utterance → context → LLM plan (tool calls) → schema validation → permission policy →
 *   confirmation (if SENSITIVE) → execution → verification status → result back to LLM →
 *   … until the LLM produces a final reply → spoken response.
 *
 * The LLM only ever *proposes* tool calls. Everything that decides whether something runs
 * lives here and in [PermissionPolicy], outside the model.
 */
class AgentOrchestrator(
    private val container: AppContainer,
    private val scope: CoroutineScope,
) {
    private val history = mutableListOf<ChatItem>()
    private val mutex = Mutex()
    private var currentJob: Job? = null
    private var pending: PendingConfirmation? = null

    private val _phase = MutableStateFlow<AssistantPhase>(AssistantPhase.Idle)
    val phase: StateFlow<AssistantPhase> = _phase

    private val _transcript = MutableSharedFlow<TranscriptLine>(extraBufferCapacity = 64)
    val transcript: SharedFlow<TranscriptLine> = _transcript

    var speechSink: SpeechSink? = null

    data class TranscriptLine(val fromUser: Boolean, val text: String)

    private data class PendingConfirmation(
        val calls: List<ToolCall>,
        val index: Int,
        val tool: Tool,
        val args: ToolArgs,
        val results: List<ToolResultItem>,
        val origin: Origin,
        val prompt: String,
    )

    fun setPhase(p: AssistantPhase) { _phase.value = p }

    val isAwaitingConfirmation: Boolean get() = pending != null

    /** Entry point for voice, typed text and routines. */
    fun submit(text: String, origin: Origin) {
        val utterance = text.trim()
        if (utterance.isEmpty()) return
        currentJob?.cancel()
        currentJob = scope.launch {
            mutex.withLock {
                _transcript.tryEmit(TranscriptLine(true, utterance))
                container.db.conversation().insert(ConversationEntity(role = "user", text = utterance))
                try {
                    val p = pending
                    if (p != null) handleConfirmationReply(p, utterance) else {
                        repairHistory()
                        history += UserMessage(utterance)
                        runLoop(origin)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "agent failure", e)
                    finishWith("Sorry, something went wrong: ${e.message?.take(120)}", origin, error = true)
                }
            }
        }
    }

    /** Tap on Confirm / Cancel in the UI or notification. */
    fun resolveConfirmation(confirmed: Boolean) {
        submit(if (confirmed) "yes" else "no", pending?.origin ?: Origin.TEXT)
    }

    /** Barge-in: stop generating/speaking. A tool already executing is allowed to finish. */
    fun interrupt() {
        currentJob?.cancel()
        _phase.value = if (pending != null) AssistantPhase.AwaitingConfirmation(pending!!.prompt) else AssistantPhase.Idle
    }

    fun resetConversation() {
        currentJob?.cancel(); pending = null; history.clear(); _phase.value = AssistantPhase.Idle
        container.notifier.cancelConfirmation()
    }

    /**
     * If a previous turn was interrupted after the model asked for tools but before results were
     * recorded, close those calls so the transcript stays valid for every provider.
     */
    private fun repairHistory() {
        val last = history.lastOrNull() as? AssistantMessage ?: return
        if (last.toolCalls.isEmpty()) return
        history += ToolResults(last.toolCalls.map {
            ToolResultItem(it.id, it.name, "INTERRUPTED: the user interrupted before this finished. It may or may not have completed; don't assume either.", true)
        })
    }

    private suspend fun handleConfirmationReply(p: PendingConfirmation, reply: String) {
        when (ConfirmationParser.parse(reply)) {
            ConfirmationParser.Answer.YES -> {
                pending = null
                container.policy.recordSensitive()
                val result = execute(p.tool, p.args, p.origin)
                val results = p.results + ToolResultItem(p.calls[p.index].id, p.tool.spec.name, render(result), result.status.isError(), result.image)
                if (result.status == ResultStatus.VERIFIED && p.index == p.calls.lastIndex) {
                    // The confirmed action was the last step and is verified done ("WhatsApp message
                    // sent to Rudra."): say so now instead of waiting for another AI round trip.
                    history += ToolResults(results)
                    finishWith(result.message, p.origin)
                    return
                }
                continueBatch(p.calls, p.index + 1, results, p.origin)
            }
            ConfirmationParser.Answer.NO -> {
                pending = null
                log(p.tool, p.args, ToolResult.denied("Cancelled by user"))
                // Close the open tool calls so the conversation stays valid, then end quietly.
                val results = p.results + p.calls.drop(p.index).map {
                    ToolResultItem(it.id, it.name, "DENIED: the user cancelled this action. Do not retry unless asked.", true)
                }
                history += ToolResults(results)
                history += AssistantMessage("Okay, cancelled.")
                finishWith("Okay, cancelled.", p.origin, addToHistory = false)
            }
            ConfirmationParser.Answer.OTHER -> {
                pending = null
                // The user changed something ("no, say 45 minutes"). Let the model revise the plan.
                val results = p.results + p.calls.drop(p.index).mapIndexed { i, c ->
                    val msg = if (i == 0) "NOT CONFIRMED. Instead of confirming, the user said: \"$reply\". Revise the action accordingly and call the tool again, or ask what they want."
                    else "SKIPPED: waiting on the previous action."
                    ToolResultItem(c.id, c.name, msg, true)
                }
                history += ToolResults(results)
                runLoop(p.origin)
            }
        }
    }

    private suspend fun runLoop(origin: Origin) {
        repeat(MAX_STEPS) { step ->
            _phase.value = if (step < 2) AssistantPhase.Thinking else AssistantPhase.Executing("Working on it · step ${step + 1}")
            val response = callModel(origin) ?: return
            history += response.message
            if (response.stopReason == StopReason.REFUSAL) {
                finishWith(response.message.text.ifBlank { "I can't help with that one." }, origin, addToHistory = false, alreadyStreamed = response.message.text.isNotBlank()); return
            }
            if (response.message.toolCalls.isEmpty()) {
                finishWith(response.message.text, origin, addToHistory = false, alreadyStreamed = true); return
            }
            val done = continueBatch(response.message.toolCalls, 0, emptyList(), origin, loopAfter = false)
            if (!done) return // waiting for confirmation
        }
        finishWith("I've paused after $MAX_STEPS steps so nothing runs away. Say \"continue\" and I'll carry on from here.", origin)
    }

    /**
     * Executes calls[startIndex..]. Returns false if paused for confirmation.
     * When [loopAfter] is true (resuming after a confirmation) it re-enters the LLM loop itself.
     */
    private suspend fun continueBatch(
        calls: List<ToolCall>, startIndex: Int, prior: List<ToolResultItem>, origin: Origin, loopAfter: Boolean = true,
    ): Boolean {
        val results = prior.toMutableList()
        for (i in startIndex until calls.size) {
            val call = calls[i]
            val tool = container.tools[call.name]
            if (tool == null) {
                results += ToolResultItem(call.id, call.name, "ERROR: no such tool '${call.name}'.", true); continue
            }
            val args = when (val v = ToolValidator.validate(tool.spec, call.argumentsJson)) {
                is ToolValidator.Outcome.Invalid -> {
                    results += ToolResultItem(call.id, call.name, "INVALID ARGUMENTS: ${v.reason}. Fix and retry.", true); continue
                }
                is ToolValidator.Outcome.Valid -> v.args
            }
            when (val d = container.policy.decide(tool.spec, origin, tool.needsConfirmation(args))) {
                is PermissionPolicy.Decision.Deny -> {
                    val r = ToolResult.denied(d.reason); log(tool, args, r)
                    results += ToolResultItem(call.id, call.name, render(r), true)
                }
                PermissionPolicy.Decision.Allow -> {
                    val r = execute(tool, args, origin)
                    results += ToolResultItem(call.id, call.name, render(r), r.status.isError(), r.image)
                }
                PermissionPolicy.Decision.NeedsConfirmation -> {
                    _phase.value = AssistantPhase.Executing("Preparing: ${tool.spec.label}")
                    when (val pv = safePreview(tool, args, origin)) {
                        is PreviewOutcome.Blocked -> results += ToolResultItem(call.id, call.name, render(pv.result), pv.result.status.isError())
                        is PreviewOutcome.Ready -> {
                            val p = PendingConfirmation(calls, i, tool, pv.resolvedArgs ?: args, results.toList(), origin, pv.confirmationPrompt)
                            pending = p
                            askConfirmation(p)
                            return false
                        }
                    }
                }
            }
        }
        history += ToolResults(results)
        if (loopAfter) runLoop(origin)
        return true
    }

    private suspend fun safePreview(tool: Tool, args: ToolArgs, origin: Origin): PreviewOutcome = try {
        tool.preview(args, ToolContext(container.app, container, origin))
    } catch (e: Exception) {
        PreviewOutcome.Blocked(ToolResult.failed("Could not prepare: ${e.message}"))
    }

    private fun askConfirmation(p: PendingConfirmation) {
        _phase.value = AssistantPhase.AwaitingConfirmation(p.prompt)
        _transcript.tryEmit(TranscriptLine(false, p.prompt))
        if (p.origin == Origin.ROUTINE) {
            container.notifier.postConfirmationRequest(p.prompt)
        } else {
            speechSink?.onSentence(p.prompt)
            speechSink?.onTurnComplete(expectsReply = true)
        }
    }

    private suspend fun execute(tool: Tool, args: ToolArgs, origin: Origin): ToolResult {
        _phase.value = AssistantPhase.Executing(tool.spec.label)
        val result = try {
            // A barge-in must not abort an action halfway (e.g. between opening WhatsApp and pressing Send).
            withContext(NonCancellable) { withTimeout(TOOL_TIMEOUT_MS) { tool.execute(args, ToolContext(container.app, container, origin)) } }
        } catch (e: TimeoutCancellationException) {
            ToolResult.unverified("${tool.spec.label} took too long; it may not have completed.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "tool ${tool.spec.name} failed", e)
            ToolResult.failed("Error while running ${tool.spec.label.lowercase()}: ${e.message?.take(160)}")
        }
        withContext(NonCancellable) { log(tool, args, result) }
        return result
    }

    private suspend fun callModel(origin: Origin): LlmResponse? {
        val settings = container.settings.current
        val memories = container.db.memory().all()
        val req = LlmRequest(
            system = SystemPrompt.build(settings),
            context = SystemPrompt.context(settings, memories, container.modes.active.value),
            history = trimmedHistory(),
            tools = container.tools.specs,
            maxTokens = 4096,
        )
        val chunker = SentenceChunker { s -> if (origin != Origin.ROUTINE) speechSink?.onSentence(s) }
        val primary: LlmProvider = container.providers.active()
        var attempt = 0
        while (true) {
            try {
                val provider = if (attempt >= 2) container.providers.offline else primary
                val started = System.currentTimeMillis()
                val r = provider.complete(req) { delta ->
                    if (_phase.value !is AssistantPhase.Speaking) _phase.value = AssistantPhase.Speaking()
                    chunker.push(delta)
                }
                chunker.flush()
                Log.i(TAG, "${provider.id} replied in ${System.currentTimeMillis() - started}ms (tools: ${r.message.toolCalls.joinToString { it.name }.ifBlank { "none" }})")
                if (r.message.text.isNotBlank()) _transcript.tryEmit(TranscriptLine(false, r.message.text))
                return r
            } catch (e: CancellationException) {
                throw e
            } catch (e: LlmException) {
                attempt++
                Log.w(TAG, "LLM error (attempt $attempt): ${e.message}")
                when {
                    e.final -> { finishWith(e.message.orEmpty(), origin, error = true); return null }
                    e.retryable && attempt == 1 -> delay(800)
                    settings.offlineFallback && primary !is OfflineProvider && attempt < 3 -> attempt = 2
                    else -> { finishWith("I can't reach the AI service right now. ${e.message?.take(80)}", origin, error = true); return null }
                }
            } catch (e: java.io.IOException) {
                attempt++
                if (settings.offlineFallback && primary !is OfflineProvider && attempt < 3) attempt = 2
                else { finishWith("I'm offline and can't do that right now.", origin, error = true); return null }
            }
        }
    }

    /** Keep the last N turns, cutting only at a user message so tool calls stay paired with results. */
    private fun trimmedHistory(): List<ChatItem> {
        var start = 0
        if (history.size > MAX_HISTORY) {
            start = history.size - MAX_HISTORY
            while (start < history.size && history[start] !is UserMessage) start++
            // A long multi-step task has no user message in the window: keep the whole current task instead.
            if (start >= history.size) start = history.indexOfLast { it is UserMessage }.coerceAtLeast(0)
        }
        return compactScreens(history.subList(start, history.size).toList())
    }

    /**
     * Screen readings are large and only the latest ones matter. Keep the newest screenshot and the
     * newest [KEEP_SCREENS] element lists; older ones become a one-line placeholder.
     */
    private fun compactScreens(items: List<ChatItem>): List<ChatItem> {
        var imagesLeft = 1
        var screensLeft = KEEP_SCREENS
        return items.asReversed().map { item ->
            if (item !is ToolResults) return@map item
            ToolResults(item.results.asReversed().map { r ->
                var out = r
                if (out.image != null) { if (imagesLeft > 0) imagesLeft-- else out = out.copy(image = null) }
                val i = out.content.indexOf(SCREEN_MARK)
                if (i >= 0) { if (screensLeft > 0) screensLeft-- else out = out.copy(content = out.content.substring(0, i) + " [older screen omitted]") }
                out
            }.asReversed())
        }.asReversed()
    }

    private suspend fun finishWith(text: String, origin: Origin, error: Boolean = false, addToHistory: Boolean = true, alreadyStreamed: Boolean = false) {
        if (addToHistory && text.isNotBlank()) history += AssistantMessage(text)
        if (text.isNotBlank()) {
            if (!alreadyStreamed) {
                _transcript.tryEmit(TranscriptLine(false, text))
                if (origin != Origin.ROUTINE) speechSink?.onSentence(text)
            }
            container.db.conversation().insert(ConversationEntity(role = "assistant", text = text))
        }
        if (origin == Origin.ROUTINE && text.isNotBlank()) container.notifier.postRoutineResult(text)
        speechSink?.onTurnComplete(expectsReply = text.trimEnd().endsWith("?"))
        if (error) {
            _phase.value = AssistantPhase.Error(text); delay(2500)
        }
        if (_phase.value !is AssistantPhase.Speaking) _phase.value = AssistantPhase.Idle
    }

    private suspend fun log(tool: Tool, args: ToolArgs, r: ToolResult) {
        val redacted = if (tool.spec.risk == Risk.SENSITIVE || !container.settings.current.storeHistory) "(details hidden)" else args.toString().take(300)
        container.db.activity().insert(
            ActivityEntity(tool = tool.spec.name, label = tool.spec.label, args = redacted, status = r.status.name, message = r.message.take(500))
        )
    }

    private fun render(r: ToolResult): String = buildString {
        append(r.status.name).append(": ").append(r.message)
        r.data?.let { append(" [data: ").append(it.toString().take(3000)).append("]") }
    }

    private fun ResultStatus.isError() = this == ResultStatus.FAILED || this == ResultStatus.DENIED

    /** Wait until the agent is idle (used by routines so they don't overlap a live conversation). */
    suspend fun awaitIdle() { phase.first { it is AssistantPhase.Idle || it is AssistantPhase.WakeWordListening } }

    companion object {
        private const val TAG = "JarvisAgent"
        /** Enough for real app tasks (open, search, pick, fill, review) while still bounded. */
        private const val MAX_STEPS = 40
        private const val MAX_HISTORY = 120
        private const val KEEP_SCREENS = 2
        /** Marks the screen dump inside a tool result so old ones can be compacted. Matches ScreenTools. */
        const val SCREEN_MARK = "\n<screen>"
        private const val TOOL_TIMEOUT_MS = 30_000L
    }
}
