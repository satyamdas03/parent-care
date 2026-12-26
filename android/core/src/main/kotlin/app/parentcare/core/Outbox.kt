package app.parentcare.core

sealed interface UploadResult {
    data object Success : UploadResult

    /** The server will never accept this recording again (410): stop retrying. */
    data object Gone : UploadResult

    data class Failure(val reason: String) : UploadResult
}

fun interface Uploader {
    fun upload(entry: OutboxEntry): UploadResult
}

/**
 * Sends queued recordings one at a time.
 *
 * Exactly-once is impossible on the client: a crash between the server's
 * acknowledgement and our own log write means one retry. The entry's
 * recordingId is the idempotency key, and the server must deduplicate on it.
 */
class OutboxProcessor(private val service: ParentCareService) {

    fun flush(uploader: Uploader): Int {
        var attempted = 0
        for (entry in service.pendingUploads()) {
            attempted++
            val result = try {
                uploader.upload(entry)
            } catch (t: Throwable) {
                UploadResult.Failure(t.message ?: t::class.simpleName ?: "error")
            }
            when (result) {
                is UploadResult.Success -> service.markUploaded(entry.recordingId)
                is UploadResult.Gone -> service.markUploadGone(entry.recordingId)
                is UploadResult.Failure -> service.markUploadFailed(entry.recordingId, result.reason)
            }
        }
        return attempted
    }
}

/** Used until a real server is configured. It must never claim success. */
object NoUploader : Uploader {
    override fun upload(entry: OutboxEntry): UploadResult =
        UploadResult.Failure("no uploader configured")
}
