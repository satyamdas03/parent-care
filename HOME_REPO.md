# Home: Parent Care

The one page to read before working on this repo. It says what we are building, where things stand and what comes next. It must change in the same push as the work it describes.

## Current status

**Phase:** building stage 1. The design and the implementation plan are committed; app code is being written.

**In the repo today:** this page, the README, the checks that keep this page current, the design and plan under `docs/`, and the offline rules in `android/core` with 50 passing JVM tests. The Android app is being added.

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

- Added the offline rules in `android/core`: append-only event log with a tail repair and checksum, schedule maths, consent and mute, missed reminders split into "tablet was off" and "shown, no response", the recording gate and the upload outbox. 50 JVM tests pass. Not yet exercised on a device.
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
```
<!-- AUTO:END -->
