package app.parentcare.tablet

import android.app.Application
import android.content.Context
import app.parentcare.core.Clock
import app.parentcare.core.ConsentStatus
import app.parentcare.core.EventStore
import app.parentcare.core.FileEventStore
import app.parentcare.core.ParentCareService
import app.parentcare.core.OutboxProcessor
import app.parentcare.core.QuestionPlan
import app.parentcare.core.RecordingFiles
import app.parentcare.core.Reminder
import app.parentcare.core.ReminderPlan
import app.parentcare.core.Uploader
import java.io.File
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.Executors

class ParentCareApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppGraph.init(this)
        Notifications.ensureChannels(this)
        AppGraph.service.startIfNeeded()
        runCatching { AppGraph.recoverOrphans() }
        runCatching { AppGraph.service.retryPendingDeletes(AppGraph.files) }
        AppGraph.background {
            runCatching {
                AppGraph.sync.bootstrapIfNeeded()
                AppGraph.sync.pullSettings()
                AppGraph.sync.pushEvents()
                AppGraph.sync.pullVoiceNotes()
                AppGraph.sync.pushPurge()
            }
        }
    }
}

class SystemUsersClock : Clock {
    override fun now() = java.time.Instant.now()
    override fun zone(): ZoneId = ZoneId.systemDefault()
}

/** Owner decisions and pilot tokens, kept out of code. */
class LocalSettings(private val context: Context) {
    private val prefs = context.getSharedPreferences("parentcare", Context.MODE_PRIVATE)

    var reminderTime: LocalTime
        get() = parseTime(prefs.getString("reminderTime", "09:00"))
        set(value) { prefs.edit().putString("reminderTime", value.toString()).apply() }

    var questionTime: LocalTime
        get() = parseTime(prefs.getString("questionTime", "10:00"))
        set(value) { prefs.edit().putString("questionTime", value.toString()).apply() }

    val promptLanguage: String
        get() = prefs.getString("language", null) ?: context.getString(R.string.prompt_language)

    var deviceToken: String?
        get() = prefs.getString("deviceToken", null)
        set(value) { prefs.edit().putString("deviceToken", value).apply() }

    var familyToken: String?
        get() = prefs.getString("familyToken", null)
        set(value) { prefs.edit().putString("familyToken", value).apply() }

    var lastVoiceNoteId: String?
        get() = prefs.getString("lastVoiceNote", null)
        set(value) { prefs.edit().putString("lastVoiceNote", value).apply() }

    var lastVoiceNoteAt: Long
        get() = prefs.getLong("lastVoiceNoteAt", 0L)
        set(value) { prefs.edit().putLong("lastVoiceNoteAt", value).apply() }

    var pairingCode: String?
        get() = prefs.getString("pairingCode", null)
        set(value) { prefs.edit().putString("pairingCode", value).apply() }

    var lastPushedIndex: Int
        get() = prefs.getInt("lastPushedIndex", 0)
        set(value) { prefs.edit().putInt("lastPushedIndex", value).apply() }

    var pendingPurge: Boolean
        get() = prefs.getBoolean("pendingPurge", false)
        set(value) { prefs.edit().putBoolean("pendingPurge", value).apply() }

    fun plan(): ReminderPlan =
        ReminderPlan(listOf(Reminder("medicine_morning", "medicine_morning", reminderTime)))

    fun questionPlan(): QuestionPlan = QuestionPlan(questionTime)

    private fun parseTime(raw: String?): LocalTime =
        runCatching { LocalTime.parse(raw) }.getOrDefault(LocalTime.of(9, 0))
}

class RecordingFilesImpl(context: Context) : RecordingFiles {
    private val root = File(context.filesDir, "recordings")
    val pending = File(root, "pending").apply { mkdirs() }
    val sent = File(root, "sent").apply { mkdirs() }

    fun pendingFile(name: String): File = File(pending, name)

    /** "<id>.q" holds the question id, so an interrupted recording can be
     *  recovered with the right answer attached. */
    fun sidecar(id: String): File = File(pending, "$id.q")

    override fun delete(fileName: String): Boolean {
        val id = fileName.removeSuffix(".aac")
        File(pending, fileName).delete()
        File(sent, fileName).delete()
        sidecar(id).delete()
        File(sent, "$id.q").delete()
        return !File(pending, fileName).exists() && !File(sent, fileName).exists()
    }
}

object AppGraph {
    private lateinit var app: Context
    val executor = Executors.newSingleThreadExecutor()
    /** Speech synthesis must not queue behind network timeouts. */
    val speechExecutor = Executors.newSingleThreadExecutor()

    fun init(context: Context) { app = context.applicationContext }
    val context: Context get() = app

    val settings by lazy { LocalSettings(app) }
    val store: EventStore by lazy { FileEventStore(File(app.filesDir, "events.tsv")) }
    val service by lazy { ParentCareService(store, SystemUsersClock()) }
    val files by lazy { RecordingFilesImpl(app) }
    val catalog by lazy { PromptCatalog(app, settings.promptLanguage) }
    val scheduler by lazy { AlarmScheduler(app, service) }
    val sync by lazy { Sync(app, settings, store, service) }

    val uploader: Uploader get() = HttpUploader(BuildConfig.SERVER_URL, settings.deviceToken, files)

    fun plan() = settings.plan()
    fun questionPlan() = settings.questionPlan()

    fun rearm() {
        runCatching { scheduler.rearm(plan(), questionPlan()) }
    }

    /** Send anything queued, then tell the server about new facts. */
    fun uploadAndPush() {
        runCatching { OutboxProcessor(service).flush(uploader) }
        runCatching { sync.pushEvents() }
    }

    fun background(block: () -> Unit) {
        executor.execute { runCatching(block) }
    }

    fun speech(block: () -> Unit) {
        speechExecutor.execute { runCatching(block) }
    }

    /**
     * A recording can outlive the process that started it. At startup, any
     * pending file with no outbox entry is attached to its question instead of
     * being deleted. Zero-byte files and files made after consent was withdrawn
     * are deleted; a file made before mute was switched on is kept.
     */
    fun recoverOrphans() {
        val state = runCatching { service.state() }.getOrNull() ?: return
        val recordings = files.pending.listFiles { f -> f.extension == "aac" } ?: return
        for (file in recordings) {
            val id = file.nameWithoutExtension
            if (state.outbox.containsKey(id)) continue
            val sidecar = files.sidecar(id)
            val questionId = runCatching { sidecar.readText().trim() }.getOrNull()
            // Start time, not end time: a mute pressed while recording must not
            // retroactively forbid an answer that had already begun.
            val recordedAt = java.time.Instant.ofEpochMilli(
                if (sidecar.exists()) sidecar.lastModified() else file.lastModified(),
            )
            val withdrawn = state.consent == ConsentStatus.WITHDRAWN
            val mutedAfterRecording = state.mutedAt?.let { recordedAt.isBefore(it) } ?: true
            when {
                withdrawn || file.length() < 1024 || questionId.isNullOrBlank() -> {
                    file.delete(); sidecar.delete()
                }
                state.consent == ConsentStatus.ACCEPTED && mutedAfterRecording -> {
                    val kept = service.finishAnswer(
                        questionId, id, file.name, recovered = true, recordedAt = recordedAt,
                    )
                    if (!kept) { file.delete(); sidecar.delete() }
                }
                else -> Unit
            }
        }
    }
}
