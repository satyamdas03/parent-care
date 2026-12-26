package app.parentcare.tablet

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.parentcare.core.ConsentStatus
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val player = Player()
    private val photos = intArrayOf(
        R.drawable.placeholder_photo_1,
        R.drawable.placeholder_photo_2,
        R.drawable.placeholder_photo_3,
    )

    private lateinit var photo: ImageView
    private lateinit var root: FrameLayout
    private lateinit var scrim: View
    private lateinit var overlay: LinearLayout
    private lateinit var clock: TextView
    private lateinit var dateText: TextView
    private lateinit var message: TextView
    private lateinit var primary: Button
    private lateinit var secondary: Button
    private lateinit var muteButton: Button
    private lateinit var settingsHotspot: TextView

    private lateinit var recorder: Recorder
    private var voice: PromptVoice? = null

    private var recordingId: String? = null
    private var recordingQuestionId: String? = null
    private var lastPrimaryTap = 0L

    private var panelKey: String? = null
    private var notice: String? = null
    private var noticeUntil = 0L

    private var photoFiles: List<java.io.File> = emptyList()
    private var photoIndex = 0

    private val autoStop = Runnable { if (recordingId != null) stopRecording() }
    private val longWarning = Runnable {
        if (recordingId != null) {
            notice = getString(R.string.recording_warning)
            noticeUntil = System.currentTimeMillis() + 8_000
            message.text = notice
        }
    }

    private val openSettings = Runnable {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private val ticker = object : Runnable {
        override fun run() {
            updateClock()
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
                    AppGraph.sync.pullPhotos()
                }
            }
            handler.postDelayed(this, 60_000)
        }
    }

    private val refreshReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = refresh()
    }

    private val slideshow = object : Runnable {
        override fun run() {
            if (photo.visibility == View.VISIBLE) {
                if (photoFiles.isNotEmpty()) {
                    photoIndex = (photoIndex + 1) % photoFiles.size
                    showPhotoFile(photoFiles[photoIndex])
                } else {
                    photoIndex = (photoIndex + 1) % photos.size
                    photo.scaleType = ImageView.ScaleType.CENTER_CROP
                    photo.setImageResource(photos[photoIndex])
                }
            }
            handler.postDelayed(this, 20_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        recorder = Recorder(this, AppGraph.files)
        buildUi()
        hideSystemBars()
        updateClock()
        if (AppGraph.service.state().consent != ConsentStatus.ACCEPTED) {
            startActivity(Intent(this, ConsentActivity::class.java))
        }
        handler.postDelayed(slideshow, 20_000)
        handler.post(ticker)
        handler.postDelayed(syncTicker, 60_000)
        askForMicIfNeeded()
    }

    override fun onStart() {
        super.onStart()
        AppGraph.appVisible = true
        val filter = IntentFilter(AlarmActions.REFRESH)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(refreshReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(refreshReceiver, filter)
        }
    }

    override fun onStop() {
        AppGraph.appVisible = false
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
            AppGraph.sync.pullPhotos()
        }
        askForNotificationPermissionOnce()
        askForMicIfNeeded()
        refresh()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // A permission dialog or a system bar swipe brings the bars back.
        if (hasFocus) hideSystemBars()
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
        Chime.stop()
        voice?.shutdown()
        voice = null
        super.onDestroy()
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            runCatching {
                window.insetsController?.let {
                    it.hide(WindowInsets.Type.systemBars())
                    it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                )
        }
    }

    // ---- screen -------------------------------------------------------------

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(WARM) }

        photo = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(photos[0])
            contentDescription = getString(R.string.placeholder_photo)
        }
        root.addView(photo, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        ))

        // A soft dark base so white text stays readable on any photo.
        scrim = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.parseColor("#D9000000"), Color.TRANSPARENT),
            )
        }
        root.addView(scrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(380), Gravity.BOTTOM,
        ))

        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(36), dp(24), dp(36), dp(28))
        }
        root.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        ))

        val top = FrameLayout(this)
        settingsHotspot = TextView(this).apply {
            text = "i"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#6B5A45"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#33FFFFFF"))
                setStroke(dp(1), Color.parseColor("#556B5A45"))
            }
            alpha = 0.55f
            contentDescription = getString(R.string.settings_hold)
            setOnTouchListener(holdToOpenSettings())
        }
        top.addView(settingsHotspot, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.START or Gravity.CENTER_VERTICAL))

        muteButton = Button(this).apply {
            textSize = 24f
            isAllCaps = false
            minHeight = dp(120)
            minWidth = dp(220)
            setTextColor(INK)
            stateListAnimator = null
            setOnClickListener { toggleMute() }
        }
        styleSecondary(muteButton)
        top.addView(muteButton, FrameLayout.LayoutParams(dp(260), dp(120), Gravity.END or Gravity.CENTER_VERTICAL))
        overlay.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(120)))

        overlay.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))

        message = TextView(this).apply {
            textSize = 52f
            gravity = Gravity.CENTER
            setTextColor(INK)
            setLineSpacing(0f, 1.15f)
            setPadding(0, dp(8), 0, dp(20))
        }
        overlay.addView(message, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        primary = Button(this).apply {
            textSize = 38f
            isAllCaps = false
            minHeight = dp(210)
            stateListAnimator = null
            typeface = Typeface.DEFAULT_BOLD
        }
        overlay.addView(primary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        secondary = Button(this).apply {
            textSize = 26f
            isAllCaps = false
            minHeight = dp(130)
            stateListAnimator = null
            visibility = View.GONE
        }
        overlay.addView(secondary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        clock = TextView(this).apply {
            textSize = 84f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            gravity = Gravity.START
            setShadowLayer(10f, 0f, 2f, Color.parseColor("#99000000"))
        }
        overlay.addView(clock, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        dateText = TextView(this).apply {
            textSize = 28f
            setTextColor(Color.WHITE)
            gravity = Gravity.START
            setShadowLayer(8f, 0f, 1f, Color.parseColor("#99000000"))
        }
        overlay.addView(dateText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        setContentView(root)
    }

    private fun updateClock() {
        if (!::clock.isInitialized) return
        val time = LocalTime.now().format(DateTimeFormatter.ofPattern(getString(R.string.clock_format), Locale.getDefault()))
        val day = LocalDate.now().format(DateTimeFormatter.ofPattern(getString(R.string.date_format), Locale.getDefault()))
        clock.text = time
        dateText.text = day
    }

    private fun refresh() {
        val state = AppGraph.service.state()
        muteButton.text = getString(if (state.muted) R.string.mute_off else R.string.mute_on)

        val noticeActive = notice != null && System.currentTimeMillis() < noticeUntil
        if (noticeActive) message.text = notice

        if (recordingId != null) {
            panelKey = null
            leavePhotoScreen()
            photo.visibility = View.GONE
            clock.visibility = View.GONE
            dateText.visibility = View.GONE
            message.visibility = View.VISIBLE
            message.textSize = 48f
            primary.visibility = View.VISIBLE
            stylePrimary(primary, RECORDING)
            primary.text = getString(R.string.stop)
            primary.setOnClickListener { guarded { stopRecording() } }
            secondary.visibility = View.GONE
            if (!noticeActive) message.text = getString(R.string.recording_now)
            return
        }

        if (state.consent != ConsentStatus.ACCEPTED) {
            panelKey = null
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
        panelKey = null
        photo.visibility = View.VISIBLE
        root.setBackgroundColor(PHOTO_BG)
        overlay.setBackgroundColor(Color.TRANSPARENT)
        scrim.visibility = View.VISIBLE
        clock.visibility = View.VISIBLE
        dateText.visibility = View.VISIBLE
        message.setTextColor(Color.WHITE)
        message.textSize = 40f
        secondary.visibility = View.GONE
        primary.visibility = View.GONE
        if (!noticeActive) message.text = if (state.muted) getString(R.string.muted_banner) else ""

        val files = AppGraph.sync.photoFiles()
        if (files.map { it.name } != photoFiles.map { it.name }) {
            photoFiles = files
            photoIndex = 0
        }
        if (photoFiles.isNotEmpty()) {
            showPhotoFile(photoFiles[photoIndex.coerceIn(0, photoFiles.size - 1)])
        } else {
            photo.scaleType = ImageView.ScaleType.CENTER_CROP
            if (photo.drawable == null) photo.setImageResource(photos[0])
        }

        val note = AppGraph.sync.pendingVoiceNote()
        if (note != null) {
            val id = note.nameWithoutExtension
            val alreadyPlayed = id in AppGraph.service.state().clipsPlayed
            if (!alreadyPlayed) {
                primary.visibility = View.VISIBLE
                stylePrimary(primary, ACTION)
                primary.text = getString(R.string.play_message)
                primary.setOnClickListener { playNote(note, id) }
            } else {
                // A played note leaves a small, quiet replay in the corner.
                secondary.visibility = View.VISIBLE
                styleSecondary(secondary)
                secondary.text = getString(R.string.replay_message)
                secondary.textSize = 22f
                (secondary.layoutParams as LinearLayout.LayoutParams).apply {
                    width = dp(260)
                    height = dp(84)
                    gravity = Gravity.END
                }
                secondary.setOnClickListener { playNote(note, id) }
            }
        }
    }

    private fun playNote(note: java.io.File, id: String) {
        player.play(note, onStarted = {
            AppGraph.service.markClipPlayed(id)
            AppGraph.background { AppGraph.sync.pushEvents() }
        }, onFinished = { refresh() })
    }

    private fun leavePhotoScreen() {
        root.setBackgroundColor(WARM)
        scrim.visibility = View.GONE
        overlay.setBackgroundColor(WARM)
        message.setTextColor(INK)
        (secondary.layoutParams as LinearLayout.LayoutParams).apply {
            width = ViewGroup.LayoutParams.MATCH_PARENT
            height = ViewGroup.LayoutParams.WRAP_CONTENT
            gravity = Gravity.NO_GRAVITY
        }
        secondary.textSize = 26f
    }

    /** Fit the whole photo, never crop a face; decode at screen size first. */
    private fun showPhotoFile(file: java.io.File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val width = photo.width.takeIf { it > 0 } ?: 1280
        val height = photo.height.takeIf { it > 0 } ?: 800
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= width && bounds.outHeight / (sample * 2) >= height) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        photo.scaleType = ImageView.ScaleType.FIT_CENTER
        if (bitmap != null) photo.setImageBitmap(bitmap) else photo.setImageResource(photos[0])
    }

    private fun showConsentPanel(state: app.parentcare.core.State) {
        photo.visibility = View.GONE
        leavePhotoScreen()
        clock.visibility = View.GONE
        dateText.visibility = View.GONE
        message.textSize = 44f
        primary.visibility = View.VISIBLE
        stylePrimary(primary, ACTION)
        primary.text = getString(R.string.consent_open)
        primary.setOnClickListener { startActivity(Intent(this, ConsentActivity::class.java)) }
        secondary.visibility = View.GONE
        message.text = getString(
            if (state.consent == ConsentStatus.WITHDRAWN) R.string.consent_withdrawn else R.string.consent_needed,
        )
    }

    private fun showQuestion(prompt: Prompt, muted: Boolean) {
        photo.visibility = View.GONE
        leavePhotoScreen()
        clock.visibility = View.GONE
        dateText.visibility = View.GONE
        message.visibility = View.VISIBLE
        message.textSize = 52f
        primary.visibility = View.VISIBLE
        stylePrimary(primary, ACTION)
        primary.text = getString(R.string.answer)
        primary.setOnClickListener { guarded { startRecording(prompt.id) } }
        secondary.visibility = View.VISIBLE
        styleSecondary(secondary)
        secondary.text = getString(R.string.hear_again)
        secondary.setOnClickListener { guarded { playPrompt(prompt, markPlayed = true) } }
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

    private fun showReminder(reminderId: String, date: LocalDate, alreadyShown: Boolean) {
        photo.visibility = View.GONE
        leavePhotoScreen()
        clock.visibility = View.GONE
        dateText.visibility = View.GONE
        message.visibility = View.VISIBLE
        message.textSize = 52f
        primary.visibility = View.VISIBLE
        stylePrimary(primary, ACTION)
        primary.text = getString(R.string.done)
        primary.setOnClickListener {
            guarded {
                AppGraph.service.markReminderDone(reminderId, date)
                AppGraph.scheduler.cancelRepeats()
                Chime.stop()
                getSystemService(NotificationManager::class.java).cancel(Notifications.id(reminderId))
                AppGraph.rearm()
                showNotice(getString(R.string.marked_done))
                AppGraph.background { AppGraph.sync.pushEvents() }
                handler.postDelayed({ refresh() }, 1_500)
            }
        }
        secondary.visibility = View.GONE
        val name = reminderName(reminderId)
        val instruction = getString(R.string.notif_medicine_text)
        message.textSize = 40f
        message.text = android.text.SpannableStringBuilder(name).apply {
            setSpan(android.text.style.RelativeSizeSpan(1.5f), 0, name.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, name.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }.append("\n\n").append(instruction)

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

    private fun showNotice(text: String, millis: Long = 6_000) {
        notice = text
        noticeUntil = System.currentTimeMillis() + millis
        message.text = text
        message.visibility = View.VISIBLE
    }

    private fun toggleMute() {
        val state = AppGraph.service.state()
        val muting = !state.muted
        if (muting && recordingId != null) {
            recordingId = null
            recordingQuestionId = null
            handler.removeCallbacks(autoStop)
            handler.removeCallbacks(longWarning)
            recorder.cancel()
            showNotice(getString(R.string.recording_stopped_muted), 8_000)
        }
        AppGraph.service.setMuted(muting)
        if (muting) {
            player.stop()
            Chime.stop()
        }
        if (recordingId == null) notice = null
        refresh()
        AppGraph.background { AppGraph.sync.pushEvents() }
    }

    private fun startRecording(questionId: String) {
        val state = AppGraph.service.state()
        if (!state.canRecord) {
            showNotice(
                getString(if (state.consent != ConsentStatus.ACCEPTED) R.string.consent_needed else R.string.muted_banner),
            )
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
            showNotice(getString(R.string.no_mic_permission))
            return
        }
        val id = AppGraph.service.beginAnswer() ?: return
        if (!recorder.start(id, questionId)) {
            showNotice(getString(R.string.record_failed))
            return
        }
        recordingId = id
        recordingQuestionId = questionId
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

    private var settingsHeld = false

    private fun holdToOpenSettings() = View.OnTouchListener { view, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.isPressed = true
                settingsHeld = true
                handler.postDelayed(openSettings, 3_000)
                true
            }
            MotionEvent.ACTION_UP -> {
                view.isPressed = false
                if (settingsHeld) {
                    handler.removeCallbacks(openSettings)
                    settingsHeld = false
                    Toast.makeText(this, R.string.settings_hold, Toast.LENGTH_SHORT).show()
                }
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                view.isPressed = false
                settingsHeld = false
                handler.removeCallbacks(openSettings)
                true
            }
            else -> false
        }
    }

    private fun askForMicIfNeeded() {
        if (AppGraph.service.state().consent != ConsentStatus.ACCEPTED) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
        }
    }

    private var askedForNotifications = false

    private fun askForNotificationPermissionOnce() {
        if (askedForNotifications) return
        askedForNotifications = true
        if (Build.VERSION.SDK_INT < 33) return
        if (AppGraph.service.state().consent != ConsentStatus.ACCEPTED) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
    }

    private fun stylePrimary(button: Button, color: Int) {
        button.backgroundTintList = ColorStateList.valueOf(color)
        button.setTextColor(Color.WHITE)
        button.stateListAnimator = null
    }

    private fun styleSecondary(button: Button) {
        button.backgroundTintList = ColorStateList.valueOf(SOFT)
        button.setTextColor(INK)
        button.stateListAnimator = null
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private val WARM = Color.parseColor("#FBF6EC")
        private val PHOTO_BG = Color.parseColor("#0D0D0D")
        private val INK = Color.parseColor("#241C14")
        private val ACTION = Color.parseColor("#2E6B4F")
        private val RECORDING = Color.parseColor("#A63D2F")
        private val SOFT = Color.parseColor("#EAE0CF")
        const val REQUEST_MIC = 11
        const val REQUEST_NOTIFICATIONS = 12
    }
}
