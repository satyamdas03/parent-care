package app.parentcare.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class QuestionLifecycleTest {

    private fun newService(now: String = "2026-12-26T02:00:00Z") =
        ParentCareService(
            InMemoryEventStore(),
            FixedClock(Instant.parse(now), ZoneId.of("Asia/Kolkata")),
            SeqIds(),
        )

    @Test
    fun answeringIsRefusedBeforeConsent() {
        val service = newService()
        assertNull(service.beginAnswer())
        assertFalse(service.finishAnswer("q", "r", "r.aac"))
        assertEquals(0, service.state().answers.size)
    }

    @Test
    fun answeringIsRefusedWhileMuted() {
        val service = newService()
        service.acceptConsent()
        service.setMuted(true)
        assertNull(service.beginAnswer())
        assertFalse(service.state().canRecord)
    }

    @Test
    fun oneAnswerWritesOneEventAndOneOutboxEntry() {
        val service = newService()
        service.acceptConsent()
        val id = service.beginAnswer()
        assertNotNull(id)
        assertTrue(service.finishAnswer("q-2026-12-26", id!!, "$id.aac"))
        val state = service.state()
        assertEquals(1, state.outbox.size)
        assertEquals(OutboxStatus.QUEUED, state.outbox.getValue(id).status)
        assertEquals(1, state.answers.size)
        assertEquals(1, state.counts().questionsAnswered)
    }

    @Test
    fun muteDuringRecordingMeansTheAnswerIsNotKept() {
        val service = newService()
        service.acceptConsent()
        val id = service.beginAnswer()!!
        service.setMuted(true)
        assertFalse(service.finishAnswer("q", id, "$id.aac"))
        assertEquals(0, service.state().outbox.size)
    }

    @Test
    fun theSameQuestionAnsweredTwiceCountsOnce() {
        val service = newService()
        service.acceptConsent()
        service.finishAnswer("q", "r1", "a.aac")
        service.finishAnswer("q", "r2", "b.aac")
        assertEquals(1, service.state().counts().questionsAnswered)
    }

    @Test
    fun withdrawingConsentDeletesPendingFilesAndBlocksUpload() {
        var deleted = mutableListOf<String>()
        val files = RecordingFiles { name -> deleted += name; true }
        val service = newService()
        service.acceptConsent()
        service.finishAnswer("q", "r1", "r1.aac")
        service.withdrawConsent(files)
        assertEquals(listOf("r1.aac"), deleted)
        assertEquals(OutboxStatus.DELETED, service.state().outbox.getValue("r1").status)
        assertTrue(service.pendingUploads().isEmpty())
        assertNull(service.beginAnswer())
    }

    @Test
    fun aFailedDeleteIsNotMarkedDeleted() {
        val service = newService()
        service.acceptConsent()
        service.finishAnswer("q", "r1", "r1.aac")
        service.withdrawConsent { false }
        assertEquals(OutboxStatus.QUEUED, service.state().outbox.getValue("r1").status)
    }

    @Test
    fun aRecoveredAnswerIsMarkedAsRecovered() {
        val service = newService()
        service.acceptConsent()
        service.finishAnswer("q", "r1", "r1.aac", recovered = true)
        assertTrue(service.state().outbox.getValue("r1").recovered)
    }

    @Test
    fun playedIsCountedSeparatelyFromAnswered() {
        val service = newService()
        service.markQuestionPlayed("q")
        service.markQuestionPlayed("q")
        assertEquals(1, service.state().counts().questionsPlayed)
        assertEquals(0, service.state().counts().questionsAnswered)
    }
}

class OutboxTest {

    private fun serviceWithAnswer(): ParentCareService {
        val service = ParentCareService(
            InMemoryEventStore(),
            FixedClock(Instant.parse("2026-12-26T02:00:00Z"), ZoneId.of("Asia/Kolkata")),
            SeqIds(),
        )
        service.acceptConsent()
        service.finishAnswer("q", "r1", "r1.aac")
        return service
    }

    @Test
    fun aQueuedRecordingIsUploadedAndMarked() {
        val service = serviceWithAnswer()
        val sent = mutableListOf<String>()
        val count = OutboxProcessor(service).flush { sent += it.recordingId; UploadResult.Success }
        assertEquals(1, count)
        assertEquals(listOf("r1"), sent)
        assertTrue(service.pendingUploads().isEmpty())
    }

    @Test
    fun aFailureLeavesItQueuedAndCountsAnAttempt() {
        val service = serviceWithAnswer()
        OutboxProcessor(service).flush { UploadResult.Failure("no network") }
        val entry = service.state().outbox.values.single()
        assertEquals(OutboxStatus.QUEUED, entry.status)
        assertEquals(1, entry.attempts)
        assertEquals(1, service.pendingUploads().size)
    }

    @Test
    fun aThrowingUploaderIsTreatedAsFailure() {
        val service = serviceWithAnswer()
        OutboxProcessor(service).flush { error("boom") }
        assertEquals(OutboxStatus.QUEUED, service.state().outbox.values.single().status)
    }

    @Test
    fun anUploadedRecordingIsNeverSentAgain() {
        val service = serviceWithAnswer()
        OutboxProcessor(service).flush { UploadResult.Success }
        var calls = 0
        OutboxProcessor(service).flush { calls++; UploadResult.Success }
        assertEquals(0, calls)
    }

    @Test
    fun deletedRecordingsAreNotUploaded() {
        val service = serviceWithAnswer()
        service.withdrawConsent { true }
        var calls = 0
        OutboxProcessor(service).flush { calls++; UploadResult.Success }
        assertEquals(0, calls)
    }

    @Test
    fun theIdempotencyKeyIsStableAcrossRetries() {
        val service = serviceWithAnswer()
        val keys = mutableListOf<String>()
        val uploader = Uploader { keys += it.recordingId; UploadResult.Failure("x") }
        OutboxProcessor(service).flush(uploader)
        OutboxProcessor(service).flush(uploader)
        assertEquals(2, keys.size)
        assertEquals(keys[0], keys[1])
    }

    @Test
    fun aGoneRecordingIsMarkedDeletedAndNeverRetried() {
        val service = serviceWithAnswer()
        var calls = 0
        OutboxProcessor(service).flush { calls++; UploadResult.Gone }
        assertEquals(OutboxStatus.DELETED, service.state().outbox.values.single().status)
        assertTrue(service.pendingUploads().isEmpty())

        OutboxProcessor(service).flush { calls++; UploadResult.Success }
        assertEquals("a 410 must not come back as a retry", 1, calls)
    }

    @Test
    fun theNoUploaderNeverClaimsSuccess() {
        val service = serviceWithAnswer()
        OutboxProcessor(service).flush(NoUploader)
        assertEquals(1, service.pendingUploads().size)
        assertEquals(OutboxStatus.QUEUED, service.state().outbox.values.single().status)
    }
}

class CountsTest {
    @Test
    fun countsReflectEveryFactExactlyOnce() {
        val service = ParentCareService(
            InMemoryEventStore(),
            FixedClock(Instant.parse("2026-12-26T02:00:00Z"), ZoneId.of("Asia/Kolkata")),
            SeqIds(),
        )
        service.acceptConsent()
        service.markQuestionPlayed("q1")
        service.markQuestionPlayed("q1")
        service.finishAnswer("q1", "r1", "r1.aac")
        service.markClipPlayed("c1")
        service.markClipPlayed("c2")
        service.markReminderShown("medicine_morning", java.time.LocalDate.parse("2026-12-26"))
        service.markReminderDone("medicine_morning", java.time.LocalDate.parse("2026-12-26"))
        val counts = service.state().counts()
        assertEquals(1, counts.questionsPlayed)
        assertEquals(1, counts.questionsAnswered)
        assertEquals(2, counts.clipsPlayed)
        assertEquals(1, counts.remindersShown)
        assertEquals(1, counts.remindersDone)
        assertEquals(1, counts.uploadsPending)
    }
}
