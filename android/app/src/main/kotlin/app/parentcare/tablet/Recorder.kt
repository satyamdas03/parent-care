package app.parentcare.tablet

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

data class Recording(val id: String, val questionId: String, val file: File)

/**
 * AAC in ADTS rather than MP4: if the process dies mid-recording, the bytes
 * already written are still decodable, where an MP4 would have lost its index.
 */
class Recorder(private val context: Context, private val files: RecordingFilesImpl) {
    private var recorder: MediaRecorder? = null
    private var current: Recording? = null

    fun start(id: String, questionId: String): Boolean {
        val file = files.pendingFile("$id.aac")
        return try {
            files.sidecar(id).writeText(questionId)
            val media = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
            media.setAudioSource(MediaRecorder.AudioSource.MIC)
            media.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            media.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            media.setAudioSamplingRate(16_000)
            media.setAudioEncodingBitRate(32_000)
            media.setAudioChannels(1)
            media.setOutputFile(file.absolutePath)
            media.prepare()
            media.start()
            recorder = media
            current = Recording(id, questionId, file)
            true
        } catch (_: Throwable) {
            releaseQuietly()
            file.delete()
            files.sidecar(id).delete()
            false
        }
    }

    fun stop(): Recording? {
        val recording = current ?: return null
        val ok = try {
            recorder?.stop()
            true
        } catch (_: Throwable) {
            false
        } finally {
            releaseQuietly()
        }
        current = null
        if (!ok || !recording.file.exists() || recording.file.length() < 1024) {
            recording.file.delete()
            files.sidecar(recording.id).delete()
            return null
        }
        return recording
    }

    fun cancel() {
        val recording = current
        runCatching { recorder?.stop() }
        releaseQuietly()
        current = null
        if (recording != null) {
            recording.file.delete()
            files.sidecar(recording.id).delete()
        }
    }

    private fun releaseQuietly() {
        runCatching { recorder?.release() }
        recorder = null
    }
}
