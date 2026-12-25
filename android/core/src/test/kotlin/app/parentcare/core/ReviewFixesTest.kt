package app.parentcare.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Regression tests for the review findings of 26 Dec. */
class ReviewFixesTest {

    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val plan = ReminderPlan.default()

    private fun service(now: String): Pair<ParentCareService, FixedClock> {
        val clock = FixedClock(Instant.parse(now), kolkata)
        return ParentCareService(InMemoryEventStore(), clock, SeqIds()) to clock
    }

    @Test
    fun withdrawalDeletesAlreadyUploadedCopiesToo() {
        val (service, _) = service("2026-12-26T02:00:00Z")
        service.acceptConsent()
        service.finishAnswer("q", "r1", "r1.aac")
        OutboxProcessor(service).flush { UploadResult.Success }
        assertEquals(OutboxStatus.UPLOADED, service.state().outbox.getValue("r1").status)

        val deleted = mutableListOf<String>()
        service.withdrawConsent { name -> deleted += name; true }
        assertEquals(listOf("r1.aac"), deleted)
        assertEquals(OutboxStatus.DELETED, service.state().outbox.getValue("r1").status)
    }

    @Test
    fun aFailedDeleteStillBlocksUploadAndIsNotResurrectedByReAcceptance() {
        val (service, clock) = service("2026-12-26T02:00:00Z")
        service.acceptConsent()
        service.finishAnswer("q", "r1", "r1.aac")
        service.withdrawConsent { false }
        assertEquals(OutboxStatus.QUEUED, service.state().outbox.getValue("r1").status)
        assertTrue(service.pendingUploads().isEmpty())

        clock.setNow(Instant.parse("2026-12-26T03:00:00Z"))
        service.acceptConsent()
        assertTrue("a recording from before withdrawal must never upload",
            service.pendingUploads().isEmpty())

        service.finishAnswer("q2", "r2", "r2.aac")
        assertEquals(listOf("r2"), service.pendingUploads().map { it.recordingId })
    }

    @Test
    fun aLateUploadAckCannotReviveADeletedRecording() {
        val (service, _) = service("2026-12-26T02:00:00Z")
        service.acceptConsent()
        service.finishAnswer("q", "r1", "r1.aac")
        service.withdrawConsent { true }
        service.markUploaded("r1")
        assertEquals(OutboxStatus.DELETED, service.state().outbox.getValue("r1").status)
    }

    @Test
    fun aDoseBeforeFirstLaunchIsNeverReportedAsMissed() {
        val (service, clock) = service("2026-12-26T04:00:00Z") // 09:30 IST, install
        service.startIfNeeded()
        clock.setNow(Instant.parse("2026-12-26T06:30:00Z")) // 12:00 IST
        service.reconcile(plan)
        clock.setNow(Instant.parse("2026-12-26T07:30:00Z")) // 13:00 IST
        assertTrue("09:00 happened before the app existed", service.reconcile(plan).isEmpty())
        assertEquals(0, service.state().counts().remindersMissedUnshown)
    }

    @Test
    fun aDoseAfterLaunchButBeforeFirstReconcileIsStillMissed() {
        val (service, clock) = service("2026-12-26T02:00:00Z") // 07:30 IST, install
        service.startIfNeeded()
        clock.setNow(Instant.parse("2026-12-26T06:30:00Z")) // 12:00 IST
        assertEquals("the 09:00 dose happened after install, so it is a real miss",
            1, service.reconcile(plan).size)
        assertEquals(1, service.state().counts().remindersMissedUnshown)
    }

    @Test
    fun doneAfterNoResponseCountsOnceAsDone() {
        val (service, clock) = service("2026-12-26T02:00:00Z")
        service.startIfNeeded()
        val date = LocalDate.parse("2026-12-26")
        clock.setNow(Instant.parse("2026-12-26T03:30:00Z"))
        service.markReminderShown("medicine_morning", date)
        clock.setNow(Instant.parse("2026-12-26T06:30:00Z"))
        service.reconcile(plan)
        assertEquals(1, service.state().counts().remindersNoResponse)

        service.markReminderDone("medicine_morning", date)
        val counts = service.state().counts()
        assertEquals(1, counts.remindersDone)
        assertEquals(0, counts.remindersNoResponse)
    }

    @Test
    fun aSecondDoneKeepsTheFirstTimestamp() {
        val (service, clock) = service("2026-12-26T03:31:00Z")
        val date = LocalDate.parse("2026-12-26")
        service.markReminderDone("medicine_morning", date)
        val first = service.state().reminders.getValue(ReminderKey("medicine_morning", date)).doneAt
        clock.setNow(Instant.parse("2026-12-26T03:59:00Z"))
        service.markReminderDone("medicine_morning", date)
        val now = service.state().reminders.getValue(ReminderKey("medicine_morning", date)).doneAt
        assertNotNull(first)
        assertEquals(first, now)
    }

    @Test
    fun aRecordingMadeBeforeMuteIsRecoveredEvenIfMuteIsOnNow() {
        val (service, clock) = service("2026-12-26T02:00:00Z")
        service.acceptConsent()
        val started = Instant.parse("2026-12-26T02:10:00Z")
        clock.setNow(Instant.parse("2026-12-26T02:20:00Z"))
        service.setMuted(true)
        assertTrue(service.finishAnswer("q", "r1", "r1.aac", recovered = true, recordedAt = started))
    }

    @Test
    fun aRecordingMadeAfterMuteIsNotRecovered() {
        val (service, clock) = service("2026-12-26T02:00:00Z")
        service.acceptConsent()
        clock.setNow(Instant.parse("2026-12-26T02:10:00Z"))
        service.setMuted(true)
        assertFalse(service.finishAnswer("q", "r1", "r1.aac", recovered = true,
            recordedAt = Instant.parse("2026-12-26T02:15:00Z")))
    }

    @Test
    fun carriageReturnsSurviveTheRoundTrip() {
        val event = Event("id", Instant.EPOCH, EventType.RECORDING_FAILED,
            mapOf(Keys.REASON to "first\r\nsecond"))
        assertEquals(event, EventCodec.decode(EventCodec.encode(event)))
    }

    @Test
    fun aCompleteLastLineWithoutANewlineIsKeptNotDiscarded() {
        val file = File.createTempFile("events", ".tsv").apply { deleteOnExit() }
        val store = FileEventStore(file)
        val first = Event("1", Instant.EPOCH, EventType.MUTED)
        file.writeText(EventCodec.encode(first)) // complete, but no newline
        assertEquals(listOf("1"), store.readAll().map { it.id })
        store.append(Event("2", Instant.EPOCH, EventType.UNMUTED))
        assertEquals(listOf("1", "2"), store.readAll().map { it.id })
    }

    @Test
    fun dueNowFindsTheDoseAfterABootAt0920() {
        val (service, clock) = service("2026-12-26T03:50:00Z") // 09:20 IST
        service.startIfNeeded()
        val due = service.dueNow(plan)
        assertEquals(1, due.size)
        assertEquals(LocalDate.parse("2026-12-26"), due.single().localDate)
    }

    @Test
    fun dueNowStopsAtTheGraceEdgeAndAfterDone() {
        val (service, clock) = service("2026-12-26T02:00:00Z")
        service.startIfNeeded()
        service.markReminderDone("medicine_morning", LocalDate.parse("2026-12-26"))
        clock.setNow(Instant.parse("2026-12-26T03:50:00Z"))
        assertTrue(service.dueNow(plan).isEmpty())
    }
}
