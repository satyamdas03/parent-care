package app.parentcare.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

data class Reminder(val id: String, val label: String, val time: LocalTime)

data class ReminderPlan(val reminders: List<Reminder>) {
    companion object {
        /** Placeholder times. The owners set the real ones. */
        fun default() = ReminderPlan(listOf(Reminder("medicine_morning", "medicine_morning", LocalTime.of(9, 0))))
    }
}

data class QuestionPlan(val time: LocalTime) {
    companion object {
        fun default() = QuestionPlan(LocalTime.of(10, 0))
    }
}

data class Occurrence(val reminder: Reminder, val localDate: LocalDate, val dueAt: Instant)

object Schedule {

    fun nextOccurrence(after: Instant, zone: ZoneId, time: LocalTime): Instant {
        val date = after.atZone(zone).toLocalDate()
        for (offset in 0L..3L) {
            val dateTime = ZonedDateTime.of(date.plusDays(offset), time, zone)
            if (dateTime.toInstant().isAfter(after)) return dateTime.toInstant()
        }
        error("no occurrence within four days")
    }

    fun occurrencesBetween(
        fromExclusive: Instant,
        toInclusive: Instant,
        zone: ZoneId,
        time: LocalTime,
    ): List<Instant> {
        if (!toInclusive.isAfter(fromExclusive)) return emptyList()
        val first = fromExclusive.atZone(zone).toLocalDate().minusDays(1)
        val last = toInclusive.atZone(zone).toLocalDate().plusDays(1)
        val out = mutableListOf<Instant>()
        var date = first
        while (!date.isAfter(last)) {
            val at = ZonedDateTime.of(date, time, zone).toInstant()
            if (at.isAfter(fromExclusive) && !at.isAfter(toInclusive)) out += at
            date = date.plusDays(1)
        }
        return out
    }

    fun occurrencesFor(
        plan: ReminderPlan,
        fromExclusive: Instant,
        toInclusive: Instant,
        zone: ZoneId,
    ): List<Occurrence> = plan.reminders.flatMap { reminder ->
        occurrencesBetween(fromExclusive, toInclusive, zone, reminder.time).map {
            Occurrence(reminder, it.atZone(zone).toLocalDate(), it)
        }
    }

    fun nextFor(plan: ReminderPlan, after: Instant, zone: ZoneId): Instant? =
        plan.reminders.map { nextOccurrence(after, zone, it.time) }.minOrNull()

    fun nextQuestion(plan: QuestionPlan, after: Instant, zone: ZoneId): Instant =
        nextOccurrence(after, zone, plan.time)

    fun nextAlarm(now: Instant, plan: ReminderPlan, questionPlan: QuestionPlan, zone: ZoneId): Instant {
        val reminder = nextFor(plan, now, zone)
        val question = nextQuestion(questionPlan, now, zone)
        return if (reminder != null && reminder.isBefore(question)) reminder else question
    }
}
