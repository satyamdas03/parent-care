package app.parentcare.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate

fun interface RecordingFiles {
    /** Returns true only if the file is gone afterwards. Implementations must
     *  cover both pending and already-sent copies. */
    fun delete(fileName: String): Boolean
}

/**
 * The use cases. Nothing here touches Android, files or the network except
 * through the small interfaces passed in.
 */
class ParentCareService(
    private val store: EventStore,
    val clock: Clock,
    private val ids: IdGenerator = UuidIds,
) {
    private val grace: Duration = Duration.ofHours(2)
    private val maxLookback: Duration = Duration.ofDays(7)

    fun state(): State = store.readAll().fold(EmptyState, ::reduce)

    private fun append(type: EventType, fields: Map<String, String> = emptyMap(), at: Instant = clock.now()) {
        store.append(Event(ids.newId(), at, type, fields))
    }

    fun acceptConsent() = append(EventType.CONSENT_ACCEPTED)

    fun setMuted(muted: Boolean) =
        append(if (muted) EventType.MUTED else EventType.UNMUTED)

    /** Withdrawing deletes every copy we still hold, and only marks an entry
     *  deleted when the file really was deleted, so a failed delete is retried. */
    fun withdrawConsent(files: RecordingFiles) {
        append(EventType.CONSENT_WITHDRAWN)
        for (entry in state().outbox.values.filter { it.status == OutboxStatus.QUEUED }) {
            if (files.delete(entry.fileName)) {
                append(EventType.RECORDING_DELETED, mapOf(Keys.RECORDING_ID to entry.recordingId))
            }
        }
    }

    fun deleteRecording(recordingId: String, files: RecordingFiles): Boolean {
        val entry = state().outbox[recordingId] ?: return false
        if (!files.delete(entry.fileName)) return false
        append(EventType.RECORDING_DELETED, mapOf(Keys.RECORDING_ID to recordingId))
        return true
    }

    fun markReminderShown(reminderId: String, localDate: LocalDate) = append(
        EventType.REMINDER_SHOWN,
        mapOf(Keys.REMINDER_ID to reminderId, Keys.LOCAL_DATE to localDate.toString()),
    )

    fun markReminderDone(reminderId: String, localDate: LocalDate) = append(
        EventType.REMINDER_DONE,
        mapOf(Keys.REMINDER_ID to reminderId, Keys.LOCAL_DATE to localDate.toString()),
    )

    fun markQuestionPlayed(questionId: String) =
        append(EventType.QUESTION_PLAYED, mapOf(Keys.QUESTION_ID to questionId))

    fun markClipPlayed(clipId: String) =
        append(EventType.CLIP_PLAYED, mapOf(Keys.CLIP_ID to clipId))

    /** Starts nothing; it only reserves an id after checking permission.
     *  A crash here leaves no event and no claimed answer. */
    fun beginAnswer(): String? = if (state().canRecord) ids.newId() else null

    /**
     * One event is the whole answer. Refuses — and writes nothing — if consent
     * or mute changed while the parent was recording.
     */
    fun finishAnswer(
        questionId: String,
        recordingId: String,
        fileName: String,
        recovered: Boolean = false,
        recordedAt: Instant = clock.now(),
    ): Boolean {
        if (!state().canRecord) return false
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

    fun pendingUploads(): List<OutboxEntry> =
        state().outbox.values.filter { it.status == OutboxStatus.QUEUED }.sortedBy { it.recordedAt }

    fun markUploaded(recordingId: String) =
        append(EventType.RECORDING_UPLOADED, mapOf(Keys.RECORDING_ID to recordingId))

    fun markUploadFailed(recordingId: String, reason: String) = append(
        EventType.RECORDING_FAILED,
        mapOf(Keys.RECORDING_ID to recordingId, Keys.REASON to reason),
    )

    fun nextReminderAt(plan: ReminderPlan): Instant? = Schedule.nextFor(plan, clock.now(), clock.zone())

    fun nextQuestionAt(plan: QuestionPlan): Instant = Schedule.nextQuestion(plan, clock.now(), clock.zone())

    /**
     * Records what happened while nobody was looking. Advances the reconciled
     * mark only to now minus the grace period, so an occurrence that is still
     * inside its grace window is looked at again on the next pass.
     */
    fun reconcile(plan: ReminderPlan, now: Instant = clock.now()): List<ReminderKey> {
        val state = state()
        val previous = state.lastReconciledAt
        val start = when {
            previous == null -> now
            previous.isAfter(now) -> now                       // clock jumped backwards
            previous.isBefore(now.minus(maxLookback)) -> now.minus(maxLookback)
            else -> previous
        }
        val missed = mutableListOf<ReminderKey>()
        for (occurrence in Schedule.occurrencesFor(plan, start, now, clock.zone())) {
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
        append(EventType.RECONCILED, at = now.minus(grace))
        return missed
    }
}
