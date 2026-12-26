# Home: Parent Care

The one page to read before working on this repo. It says what we are building, where things stand and what comes next. It must change in the same push as the work it describes.

## Current status

**Phase:** building stage 1. The core rules are tested and the Android app builds. The local server and the children's page are next.

**In the repo today:** this page, the README, the checks that keep this page current, the design and plan under `docs/`, the offline rules in `android/core` with 50 passing JVM tests, and the Android app in `android/app`.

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

## Proposed technical design

Recommended after research. The owners have not confirmed it yet.

| Part | Choice | Why |
|---|---|---|
| Parent's tablet | Native Android app in Kotlin | Reminders must ring offline and return after a restart |
| Children's side | Web page, with email links as the fallback | iPhone web notifications only work once the page is on the Home Screen |
| Data and audio | Supabase, Mumbai region | Private storage with links that expire |
| Speech | Questions voiced once and stored on the tablet | The first version needs no live speech recognition or language model |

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
2. Build the offline core first: schedules, missed reminders, consent, the recording outbox. In progress.
3. Then alarms, recording and the screens; test on the chosen tablet.

## How to run it

Toolchain lives outside the repo at `C:\Users\shash\android-tools` (JDK 17, Android SDK 35, Gradle 8.13). The environment script is `C:\Users\shash\android-tools\env.sh`; it trusts the Windows certificate store because this machine's HTTPS is re-signed.

```bash
source /c/Users/shash/android-tools/env.sh
cd android
./gradlew :core:test          # rules only, no emulator needed
./gradlew :app:assembleDebug  # builds the APK
```

## Daily log

Newest first. One entry per day, with a line for each push: what changed, why, and anything left broken or unfinished.

### 2026-12-26

- Added the local server (`server/`, Node's built-in SQLite, no packages to install) and the family web page (`web/`): play answers, send voice notes, see reminder results, set times, pair a frame, invite family. 11 server tests pass. Runs on this computer only. It stands in for Supabase, which has not been set up.
- Fixed the review findings in both core and app: withdrawal now deletes sent copies and blocks any upload after it, a late upload ack cannot revive a deleted recording, a dose before first launch is never reported as missed, Done after "no response" counts once as done, the first Done timestamp is kept, recovery is judged by the permission at recording start, carriage returns survive the log, a complete tail without a newline is kept, and `dueNow` answers what should be on screen after a late boot. The app also repaints on a timer and on alarm broadcasts, repeats are no longer cancelled by a re-arm, and there are three sounds per dose at most. 63 JVM tests pass.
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
docs/plan.md
scripts/home-repo.sh
server/app.mjs
server/package.json
server/schema.sql
server/start.mjs
server/test/server.test.mjs
web/app.js
web/index.html
web/style.css
```
<!-- AUTO:END -->
