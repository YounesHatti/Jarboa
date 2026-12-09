package com.youneshatti.jarboa.data.attachment

import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** A fixed explanation with the queue's retry policy. */
internal class AttachmentTransferFailure(message: String, val retryable: Boolean = false) : IOException(message)

internal fun safeTransferFailure(error: IOException) = when (error) {
    is SSLHandshakeException, is SSLPeerUnverifiedException ->
        AttachmentTransferFailure("TLS verification or handshake failed.")
    is SSLException -> AttachmentTransferFailure("The TLS connection was interrupted.", retryable = true)
    is UnknownHostException -> AttachmentTransferFailure("The upload address could not be resolved or was blocked by the network safety check.")
    is InterruptedIOException -> AttachmentTransferFailure("The transfer timed out or was interrupted.", retryable = true)
    else -> AttachmentTransferFailure("The network transfer failed.", retryable = true)
}
