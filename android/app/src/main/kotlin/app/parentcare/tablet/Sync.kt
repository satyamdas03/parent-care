package app.parentcare.tablet

import android.content.Context
import app.parentcare.core.ConsentStatus
import app.parentcare.core.Event
import app.parentcare.core.EventStore
import app.parentcare.core.EventType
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
        if (!source.exists()) {
            // A previous attempt may have uploaded and moved it before the crash.
            if (File(files.sent, entry.fileName).exists()) return UploadResult.Success
            return UploadResult.Failure("missing file")
        }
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
                when (code) {
                    410 -> {
                        // Deleted on the server: drop our copy so it cannot be
                        // retried every minute for ever.
                        source.delete()
                        File(files.sent, entry.fileName).delete()
                        files.sidecar(entry.recordingId.removeSuffix(".aac")).delete()
                        UploadResult.Gone
                    }
                    // 403: the server has not seen consent yet; the entry stays queued.
                    // 409: this recording id belongs to another home; nothing was saved.
                    403 -> UploadResult.Failure("server has not seen consent yet")
                    409 -> UploadResult.Failure("recording id belongs to another home")
                    else -> UploadResult.Failure("HTTP $code")
                }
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

    /**
     * A one-time pairing code, not an open door. Returns 0 on success, the HTTP
     * status on refusal (401 wrong code, 429 too many tries), -1 for no server,
     * -2 when no code has been entered. The family token never reaches the tablet.
     */
    fun bootstrapIfNeeded(force: Boolean = false): Int {
        if (settings.deviceToken != null && !force) return 0
        val code = settings.pairingCode
            ?.uppercase()
            ?.replace(Regex("\\s+"), "")
            ?.takeIf { it.isNotEmpty() } ?: return -2
        val body = JSONObject().put("pairingCode", code).toString()
        val (status, response) = request("POST", "/api/bootstrap", body, null, code) ?: return -1
        if (status !in 200..299) return status
        val json = runCatching { JSONObject(response) }.getOrNull() ?: return -1
        val token = json.optString("deviceToken").takeIf { it.isNotBlank() } ?: return -1
        settings.deviceToken = token
        // A new home has seen none of this tablet's events yet.
        settings.lastPushedIndex = 0
        applySettings(json)
        return 0
    }

    /** Re-pair without losing a working token if the new code is wrong. */
    fun pair(code: String): Int {
        settings.pairingCode = code.trim()
        return bootstrapIfNeeded(force = true)
    }

    private fun applySettings(json: JSONObject) {
        json.optJSONArray("reminders")?.let { settings.remindersJson = it.toString() }
        if (json.optJSONArray("reminders") == null) {
            runCatching { LocalTime.parse(json.optString("reminderTime")) }.getOrNull()?.let { time ->
                val name = context.getString(R.string.default_medicine_name)
                settings.remindersText = "$time $name"
            }
        }
        runCatching { LocalTime.parse(json.optString("questionTime")) }.getOrNull()
            ?.let { settings.questionTime = it }
    }

    /**
     * Nothing leaves the tablet before consent. After withdrawal, only the
     * withdrawal and the deletions go out.
     */
    fun pushEvents(): Boolean {
        val token = settings.deviceToken ?: return false
        val all = store.readAll()
        if (all.isEmpty()) return true
        val consent = service.state().consent
        if (consent == ConsentStatus.NOT_ACCEPTED) return true
        val start = settings.lastPushedIndex.coerceIn(0, all.size)
        val sendable = all.drop(start).filter { event ->
            when (consent) {
                ConsentStatus.ACCEPTED -> true
                ConsentStatus.WITHDRAWN ->
                    event.type == EventType.CONSENT_WITHDRAWN || event.type == EventType.RECORDING_DELETED
                ConsentStatus.NOT_ACCEPTED -> false
            }
        }
        if (sendable.isEmpty()) {
            settings.lastPushedIndex = all.size
            return true
        }
        val array = JSONArray()
        for (event in sendable) array.put(eventJson(event))
        val body = JSONObject().put("events", array).toString()
        val (code, _) = request("POST", "/api/events", body, token) ?: return false
        if (code in 200..299) {
            settings.lastPushedIndex = all.size
            return true
        }
        return false
    }

    /** Ask the server to erase this home's recordings; retried until it says yes. */
    fun pushPurge(): Boolean {
        if (!settings.pendingPurge) return true
        val token = settings.deviceToken ?: return false
        val (code, _) = request("POST", "/api/purge", "{}", token) ?: return false
        if (code in 200..299) {
            settings.pendingPurge = false
            return true
        }
        return false
    }

    fun pullSettings(): Boolean {
        val token = settings.deviceToken ?: return false
        val (code, body) = request("GET", "/api/settings", null, token) ?: return false
        if (code !in 200..299) return false
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return false
        json.let { applySettings(it) }
        AppGraph.rearm()
        return true
    }

    /** Downloads every note the server lists; the tablet decides what is unplayed. */
    fun pullVoiceNotes(): Boolean {
        val token = settings.deviceToken ?: return false
        val (code, body) = request("GET", "/api/voice-notes", null, token) ?: return false
        if (code !in 200..299) return false
        val notes = runCatching { JSONObject(body).optJSONArray("notes") }.getOrNull() ?: return false
        for (i in 0 until notes.length()) {
            val note = notes.optJSONObject(i) ?: continue
            val id = note.optString("id").takeIf { it.isNotBlank() } ?: continue
            if (voiceFile(id).exists()) continue
            downloadVoiceNote(id)
        }
        return true
    }

    /** Oldest unplayed note; when every note has been played, the newest for a replay. */
    fun pendingVoiceNote(): File? {
        val files = voiceDir().listFiles { f -> f.extension == "aac" }
            ?.sortedBy { it.lastModified() } ?: return null
        if (files.isEmpty()) return null
        val played = service.state().clipsPlayed
        return files.firstOrNull { it.nameWithoutExtension !in played } ?: files.last()
    }

    /** Photos the family chose, downloaded for offline display. Photos deleted
     *  on the page are deleted here too. */
    fun pullPhotos(): Boolean {
        val token = settings.deviceToken ?: return false
        val (code, body) = request("GET", "/api/photos", null, token) ?: return false
        if (code !in 200..299) return false
        val photos = runCatching { JSONObject(body).optJSONArray("photos") }.getOrNull() ?: return false
        val dir = photoDir()
        val keep = mutableSetOf<String>()
        for (i in 0 until photos.length()) {
            val id = photos.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() } ?: continue
            keep += id
            val file = File(dir, "$id.jpg")
            if (!file.exists() || file.length() == 0L || !isDecodableJpeg(file)) {
                file.delete()
                downloadPhoto(id, file)
            }
        }
        dir.listFiles { f -> f.extension == "jpg" }?.forEach { if (it.nameWithoutExtension !in keep) it.delete() }
        return true
    }

    fun photoFiles(): List<File> = photoDir()
        .listFiles { f -> f.extension == "jpg" && f.length() > 0 }
        ?.sortedBy { it.lastModified() }
        ?: emptyList()

    private fun photoDir(): File = File(context.filesDir, "photos").apply { mkdirs() }

    private fun isDecodableJpeg(file: File): Boolean {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.path, bounds)
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    private fun downloadPhoto(id: String, target: File): Boolean {
        val token = settings.deviceToken ?: return false
        val temp = File(target.parentFile, "$id.tmp").apply { delete() }
        val connection = try {
            (URL("$base/api/photos/$id/image").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 30_000
                setRequestProperty("Authorization", "Bearer $token")
            }
        } catch (_: IOException) {
            return false
        }
        return try {
            if (connection.responseCode !in 200..299) return false
            val expected = connection.contentLengthLong
            connection.inputStream.use { input -> temp.outputStream().use { input.copyTo(it) } }
            val complete = temp.length() > 0 &&
                (expected < 0 || temp.length() == expected) &&
                isDecodableJpeg(temp)
            if (!complete) {
                temp.delete()
                return false
            }
            target.delete()
            temp.renameTo(target)
        } catch (_: Throwable) {
            temp.delete()
            false
        } finally {
            connection.disconnect()
        }
    }

    fun latestVoiceNote(): File? = pendingVoiceNote()

    private fun voiceFile(id: String): File = File(voiceDir(), "$id.aac")

    private fun voiceDir(): File = File(context.filesDir, "voice-notes").apply { mkdirs() }

    private fun downloadVoiceNote(id: String): File? {
        val token = settings.deviceToken ?: return null
        val target = voiceFile(id)
        val temp = File(target.parentFile, "$id.tmp").apply { delete() }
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
            val expected = connection.contentLengthLong
            connection.inputStream.use { input -> temp.outputStream().use { input.copyTo(it) } }
            // A dropped connection must not leave a playable-looking stub.
            if (temp.length() <= 0 || (expected >= 0 && temp.length() != expected)) {
                temp.delete()
                return null
            }
            target.delete()
            if (temp.renameTo(target)) target else null
        } catch (_: Throwable) {
            temp.delete()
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
        pairingCode: String? = null,
    ): Pair<Int, String>? = try {
        val connection = (URL("$base$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 20_000
            token?.let { setRequestProperty("Authorization", "Bearer $it") }
            pairingCode?.let { setRequestProperty("X-Pairing-Code", it) }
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
