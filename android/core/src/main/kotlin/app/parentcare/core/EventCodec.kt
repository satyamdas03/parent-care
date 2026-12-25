package app.parentcare.core

import java.time.Instant
import java.util.zip.CRC32

/**
 * One escaped line per event, ending in a CRC32 of the payload.
 *
 * The checksum is what lets a torn write at the end of the file be told
 * apart from a complete event whose fields happen to end mid-word.
 */
object EventCodec {
    private const val VERSION = "v1"

    fun encode(event: Event): String {
        val parts = buildList {
            add(VERSION)
            add(escape(event.id))
            add(event.at.toEpochMilli().toString())
            add(event.type.name)
            for ((k, v) in event.fields) add("${escape(k)}=${escape(v)}")
        }
        val payload = parts.joinToString("\t")
        return payload + "\t#" + crc(payload)
    }

    fun decode(line: String): Event? {
        val marker = line.lastIndexOf("\t#")
        if (marker <= 0) return null
        val payload = line.substring(0, marker)
        if (line.substring(marker + 2) != crc(payload)) return null
        val parts = payload.split("\t")
        if (parts.size < 4) return null
        if (parts[0] != VERSION) return null
        val type = try {
            EventType.valueOf(parts[3])
        } catch (_: IllegalArgumentException) {
            return null
        }
        val at = parts[2].toLongOrNull()?.let(Instant::ofEpochMilli) ?: return null
        val fields = LinkedHashMap<String, String>()
        for (i in 4 until parts.size) {
            val eq = parts[i].indexOf('=')
            if (eq <= 0) return null
            fields[unescape(parts[i].substring(0, eq))] = unescape(parts[i].substring(eq + 1))
        }
        return Event(unescape(parts[1]), at, type, fields)
    }

    private fun crc(payload: String): String {
        val crc = CRC32()
        crc.update(payload.toByteArray(Charsets.UTF_8))
        return crc.value.toString(16)
    }

    private fun escape(value: String): String = buildString(value.length) {
        for (c in value) when (c) {
            '\\' -> append("\\\\")
            '\t' -> append("\\t")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            else -> append(c)
        }
    }

    private fun unescape(value: String): String = buildString(value.length) {
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                when (value[i + 1]) {
                    '\\' -> { append('\\'); i += 2 }
                    't' -> { append('\t'); i += 2 }
                    'n' -> { append('\n'); i += 2 }
                    'r' -> { append('\r'); i += 2 }
                    else -> { append(c); i += 1 }
                }
            } else {
                append(c); i += 1
            }
        }
    }
}
