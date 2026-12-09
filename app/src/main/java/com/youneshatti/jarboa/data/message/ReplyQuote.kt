package com.youneshatti.jarboa.data.message

import com.youneshatti.jarboa.data.attachment.EncryptedAttachment

private const val MAX_QUOTE_CODE_POINTS = 160
private val quoteWhitespace = Regex("[\\s\\p{Z}\\p{Cc}]+")

/** A quote can describe an attachment, but must never copy its download URL or decryption key. */
internal fun replyQuote(body: String): String {
    if (body.startsWith("aesgcm:", ignoreCase = true)) {
        return if (EncryptedAttachment.parse(body)?.isImage == true) "Photo" else "Attachment"
    }
    if (body.contains("aesgcm:", ignoreCase = true)) return "Attachment"
    val text = body.replace(quoteWhitespace, " ").trim().ifEmpty { "Message" }
    if (text.codePointCount(0, text.length) <= MAX_QUOTE_CODE_POINTS) return text
    return text.substring(0, text.offsetByCodePoints(0, MAX_QUOTE_CODE_POINTS - 1)).trimEnd() + "…"
}
