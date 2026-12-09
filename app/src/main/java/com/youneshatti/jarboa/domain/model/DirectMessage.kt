package com.youneshatti.jarboa.domain.model

data class DirectMessage(
    val id: String,
    val conversationJid: String,
    val senderJid: String,
    val body: String,
    val timestamp: Long,
    val outgoing: Boolean,
    val status: MessageStatus,
    val encryption: MessageEncryption,
    val senderDeviceId: Int? = null,
    val senderFingerprint: String? = null,
    val stanzaId: String? = null,
    val originId: String? = null,
    val reply: MessageReply? = null,
    val queuedAttachmentFileName: String? = null,
) {
    val replyReferenceId: String?
        get() = originId?.takeIf(::isReplyReferenceId) ?: stanzaId?.takeIf(::isReplyReferenceId)

    val canReplyTo: Boolean
        get() = replyReferenceId != null && (!outgoing || status == MessageStatus.SENT || status == MessageStatus.DELIVERED)

    internal val canCancelSend: Boolean
        get() = outgoing && (status == MessageStatus.QUEUED ||
            (status == MessageStatus.FAILED && queuedAttachmentFileName != null && body.isEmpty()))
}

enum class MessageStatus {
    QUEUED,
    PENDING,
    SENT,
    DELIVERED,
    FAILED,
}
