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
| Two reminders from the family page | Both scheduled with their own server ids; the first appeared, Done moved to the second, and both counted separately. |
| Photo screen, landscape | A real family photo filled the frame, near-black bars, clock and date bottom-left over a dark gradient, and a played note left only a small corner "Play again". The frame is locked to landscape and the activity declares the orientation and screen-size changes, so rotating mid-recording does not restart it; tested on the emulator by rotating during a recording, which continued and saved once on Stop. |
| Wrong pairing code | Typed a wrong code in Settings: the plain "wrong or has expired" message appeared, the frame still said it was paired, and the stored device token was unchanged. |
| Offline withdraw, accept, next answer | Proven on the emulator by the peer: after reconnect the old recording's file was gone, the new answer arrived and stayed, and the upload queue emptied. |
| Browser photos to tablet | Two photos added in a real browser reached the tablet's `files/photos` and still showed offline. |
| Family page refinement | Serif headings, hover and active states, palette selection colour, reduced-motion handling, anchor scroll margins, clearer empty-state copy, and a full-width demo band. Checked rendered at 390 and 1280 px in Chromium; playing the made-up answer, recording and sending a note, photo upload and saving times all worked. iPhone and Safari are not tested. |
| Reboot | `adb reboot`, then the boot receiver logged and `dumpsys alarm` showed the question alarm and both reminder alarms re-armed, as Alarm Clock entries. The app was not auto-launched; data and counts survived. |
| Withdraw consent | Confirmation shown; local pending and sent files deleted, `CONSENT_WITHDRAWN` and `RECORDING_DELETED` written; the tablet stopped offering uploads; the server removed the audio file and stamped `deleted_at`; the main screen switched to "Recording is off." |
| Small tablet layout | Repeated at 1280x800 and 160 dpi: the 52 sp question, 200 dp Answer and Hear again all fit without clipping. |
| Three sounds per dose | A reminder at 03:53 chimed at 03:53, 03:56 and 03:59, then stopped; dumpsys showed no fourth repeat. The panel stayed up until Done. |
| Mute during recording | Answer started a recording, then Mute cancelled it: no file left in pending and no `RECORDING_QUEUED` event; the screen switched to "Sound is off. Nothing is recorded." |

## What is not tested

- **Microphone audio quality.** The emulator's microphone is not a real room; the file is non-empty and decodable, but nobody has listened.
- **A slow or flaky connection while photos transfer.** The temporary-file rule is written for it, but every test ran on a fast local link.
- **iPhone and Safari.** Chromium was used for the browser notes and the page.
- **Kiosk lock, device owner, cheap-tablet battery managers.** Deployment work, not this build.

Proven since this file was written: browser MP4 and WebM voice notes both played on the frame, oldest first, and showed as played on the family page; Chromium played the ADTS answer. Safari and iPhone remain untested.
