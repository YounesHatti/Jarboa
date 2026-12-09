package com.youneshatti.jarboa.domain.model

data class MessageReply(
    val targetId: String,
    val senderJid: String?,
    val quote: String?,
) {
    override fun toString() = "MessageReply"
}

internal fun isReplyReferenceId(id: String): Boolean =
    id.length <= 1024 && id.isNotBlank() && id.none(Char::isISOControl)
