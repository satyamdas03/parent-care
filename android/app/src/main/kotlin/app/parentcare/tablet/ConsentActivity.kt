package app.parentcare.tablet

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.parentcare.core.ConsentStatus

class ConsentActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                )
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(36), dp(28), dp(36), dp(28))
            setBackgroundColor(Color.parseColor("#FBF6EC"))
        }

        val title = TextView(this).apply {
            text = getString(R.string.consent_title)
            textSize = 40f
            setTextColor(Color.parseColor("#241C14"))
            setPadding(0, 0, 0, dp(18))
        }
        val body = TextView(this).apply {
            text = getString(R.string.consent_body)
            textSize = 24f
            setLineSpacing(0f, 1.3f)
            setTextColor(Color.parseColor("#3A2F24"))
        }
        val accept = Button(this).apply {
            text = getString(R.string.consent_accept)
            textSize = 28f
            isAllCaps = false
            minHeight = dp(110)
            stateListAnimator = null
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#2E6B4F"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                AppGraph.service.acceptConsent()
                AppGraph.rearm()
                AppGraph.background { AppGraph.sync.pushEvents() }
                finish()
            }
        }
        val notNow = Button(this).apply {
            text = getString(R.string.consent_not_now)
            textSize = 22f
            isAllCaps = false
            minHeight = dp(80)
            stateListAnimator = null
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EAE0CF"))
            setTextColor(Color.parseColor("#241C14"))
            setOnClickListener { finish() }
        }

        root.addView(title)
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(accept, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(notNow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(this).apply {
            addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        setContentView(scroll)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
