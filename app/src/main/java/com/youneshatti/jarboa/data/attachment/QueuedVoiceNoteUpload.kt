package com.youneshatti.jarboa.data.attachment

import com.youneshatti.jarboa.data.message.MessageRepository
import com.youneshatti.jarboa.domain.model.DirectMessage
import kotlinx.coroutines.delay

internal suspend fun uploadQueuedVoiceNote(
    message: DirectMessage,
    messages: MessageRepository,
    attachments: AttachmentStore,
    canSend: suspend () -> Boolean,
    requestSlot: suspend (String, Long) -> UploadSlot,
) {
    val file = checkNotNull(message.voiceNoteFileName?.let(attachments::queuedVoiceNote)) {
        "The queued recording is missing."
    }
    val selected = SelectedAttachment(file, "Voice note", "m4a")
    for (retryDelay in listOf(2_000L, 5_000L, null)) {
        try {
            check(canSend())
            attachments.upload(
                selected,
                requestSlot,
                recordUpload = { body -> messages.recordVoiceNoteUpload(message.id, body) },
            ) { _, _ -> }
            return
        } catch (failure: AttachmentTransferFailure) {
            if (retryDelay == null || !failure.retryable) throw failure
            delay(retryDelay)
        }
    }
}
