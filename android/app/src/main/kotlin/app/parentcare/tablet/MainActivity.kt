package app.parentcare.tablet

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.parentcare.core.ConsentStatus
import app.parentcare.core.ReminderKey
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val player = Player()
    private val photos = intArrayOf(
        R.drawable.placeholder_photo_1,
        R.drawable.placeholder_photo_2,
        R.drawable.placeholder_photo_3,
    )

    private lateinit var photo: ImageView
    private lateinit var message: TextView
    private lateinit var primary: Button
    private lateinit var secondary: Button
    private lateinit var muteButton: Button

    private lateinit var recorder: Recorder
    private var voice: PromptVoice? = null

    private var recordingId: String? = null
    private var recordingQuestionId: String? = null
    private var lastQuestionShown: String? = null

    private val slideshow = object : Runnable {
        private var index = 0
        override fun run() {
            if (photo.visibility == View.VISIBLE) {
                index = (index + 1) % photos.size
                photo.setImageResource(photos[index])
            }
            handler.postDelayed(this, 8_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        recorder = Recorder(this, AppGraph.files)
        buildUi()
        if (AppGraph.service.state().consent != ConsentStatus.ACCEPTED) {
            startActivity(Intent(this, ConsentActivity::class.java))
        }
        handler.postDelayed(slideshow, 8_000)
    }

    override fun onResume() {
        super.onResume()
        runCatching { AppGraph.recoverOrphans() }
        runCatching { AppGraph.service.reconcile(AppGraph.plan()) }
        AppGraph.rearm()
        AppGraph.background {
            AppGraph.sync.bootstrapIfNeeded()
            AppGraph.sync.pullSettings()
            AppGraph.uploadAndPush()
            AppGraph.sync.pullVoiceNotes()
        }
        askForNotificationPermissionOnce()
        refresh()
    }

    override fun onPause() {
        super.onPause()
        if (recordingId != null) stopRecording()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        player.stop()
        voice?.shutdown()
        voice = null
        super.onDestroy()
    }

    // ---- screen -------------------------------------------------------------

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), dp(16))
            setBackgroundColor(Color.WHITE)
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val settings = Button(this).apply {
            text = getString(R.string.settings)
            textSize = 14f
            isAllCaps = false
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        muteButton = Button(this).apply {
            textSize = 18f
            isAllCaps = false
            minHeight = dp(56)
            setOnClickListener { toggleMute() }
        }
        top.addView(settings, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(muteButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(56)))
        root.addView(top)

        photo = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(photos[0])
            contentDescription = getString(R.string.placeholder_photo)
        }
        root.addView(photo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        message = TextView(this).apply {
            textSize = 24f
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(10))
            setTextColor(Color.rgb(40, 40, 40))
        }
        root.addView(message, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        primary = Button(this).apply {
            textSize = 30f
            isAllCaps = false
            minHeight = dp(104)
        }
        root.addView(primary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        secondary = Button(this).apply {
            textSize = 20f
            isAllCaps = false
            minHeight = dp(64)
            visibility = View.GONE
        }
        root.addView(secondary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        setContentView(root)
    }

    private fun refresh() {
        val state = AppGraph.service.state()
        muteButton.text = getString(if (state.muted) R.string.mute_off else R.string.mute_on)

        if (recordingId != null) {
            photo.visibility = View.GONE
            primary.visibility = View.VISIBLE
            primary.text = getString(R.string.stop)
            primary.setOnClickListener { stopRecording() }
            secondary.visibility = View.GONE
            message.text = getString(R.string.recording_now)
            return
        }

        if (state.consent != ConsentStatus.ACCEPTED) {
            showConsentPanel(state)
            return
        }

        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val today = now.atZone(zone).toLocalDate()

        val prompt = AppGraph.catalog.forDate(today)
        val questionDue = ZonedDateTime.of(today, AppGraph.questionPlan().time, zone).toInstant()
        if (!state.answers.containsKey(prompt.id) && !now.isBefore(questionDue)) {
            showQuestion(prompt, state.muted)
            return
        }

        val reminder = AppGraph.plan().reminders.first()
        val due = ZonedDateTime.of(today, reminder.time, zone).toInstant()
        val record = state.reminders[ReminderKey(reminder.id, today)]
        if (!now.isBefore(due) && now.isBefore(due.plusSeconds(2 * 60 * 60)) &&
            record?.doneAt == null && record?.missedAs == null
        ) {
            showReminder(reminder.id, today, record?.shown == true)
            return
        }

        showPhoto(state)
    }

    private fun showPhoto(state: app.parentcare.core.State) {
        photo.visibility = View.VISIBLE
        primary.visibility = View.GONE
        secondary.visibility = View.GONE
        message.text = if (state.muted) getString(R.string.muted_banner) else ""
        val note = AppGraph.sync.latestVoiceNote()
        if (note != null) {
            primary.visibility = View.VISIBLE
            primary.text = getString(R.string.play_message)
            primary.setOnClickListener {
                val id = AppGraph.settings.lastVoiceNoteId
                player.play(note, onStarted = {
                    if (id != null) AppGraph.service.markClipPlayed(id)
                })
            }
        }
    }

    private fun showConsentPanel(state: app.parentcare.core.State) {
        photo.visibility = View.GONE
        primary.visibility = View.VISIBLE
        primary.text = getString(R.string.consent_open)
        primary.setOnClickListener { startActivity(Intent(this, ConsentActivity::class.java)) }
        secondary.visibility = View.GONE
        message.text = getString(
            if (state.consent == ConsentStatus.WITHDRAWN) R.string.consent_withdrawn else R.string.consent_needed,
        )
    }

    private fun showQuestion(prompt: Prompt, muted: Boolean) {
        photo.visibility = View.GONE
        primary.visibility = View.VISIBLE
        primary.text = getString(R.string.answer)
        primary.setOnClickListener { startRecording(prompt.id) }
        secondary.visibility = View.GONE
        message.text = prompt.text
        if (muted) message.append("\n\n" + getString(R.string.muted_banner))

        if (lastQuestionShown != prompt.id) {
            lastQuestionShown = prompt.id
            AppGraph.service.markQuestionPlayed(prompt.id)
            if (!muted) speak(prompt)
        }
    }

    private fun speak(prompt: Prompt) {
        val engine = voice ?: PromptVoice(this).also { voice = it }
        AppGraph.background {
            val file = engine.ensureFile(prompt.text, prompt.id)
            runOnUiThread {
                if (file == null) {
                    if (message.text.startsWith(prompt.text)) {
                        message.append("\n\n" + getString(R.string.question_unavailable))
                    }
                } else if (!AppGraph.service.state().muted) {
                    player.play(file)
                }
            }
        }
    }

    private fun showReminder(reminderId: String, date: java.time.LocalDate, alreadyShown: Boolean) {
        photo.visibility = View.GONE
        primary.visibility = View.VISIBLE
        primary.text = getString(R.string.done)
        primary.setOnClickListener {
            AppGraph.service.markReminderDone(reminderId, date)
            AppGraph.scheduler.cancelRepeats()
            AppGraph.rearm()
            AppGraph.background { AppGraph.sync.pushEvents() }
            message.text = getString(R.string.marked_done)
            handler.postDelayed({ refresh() }, 1_500)
        }
        secondary.visibility = View.GONE
        message.text = getString(R.string.medicine_time)
        if (!alreadyShown) AppGraph.service.markReminderShown(reminderId, date)
    }

    // ---- actions ------------------------------------------------------------

    private fun toggleMute() {
        val state = AppGraph.service.state()
        AppGraph.service.setMuted(!state.muted)
        if (!state.muted) player.stop() // muting now
        refresh()
        AppGraph.background { AppGraph.sync.pushEvents() }
    }

    private fun startRecording(questionId: String) {
        val state = AppGraph.service.state()
        if (!state.canRecord) {
            message.text = getString(
                if (state.consent != ConsentStatus.ACCEPTED) R.string.consent_needed else R.string.muted_banner,
            )
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
            message.text = getString(R.string.no_mic_permission)
            return
        }
        val id = AppGraph.service.beginAnswer() ?: return
        if (!recorder.start(id, questionId)) {
            message.text = getString(R.string.record_failed)
            return
        }
        recordingId = id
        recordingQuestionId = questionId
        message.text = getString(R.string.recording_now)
        refresh()
        handler.postDelayed({ if (recordingId != null) stopRecording() }, 120_000)
    }

    private fun stopRecording() {
        val id = recordingId ?: return
        val questionId = recordingQuestionId
        recordingId = null
        recordingQuestionId = null
        val recording = recorder.stop()
        if (recording == null || questionId == null) {
            message.text = getString(R.string.record_failed)
            refresh()
            return
        }
        val kept = AppGraph.service.finishAnswer(questionId, id, recording.file.name)
        if (!kept) {
            AppGraph.files.delete(recording.file.name)
            message.text = getString(R.string.save_failed)
            refresh()
            return
        }
        message.text = getString(R.string.saved)
        AppGraph.background { AppGraph.uploadAndPush() }
        refresh()
    }

    private fun askForNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < 33) return
        if (AppGraph.service.state().consent != ConsentStatus.ACCEPTED) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val REQUEST_MIC = 11
        const val REQUEST_NOTIFICATIONS = 12
    }
}
