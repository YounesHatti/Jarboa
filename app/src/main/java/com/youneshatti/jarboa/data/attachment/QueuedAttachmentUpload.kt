package com.youneshatti.jarboa.data.attachment

import com.youneshatti.jarboa.data.message.MessageRepository
import com.youneshatti.jarboa.domain.model.DirectMessage
import kotlinx.coroutines.delay

internal data class AttachmentUploadProgress(val messageId: String, val status: String, val percent: Int? = null)

internal suspend fun uploadQueuedAttachment(
    message: DirectMessage,
    messages: MessageRepository,
    attachments: AttachmentStore,
    canSend: suspend () -> Boolean,
    requestSlot: suspend (String, Long) -> UploadSlot,
    progress: (String, Int?) -> Unit = { _, _ -> },
) {
    val file = checkNotNull(message.queuedAttachmentFileName?.let(attachments::queuedAttachment)) {
        "The queued attachment is missing."
    }
    val selected = SelectedAttachment(file, file.name, file.extension)
    for (retryDelay in listOf(2_000L, 5_000L, null)) {
        try {
            check(canSend())
            attachments.upload(
                selected,
                requestSlot,
                recordUpload = { body -> messages.recordAttachmentUpload(message.id, body) },
                progress = progress,
            )
            return
        } catch (failure: AttachmentTransferFailure) {
            if (retryDelay == null || !failure.retryable) throw failure
            progress("Retrying upload", null)
            delay(retryDelay)
        }
    }
}
