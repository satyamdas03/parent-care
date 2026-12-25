# Parent care tablet, stage 1 — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A working, tested Android tablet app that runs offline, reminds, asks one question a day, records only on a button press, and never loses a recording.

**Architecture:** All rules live in a pure Kotlin `:core` module driven by an append-only event log, tested on the JVM. A thin `:app` module supplies Android screens, alarms, audio and files. There is no network and no cloud in this stage.

**Tech Stack:** Kotlin 2.0.21, Gradle 8.13, AGP 8.7.3, JDK 17, `minSdk 26`, `compileSdk`/`targetSdk` 35, `java.time`, JUnit 4.13.2. No AndroidX, no DI framework, no coroutines.

**Spec:** `docs/design.md`

## Global Constraints

- `minSdk 26`, `targetSdk 35`, `compileSdk 35`, JDK 17, Kotlin 2.0.21, Gradle 8.13, AGP 8.7.3.
- `:core` has **no Android imports** and no dependency beyond the Kotlin standard library and `java.time`.
- All user-visible text lives in `android/app/src/main/res/values/strings.xml`. No text literals in Kotlin.
- No network code, cloud account, secret or real family data. Uploads go through `StubUploader`.
- "Done" means the button was pressed. Never write or display "taken".
- Recordings start only after a button press and only when `State.canRecord` is true.
- Never `git add -A`; stage files by name. Never commit the PDF, `helper/`, recordings or pricing.
- Every commit updates the written part of `HOME_REPO.md` (current status, and a line under today's date).
- Branch: `build/first-version`. Do not push.
- Run commands from `android/` with `JAVA_HOME` and `ANDROID_HOME` set (see Task 1).

## Review Focus

The five conditions most likely to hurt a real parent, each pinned by a test in the owning task:

1. **Tablet reboots through a dose time** — the reminder must be recorded as missed, not vanish (Task 6).
2. **Clock or timezone changes** — no duplicate reminder the same day and no silently skipped day (Tasks 5, 11).
3. **Double tap on Done, or a crash between upload and log write** — one occurrence counted once, one recording uploaded at most once per attempt with the same key (Tasks 6, 8).
4. **Mute or consent withdrawn at the moment Answer is pressed** — nothing is recorded, and the screen says why (Task 7).
5. **Disk full or recorder failure** — a plain failure message, no event, no silent loss (Task 12).

---

### Task 1: Toolchain

**Files:** none in the repo. Install under `C:\Users\shash\android-tools\`.

**Produces:** `C:\Users\shash\android-tools\env.sh` exporting `JAVA_HOME`, `ANDROID_HOME`, and prepending their `bin` directories to `PATH`.

- [ ] **Step 1: Install JDK 17 without touching the existing Java 8**

```bash
mkdir -p /c/Users/shash/android-tools && cd /c/Users/shash/android-tools
curl -L --ssl-no-revoke -o jdk17.zip "https://api.adoptium.net/v3/binary/latest/17/ga/windows/x64/jdk/hotspot/normal/eclipse?project=jdk"
unzip -q jdk17.zip && rm jdk17.zip && ls -d jdk-17*
```

- [ ] **Step 2: Install the Android command-line tools**

```bash
curl -L --ssl-no-revoke -o cmdline.zip "https://dl.google.com/android/repository/commandlinetools-win-17093898_latest.zip"
mkdir -p android-sdk/cmdline-tools && unzip -q cmdline.zip -d android-sdk/cmdline-tools && rm cmdline.zip
mv android-sdk/cmdline-tools/cmdline-tools android-sdk/cmdline-tools/latest
```

- [ ] **Step 3: Write the environment script**

`C:\Users\shash\android-tools\env.sh`:

```sh
export JAVA_HOME="/c/Users/shash/android-tools/jdk-17.0.13+11"
export ANDROID_HOME="/c/Users/shash/android-tools/android-sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:/c/Users/shash/android-tools/gradle-8.13/bin:$PATH"
```

Adjust the JDK directory name to what Step 1 actually produced.

- [ ] **Step 4: Accept licences and install the SDK packages**

```bash
source /c/Users/shash/android-tools/env.sh
yes | sdkmanager --licenses
sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0" "emulator"
sdkmanager --list_installed
```

Expected: `platforms;android-35` and `build-tools;35.0.0` listed.

- [ ] **Step 5: Install one emulator image and check acceleration**

```bash
sdkmanager "system-images;android-35;google_apis;x86_64"
avdmanager create avd -n parentcare -k "system-images;android-35;google_apis;x86_64" -d pixel_tablet --force
emulator -accel-check
```

If `emulator -accel-check` reports no acceleration, record that and continue: logic tests do not need an emulator, and the emulator becomes "untested" in the report.

- [ ] **Step 6: Install Gradle 8.13 (used only to generate the wrapper)**

```bash
curl -L --ssl-no-revoke -o gradle.zip https://services.gradle.org/distributions/gradle-8.13-bin.zip
unzip -q gradle.zip && rm gradle.zip && gradle -v
```

- [ ] **Step 7: Verify and report**

```bash
source /c/Users/shash/android-tools/env.sh
java -version        # expect 17.x
java8 -version 2>/dev/null || true
node -v              # expect v26.x, unchanged
df -h /c | tail -1   # expect at least 15G free
```

---

### Task 2: Gradle skeleton and the core module

**Files:**
- Create: `android/settings.gradle.kts`, `android/build.gradle.kts`, `android/gradle.properties`, `android/.gitignore`
- Create: `android/core/build.gradle.kts`
- Create: `android/core/src/main/kotlin/in/parentcare/core/Clock.kt`
- Create: `android/core/src/main/kotlin/in/parentcare/core/Ids.kt`
- Test: `android/core/src/test/kotlin/in/parentcare/core/ClockTest.kt`

**Interfaces:**
- Produces: `interface Clock { fun now(): Instant; fun zone(): ZoneId }`; `class FixedClock(var instant: Instant, var zone: ZoneId) : Clock` with `setNow` and `setZone`; `fun interface IdGenerator { fun newId(): String }`; `object UuidIds : IdGenerator`; `class FixedIds(vararg ids: String) : IdGenerator`.

- [ ] **Step 1: Write the failing test**

```kotlin
class ClockTest {
    @Test fun fixedClockCanMoveForwardAndChangeZone() {
        val clock = FixedClock(Instant.parse("2026-12-26T03:30:00Z"), ZoneId.of("Asia/Kolkata"))
        clock.setNow(Instant.parse("2026-12-26T04:30:00Z"))
        clock.setZone(ZoneId.of("Europe/London"))
        assertEquals(Instant.parse("2026-12-26T04:30:00Z"), clock.now())
        assertEquals(ZoneId.of("Europe/London"), clock.zone())
    }

    @Test fun fixedIdsRepeatsInOrder() {
        val ids = FixedIds("a", "b")
        assertEquals("a", ids.newId())
        assertEquals("b", ids.newId())
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `cd android && ./gradlew :core:test --tests '*ClockTest*'`
Expected: build failure, `FixedClock` unresolved.

- [ ] **Step 3: Write the build files and the two small types**

`settings.gradle.kts`: `pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }`, `dependencyResolutionManagement { repositories { google(); mavenCentral() } }`, `rootProject.name = "parentcare"`, `include(":core")`.

`build.gradle.kts`: plugins `kotlin("jvm") version "2.0.21" apply false`, `id("com.android.application") version "8.7.3" apply false`, `id("org.jetbrains.kotlin.android") version "2.0.21" apply false`.

`gradle.properties`: `org.gradle.jvmargs=-Xmx2g -Djavax.net.ssl.trustStoreType=Windows-ROOT`, `android.useAndroidX=false`, `kotlin.code.style=official`.

`core/build.gradle.kts`: `plugins { kotlin("jvm") }`, `kotlin { jvmToolchain(17) }`, `dependencies { testImplementation("junit:junit:4.13.2") }`, `tasks.test { useJUnit() }`.

- [ ] **Step 4: Generate the wrapper and run the tests**

```bash
cd android && gradle wrapper --gradle-version 8.13 && ./gradlew :core:test
```

Expected: `BUILD SUCCESSFUL`, 2 tests pass.

- [ ] **Step 5: Commit**

```bash
git add android/settings.gradle.kts android/build.gradle.kts android/gradle.properties android/.gitignore android/gradlew android/gradlew.bat android/gradle android/core
git commit -m "build: add core Kotlin module and clock"
```

---

### Task 3: Event log

**Files:**
- Create: `android/core/src/main/kotlin/in/parentcare/core/Event.kt`
- Create: `android/core/src/main/kotlin/in/parentcare/core/EventCodec.kt`
- Create: `android/core/src/main/kotlin/in/parentcare/core/EventStore.kt`
- Test: `android/core/src/test/kotlin/in/parentcare/core/EventCodecTest.kt`
- Test: `android/core/src/test/kotlin/in/parentcare/core/FileEventStoreTest.kt`

**Interfaces:**
- Consumes: `IdGenerator`.
- Produces: `enum class EventType` with the fifteen types in `docs/design.md` §3; `data class Event(val id: String, val at: Instant, val type: EventType, val fields: Map<String,String> = emptyMap())`; `object EventCodec { fun encode(e: Event): String; fun decode(line: String): Event? }`; `object Keys` with the field names `reminderId`, `dueAt`, `questionId`, `recordingId`, `fileName`, `kind`, `reason`, `clipId`; `interface EventStore { fun append(event: Event); fun readAll(): List<Event> }`; `class InMemoryEventStore : EventStore`; `class FileEventStore(file: File) : EventStore`.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun everyEventTypeRoundTrips() {
    for (type in EventType.values()) {
        val e = Event("id-1", Instant.ofEpochMilli(1_800_000_000_000), type,
            mapOf(Keys.RECORDING_ID to "r1", Keys.REASON to "no network"))
        assertEquals(e, EventCodec.decode(EventCodec.encode(e)))
    }
}

@Test fun tabsAndNewlinesAreEscaped() {
    val e = Event("id\t2", Instant.EPOCH, EventType.RECORDING_FAILED,
        mapOf(Keys.REASON to "line1\nline2\ttab"))
    val line = EventCodec.encode(e)
    assertFalse(line.drop(4).contains('\t'))  // only field separators after the version
    assertEquals(e, EventCodec.decode(line))
}

@Test fun malformedAndUnknownLinesDecodeToNull() {
    assertNull(EventCodec.decode(""))
    assertNull(EventCodec.decode("v1\tonly\tthree"))
    assertNull(EventCodec.decode("v9\ta\t1\tCONSENT_ACCEPTED"))
    assertNull(EventCodec.decode("v1\ta\t1\tNOT_A_TYPE"))
}

@Test fun aTornLastLineIsSkippedAndEarlierFactsSurvive() {
    val file = File.createTempFile("events", ".tsv").apply { deleteOnExit() }
    val store = FileEventStore(file)
    store.append(Event("1", Instant.EPOCH, EventType.MUTED))
    file.appendText("v1\t2\t1800000\tCONSENT_ACC")
    assertEquals(1, store.readAll().size)
    assertEquals(EventType.MUTED, store.readAll().first().type)
}

@Test fun appendKeepsPreviousEvents() {
    val store = InMemoryEventStore()
    store.append(Event("1", Instant.EPOCH, EventType.MUTED))
    store.append(Event("2", Instant.EPOCH, EventType.UNMUTED))
    assertEquals(listOf("1", "2"), store.readAll().map { it.id })
}
```

- [ ] **Step 2: Run and watch them fail**

Run: `./gradlew :core:test --tests '*EventCodecTest*' --tests '*FileEventStoreTest*'`
Expected: unresolved references.

- [ ] **Step 3: Implement the codec and stores**

Format: `v1<TAB>id<TAB>epochMillis<TAB>TYPE<TAB>key=value...`. Escape `\`, tab and newline in id, keys and values as `\\`, `\t`, `\n`. `FileEventStore.append` opens `FileOutputStream(file, append = true)`, writes one line, flushes, calls `fd.sync()`, and is `synchronized`. `readAll` returns `emptyList()` when the file is absent and drops lines that decode to `null`.

- [ ] **Step 4: Run the tests until green**

Run: `./gradlew :core:test`
Expected: all tests pass.

- [ ] **Step 5: Commit**

```bash
git add android/core/src
git commit -m "feat: append-only event log with crash-tolerant replay"
```

---

### Task 4: State, consent and mute

**Files:**
- Create: `android/core/src/main/kotlin/in/parentcare/core/State.kt`
- Test: `android/core/src/test/kotlin/in/parentcare/core/StateTest.kt`

**Interfaces:**
- Consumes: `Event`, `EventType`, `Keys`.
- Produces: the types in `docs/design.md` §3 (`ConsentStatus`, `ReminderKey`, `ReminderRecord`, `RecordingKind`, `OutboxStatus`, `OutboxEntry`, `State`, `Counts`), plus `fun reduce(state: State, event: Event): State` and `val EmptyState: State`.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun consentStartsUnacceptedAndBlocksRecording() {
    assertFalse(EmptyState.canRecord)
    val s = reduce(EmptyState, Event("1", Instant.EPOCH, EventType.CONSENT_ACCEPTED))
    assertEquals(ConsentStatus.ACCEPTED, s.consent)
    assertTrue(s.canRecord)
}

@Test fun mutedBlocksRecordingWithoutChangingConsent() {
    var s = reduce(EmptyState, Event("1", Instant.EPOCH, EventType.CONSENT_ACCEPTED))
    s = reduce(s, Event("2", Instant.EPOCH, EventType.MUTED))
    assertEquals(ConsentStatus.ACCEPTED, s.consent)
    assertFalse(s.canRecord)
    s = reduce(s, Event("3", Instant.EPOCH, EventType.UNMUTED))
    assertTrue(s.canRecord)
}

@Test fun withdrawingConsentIsStickyAndBlocksRecording() {
    var s = reduce(EmptyState, Event("1", Instant.EPOCH, EventType.CONSENT_ACCEPTED))
    s = reduce(s, Event("2", Instant.EPOCH, EventType.CONSENT_WITHDRAWN))
    assertEquals(ConsentStatus.WITHDRAWN, s.consent)
    assertFalse(s.canRecord)
}

@Test fun laterEventsWithEarlierTimestampsDoNotRewindState() {
    var s = reduce(EmptyState, Event("1", Instant.parse("2026-12-26T00:00:00Z"), EventType.MUTED))
    s = reduce(s, Event("2", Instant.parse("2026-12-25T00:00:00Z"), EventType.UNMUTED))
    assertTrue(s.muted)   // replay order is file order; last line wins
}
```

- [ ] **Step 2: Run and fail.** `./gradlew :core:test --tests '*StateTest*'`

- [ ] **Step 3: Implement.** Replay is in file order; the last matching event wins. `State.counts()` returns the table in §7 of the design. Every other field in `Counts` may be zero until its event type exists.

- [ ] **Step 4: Run green.** `./gradlew :core:test`

- [ ] **Step 5: Commit**

```bash
git add android/core/src
git commit -m "feat: derive consent and mute state from events"
```

---

### Task 5: Schedule arithmetic

**Files:**
- Create: `android/core/src/main/kotlin/in/parentcare/core/Schedule.kt`
- Test: `android/core/src/test/kotlin/in/parentcare/core/ScheduleTest.kt`

**Interfaces:**
- Produces: `object Schedule` with
  - `fun nextOccurrence(after: Instant, zone: ZoneId, time: LocalTime): Instant`
  - `fun occurrencesBetween(fromExclusive: Instant, toInclusive: Instant, zone: ZoneId, time: LocalTime): List<Instant>`
  - `fun nextFor(plan: ReminderPlan, after: Instant, zone: ZoneId): Instant?`
  - `fun occurrencesFor(plan: ReminderPlan, fromExclusive: Instant, toInclusive: Instant, zone: ZoneId): List<Pair<Reminder, Instant>>`
- Also produces `data class Reminder(val id: String, val label: String, val time: LocalTime)`, `data class ReminderPlan(val reminders: List<Reminder>)` with `companion object { fun default(): ReminderPlan }` (one reminder at `LocalTime.of(9, 0)` labelled `medicine_morning`), `data class QuestionPlan(val time: LocalTime)` with `default()` at `LocalTime.of(10, 0)`.

- [ ] **Step 1: Write the failing tests**

```kotlin
private val kolkata = ZoneId.of("Asia/Kolkata")

@Test fun nextOccurrenceIsStrictlyAfterNow() {
    val at8 = Instant.parse("2026-12-26T02:30:00Z")   // 08:00 IST
    val next = Schedule.nextOccurrence(at8, kolkata, LocalTime.of(9, 0))
    assertEquals(Instant.parse("2026-12-26T03:30:00Z"), next)
    val exactly9 = Instant.parse("2026-12-26T03:30:00Z")
    assertEquals(Instant.parse("2026-12-27T03:30:00Z"),
        Schedule.nextOccurrence(exactly9, kolkata, LocalTime.of(9, 0)))
}

@Test fun occurrencesBetweenIncludesDueTimeAndExcludesStart() {
    val from = Instant.parse("2026-12-26T03:30:00Z")
    val to = Instant.parse("2026-12-28T03:30:00Z")
    val got = Schedule.occurrencesBetween(from, to, kolkata, LocalTime.of(9, 0))
    assertEquals(listOf(Instant.parse("2026-12-27T03:30:00Z"),
        Instant.parse("2026-12-28T03:30:00Z")), got)
}

@Test fun missingDstTimeIsShiftedForwardNotSkipped() {
    val london = ZoneId.of("Europe/London")
    // 2027-03-28 01:30 does not exist in London.
    val got = Schedule.nextOccurrence(Instant.parse("2027-03-27T00:00:00Z"), london, LocalTime.of(1, 30))
    assertEquals(Instant.parse("2027-03-28T01:30:00Z"), got)   // 02:30 BST
}

@Test fun repeatedDstTimeResolvesToTheEarlierOffset() {
    val london = ZoneId.of("Europe/London")
    val got = Schedule.nextOccurrence(Instant.parse("2027-10-30T12:00:00Z"), london, LocalTime.of(1, 30))
    assertEquals(Instant.parse("2027-10-31T00:30:00Z"), got)   // 01:30 BST, before the clocks go back
}

@Test fun nextForPicksTheEarliestReminder() {
    val plan = ReminderPlan(listOf(
        Reminder("a", "medicine_morning", LocalTime.of(9, 0)),
        Reminder("b", "medicine_night", LocalTime.of(21, 0))))
    val got = Schedule.nextFor(plan, Instant.parse("2026-12-26T15:00:00Z"), kolkata)
    assertEquals(Instant.parse("2026-12-26T15:30:00Z"), got)   // 21:00 IST
}

@Test fun changingZoneChangesTheInstantForTheSameLocalTime() {
    val now = Instant.parse("2026-12-26T00:00:00Z")
    assertEquals(Instant.parse("2026-12-26T03:30:00Z"),
        Schedule.nextOccurrence(now, kolkata, LocalTime.of(9, 0)))
    assertEquals(Instant.parse("2026-12-26T09:00:00Z"),
        Schedule.nextOccurrence(now, ZoneId.of("Europe/London"), LocalTime.of(9, 0)))
}
```

- [ ] **Step 2: Run and fail.** `./gradlew :core:test --tests '*ScheduleTest*'`

- [ ] **Step 3: Implement** with `ZonedDateTime.of(date, time, zone).toInstant()`, iterating dates from `from` minus one day to `to` plus one day so a window crossing midnight is covered. `nextFor` returns `minOf` over reminders' next occurrences, or `null` for an empty plan.

- [ ] **Step 4: Run green.** `./gradlew :core:test`

- [ ] **Step 5: Commit**

```bash
git add android/core/src
git commit -m "feat: schedule occurrences across midnight, DST and zone changes"
```

---

### Task 6: Reminder lifecycle and missed detection

**Files:**
- Create: `android/core/src/main/kotlin/in/parentcare/core/ParentCareService.kt`
- Create: `android/core/src/main/kotlin/in/parentcare/core/RecordingFiles.kt`
- Test: `android/core/src/test/kotlin/in/parentcare/core/ReminderLifecycleTest.kt`

**Interfaces:**
- Consumes: `EventStore`, `Clock`, `IdGenerator`, `Schedule`, `ReminderPlan`, `State`.
- Produces: `class ParentCareService(store: EventStore, clock: Clock, ids: IdGenerator = UuidIds)` with `fun state(): State`, `fun acceptConsent()`, `fun withdrawConsent(files: RecordingFiles)`, `fun setMuted(muted: Boolean)`, `fun markReminderShown(reminderId: String, dueAt: Instant)`, `fun markReminderDone(reminderId: String, dueAt: Instant)`, `fun reconcile(plan: ReminderPlan, now: Instant = clock.now()): List<ReminderKey>`, `fun nextReminderAt(plan: ReminderPlan): Instant?`; `fun interface RecordingFiles { fun delete(fileName: String): Boolean }`.

- [ ] **Step 1: Write the failing tests**

```kotlin
private fun service(now: String = "2026-12-26T03:00:00Z") =
    ParentCareService(InMemoryEventStore(), FixedClock(Instant.parse(now), ZoneId.of("Asia/Kolkata")), FixedIds("e1","e2","e3","e4","e5","e6"))

@Test fun firstReconcileRecordsNoMisses() {
    val s = service("2026-12-30T03:00:00Z")
    assertTrue(s.reconcile(ReminderPlan.default()).isEmpty())
    assertNotNull(s.state().lastReconciledAt)
}

@Test fun anUnansweredReminderOlderThanTheGracePeriodIsMissed() {
    val clock = FixedClock(Instant.parse("2026-12-26T02:00:00Z"), ZoneId.of("Asia/Kolkata"))
    val s = ParentCareService(InMemoryEventStore(), clock, FixedIds("1","2","3"))
    s.reconcile(ReminderPlan.default())
    clock.setNow(Instant.parse("2026-12-26T13:00:00Z"))   // 6h after 09:00 IST
    val missed = s.reconcile(ReminderPlan.default())
    assertEquals(1, missed.size)
    assertEquals(1, s.state().counts().remindersMissed)
}

@Test fun pressingDoneSuppressesTheMissedRecord() {
    val clock = FixedClock(Instant.parse("2026-12-26T02:00:00Z"), ZoneId.of("Asia/Kolkata"))
    val s = ParentCareService(InMemoryEventStore(), clock, FixedIds("1","2","3","4"))
    s.reconcile(ReminderPlan.default())
    val due = Instant.parse("2026-12-26T03:30:00Z")
    s.markReminderDone("medicine_morning", due)
    clock.setNow(Instant.parse("2026-12-26T13:00:00Z"))
    assertTrue(s.reconcile(ReminderPlan.default()).isEmpty())
    assertEquals(1, s.state().counts().remindersDone)
    assertEquals(0, s.state().counts().remindersMissed)
}

@Test fun pressingDoneTwiceCountsOnce() {
    val s = service()
    val due = Instant.parse("2026-12-26T03:30:00Z")
    s.markReminderDone("medicine_morning", due)
    s.markReminderDone("medicine_morning", due)
    assertEquals(1, s.state().counts().remindersDone)
}

@Test fun remindersInsideTheGracePeriodAreNotYetMissed() {
    val clock = FixedClock(Instant.parse("2026-12-26T03:35:00Z"), ZoneId.of("Asia/Kolkata"))
    val s = ParentCareService(InMemoryEventStore(), clock, FixedIds("1","2"))
    s.reconcile(ReminderPlan.default(), Instant.parse("2026-12-26T02:00:00Z"))
    assertTrue(s.reconcile(ReminderPlan.default()).isEmpty())
}

@Test fun reconcileIsIdempotent() {
    val clock = FixedClock(Instant.parse("2026-12-26T02:00:00Z"), ZoneId.of("Asia/Kolkata"))
    val s = ParentCareService(InMemoryEventStore(), clock, FixedIds("1","2","3","4"))
    s.reconcile(ReminderPlan.default())
    clock.setNow(Instant.parse("2026-12-26T13:00:00Z"))
    assertEquals(1, s.reconcile(ReminderPlan.default()).size)
    assertTrue(s.reconcile(ReminderPlan.default()).isEmpty())
    assertEquals(1, s.state().counts().remindersMissed)
}
```

- [ ] **Step 2: Run and fail.** `./gradlew :core:test --tests '*ReminderLifecycleTest*'`

- [ ] **Step 3: Implement** with a two-hour grace constant, a seven-day lookback cap on the first reconcile window, and deduplication by `ReminderKey` against existing events. `reconcile` appends `RECONCILED` last with the `now` instant.

- [ ] **Step 4: Run green.**

- [ ] **Step 5: Commit**

```bash
git add android/core/src
git commit -m "feat: record missed reminders without double counting"
```

---

### Task 7: The daily question and the recording gate

**Files:**
- Modify: `android/core/src/main/kotlin/in/parentcare/core/ParentCareService.kt`
- Test: `android/core/src/test/kotlin/in/parentcare/core/QuestionLifecycleTest.kt`

**Interfaces:**
- Produces: `fun markQuestionPlayed(questionId: String, dueAt: Instant)`, `fun startAnswer(questionId: String, fileName: String): String?` (returns the recording id, or `null` when recording is not allowed), `fun nextQuestionAt(plan: QuestionPlan): Instant?`, `fun markClipPlayed(clipId: String)`.
- `startAnswer` appends `QUESTION_ANSWERED` and `RECORDING_QUEUED` with the same recording id.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun answeringIsRefusedBeforeConsent() {
    val s = service()
    assertNull(s.startAnswer("q-2026-12-26", "q.m4a"))
    assertEquals(0, s.state().answers.size)
    assertEquals(0, s.state().outbox.size)
}

@Test fun answeringIsRefusedWhileMutedAndExplainedByState() {
    val s = service(); s.acceptConsent(); s.setMuted(true)
    assertNull(s.startAnswer("q", "q.m4a"))
    assertFalse(s.state().canRecord)
}

@Test fun anAcceptedAnswerQueuesOneRecording() {
    val s = service(); s.acceptConsent()
    val id = s.startAnswer("q-2026-12-26", "q.m4a")
    assertNotNull(id)
    assertEquals(1, s.state().answers.size)
    assertEquals(OutboxStatus.QUEUED, s.state().outbox.getValue(id!!).status)
    assertEquals("q.m4a", s.state().outbox.getValue(id).fileName)
}

@Test fun theSameQuestionIdCountsOnceEvenIfAnsweredTwice() {
    val s = service(); s.acceptConsent()
    s.startAnswer("q", "a.m4a"); s.startAnswer("q", "b.m4a")
    assertEquals(1, s.state().counts().questionsAnswered)
}

@Test fun withdrawingConsentDeletesPendingFilesAndBlocksUpload() {
    val files = RecordingFiles { true }
    val s = service(); s.acceptConsent()
    s.startAnswer("q", "q.m4a")
    s.withdrawConsent(files)
    assertEquals(OutboxStatus.DELETED, s.state().outbox.values.single().status)
    assertTrue(s.pendingUploads().isEmpty())
    assertNull(s.startAnswer("q2", "q2.m4a"))
}

@Test fun playedIsCountedSeparatelyFromAnswered() {
    val s = service()
    s.markQuestionPlayed("q", Instant.EPOCH)
    assertEquals(1, s.state().counts().questionsPlayed)
    assertEquals(0, s.state().counts().questionsAnswered)
}
```

- [ ] **Step 2: Run and fail.**

- [ ] **Step 3: Implement.** `startAnswer` returns `null` without appending when `!state.canRecord`. `withdrawConsent` calls `files.delete(fileName)` for every queued or failed entry and appends `RECORDING_DELETED`.

- [ ] **Step 4: Run green.**

- [ ] **Step 5: Commit**

```bash
git add android/core/src
git commit -m "feat: gate recording on consent and mute"
```

---

### Task 8: Outbox and uploader

**Files:**
- Create: `android/core/src/main/kotlin/in/parentcare/core/Outbox.kt`
- Test: `android/core/src/test/kotlin/in/parentcare/core/OutboxTest.kt`

**Interfaces:**
- Produces: `sealed interface UploadResult { data object Success : UploadResult; data class Failure(val reason: String) : UploadResult }`; `fun interface Uploader { fun upload(entry: OutboxEntry): UploadResult }`; `class OutboxProcessor(private val service: ParentCareService) { fun flush(uploader: Uploader): Int }`.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun aQueuedRecordingIsUploadedAndMarked() {
    val s = service(); s.acceptConsent(); s.startAnswer("q", "q.m4a")
    val sent = mutableListOf<String>()
    val n = OutboxProcessor(s).flush { sent += it.recordingId; UploadResult.Success }
    assertEquals(1, n)
    assertEquals(listOf(s.state().outbox.keys.single()), sent)
    assertTrue(s.pendingUploads().isEmpty())
}

@Test fun aFailureLeavesItQueuedAndCountsAnAttempt() {
    val s = service(); s.acceptConsent(); s.startAnswer("q", "q.m4a")
    OutboxProcessor(s).flush { UploadResult.Failure("no network") }
    val e = s.state().outbox.values.single()
    assertEquals(OutboxStatus.QUEUED, e.status)
    assertEquals(1, e.attempts)
    assertEquals(1, s.pendingUploads().size)
}

@Test fun aThrowingUploaderIsTreatedAsFailure() {
    val s = service(); s.acceptConsent(); s.startAnswer("q", "q.m4a")
    OutboxProcessor(s).flush { error("boom") }
    assertEquals(OutboxStatus.QUEUED, s.state().outbox.values.single().status)
}

@Test fun anUploadedRecordingIsNeverSentAgain() {
    val s = service(); s.acceptConsent(); s.startAnswer("q", "q.m4a")
    OutboxProcessor(s).flush { UploadResult.Success }
    var calls = 0
    OutboxProcessor(s).flush { calls++; UploadResult.Success }
    assertEquals(0, calls)
}

@Test fun deletedAndWithdrawnRecordingsAreNotUploaded() {
    val s = service(); s.acceptConsent(); s.startAnswer("q", "q.m4a")
    s.withdrawConsent { true }
    var calls = 0
    OutboxProcessor(s).flush { calls++; UploadResult.Success }
    assertEquals(0, calls)
}

@Test fun theIdempotencyKeyIsStableAcrossRetries() {
    val s = service(); s.acceptConsent(); s.startAnswer("q", "q.m4a")
    val keys = mutableListOf<String>()
    val up = Uploader { keys += it.recordingId; UploadResult.Failure("x") }
    OutboxProcessor(s).flush(up); OutboxProcessor(s).flush(up)
    assertEquals(2, keys.size)
    assertEquals(keys[0], keys[1])
}
```

- [ ] **Step 2: Run and fail.**

- [ ] **Step 3: Implement.** One entry at a time in queue order. Catch `Throwable` from the uploader and treat it as `Failure(e.message ?: e::class.simpleName ?: "error")`. Skip `UPLOADED` and `DELETED`.

- [ ] **Step 4: Run green.**

- [ ] **Step 5: Commit**

```bash
git add android/core/src
git commit -m "feat: durable upload outbox with retries and stable keys"
```

---

### Task 9: Counts and the service facade are complete

**Files:**
- Modify: `android/core/src/main/kotlin/in/parentcare/core/State.kt`
- Test: `android/core/src/test/kotlin/in/parentcare/core/CountsTest.kt`

- [ ] **Step 1: Write the failing test**

```kotlin
@Test fun countsReflectEveryFactExactlyOnce() {
    val s = service(); s.acceptConsent()
    s.markQuestionPlayed("q1", Instant.EPOCH); s.markQuestionPlayed("q1", Instant.EPOCH)
    s.startAnswer("q1", "q1.m4a")
    s.markClipPlayed("c1"); s.markClipPlayed("c2")
    val due = Instant.parse("2026-12-26T03:30:00Z")
    s.markReminderShown("medicine_morning", due)
    s.markReminderDone("medicine_morning", due)
    val c = s.state().counts()
    assertEquals(1, c.questionsPlayed)
    assertEquals(1, c.questionsAnswered)
    assertEquals(2, c.clipsPlayed)
    assertEquals(1, c.remindersShown)
    assertEquals(1, c.remindersDone)
    assertEquals(1, c.uploadsPending)
}
```

- [ ] **Step 2: Run, fail, implement, run green.**
- [ ] **Step 3: Commit**

```bash
git add android/core/src
git commit -m "feat: counts derived from events"
```

---

### Task 10: The Android app builds

**Files:**
- Create: `android/app/build.gradle.kts`
- Create: `android/app/src/main/AndroidManifest.xml`
- Create: `android/app/src/main/res/values/strings.xml`, `config.xml`, `themes.xml`
- Create: `android/app/src/main/res/drawable-nodpi/placeholder_photo_1.jpg` (and `_2`, `_3`)
- Create: `android/app/src/main/kotlin/in/parentcare/tablet/AppGraph.kt`
- Create: `android/app/src/main/kotlin/in/parentcare/tablet/MainActivity.kt` (a placeholder screen)
- Create: `android/app/src/main/assets/prompts/en/prompts.tsv`

**Interfaces:**
- Produces: `object AppGraph { lateinit var context: Context; val store: EventStore; val service: ParentCareService; val scheduler: AlarmScheduler }`; `class SystemUsersClock : Clock`.
- Manifest: permissions `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `USE_EXACT_ALARM`, `RECEIVE_BOOT_COMPLETED`, `WAKE_LOCK`.

- [ ] **Step 1: Write the manifest and build file.** `namespace "in.parentcare.tablet"`, `applicationId "in.parentcare.tablet"`, `minSdk 26`, `targetSdk 35`, `compileSdk 35`, single `implementation(project(":core"))`. No AndroidX. Theme `@android:style/Theme.Material.Light.NoActionBar`.

- [ ] **Step 2: Generate the three placeholder photos**

```bash
cd android/app/src/main/res/drawable-nodpi
for n in 1 2 3; do magick -size 1280x800 gradient:'#d9c7a7-#8a6f4d' -gravity center -pointsize 64 -fill white -annotate 0 "PLACEHOLDER PHOTO $n" placeholder_photo_$n.jpg; done
```

- [ ] **Step 3: Write `AppGraph` and a placeholder `MainActivity`** that shows the app name and the string `placeholder_screen_note`.

- [ ] **Step 4: Build**

```bash
source /c/Users/shash/android-tools/env.sh && cd android
./gradlew :app:assembleDebug
```

Expected: `BUILD SUCCESSFUL`, an APK at `android/app/build/outputs/apk/debug/app-debug.apk`. If Gradle cannot verify TLS, add `-Djavax.net.ssl.trustStoreType=Windows-ROOT` to `org.gradle.jvmargs` (already present) and retry; record the error if it still fails.

- [ ] **Step 5: Commit**

```bash
git add android/app android/settings.gradle.kts
git commit -m "build: Android app skeleton with placeholder photos"
```

---

### Task 11: Alarms, reboot and notifications

**Files:**
- Create: `android/app/src/main/kotlin/in/parentcare/tablet/AlarmScheduler.kt`
- Create: `.../AlarmReceiver.kt`, `.../BootReceiver.kt`, `.../TimeChangeReceiver.kt`, `.../DoneReceiver.kt`, `.../Notifications.kt`
- Modify: `AndroidManifest.xml`

**Interfaces:**
- Consumes: `AppGraph.service`, `Schedule.nextFor`, `Schedule.nextOccurrence`, `QuestionPlan`, `ReminderPlan`.
- Produces: `AlarmScheduler.rearm()`, `AlarmScheduler.cancelAll()`; receivers registered for `BOOT_COMPLETED`, `TIME_SET`, `TIMEZONE_CHANGED`, `MY_PACKAGE_REPLACED`, and the two app alarm actions.

- [ ] **Step 1: Add a core test for the re-arm decision** — `nextAlarm(now, plan, questionPlan)` returns the earlier of the next reminder and the next question, and a second call after the alarm fired returns the following occurrence, not the same one.

```kotlin
@Test fun rearmingAfterFireMovesToTheNextOccurrence() {
    val plan = ReminderPlan.default(); val q = QuestionPlan.default()
    val now = Instant.parse("2026-12-26T02:00:00Z")
    val first = Schedule.nextAlarm(now, plan, q, kolkata)
    val second = Schedule.nextAlarm(first!!, plan, q, kolkata)
    assertTrue(second!!.isAfter(first))
}
```

(Add `Schedule.nextAlarm(now, plan, questionPlan, zone): Instant?` to `Schedule.kt`.)

- [ ] **Step 2: Implement the receivers.** Alarm receiver: read `kind`, `reminderId`, `dueAt` extras; for a reminder call `markReminderShown` and post a high-importance notification with a **Done** action (`DoneReceiver`); for a question post a notification that opens `MainActivity` with `EXTRA_SHOW_QUESTION`. Call `rearm()` at the end of every receiver. Boot/time-change receiver: `service.reconcile(ReminderPlan.default())` then `rearm()`.

- [ ] **Step 3: Schedule with `setAlarmClock`** and distinct request codes `1001` (question), `1002` (medicine). Use `PendingIntent.FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE`.

- [ ] **Step 4: Build.** `./gradlew :app:assembleDebug`
- [ ] **Step 5: Commit**

```bash
git add android/app/src android/app/src/main/AndroidManifest.xml
git commit -m "feat: exact alarms that survive reboot and clock changes"
```

---

### Task 12: Recorder, prompt voice, screens

**Files:**
- Create: `.../Recorder.kt`, `.../PromptVoice.kt`, `.../PromptCatalog.kt`, `.../Player.kt`, `.../ConsentActivity.kt`, `.../SettingsActivity.kt`
- Modify: `MainActivity.kt`, `strings.xml`, `AndroidManifest.xml`

**Interfaces:**
- Produces: `Recorder.start(id): Boolean`, `Recorder.stop(): File?`, `Recorder.cancel()`; `PromptVoice.speakToFile(text: String, cacheKey: String): File?`; `PromptCatalog.today(zone: ZoneId): Prompt` where `data class Prompt(val id: String, val text: String)`.
- `MainActivity` reads `AppGraph.service.state()` on every `onResume` and renders one of: consent needed, photo frame, question, reminder.

- [ ] **Step 1: Write the manual checklist** into `docs/manual-test.md` first, so the build is written against it: fresh install shows consent; accept then Answer records; mute blocks recording; Done from the notification; airplane mode leaves the recording queued; force-stop and relaunch keeps it; reboot keeps alarms.

- [ ] **Step 2: Implement `Recorder`** with `MediaRecorder`, `AAC`, `MPEG_4`, 16 kHz, 32 kbps, output to `filesDir/recordings/pending/<id>.m4a`, 120-second cap. On stop shorter than one second, delete the file and return `null`.

- [ ] **Step 3: Implement `PromptVoice`** with `TextToSpeech`, `synthesizeToFile` into `filesDir/prompts/<lang>/<key>.wav`, a 15-second latch, and `null` on any failure. `PromptCatalog` reads `assets/prompts/<lang>/prompts.tsv` (id TAB text) and picks `prompts[dayOfYear % size]`, prefixing the date. All prompt text is marked `PLACEHOLDER`.

- [ ] **Step 4: Implement the three screens** with platform views built in code, text from `strings.xml`, minimum touch target 64dp, and a mute control visible at all times on the main screen. Settings shows the counts from `state.counts()`, consent status, a withdraw button, a delete-recordings button, and a marked testing section.

- [ ] **Step 5: Build and run the checklist on the emulator if it accelerates; otherwise record which items are untested.**

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

- [ ] **Step 6: Commit**

```bash
git add android/app/src docs/manual-test.md
git commit -m "feat: recording, spoken prompts, consent and settings screens"
```

---

### Task 13: Finish

- [ ] **Step 1: Full test and build**

```bash
source /c/Users/shash/android-tools/env.sh && cd android
./gradlew :core:test :app:assembleDebug
```

- [ ] **Step 2: Update `HOME_REPO.md`** — Current status, How to run it (exact commands and the env script path), Next steps, and today's log line. Leave the file map to the hook.

- [ ] **Step 3: Commit and report** the commit hash, the exact commands, real output including failures, and everything untested.

```bash
git add HOME_REPO.md
git commit -m "docs: record the first build and how to run it"
```

---

## Self-review notes

- Spec coverage: photos (Task 12), question (7, 12), recording and outbox (7, 8, 12), reminders (6, 11), mute (4, 12), consent (4, 7, 12), counts (9, 12), reboot/time change (5, 11), configurable language/voice/tablet/parents (Task 10 config, Task 12 prompt catalog, no hard-coded text).
- Deliberately absent: anything network, cloud, speech vendor, LLM, kiosk provisioning, or store release.
- The `USE_EXACT_ALARM` choice is pilot-only and called out in the design; the plan does not add `SCHEDULE_EXACT_ALARM`.
