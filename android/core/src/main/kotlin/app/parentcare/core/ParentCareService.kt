package app.parentcare.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime

fun interface RecordingFiles {
    /** Returns true only if the file is gone afterwards. Implementations must
     *  cover both pending and already-sent copies. */
    fun delete(fileName: String): Boolean
}

data class DueReminder(
    val reminderId: String,
    val localDate: LocalDate,
    val dueAt: Instant,
    val shown: Boolean,
)

/**
 * The use cases. Nothing here touches Android, files or the network except
 * through the small interfaces passed in. Every public method is synchronized,
 * because the UI, alarm receivers and the uploader share one log.
 */
class ParentCareService(
    private val store: EventStore,
    val clock: Clock,
    private val ids: IdGenerator = UuidIds,
) {
    private val grace: Duration = Duration.ofHours(2)
    private val maxLookback: Duration = Duration.ofDays(7)

    @Synchronized
    fun state(): State = store.readAll().fold(EmptyState, ::reduce)

    /** Marks first launch once. Nothing before it can be a missed dose. */
    @Synchronized
    fun startIfNeeded() {
        if (state().startedAt == null) append(EventType.STARTED)
    }

    private fun append(type: EventType, fields: Map<String, String> = emptyMap(), at: Instant = clock.now()) {
        store.append(Event(ids.newId(), at, type, fields))
    }

    @Synchronized
    fun acceptConsent() = append(EventType.CONSENT_ACCEPTED)

    @Synchronized
    fun setMuted(muted: Boolean) =
        append(if (muted) EventType.MUTED else EventType.UNMUTED)

    /**
     * Withdrawing deletes every copy we still hold — pending and already sent —
     * and only marks an entry deleted when the file really was deleted, so a
     * failed delete is retried on the next withdrawal or app start.
     */
    @Synchronized
    fun withdrawConsent(files: RecordingFiles) {
        append(EventType.CONSENT_WITHDRAWN)
        retryPendingDeletes(files)
    }

    @Synchronized
    fun retryPendingDeletes(files: RecordingFiles) {
        if (state().consent != ConsentStatus.WITHDRAWN) return
        for (entry in state().outbox.values.filter { it.status != OutboxStatus.DELETED }) {
            if (files.delete(entry.fileName)) {
                append(EventType.RECORDING_DELETED, mapOf(Keys.RECORDING_ID to entry.recordingId))
            }
        }
    }

    @Synchronized
    fun deleteRecording(recordingId: String, files: RecordingFiles): Boolean {
        val entry = state().outbox[recordingId] ?: return false
        if (!files.delete(entry.fileName)) return false
        append(EventType.RECORDING_DELETED, mapOf(Keys.RECORDING_ID to recordingId))
        return true
    }

    @Synchronized
    fun markReminderShown(reminderId: String, localDate: LocalDate) = append(
        EventType.REMINDER_SHOWN,
        mapOf(Keys.REMINDER_ID to reminderId, Keys.LOCAL_DATE to localDate.toString()),
    )

    @Synchronized
    fun markReminderDone(reminderId: String, localDate: LocalDate) = append(
        EventType.REMINDER_DONE,
        mapOf(Keys.REMINDER_ID to reminderId, Keys.LOCAL_DATE to localDate.toString()),
    )

    @Synchronized
    fun markQuestionPlayed(questionId: String) =
        append(EventType.QUESTION_PLAYED, mapOf(Keys.QUESTION_ID to questionId))

    @Synchronized
    fun markQuestionShown(questionId: String) =
        append(EventType.QUESTION_SHOWN, mapOf(Keys.QUESTION_ID to questionId))

    @Synchronized
    fun markClipPlayed(clipId: String) =
        append(EventType.CLIP_PLAYED, mapOf(Keys.CLIP_ID to clipId))

    /** Starts nothing; it only reserves an id after checking permission.
     *  A crash here leaves no event and no claimed answer. */
    @Synchronized
    fun beginAnswer(): String? = if (state().canRecord) ids.newId() else null

    /**
     * One event is the whole answer. A live answer is refused if consent or mute
     * changed while the parent was recording. A recovered answer is judged by
     * the permission that held when its recording began.
     */
    @Synchronized
    fun finishAnswer(
        questionId: String,
        recordingId: String,
        fileName: String,
        recovered: Boolean = false,
        recordedAt: Instant = clock.now(),
    ): Boolean {
        val state = state()
        val allowed = if (recovered) {
            state.consent == ConsentStatus.ACCEPTED &&
                state.consentSince?.let { !recordedAt.isBefore(it) } == true &&
                (state.mutedAt == null || recordedAt.isBefore(state.mutedAt))
        } else {
            state.canRecord
        }
        if (!allowed) return false
        append(
            EventType.RECORDING_QUEUED,
            buildMap {
                put(Keys.RECORDING_ID, recordingId)
                put(Keys.FILE_NAME, fileName)
                put(Keys.QUESTION_ID, questionId)
                if (recovered) put(Keys.RECOVERED, "true")
            },
            at = recordedAt,
        )
        return true
    }

    /**
     * Only recordings made after the current consent was granted may leave the
     * tablet. Withdrawal stops the queue at once, even if a delete failed.
     */
    @Synchronized
    fun pendingUploads(): List<OutboxEntry> {
        val state = state()
        if (state.consent != ConsentStatus.ACCEPTED) return emptyList()
        val since = state.consentSince
        return state.outbox.values
            .filter { it.status == OutboxStatus.QUEUED }
            .filter { since == null || !it.recordedAt.isBefore(since) }
            .sortedBy { it.recordedAt }
    }

    @Synchronized
    fun markUploaded(recordingId: String) =
        append(EventType.RECORDING_UPLOADED, mapOf(Keys.RECORDING_ID to recordingId))

    @Synchronized
    fun markUploadFailed(recordingId: String, reason: String) = append(
        EventType.RECORDING_FAILED,
        mapOf(Keys.RECORDING_ID to recordingId, Keys.REASON to reason),
    )

    /** The server said this recording is gone for good; never retry it. */
    @Synchronized
    fun markUploadGone(recordingId: String) = append(
        EventType.RECORDING_DELETED,
        mapOf(Keys.RECORDING_ID to recordingId),
    )

    @Synchronized
    fun nextReminderAt(plan: ReminderPlan): Instant? = Schedule.nextFor(plan, clock.now(), clock.zone())

    @Synchronized
    fun nextQuestionAt(plan: QuestionPlan): Instant = Schedule.nextQuestion(plan, clock.now(), clock.zone())

    /**
     * What belongs on screen right now: a dose that is due, still inside its
     * grace window, and neither done nor already recorded as missed. Covers a
     * tablet that booted after the dose time, which a "next occurrence" cannot.
     */
    @Synchronized
    fun dueNow(plan: ReminderPlan, now: Instant = clock.now()): List<DueReminder> {
        val zone = clock.zone()
        val today = now.atZone(zone).toLocalDate()
        val state = state()
        val out = mutableListOf<DueReminder>()
        for (reminder in plan.reminders) {
            var best: DueReminder? = null
            for (date in listOf(today.minusDays(1), today)) {
                val due = ZonedDateTime.of(date, reminder.time, zone).toInstant()
                if (now.isBefore(due) || !now.isBefore(due.plus(grace))) continue
                val record = state.reminders[ReminderKey(reminder.id, date)]
                if (record?.doneAt != null || record?.missedAs != null) continue
                if (best == null || due.isAfter(best.dueAt)) {
                    best = DueReminder(reminder.id, date, due, record?.shown == true)
                }
            }
            best?.let(out::add)
        }
        return out
    }

    /**
     * Records what happened while nobody was looking. Advances the reconciled
     * mark only to now minus the grace period, so an occurrence that is still
     * inside its grace window is looked at again on the next pass. Never looks
     * before first launch, so a dose from before install is not a missed dose.
     */
    @Synchronized
    fun reconcile(plan: ReminderPlan, now: Instant = clock.now()): List<ReminderKey> {
        startIfNeeded() // no entry point can forget the install floor
        val state = state()
        val previous = state.lastReconciledAt
        val floor = state.startedAt
        val clockWentBack = previous != null && previous.isAfter(now)
        var start = when {
            previous == null -> floor ?: now
            clockWentBack -> now                              // clock jumped backwards
            previous.isBefore(now.minus(maxLookback)) -> now.minus(maxLookback)
            else -> previous
        }
        if (!clockWentBack && floor != null && start.isBefore(floor)) start = floor
        val missed = mutableListOf<ReminderKey>()
        // One second of overlap so a dose at the exact mark is never skipped.
        for (occurrence in Schedule.occurrencesFor(plan, start.minusSeconds(1), now, clock.zone())) {
            val key = ReminderKey(occurrence.reminder.id, occurrence.localDate)
            val record = state.reminders[key]
            if (record?.doneAt != null || record?.missedAs != null) continue
            if (now.isBefore(occurrence.dueAt.plus(grace))) continue
            val type = if (record?.shown == true) {
                EventType.REMINDER_NO_RESPONSE
            } else {
                EventType.REMINDER_MISSED_UNSHOWN
            }
            append(
                type,
                mapOf(Keys.REMINDER_ID to key.reminderId, Keys.LOCAL_DATE to key.localDate.toString()),
                at = occurrence.dueAt,
            )
            missed += key
        }
        val mark = when {
            clockWentBack -> now
            else -> now.minus(grace).let { if (floor != null && it.isBefore(floor)) floor else it }
        }
        append(EventType.RECONCILED, at = mark)
        return missed
    }
}
