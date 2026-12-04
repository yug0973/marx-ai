# Phone calls: what Android allows

I checked these APIs before deciding what to build. Summary: JARVIS can **detect, identify, announce, answer, decline, hang up, and apply rules** to calls. It **cannot hold an AI voice conversation inside a cellular call**, and does not pretend to.

## APIs

| API | What a normal app gets | Used for |
|---|---|---|
| `PhoneStateListener` / `TelephonyCallback` + `READ_PHONE_STATE` (+ `READ_CALL_LOG` for the number) | Ringing / off-hook / idle for every call | Announcing callers, auto-answer rules, releasing the mic during calls |
| `CallScreeningService` (role `ROLE_CALL_SCREENING`, Android 10+) | Allow, reject, silence or skip the notification **before the phone rings**. No audio. Android may not consult a non-dialer screening app for numbers already in contacts. | Decline/silence rules, unknown-caller handling |
| `TelecomManager.acceptRingingCall()` / `endCall()` + `ANSWER_PHONE_CALLS` | Answer/hang up. Deprecated since Android 10, and some OEMs ignore it | Fallback answer/decline/hang-up |
| `InCallService` (default dialer, `ROLE_DIALER`) | Full call control (answer, reject with SMS, disconnect, mute, speaker). The app must provide the in-call UI | Optional "most reliable" mode; JARVIS ships a minimal in-call screen and dialer |
| Call audio (`AudioSource.VOICE_CALL`, `CAPTURE_AUDIO_OUTPUT`) | **Not available**: signature/privileged permissions only. Cellular voice goes through the modem. | none |

## Why there's no "AI talks to the caller"

To converse, JARVIS would need to hear the caller (downlink audio) and inject speech (uplink). On stock Android neither is available to third-party apps, including default dialers. Google's own Call Screen is a privileged system feature on Pixel. Workarounds like playing TTS through the speakerphone into the mic are unreliable, fail on many devices, leak the conversation to the room, and can't hear the caller reliably. That isn't good enough to ship.

## What JARVIS does instead

- **Announce:** "Rahul is calling. Say answer or decline." Then it listens.
- **Rules** (Calls screen, or by voice: "Automatically answer calls from my family"): match everyone, contacts, starred, unknown or specific people, within a time window, then announce / auto-answer / decline / silence / **decline and text a callback note**.
- **Callback note:** the caller gets an SMS that clearly identifies JARVIS as an automated AI assistant and invites them to reply. Their reply arrives as a normal notification, which JARVIS can read and summarise. It's opt-in per rule. JARVIS never pretends to be you, and the disclosure is added automatically if a custom message lacks it.
- **No recording.** JARVIS never records calls.

## Emergency safeguards

- JARVIS never places calls to emergency numbers (`TelephonyManager.isEmergencyNumber`).
- Call rules never answer, reject or silence calls from emergency numbers, or **any** call within 30 minutes of an outgoing emergency call, since that could be the emergency service calling back.
- Voice commands won't answer, decline or hang up a call JARVIS can identify as an emergency call.
- The mic and TTS are released for the whole duration of any call.

## OEM notes

- Xiaomi/MIUI, Oppo/ColorOS, Vivo: battery managers may kill the voice service; users need "Autostart" and "No restrictions".
- Some OEM builds ignore `acceptRingingCall`. JARVIS detects this (the call keeps ringing) and suggests the default-dialer mode.
