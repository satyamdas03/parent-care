package app.parentcare.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class StateTest {

    @Test
    fun consentStartsUnacceptedAndBlocksRecording() {
        assertFalse(EmptyState.canRecord)
        val state = reduce(EmptyState, Event("1", Instant.EPOCH, EventType.CONSENT_ACCEPTED))
        assertEquals(ConsentStatus.ACCEPTED, state.consent)
        assertTrue(state.canRecord)
    }

    @Test
    fun mutedBlocksRecordingWithoutChangingConsent() {
        var state = reduce(EmptyState, Event("1", Instant.EPOCH, EventType.CONSENT_ACCEPTED))
        state = reduce(state, Event("2", Instant.EPOCH, EventType.MUTED))
        assertEquals(ConsentStatus.ACCEPTED, state.consent)
        assertFalse(state.canRecord)
        state = reduce(state, Event("3", Instant.EPOCH, EventType.UNMUTED))
        assertTrue(state.canRecord)
    }

    @Test
    fun withdrawingConsentIsStickyAndBlocksRecording() {
        var state = reduce(EmptyState, Event("1", Instant.EPOCH, EventType.CONSENT_ACCEPTED))
        state = reduce(state, Event("2", Instant.EPOCH, EventType.CONSENT_WITHDRAWN))
        assertEquals(ConsentStatus.WITHDRAWN, state.consent)
        assertFalse(state.canRecord)
    }

    @Test
    fun theLastEventWinsEvenWhenItsTimestampIsEarlier() {
        // The log is the truth; a corrected device clock must not rewind the state.
        var state = reduce(EmptyState, Event("1", Instant.parse("2026-12-26T00:00:00Z"), EventType.MUTED))
        state = reduce(state, Event("2", Instant.parse("2026-12-25T00:00:00Z"), EventType.UNMUTED))
        assertFalse(state.muted)
    }

    @Test
    fun aRecordingWithoutAQuestionStillEntersTheOutboxButIsNotAnAnswer() {
        val state = reduce(EmptyState, Event("1", Instant.EPOCH, EventType.RECORDING_QUEUED,
            mapOf(Keys.RECORDING_ID to "r1", Keys.FILE_NAME to "r1.aac")))
        assertEquals(1, state.outbox.size)
        assertEquals(0, state.answers.size)
    }
}
