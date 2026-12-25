package app.parentcare.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

class ScheduleTest {

    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val nine = LocalTime.of(9, 0)

    @Test
    fun nextOccurrenceIsStrictlyAfterNow() {
        val at8 = Instant.parse("2026-12-26T02:30:00Z") // 08:00 IST
        assertEquals(Instant.parse("2026-12-26T03:30:00Z"), Schedule.nextOccurrence(at8, kolkata, nine))
        val exactly9 = Instant.parse("2026-12-26T03:30:00Z")
        assertEquals(Instant.parse("2026-12-27T03:30:00Z"), Schedule.nextOccurrence(exactly9, kolkata, nine))
    }

    @Test
    fun occurrencesBetweenIncludesDueTimeAndExcludesStart() {
        val from = Instant.parse("2026-12-26T03:30:00Z")
        val to = Instant.parse("2026-12-28T03:30:00Z")
        assertEquals(
            listOf(Instant.parse("2026-12-27T03:30:00Z"), Instant.parse("2026-12-28T03:30:00Z")),
            Schedule.occurrencesBetween(from, to, kolkata, nine),
        )
    }

    @Test
    fun missingDstTimeIsShiftedForwardNotSkipped() {
        val london = ZoneId.of("Europe/London")
        // 2027-03-28 01:30 does not exist in London; it becomes 02:30 BST.
        val got = Schedule.nextOccurrence(Instant.parse("2027-03-27T12:00:00Z"), london, LocalTime.of(1, 30))
        assertEquals(Instant.parse("2027-03-28T01:30:00Z"), got)
    }

    @Test
    fun repeatedDstTimeResolvesToTheEarlierOffset() {
        val london = ZoneId.of("Europe/London")
        val got = Schedule.nextOccurrence(Instant.parse("2027-10-30T12:00:00Z"), london, LocalTime.of(1, 30))
        assertEquals(Instant.parse("2027-10-31T00:30:00Z"), got)
    }

    @Test
    fun nextForPicksTheEarliestReminder() {
        val plan = ReminderPlan(listOf(
            Reminder("a", "medicine_morning", LocalTime.of(9, 0)),
            Reminder("b", "medicine_night", LocalTime.of(21, 0)),
        ))
        assertEquals(
            Instant.parse("2026-12-26T15:30:00Z"),
            Schedule.nextFor(plan, Instant.parse("2026-12-26T15:00:00Z"), kolkata),
        )
    }

    @Test
    fun anEmptyPlanHasNoNextReminder() {
        assertNull(Schedule.nextFor(ReminderPlan(emptyList()), Instant.EPOCH, kolkata))
    }

    @Test
    fun changingZoneChangesTheInstantForTheSameLocalTime() {
        val now = Instant.parse("2026-12-26T00:00:00Z")
        assertEquals(Instant.parse("2026-12-26T03:30:00Z"), Schedule.nextOccurrence(now, kolkata, nine))
        assertEquals(Instant.parse("2026-12-26T09:00:00Z"),
            Schedule.nextOccurrence(now, ZoneId.of("Europe/London"), nine))
    }

    @Test
    fun occurrencesAcrossMidnightStayOnTheirOwnLocalDay() {
        val zone = ZoneId.of("Asia/Kolkata")
        val got = Schedule.occurrencesBetween(
            Instant.parse("2026-12-26T18:00:00Z"), // 23:30 IST
            Instant.parse("2026-12-27T19:00:00Z"), // 00:30 IST next day
            zone,
            LocalTime.of(0, 15),
        )
        // 26 Dec 23:30 IST to 28 Dec 00:30 IST: two midnights pass, so two 00:15s.
        assertEquals(
            listOf(Instant.parse("2026-12-26T18:45:00Z"), Instant.parse("2026-12-27T18:45:00Z")),
            got,
        )
    }

    @Test
    fun nextAlarmChoosesTheEarlierOfQuestionAndReminder() {
        val plan = ReminderPlan(listOf(Reminder("m", "medicine_morning", LocalTime.of(9, 0))))
        val question = QuestionPlan(LocalTime.of(10, 0))
        assertEquals(
            Instant.parse("2026-12-26T03:30:00Z"),
            Schedule.nextAlarm(Instant.parse("2026-12-26T02:00:00Z"), plan, question, kolkata),
        )
    }

    @Test
    fun rearmingAfterFireMovesForward() {
        val plan = ReminderPlan.default()
        val question = QuestionPlan.default()
        val now = Instant.parse("2026-12-26T02:00:00Z")
        val first = Schedule.nextAlarm(now, plan, question, kolkata)
        val second = Schedule.nextAlarm(first, plan, question, kolkata)
        assertTrue(second.isAfter(first))
    }
}
