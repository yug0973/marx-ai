# JARVIS: a voice agent for Android

JARVIS is an Android assistant that listens for "Hey Jarvis", understands English, Hindi and Hinglish, plans multi-step tasks with an LLM (Claude, OpenAI or Gemini), and carries them out on the phone: WhatsApp, calls, alarms, navigation, settings, reminders and routines. It confirms anything that contacts people, checks whether each action actually worked, and reports the result truthfully.

> Status: first version. It compiles, passes Android Lint with no errors, the 22 unit tests pass, and `assembleDebug` produces an APK. It has **not been run on a phone yet**, so expect on-device tuning, especially for WhatsApp's UI IDs and OEM call behaviour.

## What it does

| Area | How it works | Verified? |
|---|---|---|
| "Message Rahul on WhatsApp saying…" | Contact resolution → you confirm → click-to-chat link opens the chat with the text → Accessibility presses **Send** → looks for the sent bubble | Yes, when Accessibility is on. Otherwise it says the chat is open and you need to tap Send |
| Group messages | Accessibility drives WhatsApp search → chat → type → Send | Best effort (WhatsApp UI changes) |
| "Read my unread WhatsApp messages" / "What did I miss?" | NotificationListener captures MessagingStyle notifications into Room, ranks them, and the LLM summarises | n/a |
| "Reply to Priya…" | Uses WhatsApp's own inline-reply action from the notification (RemoteInput) | Yes: checks that the notification shows the reply |
| "Call Dad" / "Call back the last caller" | Contacts + memory aliases (`contact:dad`) → confirm → `TelecomManager.placeCall` | Yes: call state goes off-hook |
| "Answer it" / "Decline" / "Hang up" | InCallService if JARVIS is the default phone app, otherwise `TelecomManager` | Yes: call state |
| Call rules (auto-answer family, decline unknown at night…) | `CallScreeningService` role + phone-state listener + rule engine | Logged on the Calls screen |
| Alarms, timers | `AlarmClock` intents | Alarms: checks `AlarmManager.nextAlarmClock`. Timers: can't be read back |
| Bluetooth / Wi-Fi / data | System panels or the system "turn on Bluetooth?" prompt (apps can't toggle these silently) | Reported as "panel opened" |
| Volume, flashlight, brightness, DND modes | Official APIs | Yes: read back |
| Reminders, routines | WorkManager + Room. Routines run an instruction through the agent; anything sensitive waits for a tap on a notification | Yes: work is enqueued |
| Calendar, weather, briefing, clipboard, email drafts | CalendarContract, Open-Meteo, ClipboardManager, `mailto:` | Varies, as the tool reports |
| Screen control | Accessibility: read, tap, type, scroll, back/home/screenshot/lock | Never in banking, payment or password apps. "Pay/send/delete…" taps need confirmation |

## Setup

1. **Open in Android Studio** (Narwhal or newer, JDK 17+). The Gradle wrapper (8.13) is included.
2. Build and install: `./gradlew installDebug`. Run the unit tests with `./gradlew testDebugUnitTest`.
3. In the app, go to **Settings**:
   - Choose a provider and paste its API key (stored encrypted with the Android Keystore). With no key, JARVIS runs in **Offline** mode with basic commands.
   - For "Hey Jarvis", add a free **Picovoice AccessKey** (console.picovoice.ai) and turn on the wake word. By default it uses Porcupine's built-in "Jarvis" keyword. For a true "Hey Jarvis" model, train one in Picovoice Console and put it at `app/src/main/assets/hey-jarvis_android.ppn`.
4. Open **Permissions** (shield icon) and grant what you want to use. Each item says what it's for.

## Architecture (short)

```
voice/            Porcupine wake word → SpeechRecognizer (on-device first) → TTS (sentence-streamed, interruptible)
agent/            AgentOrchestrator: context → LLM plan → validate → policy → confirm → execute → verify → loop
agent/tools/      ToolSpec / ToolValidator / PermissionPolicy / ToolRegistry  +  impl/ (40 tools)
llm/              Claude, OpenAI, Gemini over one OkHttp SSE layer; Offline (rule-based) provider = mock & fallback
telecom/          CallScreeningService, InCallService, CallCoordinator, rule engine, CallController
service/          Voice foreground service, Accessibility, NotificationListener, QS tile, boot receiver
automation/       WorkManager reminders/routines, DND modes, notifications
data/             Room (conversation, activity, memory, rules, call events, routines, reminders, notifications), settings, SecureStore
ui/               Compose: Home (orb), Conversation, Routines, Calls, Activity, Permissions, Settings, in-call screen
```

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the agent loop and safety model, and [docs/CALLS.md](docs/CALLS.md) for what Android does and doesn't allow with phone calls.

## Things to know before shipping

- **Play Store policy.** Call log, SMS, Accessibility and default-dialer use all need policy declarations, and Google restricts Accessibility to apps whose main purpose is helping users. A personal sideloaded build is fine. For Play distribution, plan the declarations or ship a reduced build.
- **WhatsApp** has no public send API for personal accounts. JARVIS uses the click-to-chat link and the Accessibility service. View IDs (`com.whatsapp:id/send`, `entry`, `menuitem_search`) can change with WhatsApp updates; every step falls back to content descriptions and reports honestly when it can't verify.
- **Battery.** Only Porcupine runs continuously. Ask users to set JARVIS to "Unrestricted" battery. On Android 14+, the microphone service can only start while the app is visible, so after a reboot JARVIS posts a "tap to resume" notification.
- **Privacy.** Audio stays on the device until the wake word fires. What you say, tool results and approved memories go to the chosen LLM provider. Outgoing message text is never stored in the Activity log.
