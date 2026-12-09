package com.youneshatti.jarboa.data.attachment

import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

internal enum class AttachmentSendStage(val label: String) {
    CHECKING("Encryption check"), REQUESTING("Upload request"), ENCRYPTING("File encryption"),
    UPLOADING("File upload"), STORING("Local storage"), SAVING("Saving the attachment message"),
}

/** Only fixed local text and numeric HTTP codes may reach the diagnostic UI. */
internal class AttachmentTransferFailure(message: String, val retryable: Boolean = false) : IOException(message)

internal fun safeTransferFailure(error: IOException) = when (error) {
    is SSLHandshakeException, is SSLPeerUnverifiedException ->
        AttachmentTransferFailure("TLS verification or handshake failed.")
    is SSLException -> AttachmentTransferFailure("The TLS connection was interrupted.", retryable = true)
    is UnknownHostException -> AttachmentTransferFailure("The upload address could not be resolved or was blocked by the network safety check.")
    is InterruptedIOException -> AttachmentTransferFailure("The transfer timed out or was interrupted.", retryable = true)
    else -> AttachmentTransferFailure("The network transfer failed.", retryable = true)
}

internal fun attachmentSendFailure(stage: AttachmentSendStage, error: Exception): String {
    val detail = if (error is AttachmentTransferFailure) " ${error.message}" else ""
    return "${stage.label} failed.$detail Your draft is still here."
}
