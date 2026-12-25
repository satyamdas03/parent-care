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

    /** A final line with no newline is kept if it decodes whole (a crash after
     *  the write but before the newline); otherwise it was torn and is dropped. */
    private fun repairTail() {
        if (!file.exists() || file.length() == 0L) return
        RandomAccessFile(file, "rw").use { raf ->
            val length = raf.length()
            var pos = length - 1
            while (pos >= 0) {
                raf.seek(pos)
                if (raf.readByte().toInt() == '\n'.code) break
                pos--
            }
            val tailStart = pos + 1
            val tailLength = (length - tailStart).toInt()
            if (tailLength == 0) return
            val tail = ByteArray(tailLength)
            raf.seek(tailStart)
            raf.readFully(tail)
            val text = String(tail, Charsets.UTF_8)
            if (EventCodec.decode(text) != null) {
                raf.seek(length)
                raf.write('\n'.code)
            } else {
                raf.setLength(tailStart)
            }
        }
    }
}
