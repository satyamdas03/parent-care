package app.parentcare.tablet

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Speaks a prompt into a cached WAV using the tablet's own engine, so the
 * spoken-question pipeline is real without a speech vendor. Returns null when
 * the engine or the language is missing; the caller then shows text.
 */
class PromptVoice(context: Context) {
    private var tts: TextToSpeech? = null
    private val ready = CountDownLatch(1)
    private var languageOk = false

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val result = tts?.setLanguage(Locale.forLanguageTag(languageTag))
                languageOk = result != TextToSpeech.LANG_MISSING_DATA &&
                    result != TextToSpeech.LANG_NOT_SUPPORTED
            }
            ready.countDown()
        }
    }

    private val languageTag: String
        get() = if (AppGraph.settings.promptLanguage == "hi") "hi-IN" else "en-IN"

    fun ensureFile(text: String, key: String): File? {
        if (!ready.await(15, TimeUnit.SECONDS)) return null
        val engine = tts ?: return null
        if (!languageOk) return null
        val dir = File(AppGraph.context.filesDir, "prompts/${AppGraph.settings.promptLanguage}")
        dir.mkdirs()
        val safe = key.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val file = File(dir, "$safe.wav")
        if (file.exists() && file.length() > 0) return file
        val done = CountDownLatch(1)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { done.countDown() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { done.countDown() }
            override fun onError(utteranceId: String?, errorCode: Int) { done.countDown() }
        })
        val queued = engine.synthesizeToFile(text, Bundle(), file, safe)
        if (queued != TextToSpeech.SUCCESS) return null
        if (!done.await(20, TimeUnit.SECONDS)) return null
        return file.takeIf { it.exists() && it.length() > 0 }
    }

    fun shutdown() {
        runCatching { tts?.shutdown() }
        tts = null
    }
}
