# Home: Parent Care

The one page to read before working on this repo. It says what we are building, where things stand and what comes next. It must change in the same push as the work it describes.

## Current status

**Phase:** the first version runs end to end: tablet app, local server and family web page, all in this repository. The tablet records and uploads, the page plays the answer, sends a voice note back, and takes family photos for the frame. Not yet tried on a real tablet, or in a home with a cheap tablet's battery manager.

**In the repo today:** the Android app in `android/` (64 rules tests), the local server in `server/` (15 tests), the family page in `web/`, `scripts/start.sh` and `scripts/test.sh`, the design, plan and manual test notes under `docs/`, and a CI workflow that runs the server tests and the Android rules and build.

## What we are building

A tablet that sits in a parent's home like a photo frame. Their children, who live in another city or country, use a web page.

First version:

- Family photos on screen.
- One spoken question a day. The parent presses a button and answers, and the children get the recording.
- Voice notes back from the children, played on the tablet.
- Medicine reminders with a big "Done" button. "Done" means the button was pressed, not that the medicine was taken.
- A clear mute, and a consent screen for the parent.
- Counts of questions played, questions answered and clips played.

Later, if parents keep using it: video call button, pill count, an "all good?" check, an SOS button that calls the family.

Not building: copies of a child's voice, health advice, any promise of emergency rescue.

## Technical design

Built and running. The owners still decide the language, the voice and the tablet.

| Part | Choice | Why |
|---|---|---|
| Parent's tablet | Native Android app in Kotlin | Reminders must ring offline and return after a restart |
| Children's side | Local web page, opened from a link the server prints | iPhone web notifications only work once the page is on the Home Screen, so the page is the source of truth and notifications are a later extra |
| Data and audio | Local Node server with Node's built-in SQLite, on one computer. No cloud account and no spend; hosting is undecided, and the schema is plain SQL that can move to Postgres later | Keeps the pilot to this machine until someone chooses where a home's server should live |
| Speech | Questions spoken by the tablet's own voice and cached, with a stored recording taking priority | The first version needs no speech vendor, no live recognition and no language model |

Rules that follow from it:

- Save recordings on the tablet first, upload later. A WiFi drop must not look like a parent who stopped answering.
- Record only after the parent presses the button.
- Android alarms are cleared at shutdown, so set them again after boot. `setAlarmClock()` needs an exact-alarm permission.

## Open questions

- Which language comes first?
- Which tablet model do we test on? Some tablets shut down background apps, which would silence reminders.
- Does the daily question use a neutral voice or the child's own recording?

## Next steps

1. Owners answer the open questions: language, voice, tablet model, and one or two parents per home.
2. Try it on a real tablet: the alarm after a reboot, the sound level in a room, and the battery manager on the chosen model.
3. Test the family page on an iPhone, including playing an answer and recording a note.
4. Replace the PLACEHOLDER daily questions and the PLACEHOLDER medicine name with the owners' real words.
5. Put the server somewhere a tablet in another home can reach. Today it only works on the computer that runs it.
6. Then decide whether to make a second version, and only later think about a frame of our own.

## How to run it

```bash
./scripts/test.sh          # server tests, the 64 rules tests and an Android build
./scripts/start.sh         # the server, a family page link and a pairing code
./scripts/start.sh --demo  # the same, with clearly made-up demo content
```

The server needs Node 24 or newer and nothing else. A clone with no Android tools still runs the server; `scripts/test.sh` prints exactly what it skipped and why. On this PC the Android tools are outside the repo: source `/c/Users/shash/android-tools/env.sh` before Gradle, or let `scripts/test.sh` find it.

`scripts/start.sh` reverses port 8787 and installs the debug APK on an attached emulator by itself. For a real tablet on USB it names the device and waits: run `./scripts/start.sh --install` to install on it. The app talks to `http://127.0.0.1:8787` in debug builds, so the tablet must reach this computer through that reverse; a tablet in another home needs the server hosted somewhere it can reach. Enter the pairing code on the tablet within fifteen minutes; it works once.

## Daily log

Newest first. One entry per day, with a line for each push: what changed, why, and anything left broken or unfinished.

### 2026-12-26

- First push to GitHub. The Android check failed there while a third-party action was setting up tools, before our code ran. Removed that action, because GitHub's machines already include Android SDK 35.
- Web refinement with the impeccable and frontend-design skills: serif headings against the sans body, hover and active states, palette selection colour, reduced-motion handling, anchor scroll margins, clearer empty-state copy, and a demo band across the full page width with a clearly made-up answer tone so the demo opens on the main feature. Checked rendered at 390 and 1280 px in Chromium; recording, sending a note, photo upload and saving times all worked. iPhone and Safari remain untested.

- Parent photo screen: clock and date moved to the bottom-left over a soft dark gradient, near-black behind and beside the photo, and a note that has been played now leaves only a small corner "Play again" instead of a full-width button over the picture. Checked in landscape on the emulator with a real photo. The activity is locked to landscape and handles orientation and screen-size changes itself, so rotating mid-recording does not restart it; tested on the emulator by rotating during a recording, which continued and saved and uploaded once on Stop.
- Checked a wrong pairing code on the tablet: the plain message appears, the frame stays paired and the stored device token is unchanged.

- Upgrade safety: opening an older database sets each existing answer's event number to the home's current maximum, so the new withdrawal rule cannot delete an answer that was already there. Re-pairing now resets the sent-events mark on success and keeps the old token if the new code is wrong. Photo and voice-note downloads write to a temporary file and only replace the real one when the length matches and, for photos, the image decodes.
- Web polish from the rendered screenshots: the stray `>` is gone, the top menu lines up with the content column, portrait thumbnails crop from the top, Delete sits below each photo at full tap size, the picker accepts any image and says when the browser cannot open one, and the status bar clears after four seconds (errors stay longer).

- Family photos: the family page adds several at once (resized in the browser to 1920 px JPEG, which strips location and camera data), shows them and deletes them; the server stores JPEG only, caps a home at 200, and serves them to the page and the tablet with home checks; the tablet downloads them for the offline slideshow and drops the ones the family deleted.
- Consent ordering fixed: each recording remembers the home's event number when it arrived, and a withdrawal deletes only audio older than it, so a withdraw-and-accept batch is safe and a later answer survives. Uploads now run in strict order — facts, purge, then audio — and stop if the first two fail. Orphaned and half-written media is cleaned at startup.
- Fixed the clone: executable bits on `gradlew` and both scripts; `test.sh` skips Android with a reason when the SDK is absent and ends `PASS, with N checks skipped`; `start.sh` only installs on an emulator or with `--install`.

- Merged the server and web branches into this one. The app treats a 410 upload as deleted, stops retrying and removes its copy.
- Added `scripts/start.sh` (server, family link, pairing code, and the adb reverse and install when a tablet is attached), `scripts/test.sh` (server tests, rules tests, Android build, one pass/fail line), `scripts/start.sh --demo` with a seeded made-up home, and a CI workflow for the server and Android jobs. The Windows certificate setting moved out of the repo to this PC's Gradle settings, so Linux CI is clean.
- Corrected this page and the README: the design table now describes the local server and web page that exist, not a future Supabase setup, and the run instructions match the scripts.

- Added the local server (`server/`, Node's built-in SQLite, no packages to install) and the family web page (`web/`): play answers, send voice notes, see reminder results, set times, pair a frame, invite family. 11 server tests pass. Runs on this computer only. It stands in for Supabase, which has not been set up.
- Added a one-line log when the app rings itself; it is how the three-sounds check was counted and costs nothing in normal use.
- Finished the device checklist: a dose chimed exactly three times, three minutes apart, then stopped; muting during a recording cancelled it with no file and no queued answer; two child voice notes played oldest first.
- Brought `docs/design.md` in line with what was built: the local pilot server, the server-owned reminder list and pairing code, notifications only when the app is not in front, three sounds per dose, five-minute recordings in ADTS, orphan recovery, and the 403/409 upload rules.
- Tested on the emulator: two reminders from the family page showed one after the other; a reboot re-armed the question alarm and both reminder alarms; withdrawal deleted local pending and sent files, stopped uploads, purged the server copy and left "Recording is off" on screen. Results and remaining gaps in `docs/manual-test.md`.
- Redesigned the parent screens: full-bleed photo with a large clock and date, 52 sp questions on a warm background, one main action about 200 dp tall, a red recording state, hidden system bars, and Settings behind a three-second press. The app rings itself when it is in front instead of covering its own buttons with a notification. Multiple reminders come from the family page as a list. Pairing is now a one-time code; the tablet never receives a family token.
- Ran the full loop on the emulator: consent, reminder, Done, spoken question, recording, upload, and a child's voice note downloaded and played. Details and the list of what is still untested are in `docs/manual-test.md`.
- Fixed the review findings in both core and app: withdrawal now deletes sent copies and blocks any upload after it, a late upload ack cannot revive a deleted recording, a dose before first launch is never reported as missed, Done after "no response" counts once as done, the first Done timestamp is kept, recovery is judged by the permission at recording start, carriage returns survive the log, a complete tail without a newline is kept, and `dueNow` answers what should be on screen after a late boot. 63 JVM tests pass.
- Added the Android app in `android/app`: consent screen, photo frame with placeholder images, spoken daily question from the device's own voice, answer recording only on a button press, medicine reminder with Done in the notification and on screen, mute, counts, and settings. Alarms use `setAlarmClock`, re-arm after boot, time change and app update. `assembleDebug` succeeds and produces a 927 KB APK. Not yet run on a device.
- Added the offline rules in `android/core`: append-only event log with a tail repair and checksum, schedule maths, consent and mute, missed reminders split into "tablet was off" and "shown, no response", the recording gate and the upload outbox. 50 JVM tests pass.
- Added `docs/design.md` (scope, the event log, alarm and consent decisions, failure table) and `docs/plan.md` (test-first tasks from toolchain to screens).

### 2026-12-25

- Created the repo with this page, the README and the checks that keep this page current.

## File map

Written by `scripts/home-repo.sh`. Do not edit by hand.

<!-- AUTO:START -->
```text
.claude/settings.json
.gitattributes
.githooks/pre-commit
.githooks/pre-push
.github/workflows/home-repo.yml
.github/workflows/tests.yml
.gitignore
CLAUDE.md
HOME_REPO.md
README.md
android/.gitignore
android/app/build.gradle.kts
android/app/src/debug/AndroidManifest.xml
android/app/src/debug/res/xml/network_security_config.xml
android/app/src/main/AndroidManifest.xml
android/app/src/main/assets/prompts/en/prompts.tsv
android/app/src/main/kotlin/app/parentcare/tablet/AlarmScheduler.kt
android/app/src/main/kotlin/app/parentcare/tablet/Chime.kt
android/app/src/main/kotlin/app/parentcare/tablet/ConsentActivity.kt
android/app/src/main/kotlin/app/parentcare/tablet/MainActivity.kt
android/app/src/main/kotlin/app/parentcare/tablet/Notifications.kt
android/app/src/main/kotlin/app/parentcare/tablet/ParentCareApp.kt
android/app/src/main/kotlin/app/parentcare/tablet/Player.kt
android/app/src/main/kotlin/app/parentcare/tablet/PromptCatalog.kt
android/app/src/main/kotlin/app/parentcare/tablet/PromptVoice.kt
android/app/src/main/kotlin/app/parentcare/tablet/Receivers.kt
android/app/src/main/kotlin/app/parentcare/tablet/Recorder.kt
android/app/src/main/kotlin/app/parentcare/tablet/SettingsActivity.kt
android/app/src/main/kotlin/app/parentcare/tablet/Sync.kt
android/app/src/main/res/drawable/placeholder_photo_1.xml
android/app/src/main/res/drawable/placeholder_photo_2.xml
android/app/src/main/res/drawable/placeholder_photo_3.xml
android/app/src/main/res/values/config.xml
android/app/src/main/res/values/strings.xml
android/app/src/main/res/values/styles.xml
android/build.gradle.kts
android/core/build.gradle.kts
android/core/src/main/kotlin/app/parentcare/core/Clock.kt
android/core/src/main/kotlin/app/parentcare/core/Event.kt
android/core/src/main/kotlin/app/parentcare/core/EventCodec.kt
android/core/src/main/kotlin/app/parentcare/core/EventStore.kt
android/core/src/main/kotlin/app/parentcare/core/Ids.kt
android/core/src/main/kotlin/app/parentcare/core/Outbox.kt
android/core/src/main/kotlin/app/parentcare/core/ParentCareService.kt
android/core/src/main/kotlin/app/parentcare/core/Schedule.kt
android/core/src/main/kotlin/app/parentcare/core/State.kt
android/core/src/test/kotlin/app/parentcare/core/EventLogTest.kt
android/core/src/test/kotlin/app/parentcare/core/ReminderLifecycleTest.kt
android/core/src/test/kotlin/app/parentcare/core/ReviewFixesTest.kt
android/core/src/test/kotlin/app/parentcare/core/ScheduleTest.kt
android/core/src/test/kotlin/app/parentcare/core/ServiceTest.kt
android/core/src/test/kotlin/app/parentcare/core/StateTest.kt
android/gradle.properties
android/gradle/wrapper/gradle-wrapper.jar
android/gradle/wrapper/gradle-wrapper.properties
android/gradlew
android/gradlew.bat
android/settings.gradle.kts
docs/design.md
docs/manual-test.md
docs/plan.md
scripts/home-repo.sh
scripts/start.sh
scripts/test.sh
server/app.mjs
server/package.json
server/schema.sql
server/seed.mjs
server/start.mjs
server/test/server.test.mjs
web/app.js
web/index.html
web/style.css
```
<!-- AUTO:END -->
