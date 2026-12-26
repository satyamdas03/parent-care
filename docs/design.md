# Parent care tablet — design

Status: proposed for the first version. Owners have not confirmed the choices marked **owner decision**.

This document is the spec. `docs/plan.md` is the implementation plan that follows it.

## 1. What this is

An Android tablet in a parent's home that behaves like a photo frame. It reminds the parent about medicine, asks one spoken question a day, records the answer when the parent presses a button, and keeps the recording until it can be uploaded. Children use a web page that is not part of this stage.

The first version is a **pilot build**: three homes, one month, no cloud account, no family data.

### In scope for this stage

- Family photos on screen, from bundled placeholder images.
- One spoken question a day, played at a set time.
- Answer recording that starts only on a button press, is saved locally first, and uploads later (uploader is a stub).
- Medicine reminders with a big **Done** button, including from the notification.
- A clear mute that silences audio and blocks recording.
- A consent screen the parent must accept before any recording, and a way to withdraw it.
- Counts of questions played, questions answered and clips played, plus reminder and upload facts.
- Survives reboot, app update and time or timezone change.
- For the pilot only: a small server on one computer and a children's web page, reachable on the same machine or over `adb reverse` from a tablet. It stores the audio, lists the facts, and lets the family set reminder times and leave a voice note.

### Out of scope, deliberately

No language model, live speech recognition, text to speech service, voice cloning, health advice or rescue promise. No cloud projects, accounts or deploys; the pilot server runs locally and binds to `127.0.0.1`. No video call, pill count, SOS or fall detection.

### Vocabulary

**Done** means the button was pressed. It never means the medicine was taken. This word choice is a safety rule, not a style preference: it must hold in code, in the UI, in the event names and in the counts.

## 2. Constraints

- The repository is public. No recordings, family details, plan PDF, transcript, pricing or strategy in it.
- The build must work offline at runtime. Network is only ever needed by a future uploader.
- No new cloud accounts, no spending, no deploys in this stage.
- The tablet's language, voice, tablet model and number of parents per home are **owner decisions**. None may be hard-coded.
- Cheap tablets may kill background work. The app must not depend on staying alive in memory.
- `minSdk 26`, `targetSdk 35`, Kotlin, JDK 17.

## 3. Architecture

```text
android/
  core/        pure Kotlin JVM library: all rules, no Android imports
  app/         Android UI, alarms, recorder, files; thin
docs/          this document and the plan
```

The split exists so the rules that matter — schedules, missed reminders, consent, the outbox — are tested on the JVM in milliseconds, without an emulator. The Android layer only does four things: show screens, set alarms, record audio, read and write files.

### Core model: an append-only event log

Every fact is an event appended to a log file, `files/events.tsv`. Current state is the log replayed from the start. There is no mutable database.

Why:

- A crash mid-write can lose at most the last, torn line; the rest still replays.
- Counts are derived, so they cannot drift out of step with reality.
- An event is a fact with a timestamp, which is what the pilot needs to read later.
- "Never upload twice" and "Done pressed twice" become idempotency rules over stable ids.

The log is small: roughly ten events a day per home. Reading it whole on each query is fine.

### Core types

```kotlin
interface Clock { fun now(): Instant; fun zone(): ZoneId }

enum class ConsentStatus { NOT_ACCEPTED, ACCEPTED, WITHDRAWN }

data class Reminder(val id: String, val label: String, val time: LocalTime)
data class ReminderPlan(val reminders: List<Reminder>)
data class QuestionPlan(val time: LocalTime)

data class ReminderKey(val reminderId: String, val dueAt: Instant)
data class ReminderRecord(val shown: Boolean, val doneAt: Instant?, val missedAt: Instant?)

enum class RecordingKind { QUESTION_ANSWER }
enum class OutboxStatus { QUEUED, UPLOADED, FAILED, DELETED }
data class OutboxEntry(
    val recordingId: String,
    val fileName: String,
    val recordedAt: Instant,
    val kind: RecordingKind,
    val status: OutboxStatus,
    val attempts: Int,
)

data class State(
    val consent: ConsentStatus,
    val muted: Boolean,
    val reminders: Map<ReminderKey, ReminderRecord>,
    val questionsPlayed: Set<String>,          // questionId, unique per day
    val answers: Map<String, String>,          // questionId -> recordingId
    val outbox: Map<String, OutboxEntry>,      // recordingId -> entry
    val clipsPlayed: Int,
    val lastReconciledAt: Instant?,
) {
    val canRecord: Boolean get() = consent == ConsentStatus.ACCEPTED && !muted
    fun counts(): Counts
}

data class Counts(
    val questionsPlayed: Int,
    val questionsAnswered: Int,
    val clipsPlayed: Int,
    val remindersShown: Int,
    val remindersDone: Int,
    val remindersMissed: Int,
    val uploadsPending: Int,
)
```

`ReminderKey` uses the *scheduled* instant, not the tap time, so the same occurrence can never be counted twice.

### Event types

`CONSENT_ACCEPTED`, `CONSENT_WITHDRAWN`, `MUTED`, `UNMUTED`, `REMINDER_SHOWN`, `REMINDER_DONE`, `REMINDER_MISSED`, `QUESTION_PLAYED`, `QUESTION_ANSWERED`, `CLIP_PLAYED`, `RECORDING_QUEUED`, `RECORDING_UPLOADED`, `RECORDING_FAILED`, `RECORDING_DELETED`, `RECONCILED`.

Each event has an `id`, an `at` instant, a type and string fields. `EventCodec` writes one escaped, tab-separated line per event with a version prefix. A line that does not decode is skipped, never fatal.

## 4. Scheduling

All time arithmetic uses `java.time` with an explicit `ZoneId` from the `Clock`, never the device default at the call site. That is what makes timezone changes testable.

- `Schedule.nextOccurrence(after, zone, time)` returns the next instant strictly after `after`.
- `Schedule.occurrencesBetween(fromExclusive, toInclusive, zone, time)` enumerates occurrences, looking at the calendar dates that overlap the window. A time that does not exist on a daylight-saving day is shifted forward by `ZonedDateTime`, and a repeated time resolves to its earlier offset; both are covered by tests even though India has no DST today.
- The next alarm across a plan is the earliest next occurrence of any reminder, and separately the next question.

### Alarms on Android

- One `setAlarmClock` per pending item: question and medicine. `setAlarmClock` is the only alarm type that fires normally in Doze, and it needs the exact-alarm permission.
- The pilot declares `USE_EXACT_ALARM` (granted at install on Android 13+). This is acceptable for sideloaded pilot tablets; a Play release would need `SCHEDULE_EXACT_ALARM` with a user grant, or a policy review. A later Play release is **owner decision**.
- Alarms are re-armed after firing, on `BOOT_COMPLETED`, on `TIME_SET`, on `TIMEZONE_CHANGED`, on `MY_PACKAGE_REPLACED`, and whenever the app opens. Each re-arm recomputes from the current time, so a duplicate re-arm is harmless.
- Android clears alarms on shutdown. The boot receiver re-creates them. The app must have been launched once since install for the receiver to run.
- A reminder is identified by its id and the scheduled **local date**, never by an instant, so a timezone change cannot turn one morning into two doses.
- At most three sounds per dose: the alarm, then two repeats three minutes apart, then silence. The panel stays on screen until Done or until the two-hour grace period ends.
- A notification is posted only when the app is not in front. When it is, the app shows its own panel and rings a short chime, so a banner never covers the parent's buttons. Kiosk mode can hide notifications entirely, which is why the app screen has to carry the reminder itself.

### Missed while the tablet was off

`reconcile(plan, now)` looks at occurrences after `lastReconciledAt` and up to `now`. An occurrence with no Done event, and more than the grace period past, becomes `REMINDER_MISSED`. On the very first run there is no `lastReconciledAt`, so it records nothing and only starts the clock; otherwise a fresh install would report a week of imaginary misses.

Grace period: two hours. **Owner decision** if the pilot wants a different window.

## 5. Recording and the outbox

Flow:

1. The parent presses **Answer**. The app checks `state.canRecord`. If false, it says why and records nothing.
2. A recording id is generated, the file goes to `files/recordings/pending/<id>.aac` with a `<id>.q` sidecar holding the question id, and `RECORDING_QUEUED` is appended **when recording stops**, not when it starts. A crash mid-recording leaves an orphan file; at startup it is attached to its question and marked recovered, unless consent was absent or withdrawn, or the file is under a kilobyte. AAC in ADTS, not MP4, so the bytes written before a crash remain decodable.
3. `OutboxProcessor.flush(uploader)` walks queued entries and calls `uploader.upload(entry)`.
4. Success appends `RECORDING_UPLOADED`; the app moves the file to `recordings/sent/`. Failure appends `RECORDING_FAILED` with a reason and leaves it queued.

Exactly-once delivery is impossible from the client: a crash between the upload and the log write causes one retry. The contract is **at-least-once with a stable idempotency key**: `entry.recordingId` is that key, and a future server must deduplicate on it. The code must never rely on a second upload not happening.

Uploads run on a single background thread, one at a time, started on app open, after a recording, and when connectivity returns. A `403` means the server has not yet seen consent, so the entry stays queued and events are pushed first; a `409` means the recording id belongs to another home and nothing was stored, so it is never treated as success. A `2xx` marks the upload and moves the file from pending to sent.

## 6. Consent and mute

Consent has three states and only one of them allows recording.

- First run shows the consent screen. Nothing is recorded before acceptance. Accepting appends `CONSENT_ACCEPTED` with the instant.
- Withdrawing appends `CONSENT_WITHDRAWN`, deletes every pending recording file, and marks those outbox entries deleted. It does not silently keep audio.
- The consent text must list, in the parent's language: what is recorded, when, who hears it, how long it is kept, and how to stop. The actual translation is **owner decision**; the build ships marked placeholders.

Mute is a toggle with a permanent, obvious control on the main screen.

- While muted: the question is not played aloud, no chime plays, and recording is blocked.
- While muted: medicine reminders still appear on screen as text, because a silent screen is worse than a silent reminder. **Owner decision** if mute should suppress reminders entirely.

Mute and consent are different: mute is a daily convenience the parent controls; consent is the legal basis for processing. Neither implies the other.

## 7. Counts

Derived from events, never stored as counters:

| Count | Derived from |
|---|---|
| Questions played | distinct `questionId` in `QUESTION_PLAYED` |
| Questions answered | distinct `questionId` in `QUESTION_ANSWERED` |
| Clips played | number of `CLIP_PLAYED` events |
| Reminders shown | distinct `ReminderKey` in `REMINDER_SHOWN` |
| Reminders done | distinct `ReminderKey` in `REMINDER_DONE` |
| Reminders missed | distinct `ReminderKey` in `REMINDER_MISSED` |
| Uploads pending | outbox entries with status `QUEUED` or `FAILED` |

A question is "played" only when its audio actually starts, not when the screen appears. The pilot's pass criterion depends on that distinction.

## 8. The Android layer

Thin, and deliberately boring:

- `MainActivity` — one full-screen screen. Photo slideshow, the question panel, the medicine panel, mute. No navigation drawer, no tabs, no menus a parent has to learn.
- `SettingsActivity` — counts, consent status, withdraw consent, delete recordings, and a clearly marked testing section. Reached by a small, deliberate corner control.
- `ConsentActivity` — first run only. Big text, one accept button, one "not now".
- `AlarmScheduler`, `AlarmReceiver`, `BootReceiver`, `TimeChangeReceiver`, `DoneReceiver`.
- `Recorder` — `MediaRecorder`, AAC in ADTS, 16 kHz mono, 32 kbps, five-minute cap with a soft warning at four and a half minutes and no forced cut.
- `PromptVoice` — renders a prompt's text to a cached WAV with the device's own TTS so the pipeline is real without a speech vendor. If the engine or language is missing, the app shows the prompt as text and says audio is unavailable. The voice in the pilot is **owner decision**; the child-recorded-voice path is a later swap behind the same interface.
- `FileEventStore`, file moves, `HttpUploader`, `AppGraph` (manual dependency wiring; no DI framework).
- `Sync` — registration by a one-time pairing code, event push from the last acknowledged index, settings pull, voice-note download, and a purge request that is retried until the server confirms. The family token never reaches the tablet.
- Settings is behind a three-second press on a small corner control, because it contains withdrawal; the consent text tells the parent exactly how to reach it. The reminder and question editors are debug-only: the family page owns those times.

### Deployment assumptions

- Tablets are provisioned by us, not the family's own, because kiosk and alarm behaviour both want a device with no accounts.
- Device-owner provisioning and kiosk lock are deployment steps, not app code, in this stage. The app sets `FLAG_KEEP_SCREEN_ON` and turns the screen on for the question, and that is all.
- `USE_EXACT_ALARM` and full-screen intents are acceptable for a sideloaded pilot; both need review before any store release.

## 9. Failure modes and the decision taken

| Failure | Behaviour |
|---|---|
| Tablet rebooted overnight | Boot receiver reconciles, records missed reminders, re-arms alarms |
| App killed mid-recording | The orphan `.aac` and its question sidecar are recovered into the outbox at next start, marked recovered |
| Server has not seen consent (403) | Upload stays queued; events are pushed before the next attempt |
| Recording id belongs to another home (409) | Treated as a failure, never as stored |
| Pairing code wrong, expired or too many tries | Plain messages for 401, 429, missing code and no server |
| Clock or timezone changed | Re-arm recomputes; no duplicate occurrences because keys use scheduled instants |
| Alarm fires while app is dead | Notification; Done works from the notification without opening the app |
| WiFi down for days | Recordings stay queued; uploads resume; counts are unaffected |
| App killed mid-upload | Entry stays queued; retry uses the same id |
| Parent presses Done twice | Second press is ignored for the same `ReminderKey` |
| Parent presses Answer while muted or consent withdrawn | Nothing recorded; the screen explains why |
| Consent withdrawn with recordings pending | Files deleted, entries marked deleted, no further upload |
| Disk full or recorder fails | No event is written; the parent sees a plain failure message, not a silent loss |
| Corrupt or torn last log line | Skipped on replay; earlier facts survive |
| Prompt audio missing for the language | Prompt shown as text, with a note that audio is unavailable |
| Two parents share the tablet | Out of scope; one data principal per install in this stage |

## 10. Testing

- All rules live in `:core` and are tested on the JVM with `FixedClock`, `InMemoryEventStore` and fake uploader/files. No emulator needed for logic.
- Every test names a behaviour and a fact, not an implementation.
- The Android layer is verified by compilation plus a written manual checklist in `docs/manual-test.md`: fresh install consent, reminder at a set minute, Done from notification, recording after reboot, airplane mode, mute, withdraw consent. That file records what was actually seen and, separately, what was not.
- What cannot be tested here, and must be reported as untested: surviving a real cheap-tablet battery manager, real 24-hour alarm reliability, real microphone quality in a living room, and the behaviour of a real device-owner lock.

## 11. Open questions carried from the research

These remain **owner decisions** and must not be silently decided by code:

1. Which language and script comes first, and whether its TTS voice exists on the tablet.
2. Neutral voice or the child's recorded voice.
3. One or two parents per home.
4. Which tablet model the pilot uses.
5. Grace period before a reminder counts as missed.
6. Whether mute should also silence reminder text.
