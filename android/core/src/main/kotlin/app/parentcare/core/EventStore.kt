package app.parentcare.core

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

interface EventStore {
    fun append(event: Event)
    fun readAll(): List<Event>
}

class InMemoryEventStore : EventStore {
    private val lines = mutableListOf<Event>()
    override fun append(event: Event) { lines += event }
    override fun readAll(): List<Event> = lines.toList()
}

/**
 * Append-only file. Before every append, a torn tail is truncated, so a
 * half-written line can never swallow the event that follows it.
 */
class FileEventStore(private val file: File) : EventStore {

    @Synchronized
    override fun append(event: Event) {
        file.parentFile?.mkdirs()
        repairTail()
        val bytes = (EventCodec.encode(event) + "\n").toByteArray(Charsets.UTF_8)
        FileOutputStream(file, true).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
    }

    override fun readAll(): List<Event> {
        if (!file.exists()) return emptyList()
        return file.readLines(Charsets.UTF_8).mapNotNull(EventCodec::decode)
    }

    /** Drop a final line with no newline: it was never committed. */
    private fun repairTail() {
        if (!file.exists() || file.length() == 0L) return
        RandomAccessFile(file, "rw").use { raf ->
            val length = raf.length()
            var pos = length - 1
            while (pos >= 0) {
                raf.seek(pos)
                if (raf.readByte().toInt() == '\n'.code) {
                    if (pos != length - 1) raf.setLength(pos + 1)
                    return
                }
                pos--
            }
            raf.setLength(0)
        }
    }
}
