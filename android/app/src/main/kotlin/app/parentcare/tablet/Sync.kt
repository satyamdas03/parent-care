package app.parentcare.tablet

import android.content.Context
import app.parentcare.core.Event
import app.parentcare.core.EventStore
import app.parentcare.core.OutboxEntry
import app.parentcare.core.ParentCareService
import app.parentcare.core.UploadResult
import app.parentcare.core.Uploader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalTime

/** Raw-body upload of one recording. The recording id is the idempotency key. */
class HttpUploader(
    private val baseUrl: String,
    private val deviceToken: String?,
    private val files: RecordingFilesImpl,
) : Uploader {
    override fun upload(entry: OutboxEntry): UploadResult {
        val token = deviceToken ?: return UploadResult.Failure("not registered")
        val source = files.pendingFile(entry.fileName)
        if (!source.exists()) return UploadResult.Failure("missing file")
        val connection = try {
            (URL("$baseUrl/api/recordings/${entry.recordingId}").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "audio/aac")
                setRequestProperty("X-Question-Id", entry.questionId ?: "")
                setRequestProperty("X-Recorded-At", entry.recordedAt.toString())
                setRequestProperty("X-Recovered", entry.recovered.toString())
            }
        } catch (e: IOException) {
            return UploadResult.Failure(e.message ?: "connection failed")
        }
        return try {
            connection.outputStream.use { it.write(source.readBytes()) }
            val code = connection.responseCode
            if (code in 200..299) {
                source.copyTo(File(files.sent, entry.fileName), overwrite = true)
                source.delete()
                files.sidecar(entry.recordingId.removeSuffix(".aac")).delete()
                UploadResult.Success
            } else {
                UploadResult.Failure("HTTP $code")
            }
        } catch (e: Throwable) {
            UploadResult.Failure(e.message ?: "upload failed")
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * The pilot's link to the local server. Everything is best-effort: a failure
 * leaves the tablet working offline and is retried on the next pass.
 */
class Sync(
    private val context: Context,
    private val settings: LocalSettings,
    private val store: EventStore,
    private val service: ParentCareService,
) {
    private val base = BuildConfig.SERVER_URL.trimEnd('/')

    fun bootstrapIfNeeded(): Boolean {
        if (settings.deviceToken != null) return true
        val (code, body) = request("POST", "/api/bootstrap", "{}", null) ?: return false
        if (code !in 200..299) return false
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return false
        settings.deviceToken = json.optString("deviceToken").takeIf { it.isNotBlank() }
        settings.familyToken = json.optString("familyToken").takeIf { it.isNotBlank() }
        return settings.deviceToken != null
    }

    fun pushEvents(): Boolean {
        val token = settings.deviceToken ?: return false
        val events = store.readAll()
        if (events.isEmpty()) return true
        val array = JSONArray()
        for (event in events) array.put(eventJson(event))
        val body = JSONObject().put("events", array).toString()
        val (code, _) = request("POST", "/api/events", body, token) ?: return false
        return code in 200..299
    }

    fun pullSettings(): Boolean {
        val token = settings.deviceToken ?: return false
        val (code, body) = request("GET", "/api/settings", null, token) ?: return false
        if (code !in 200..299) return false
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return false
        runCatching { LocalTime.parse(json.optString("reminderTime")) }.getOrNull()
            ?.let { settings.reminderTime = it }
        runCatching { LocalTime.parse(json.optString("questionTime")) }.getOrNull()
            ?.let { settings.questionTime = it }
        AppGraph.rearm()
        return true
    }

    fun pullVoiceNotes(): Boolean {
        val token = settings.deviceToken ?: return false
        val (code, body) = request("GET", "/api/voice-notes", null, token) ?: return false
        if (code !in 200..299) return false
        val notes = runCatching { JSONObject(body).optJSONArray("notes") }.getOrNull() ?: return false
        var newest: JSONObject? = null
        for (i in 0 until notes.length()) {
            val note = notes.optJSONObject(i) ?: continue
            if (newest == null || note.optString("recordedAt") > newest.optString("recordedAt")) newest = note
        }
        val note = newest ?: return true
        val id = note.optString("id").takeIf { it.isNotBlank() } ?: return true
        if (id == settings.lastVoiceNoteId && voiceFile(id).exists()) return true
        val file = downloadVoiceNote(id) ?: return false
        if (file.length() > 0) {
            settings.lastVoiceNoteId = id
            settings.lastVoiceNoteAt = file.lastModified()
        }
        return true
    }

    fun latestVoiceNote(): File? {
        val id = settings.lastVoiceNoteId ?: return null
        return voiceFile(id).takeIf { it.exists() && it.length() > 0 }
    }

    private fun voiceFile(id: String): File = File(voiceDir(), "$id.aac")

    private fun voiceDir(): File = File(context.filesDir, "voice-notes").apply { mkdirs() }

    private fun downloadVoiceNote(id: String): File? {
        val token = settings.deviceToken ?: return null
        val connection = try {
            (URL("$base/api/voice-notes/$id/audio").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 30_000
                setRequestProperty("Authorization", "Bearer $token")
            }
        } catch (_: IOException) {
            return null
        }
        return try {
            if (connection.responseCode !in 200..299) return null
            val target = voiceFile(id)
            connection.inputStream.use { input -> target.outputStream().use { input.copyTo(it) } }
            target
        } catch (_: Throwable) {
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun eventJson(event: Event): JSONObject {
        val fields = JSONObject()
        event.fields.forEach { (k, v) -> fields.put(k, v) }
        return JSONObject()
            .put("id", event.id)
            .put("at", event.at.toString())
            .put("type", event.type.name)
            .put("fields", fields)
    }

    private fun request(
        method: String,
        path: String,
        body: String?,
        token: String?,
    ): Pair<Int, String>? = try {
        val connection = (URL("$base$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 20_000
            token?.let { setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        if (body != null) connection.outputStream.use { it.write(body.toByteArray()) }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.readText().orEmpty()
        connection.disconnect()
        code to text
    } catch (_: Throwable) {
        null
    }
}
