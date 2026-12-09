package com.youneshatti.jarboa.data.attachment

import com.youneshatti.jarboa.data.message.MessageRepository
import com.youneshatti.jarboa.domain.model.DirectMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal suspend fun uploadQueuedVoiceNote(
    message: DirectMessage,
    messages: MessageRepository,
    attachments: AttachmentStore,
    canSend: suspend () -> Boolean,
    requestSlot: suspend (String, Long) -> UploadSlot,
) {
    val file = message.voiceNoteFileName?.let(attachments::queuedVoiceNote)
    if (file == null) {
        messages.markVoiceNoteUploadFailed(message.id)
        return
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
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (retryDelay == null || (failure as? AttachmentTransferFailure)?.retryable != true) {
                messages.markVoiceNoteUploadFailed(message.id)
                return
            }
            delay(retryDelay)
        }
    }
}
