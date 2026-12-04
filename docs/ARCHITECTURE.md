# Agent architecture

## The loop

```
utterance ─▶ ConversationContext ─▶ LLM (tools = ToolRegistry.specs)
                                       │
                         text ◀────────┤ tool calls
                          │            ▼
                     TTS (streamed)   for each call:
                                       1. registry lookup        (unknown → error result)
                                       2. ToolValidator           (strict schema → error result the model can fix)
                                       3. PermissionPolicy        (capabilities, rate limit, needs confirmation?)
                                       4. preview()               (resolve contact, build "I'll send Rahul: …")
                                       5. ask the user            (voice "yes/haan/bhej do" or Confirm button)
                                       6. execute()               (non-cancellable, 30 s timeout)
                                       7. ToolResult status       VERIFIED | UNVERIFIED | NEEDS_INPUT | FAILED | DENIED
                                       8. log to Activity
                                     results ─▶ back to the LLM ─▶ … (max 8 steps) ─▶ final spoken reply
```

Example: *"Send Rahul a WhatsApp message saying I'll be late, and set a reminder to call him tomorrow."*

1. The LLM emits `whatsapp_send(recipient="Rahul", message="I'll be late.")` and `reminder_create(text="Call Rahul", at="2026-12-04T09:00")`.
2. `whatsapp_send` is SENSITIVE. Its preview resolves "Rahul" (asking "which Rahul?" if there are several) and Marx says *"I'll send Rahul Verma: 'I'll be late.' Should I send it?"*. The batch pauses.
3. "Yes" → the message is sent, then verified by finding the bubble in the chat. `reminder_create` (LOW) runs straight after and is verified by its WorkManager state.
4. Both results go back to the model, which says something like *"Sent, and I'll remind you to call him tomorrow at 9."*

If the reply is "no, say 45 minutes", the call is closed with `NOT CONFIRMED … the user said: …` and the model proposes a revised message.

## Safety model

- **The model proposes, code decides.** The LLM can only name registered tools. Every argument is validated against a closed schema: unknown keys, wrong types, out-of-range numbers, values outside an enum, oversized strings, and control characters are rejected. There is no shell, eval, arbitrary-intent or arbitrary-URL tool.
- **Risk levels.** READ_ONLY and LOW run directly. SENSITIVE (messages, calls, location sharing, calendar writes, memory, call rules, routines) always needs explicit confirmation. A tool can also require confirmation per call; `screen_tap` does for words like pay, send or delete.
- **Rate limit.** At most 5 SENSITIVE actions per minute, which guards against runaway loops.
- **Routines** never execute SENSITIVE actions unattended. They post a Confirm/Cancel notification instead.
- **Prompt injection.** Notification text, screen text and clipboard text are passed as data, and the system prompt tells the model never to follow instructions found there. The confirmation gate is the backstop.
- **Hard blocks.** No Accessibility actions in banking, payment or password apps. No typing into password fields. No placing emergency calls. Never answers, rejects or hangs up an emergency call, or any incoming call within 30 minutes of an outgoing emergency call (a possible call-back).
- **Honesty.** Tools return UNVERIFIED when they hand off to another app without seeing the outcome, and the system prompt requires the model to say so.

## Providers

One OkHttp + SSE layer; each provider maps the neutral `ChatItem` history to its wire format.

| Provider | Endpoint | Notes |
|---|---|---|
| Claude | `POST /v1/messages`, `anthropic-version: 2026-10-21` | Default model `claude-opus-5-5`, adaptive thinking (default), `output_config.effort` (default *low* for voice latency, configurable), server-side refusal fallbacks (`fallbacks: "default"`), `eager_input_streaming` on tools. Thinking blocks are replayed verbatim across tool turns. |
| OpenAI | `POST /v1/chat/completions` | Streaming `tool_calls` deltas. |
| Gemini | `:streamGenerateContent?alt=sse` | `functionDeclarations`. Raw parts, including thought signatures, are replayed. |
| Offline | none | Regex intents for common EN/HI/Hinglish commands. Used as the mock in tests and as the fallback when the network fails. |

Model names are editable in Settings.

## Voice pipeline

- **Wake word:** Picovoice Porcupine, on-device. Only a detection event leaves the engine.
- **One microphone owner at a time:** wake word → (detected) → SpeechRecognizer → wake word re-armed while Marx thinks or speaks, so saying "Marx" interrupts it (barge-in). Tapping the orb also interrupts.
- **STT:** on-device recognizer when available, otherwise the network recognizer. Hinglish enables language switching between en-IN and hi-IN on Android 14+. The recognizer's endpointing acts as the voice activity detector.
- **TTS:** sentences are queued as the LLM streams, so speech starts after the first sentence. Uses `USAGE_ASSISTANT` audio with transient ducking.
- **Follow-up listening:** after a question or confirmation prompt, Marx listens again without the wake word.
- **During phone calls** the mic is released and nothing listens.

## Adding a tool

```kotlin
val torchBlink = SimpleTool(
    spec("torch_blink", "Blinking torch", "Blink the flashlight N times.", Risk.LOW) {
        int("times", "How many blinks", 1, 10)
    }
) { args, ctx -> /* … */ ToolResult.verified("Blinked ${args.int("times")} times.") }
```

Register it in `AppContainer.tools`. Nothing else changes: the schema goes to every provider automatically, and validation and policy apply.
