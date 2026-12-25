package app.parentcare.tablet

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import app.parentcare.core.ConsentStatus
import java.time.Instant
import java.time.LocalTime

class SettingsActivity : Activity() {

    private lateinit var countsBox: LinearLayout
    private lateinit var reminderInput: EditText
    private lateinit var questionInput: EditText
    private lateinit var pairingInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(24))
            setBackgroundColor(Color.WHITE)
        }

        root.addView(heading(getString(R.string.counts_title)))
        countsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(countsBox)

        root.addView(heading(getString(R.string.reminder_time)))
        reminderInput = timeInput()
        root.addView(reminderInput)
        root.addView(heading(getString(R.string.question_time)))
        questionInput = timeInput()
        root.addView(questionInput)

        root.addView(button(getString(R.string.save_settings)) { saveTimes() })

        root.addView(heading(getString(R.string.pairing_code)))
        pairingInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            textSize = 22f
            setSingleLine(true)
            setText(AppGraph.settings.pairingCode ?: "")
        }
        root.addView(pairingInput)
        root.addView(button(getString(R.string.pair_now)) {
            AppGraph.settings.pairingCode = pairingInput.text.toString().trim()
            AppGraph.settings.deviceToken = null
            AppGraph.background {
                val ok = AppGraph.sync.bootstrapIfNeeded() && AppGraph.sync.pullSettings()
                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (ok) R.string.paired else R.string.pair_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        })

        root.addView(button(getString(R.string.withdraw)) {
            confirm(R.string.confirm_withdraw_title, R.string.confirm_withdraw_message) {
                AppGraph.service.withdrawConsent(AppGraph.files)
                AppGraph.settings.pendingPurge = true
                Toast.makeText(this, R.string.consent_withdrawn, Toast.LENGTH_LONG).show()
                renderCounts()
                AppGraph.rearm()
                AppGraph.background {
                    AppGraph.sync.pushEvents()
                    AppGraph.sync.pushPurge()
                }
            }
        })
        root.addView(button(getString(R.string.delete_all)) {
            confirm(R.string.confirm_delete_title, R.string.confirm_delete_message) {
                for (entry in AppGraph.service.state().outbox.values) {
                    AppGraph.service.deleteRecording(entry.recordingId, AppGraph.files)
                }
                renderCounts()
            }
        })

        root.addView(heading(getString(R.string.testing_title)))
        if (BuildConfig.DEBUG) {
            root.addView(button(getString(R.string.simulate_clip)) {
                AppGraph.service.markClipPlayed("test-${Instant.now().epochSecond}")
                renderCounts()
            })
        }
        root.addView(button(getString(R.string.sync_now)) {
            Toast.makeText(this, R.string.sync_done, Toast.LENGTH_SHORT).show()
            AppGraph.background {
                AppGraph.sync.bootstrapIfNeeded()
                AppGraph.uploadAndPush()
                AppGraph.sync.pullSettings()
                AppGraph.sync.pullVoiceNotes()
                runOnUiThread { renderCounts() }
            }
        })

        root.addView(button(getString(R.string.close)) { finish() })

        setContentView(ScrollView(this).apply {
            addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })

        reminderInput.setText(AppGraph.settings.reminderTime.toString())
        questionInput.setText(AppGraph.settings.questionTime.toString())
        renderCounts()
    }

    private fun renderCounts() {
        val state = AppGraph.service.state()
        val counts = state.counts()
        countsBox.removeAllViews()
        countsBox.addView(row(getString(R.string.count_questions_played), counts.questionsPlayed))
        countsBox.addView(row(getString(R.string.count_questions_shown), counts.questionsShown))
        countsBox.addView(row(getString(R.string.count_questions_answered), counts.questionsAnswered))
        countsBox.addView(row(getString(R.string.count_clips_played), counts.clipsPlayed))
        countsBox.addView(row(getString(R.string.count_reminders_shown), counts.remindersShown))
        countsBox.addView(row(getString(R.string.count_reminders_done), counts.remindersDone))
        countsBox.addView(row(getString(R.string.count_reminders_unshown), counts.remindersMissedUnshown))
        countsBox.addView(row(getString(R.string.count_reminders_no_response), counts.remindersNoResponse))
        countsBox.addView(row(getString(R.string.count_uploads_pending), counts.uploadsPending))
        val consent = when (state.consent) {
            ConsentStatus.ACCEPTED -> getString(R.string.consent_accepted_label)
            ConsentStatus.WITHDRAWN -> getString(R.string.consent_withdrawn_label)
            ConsentStatus.NOT_ACCEPTED -> getString(R.string.consent_not_accepted_label)
        }
        countsBox.addView(row("Consent", consent))
    }

    private fun confirm(title: Int, message: Int, action: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.confirm_yes) { _, _ -> action() }
            .show()
    }

    private fun saveTimes() {
        val reminder = parse(reminderInput.text.toString())
        val question = parse(questionInput.text.toString())
        if (reminder == null || question == null) {
            Toast.makeText(this, R.string.settings_bad_time, Toast.LENGTH_LONG).show()
            return
        }
        AppGraph.settings.reminderTime = reminder
        AppGraph.settings.questionTime = question
        AppGraph.rearm()
        Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show()
    }

    private fun parse(value: String): LocalTime? =
        runCatching { LocalTime.parse(value.trim()) }.getOrNull()

    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        textSize = 20f
        setTextColor(Color.rgb(90, 90, 90))
        setPadding(0, dp(18), 0, dp(6))
    }

    private fun row(label: String, value: Any) = TextView(this).apply {
        text = "$label: $value"
        textSize = 20f
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun timeInput() = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_DATETIME
        textSize = 22f
        setSingleLine(true)
    }

    private fun button(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text
        textSize = 20f
        isAllCaps = false
        minHeight = dp(64)
        setOnClickListener { action() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
