package app.parentcare.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class ReminderLifecycleTest {

    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val plan = ReminderPlan.default()

    private fun at(iso: String) = Instant.parse(iso)

    private fun newService(now: String): Pair<ParentCareService, FixedClock> {
        val clock = FixedClock(at(now), kolkata)
        return ParentCareService(InMemoryEventStore(), clock, SeqIds()) to clock
    }

    @Test
    fun firstReconcileRecordsNoMissesAndStartsTheClock() {
        val (service, _) = newService("2026-12-30T03:00:00Z")
        assertTrue(service.reconcile(plan).isEmpty())
        assertNotNull(service.state().lastReconciledAt)
    }

    @Test
    fun anUnansweredReminderOlderThanGraceIsRecordedAsNotShown() {
        val (service, clock) = newService("2026-12-26T02:00:00Z")
        service.reconcile(plan)
        clock.setNow(at("2026-12-26T13:00:00Z"))
        val missed = service.reconcile(plan)
        assertEquals(1, missed.size)
        assertEquals(1, service.state().counts().remindersMissedUnshown)
        assertEquals(0, service.state().counts().remindersNoResponse)
    }

    @Test
    fun aReminderSeenOnlyInsideItsGraceWindowIsStillMissedLater() {
        val (service, clock) = newService("2026-12-26T02:00:00Z")
        service.reconcile(plan)
        clock.setNow(at("2026-12-26T03:35:00Z")) // 09:05 IST, inside grace
        assertTrue(service.reconcile(plan).isEmpty())
        clock.setNow(at("2026-12-26T06:30:00Z")) // 12:00 IST
        assertEquals(1, service.reconcile(plan).size)
        assertEquals(1, service.state().counts().remindersMissedUnshown)
    }

    @Test
    fun pressingDoneSuppressesTheMissedRecord() {
        val (service, clock) = newService("2026-12-26T02:00:00Z")
        service.reconcile(plan)
        service.markReminderDone("medicine_morning", LocalDate.parse("2026-12-26"))
        clock.setNow(at("2026-12-26T13:00:00Z"))
        assertTrue(service.reconcile(plan).isEmpty())
        assertEquals(1, service.state().counts().remindersDone)
        assertEquals(0, service.state().counts().remindersMissedUnshown)
    }

    @Test
    fun pressingDoneTwiceCountsOnce() {
        val (service, _) = newService("2026-12-26T02:00:00Z")
        val date = LocalDate.parse("2026-12-26")
        service.markReminderDone("medicine_morning", date)
        service.markReminderDone("medicine_morning", date)
        assertEquals(1, service.state().counts().remindersDone)
    }

    @Test
    fun aShownReminderWithoutDoneIsANoResponseNotAnIgnoredParentError() {
        val (service, clock) = newService("2026-12-26T03:30:00Z") // exactly 09:00 IST
        service.markReminderShown("medicine_morning", LocalDate.parse("2026-12-26"))
        service.reconcile(plan)
        clock.setNow(at("2026-12-26T06:30:00Z"))
        service.reconcile(plan)
        assertEquals(0, service.state().counts().remindersMissedUnshown)
        assertEquals(1, service.state().counts().remindersNoResponse)
    }

    @Test
    fun reconcileIsIdempotent() {
        val (service, clock) = newService("2026-12-26T02:00:00Z")
        service.reconcile(plan)
        clock.setNow(at("2026-12-26T13:00:00Z"))
        assertEquals(1, service.reconcile(plan).size)
        assertTrue(service.reconcile(plan).isEmpty())
        assertEquals(1, service.state().counts().remindersMissedUnshown)
    }

    @Test
    fun aClockThatJumpsBackwardsAddsNothingAndDoesNotCrash() {
        val (service, clock) = newService("2026-12-26T13:00:00Z")
        service.reconcile(plan)
        clock.setNow(at("2026-12-26T02:00:00Z"))
        assertTrue(service.reconcile(plan).isEmpty())
        assertFalse(service.state().lastReconciledAt!!.isAfter(at("2026-12-26T02:00:00Z")))
    }

    @Test
    fun aClockThatStartsYearsWrongCannotInventThousandsOfMisses() {
        val (service, clock) = newService("2000-01-01T00:00:00Z")
        service.reconcile(plan)
        clock.setNow(at("2026-12-26T13:00:00Z")) // flat battery, then corrected
        val missed = service.reconcile(plan)
        assertTrue("lookback must be capped, got ${missed.size}", missed.size <= 8)
    }

    @Test
    fun theSameLocalDayIsOneDoseEvenIfTheZoneChanges() {
        val clock = FixedClock(at("2026-12-26T13:00:00Z"), kolkata)
        val service = ParentCareService(InMemoryEventStore(), clock, SeqIds())
        service.reconcile(plan)
        service.markReminderDone("medicine_morning", LocalDate.parse("2026-12-26"))
        clock.setZone(ZoneId.of("Europe/London"))
        service.reconcile(plan)
        val done = service.state().counts().remindersDone
        val missed = service.state().counts().remindersMissedUnshown + service.state().counts().remindersNoResponse
        assertEquals(1, done)
        assertTrue("a zone change must not add a second dose for the same day", missed <= 1)
    }
}
