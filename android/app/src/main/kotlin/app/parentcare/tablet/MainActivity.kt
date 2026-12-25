package app.parentcare.tablet

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
    private var warnedLongRecording = false
    private var lastPrimaryTap = 0L

    private var panelKey: String? = null
    private var notice: String? = null
    private var noticeUntil = 0L

    private val autoStop = Runnable { if (recordingId != null) stopRecording() }
    private val longWarning = Runnable {
        if (recordingId != null) {
            warnedLongRecording = true
            message.text = getString(R.string.recording_warning)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 30_000)
        }
    }

    private val syncTicker = object : Runnable {
        override fun run() {
            if (AppGraph.service.state().consent == ConsentStatus.ACCEPTED) {
                AppGraph.background {
                    AppGraph.sync.pullSettings()
                    AppGraph.uploadAndPush()
                    AppGraph.sync.pullVoiceNotes()
                }
            }
            handler.postDelayed(this, 60_000)
        }
    }

    private val refreshReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = refresh()
    }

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
        handler.post(ticker)
        handler.postDelayed(syncTicker, 60_000)
        askForMicIfNeeded()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(AlarmActions.REFRESH)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(refreshReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(refreshReceiver, filter)
        }
    }

    override fun onStop() {
        runCatching { unregisterReceiver(refreshReceiver) }
        super.onStop()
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
            AppGraph.sync.pushPurge()
        }
        askForNotificationPermissionOnce()
        askForMicIfNeeded()
        refresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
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
            textSize = 22f
            isAllCaps = false
            minHeight = dp(140)
            minWidth = dp(220)
            setOnClickListener { toggleMute() }
        }
        top.addView(settings, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(muteButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(140)))
        root.addView(top)

        photo = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(photos[0])
            contentDescription = getString(R.string.placeholder_photo)
        }
        root.addView(photo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        message = TextView(this).apply {
            textSize = 44f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(12))
            setTextColor(Color.rgb(20, 20, 20))
        }
        root.addView(message, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        primary = Button(this).apply {
            textSize = 34f
            isAllCaps = false
            minHeight = dp(200)
        }
        root.addView(primary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        secondary = Button(this).apply {
            textSize = 24f
            isAllCaps = false
            minHeight = dp(130)
            visibility = View.GONE
        }
        root.addView(secondary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        setContentView(root)
    }

    private fun refresh() {
        val state = AppGraph.service.state()
        muteButton.text = getString(if (state.muted) R.string.mute_off else R.string.mute_on)

        val noticeActive = notice != null && System.currentTimeMillis() < noticeUntil
        if (noticeActive) message.text = notice

        if (recordingId != null) {
            photo.visibility = View.GONE
            primary.visibility = View.VISIBLE
            primary.text = getString(R.string.stop)
            primary.setOnClickListener { guarded { stopRecording() } }
            secondary.visibility = View.GONE
            if (!noticeActive) message.text = getString(R.string.recording_now)
            return
        }

        if (state.consent != ConsentStatus.ACCEPTED) {
            showConsentPanel(state)
            return
        }

        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val today = now.atZone(zone).toLocalDate()

        // The medicine reminder wins over the question: an unanswered question
        // must never hide a dose.
        val due = AppGraph.service.dueNow(AppGraph.plan(), now)
        if (due.isNotEmpty()) {
            val first = due.sortedBy { it.dueAt }.first()
            showReminder(first.reminderId, first.localDate, first.shown)
            return
        }

        val prompt = AppGraph.catalog.forDate(today)
        val questionDue = ZonedDateTime.of(today, AppGraph.questionPlan().time, zone).toInstant()
        if (!state.answers.containsKey(prompt.id) && !now.isBefore(questionDue)) {
            showQuestion(prompt, state.muted)
            return
        }

        showPhoto(state, noticeActive)
    }

    private fun showPhoto(state: app.parentcare.core.State, noticeActive: Boolean) {
        photo.visibility = View.VISIBLE
        secondary.visibility = View.GONE
        primary.visibility = View.GONE
        if (!noticeActive) message.text = if (state.muted) getString(R.string.muted_banner) else ""

        val playing = AppGraph.sync.pendingVoiceNote()
        if (playing != null) {
            val id = playing.nameWithoutExtension
            val alreadyPlayed = id in AppGraph.service.state().clipsPlayed
            primary.visibility = View.VISIBLE
            primary.text = getString(if (alreadyPlayed) R.string.replay_message else R.string.play_message)
            primary.setOnClickListener {
                player.play(playing, onStarted = {
                    AppGraph.service.markClipPlayed(id)
                    AppGraph.background { AppGraph.sync.pushEvents() }
                }, onFinished = { refresh() })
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
        primary.setOnClickListener { guarded { startRecording(prompt.id) } }
        secondary.visibility = View.VISIBLE
        secondary.text = getString(R.string.hear_again)
        secondary.setOnClickListener { playPrompt(prompt, markPlayed = true) }
        message.text = prompt.text
        if (muted) message.append("\n\n" + getString(R.string.muted_banner))

        val key = "q:${prompt.id}"
        if (panelKey != key) {
            panelKey = key
            AppGraph.service.markQuestionShown(prompt.id)
            if (!muted) playPrompt(prompt, markPlayed = true)
        }
    }

    /** Audio is attempted once per question. "Hear again" repeats it. */
    private fun playPrompt(prompt: Prompt, markPlayed: Boolean) {
        if (AppGraph.service.state().muted) return
        val engine = voice ?: PromptVoice(this).also { voice = it }
        AppGraph.speech {
            val file = engine.ensureFile(prompt.text, prompt.id)
            runOnUiThread {
                if (file != null) {
                    player.play(file, onStarted = {
                        if (markPlayed) {
                            AppGraph.service.markQuestionPlayed(prompt.id)
                            AppGraph.background { AppGraph.sync.pushEvents() }
                        }
                    })
                }
            }
        }
    }

    private fun showReminder(reminderId: String, date: java.time.LocalDate, alreadyShown: Boolean) {
        photo.visibility = View.GONE
        primary.visibility = View.VISIBLE
        primary.text = getString(R.string.done)
        primary.setOnClickListener {
            guarded {
                AppGraph.service.markReminderDone(reminderId, date)
                AppGraph.scheduler.cancelRepeats()
                getSystemService(NotificationManager::class.java).cancel(Notifications.id(reminderId))
                AppGraph.rearm()
                showNotice(getString(R.string.marked_done))
                AppGraph.background { AppGraph.sync.pushEvents() }
                handler.postDelayed({ refresh() }, 1_500)
            }
        }
        secondary.visibility = View.GONE
        val name = reminderName(reminderId)
        message.text = "$name\n${getString(R.string.notif_medicine_text)}"

        val key = "r:$reminderId:$date"
        if (panelKey != key) {
            panelKey = key
            if (!alreadyShown) AppGraph.service.markReminderShown(reminderId, date)
        }
    }

    private fun reminderName(reminderId: String): String {
        val label = AppGraph.plan().reminders.firstOrNull { it.id == reminderId }?.label ?: reminderId
        val resId = resources.getIdentifier(label, "string", packageName)
        return if (resId != 0) getString(resId) else label
    }

    // ---- actions ------------------------------------------------------------

    private fun guarded(block: () -> Unit) {
        val now = System.currentTimeMillis()
        if (now - lastPrimaryTap < 700) return // tremor double taps
        lastPrimaryTap = now
        block()
    }

    private fun showNotice(text: String, millis: Long = 5_000) {
        notice = text
        noticeUntil = System.currentTimeMillis() + millis
        message.text = text
    }

    private fun toggleMute() {
        val state = AppGraph.service.state()
        AppGraph.service.setMuted(!state.muted)
        if (!state.muted) player.stop()
        notice = null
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
        warnedLongRecording = false
        notice = null
        handler.postDelayed(autoStop, 300_000)
        handler.postDelayed(longWarning, 270_000)
        refresh()
    }

    private fun stopRecording() {
        val id = recordingId ?: return
        val questionId = recordingQuestionId
        recordingId = null
        recordingQuestionId = null
        handler.removeCallbacks(autoStop)
        handler.removeCallbacks(longWarning)

        val recording = recorder.stop()
        if (recording == null || questionId == null) {
            showNotice(getString(R.string.record_failed))
            refresh()
            return
        }
        val kept = try {
            AppGraph.service.finishAnswer(questionId, id, recording.file.name)
        } catch (_: Throwable) {
            // The log could not be written (for example, storage full). Keep the
            // audio; startup recovery will try to attach it again.
            showNotice(getString(R.string.storage_failed))
            refresh()
            return
        }
        if (!kept) {
            AppGraph.files.delete(recording.file.name)
            showNotice(getString(R.string.save_failed))
            refresh()
            return
        }
        showNotice(getString(R.string.saved_plain))
        AppGraph.background { AppGraph.uploadAndPush() }
        refresh()
    }

    private fun askForMicIfNeeded() {
        if (AppGraph.service.state().consent != ConsentStatus.ACCEPTED) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
        }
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
