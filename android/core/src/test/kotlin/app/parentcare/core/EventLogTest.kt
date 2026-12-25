package app.parentcare.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant

class EventCodecTest {

    @Test
    fun everyEventTypeRoundTrips() {
        for (type in EventType.entries) {
            val event = Event(
                "id-1",
                Instant.ofEpochMilli(1_800_000_000_000),
                type,
                mapOf(Keys.RECORDING_ID to "r1", Keys.REASON to "no network"),
            )
            assertEquals(event, EventCodec.decode(EventCodec.encode(event)))
        }
    }

    @Test
    fun tabsAndNewlinesInsideFieldsAreEscaped() {
        val event = Event(
            "id\t2",
            Instant.EPOCH,
            EventType.RECORDING_FAILED,
            mapOf(Keys.REASON to "line1\nline2\ttab"),
        )
        val line = EventCodec.encode(event)
        assertEquals(6, line.split("\t").size) // version, id, time, type, one field, checksum
        assertEquals(event, EventCodec.decode(line))
    }

    @Test
    fun malformedUnknownAndTamperedLinesDecodeToNull() {
        assertNull(EventCodec.decode(""))
        assertNull(EventCodec.decode("v1\tonly\tthree"))
        assertNull(EventCodec.decode("v9\ta\t1\tCONSENT_ACCEPTED\t#0"))
        assertNull(EventCodec.decode("v1\ta\t1\tNOT_A_TYPE\t#0"))
        val good = EventCodec.encode(Event("a", Instant.EPOCH, EventType.MUTED))
        assertNull(EventCodec.decode(good.dropLast(1) + "0"))
    }

    @Test
    fun aChecksumCatchesALineCutInsideItsFields() {
        val good = EventCodec.encode(Event("abcd", Instant.EPOCH, EventType.RECORDING_FAILED,
            mapOf(Keys.REASON to "a long reason")))
        assertNull(EventCodec.decode(good.substring(0, good.length - 2)))
        assertNotNull(EventCodec.decode(good))
    }
}

class FileEventStoreTest {

    private fun tempFile() = File.createTempFile("events", ".tsv").apply { deleteOnExit() }

    @Test
    fun appendKeepsPreviousEvents() {
        val store = FileEventStore(tempFile())
        store.append(Event("1", Instant.EPOCH, EventType.MUTED))
        store.append(Event("2", Instant.EPOCH, EventType.UNMUTED))
        assertEquals(listOf("1", "2"), store.readAll().map { it.id })
    }

    @Test
    fun aTornTailIsSkippedAndThenRepairedBeforeTheNextAppend() {
        val file = tempFile()
        val store = FileEventStore(file)
        store.append(Event("1", Instant.EPOCH, EventType.MUTED))
        file.appendText("v1\t2\t1800000\tCONSENT_ACC") // no newline, no checksum
        assertEquals(1, store.readAll().size)

        store.append(Event("3", Instant.EPOCH, EventType.UNMUTED))
        assertEquals(listOf("1", "3"), store.readAll().map { it.id })
        assertTrue(file.readText().endsWith("\n"))
    }

    @Test
    fun anAbsentFileReadsAsEmpty() {
        val missing = File(tempFile().parentFile, "does-not-exist-${System.nanoTime()}.tsv")
        assertEquals(0, FileEventStore(missing).readAll().size)
    }

    @Test
    fun replayOrderIsFileOrderEvenWhenTimestampsGoBackwards() {
        val store = FileEventStore(tempFile())
        store.append(Event("1", Instant.parse("2026-12-26T00:00:00Z"), EventType.MUTED))
        store.append(Event("2", Instant.parse("2026-12-25T00:00:00Z"), EventType.UNMUTED))
        assertEquals(listOf("1", "2"), store.readAll().map { it.id })
    }
}

class SeqIds(private val prefix: String = "id") : IdGenerator {
    private var n = 0
    override fun newId(): String = "$prefix-${n++}"
}
