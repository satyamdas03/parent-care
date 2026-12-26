# Manual test on the emulator

Device: Android 15 emulator, 2560x1600 at 320 dpi. App built from this branch, debug APK.
Server: the pilot server run privately on port 8788 and reached through `adb reverse tcp:8787 tcp:8788`.

## What was run and seen

| Check | Result |
|---|---|
| Fresh install, no data | Consent screen appears before anything else. Accepted with the big green button. |
| Notification permission (Android 13+) | Asked once after consent. Reminders cannot appear without it. |
| Microphone permission | Asked when the question panel opens. Recording refuses without it and says so. |
| Medicine reminder at its time | Full-screen panel with the medicine's name and a green Done, about 200 dp tall. Reminder wins over a due question. |
| Done | Marks done, cancels the notification, stops the chime, re-arms. Counts show "Done pressed". |
| Daily question | 52 sp question, large Answer, Hear again. Audio rendered by the device TTS and played; `QUESTION_PLAYED` is written only when playback starts. |
| Recording | Start and stop on the same button, 700 ms double-tap guard, 5-minute cap with a soft warning at 4:30. AAC ADTS, about 112 KB for a minute. |
| Saved | "Saved. Your family will hear this." stays for a few seconds. |
| Upload with no server | Entry stays queued with `RECORDING_FAILED reason=not registered`; nothing is lost. |
| Pairing by code | Code seeded, app registered, received settings and reminder list. |
| Upload after pairing | 112 KB recording reached `server/data/recordings/<id>.aac`; `RECORDING_UPLOADED` logged. |
| Child's voice note | AAC note uploaded through the family API; tablet downloaded it and showed Play; playback started and `CLIP_PLAYED` was logged and synced. |
| Clock set forward by adb | Reminder and question both became due; reminder first, then the question after Done. |
| System bars | Hidden; restored after a permission dialog and hidden again on focus. |

## What is not tested

- **Reboot.** The boot receiver is written and re-arms alarms, but no reboot has been run on the emulator.
- **Repeat sounds.** Three sounds per dose are scheduled (initial plus two repeats at three minutes). Not left to run.
- **Microphone audio quality.** The emulator's microphone is not a real room; the file is non-empty and decodable, but nobody has listened.
- **WebM/MP4 voice notes from a browser.** Only AAC was available to test; the emulator has no `ffmpeg`. MediaPlayer started the AAC note. A browser WebM note must be tried before trusting the child's side.
- **Mute during recording.** Implemented (recording is cancelled and nothing is saved) but not exercised on the device.
- **Withdraw consent.** Implemented with confirmation, local deletion and a retried `/api/purge`; not exercised end to end.
- **Kiosk lock, device owner, cheap-tablet battery managers.** Deployment work, not this build.
