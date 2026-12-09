package com.youneshatti.jarboa.data.attachment

import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.*
import org.junit.Test

class AttachmentSendFailureTest {
    @Test fun transferFailuresNeverExposeRawExceptionText() {
        val secret = "https://upload.example/private?token=secret#encryption-key"
        val reports = listOf(IOException(secret), InterruptedIOException(secret), SSLException(secret),
            SSLHandshakeException(secret), UnknownHostException(secret)).map(::safeTransferFailure)
        assertTrue(reports.none { it.message.orEmpty().contains("secret") || it.message.orEmpty().contains("https:") })
    }

    @Test fun transientTransportErrorsCanRetryWhileCertificateAndAddressErrorsStop() {
        assertTrue(safeTransferFailure(InterruptedIOException()).retryable)
        assertTrue(safeTransferFailure(SSLException("connection closed")).retryable)
        assertFalse(safeTransferFailure(SSLHandshakeException("certificate")).retryable)
        assertFalse(safeTransferFailure(UnknownHostException()).retryable)
    }
}
