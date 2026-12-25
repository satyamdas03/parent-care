package app.parentcare.core

import java.time.Instant
import java.time.LocalDate

enum class ConsentStatus { NOT_ACCEPTED, ACCEPTED, WITHDRAWN }

/** A dose is identified by its scheduled local day, not by an instant:
 *  a timezone change must not turn one morning into two doses. */
data class ReminderKey(val reminderId: String, val localDate: LocalDate)

enum class MissedAs { UNSHOWN, NO_RESPONSE }

data class ReminderRecord(
    val shown: Boolean = false,
    val doneAt: Instant? = null,
    val missedAs: MissedAs? = null,
)

enum class RecordingKind { QUESTION_ANSWER }

enum class OutboxStatus { QUEUED, UPLOADED, DELETED }

data class OutboxEntry(
    val recordingId: String,
    val fileName: String,
    val recordedAt: Instant,
    val kind: RecordingKind,
    val status: OutboxStatus,
    val attempts: Int = 0,
    val questionId: String? = null,
    val recovered: Boolean = false,
    val lastReason: String? = null,
)

data class Counts(
    val questionsPlayed: Int,
    val questionsShown: Int,
    val questionsAnswered: Int,
    val clipsPlayed: Int,
    val remindersShown: Int,
    val remindersDone: Int,
    val remindersMissedUnshown: Int,
    val remindersNoResponse: Int,
    val uploadsPending: Int,
)

data class State(
    val consent: ConsentStatus = ConsentStatus.NOT_ACCEPTED,
    val muted: Boolean = false,
    /** When mute was switched on, so an orphan recording made before it is kept. */
    val mutedAt: Instant? = null,
    /** First launch. Nothing before this can be a missed dose. */
    val startedAt: Instant? = null,
    /** The last time consent was granted. Only recordings made after this may upload. */
    val consentSince: Instant? = null,
    val reminders: Map<ReminderKey, ReminderRecord> = emptyMap(),
    val questionsPlayed: Set<String> = emptySet(),
    val questionsShown: Set<String> = emptySet(),
    val answers: Map<String, String> = emptyMap(),
    val outbox: Map<String, OutboxEntry> = emptyMap(),
    val clipsPlayed: Set<String> = emptySet(),
    val lastReconciledAt: Instant? = null,
) {
    val canRecord: Boolean get() = consent == ConsentStatus.ACCEPTED && !muted

    fun counts(): Counts = Counts(
        questionsPlayed = questionsPlayed.size,
        questionsShown = questionsShown.size,
        questionsAnswered = answers.size,
        clipsPlayed = clipsPlayed.size,
        remindersShown = reminders.values.count { it.shown },
        remindersDone = reminders.values.count { it.doneAt != null },
        remindersMissedUnshown = reminders.values.count { it.missedAs == MissedAs.UNSHOWN && it.doneAt == null },
        remindersNoResponse = reminders.values.count { it.missedAs == MissedAs.NO_RESPONSE && it.doneAt == null },
        uploadsPending = outbox.values.count { it.status == OutboxStatus.QUEUED },
    )
}

val EmptyState = State()

fun reduce(state: State, event: Event): State {
    fun key(): ReminderKey? {
        val id = event.fields[Keys.REMINDER_ID] ?: return null
        val date = event.fields[Keys.LOCAL_DATE]?.let(LocalDate::parse) ?: return null
        return ReminderKey(id, date)
    }
    fun record(k: ReminderKey, change: (ReminderRecord) -> ReminderRecord): State {
        val current = state.reminders[k] ?: ReminderRecord()
        return state.copy(reminders = state.reminders + (k to change(current)))
    }
    return when (event.type) {
        EventType.STARTED -> if (state.startedAt == null) state.copy(startedAt = event.at) else state
        EventType.CONSENT_ACCEPTED -> state.copy(
            consent = ConsentStatus.ACCEPTED,
            consentSince = event.at,
        )
        EventType.CONSENT_WITHDRAWN -> state.copy(consent = ConsentStatus.WITHDRAWN)
        EventType.MUTED -> state.copy(muted = true, mutedAt = event.at)
        EventType.UNMUTED -> state.copy(muted = false, mutedAt = null)
        EventType.REMINDER_SHOWN -> key()?.let { record(it) { r -> r.copy(shown = true) } } ?: state
        EventType.REMINDER_DONE -> key()?.let {
            record(it) { r -> if (r.doneAt != null) r else r.copy(shown = true, doneAt = event.at) }
        } ?: state
        EventType.REMINDER_MISSED_UNSHOWN -> key()?.let {
            record(it) { r -> r.copy(missedAs = MissedAs.UNSHOWN) }
        } ?: state
        EventType.REMINDER_NO_RESPONSE -> key()?.let {
            record(it) { r -> r.copy(shown = true, missedAs = MissedAs.NO_RESPONSE) }
        } ?: state
        EventType.QUESTION_PLAYED -> state.copy(questionsPlayed = state.questionsPlayed + (event.fields[Keys.QUESTION_ID] ?: return state))
        EventType.QUESTION_SHOWN -> state.copy(questionsShown = state.questionsShown + (event.fields[Keys.QUESTION_ID] ?: return state))
        EventType.CLIP_PLAYED -> state.copy(clipsPlayed = state.clipsPlayed + (event.fields[Keys.CLIP_ID] ?: return state))
        EventType.RECORDING_QUEUED -> {
            val id = event.fields[Keys.RECORDING_ID] ?: return state
            val entry = OutboxEntry(
                recordingId = id,
                fileName = event.fields[Keys.FILE_NAME] ?: "$id.aac",
                recordedAt = event.at,
                kind = RecordingKind.QUESTION_ANSWER,
                status = OutboxStatus.QUEUED,
                questionId = event.fields[Keys.QUESTION_ID],
                recovered = event.fields[Keys.RECOVERED] == "true",
            )
            val answers = entry.questionId?.let { state.answers + (it to id) } ?: state.answers
            state.copy(outbox = state.outbox + (id to entry), answers = answers)
        }
        EventType.RECORDING_UPLOADED -> {
            val id = event.fields[Keys.RECORDING_ID] ?: return state
            val entry = state.outbox[id] ?: return state
            if (entry.status == OutboxStatus.DELETED) return state // a late ack must not revive it
            state.copy(outbox = state.outbox + (id to entry.copy(status = OutboxStatus.UPLOADED)))
        }
        EventType.RECORDING_FAILED -> {
            val id = event.fields[Keys.RECORDING_ID] ?: return state
            val entry = state.outbox[id] ?: return state
            state.copy(outbox = state.outbox + (id to entry.copy(
                status = OutboxStatus.QUEUED,
                attempts = entry.attempts + 1,
                lastReason = event.fields[Keys.REASON],
            )))
        }
        EventType.RECORDING_DELETED -> {
            val id = event.fields[Keys.RECORDING_ID] ?: return state
            val entry = state.outbox[id] ?: return state
            state.copy(outbox = state.outbox + (id to entry.copy(status = OutboxStatus.DELETED)))
        }
        EventType.RECONCILED -> state.copy(lastReconciledAt = event.at)
    }
}
