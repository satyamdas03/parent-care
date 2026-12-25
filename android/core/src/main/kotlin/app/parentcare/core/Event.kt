package app.parentcare.core

import java.time.Instant

enum class EventType {
    STARTED,
    CONSENT_ACCEPTED,
    CONSENT_WITHDRAWN,
    MUTED,
    UNMUTED,
    REMINDER_SHOWN,
    REMINDER_DONE,
    /** The tablet never showed it: power off, or the app was not running. */
    REMINDER_MISSED_UNSHOWN,
    /** It was shown and the parent did not press Done. */
    REMINDER_NO_RESPONSE,
    QUESTION_PLAYED,
    /** The question was shown as text but no audio played. */
    QUESTION_SHOWN,
    CLIP_PLAYED,
    RECORDING_QUEUED,
    RECORDING_UPLOADED,
    RECORDING_FAILED,
    RECORDING_DELETED,
    RECONCILED,
}

data class Event(
    val id: String,
    val at: Instant,
    val type: EventType,
    val fields: Map<String, String> = emptyMap(),
)

object Keys {
    const val REMINDER_ID = "reminderId"
    const val LOCAL_DATE = "localDate"
    const val QUESTION_ID = "questionId"
    const val RECORDING_ID = "recordingId"
    const val FILE_NAME = "fileName"
    const val KIND = "kind"
    const val REASON = "reason"
    const val CLIP_ID = "clipId"
    const val RECOVERED = "recovered"
}
