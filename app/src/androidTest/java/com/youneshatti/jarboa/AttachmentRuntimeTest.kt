package com.youneshatti.jarboa

import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.youneshatti.jarboa.data.attachment.*
import com.youneshatti.jarboa.data.local.JarboaDatabase
import com.youneshatti.jarboa.data.message.MessageRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
class AttachmentRuntimeTest {
    @Test fun queuedAttachmentSurvivesReopeningAndAnInterruptedUpload() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val server = MockWebServer()
        server.useHttps(serverTls.sslSocketFactory(), false)
        server.start()
        val http = AttachmentHttp(OkHttpClient.Builder()
            .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager)
            .protocols(listOf(Protocol.HTTP_1_1))
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build())
        val databaseName = "ci-queued-voice.db"
        val sender = "alice@jarboa.test"
        val recipient = "bob@jarboa.test"
        context.deleteDatabase(databaseName)
        val storage = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir() = File(context.cacheDir, "ci-queued-voice-files")
        }
        val store = AttachmentStore(storage, http)
        try {
            val recording = store.createVoiceNoteFile()
            recording.writeTestAudio()
            val expected = recording.readBytes()
            val fileName = store.storeQueuedAttachment(SelectedAttachment(recording, "Voice note", "m4a"))
            val original = Room.databaseBuilder(context, JarboaDatabase::class.java, databaseName).build()
            val queued = try {
                MessageRepository(original).prepareOutgoing(
                    recipient, sender, body = "", queued = true, queuedAttachmentFileName = fileName,
                )
            } finally { original.close() }
            val reopenedStore = AttachmentStore(storage, http)
            val reopened = Room.databaseBuilder(context, JarboaDatabase::class.java, databaseName).build()
            try {
                val messages = MessageRepository(reopened)
                reopenedStore.pruneQueuedAttachments(messages.queuedAttachmentFiles())
                assertArrayEquals(expected, reopenedStore.queuedAttachment(fileName)!!.readBytes())
                assertNull(messages.firstQueuedMessage(sender))
                assertFalse(messages.claimQueuedMessage(queued.id))

                val disconnect = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_REQUEST_BODY)
                val accepted = MockResponse().setResponseCode(201)
                // MockWebServer records interrupted reads without consuming a queued response.
                server.dispatcher = object : Dispatcher() {
                    override fun peek(): MockResponse = if (server.requestCount == 0) disconnect else accepted
                    override fun dispatch(request: RecordedRequest): MockResponse = accepted
                }
                withTimeout(20_000) {
                    uploadQueuedAttachment(
                        queued, messages, reopenedStore, canSend = { true },
                        requestSlot = { name, size ->
                            assertEquals(expected.size.toLong() + EncryptedAttachment.TAG_BYTES, size)
                            UploadSlot(server.url("/put/$name").toString(), server.url("/get/$name").toString(), emptyMap())
                        },
                    )
                }
                val ready = requireNotNull(messages.firstQueuedMessage(sender)) { "The completed upload link was not queued." }
                assertEquals(queued.id, ready.id)
                assertEquals(2, server.requestCount)
                val interrupted = server.takeRequest()
                val completed = server.takeRequest()
                assertNotNull(interrupted.failure)
                assertNull(completed.failure)
                assertNotEquals(interrupted.path, completed.path)
                val ciphertext = completed.body.readByteArray()
                assertFalse(ciphertext.contentEquals(expected))
                val savedUpload = requireNotNull(EncryptedAttachment.parse(ready.body))
                val decrypted = ByteArrayOutputStream()
                cryptAttachment(ciphertext.inputStream(), decrypted, savedUpload, false)
                assertArrayEquals(expected, decrypted.toByteArray())
            } finally { reopened.close() }
        } finally {
            context.deleteDatabase(databaseName)
            store.clear()
            server.shutdown()
        }
    }

    @Test fun encryptedUploadAndVerifiedDownloadOnAndroid() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val server = MockWebServer()
        server.useHttps(serverTls.sslSocketFactory(), false)
        server.start()
        // Only this test client allows its local fixture; production DNS blocks local destinations.
        val http = AttachmentHttp(OkHttpClient.Builder()
            .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager)
            .followRedirects(false).followSslRedirects(false).build())
        val store = AttachmentStore(context, http)
        val source = File.createTempFile("voice-fixture-", ".wav", context.cacheDir)
        source.writeTestAudio()
        try {
            server.enqueue(MockResponse().setResponseCode(201))
            val body = store.upload(SelectedAttachment(source, "private-voice.wav", "wav"), { name, size ->
                assertFalse(name.contains("private-voice"))
                assertEquals(source.length() + 16, size)
                UploadSlot(server.url("/put").toString(), server.url("/get/$name").toString(),
                    mapOf("Authorization" to "test-token", "X-Leak" to "must-not-be-sent"))
            }) { _, _ -> }
            val uploaded = server.takeRequest()
            assertEquals("PUT", uploaded.method)
            assertEquals("application/octet-stream", uploaded.getHeader("Content-Type"))
            assertEquals("test-token", uploaded.getHeader("Authorization"))
            assertNull(uploaded.getHeader("X-Leak"))
            val ciphertext = uploaded.body.readByteArray()
            assertFalse(ciphertext.contentEquals(source.readBytes()))
            val attachment = EncryptedAttachment.parse(body)!!
            assertTrue(attachment.isAudio)
            assertFalse(uploaded.requestUrl.toString().contains(attachment.key.hex()))
            store.clear()
            assertNull(store.cached(body))
            server.enqueue(MockResponse().setBody(Buffer().write(ciphertext)))
            val file = store.download(body) { _, _ -> }
            assertArrayEquals(source.readBytes(), file.readBytes())
            val downloaded = server.takeRequest()
            assertNull(downloaded.getHeader("Authorization"))
            assertNull(downloaded.requestUrl!!.fragment)
            assertFalse(downloaded.requestUrl.toString().contains(attachment.key.hex()))

            store.clear()
            val altered = ciphertext.clone().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            server.enqueue(MockResponse().setBody(Buffer().write(altered)))
            assertTrue(runCatching { store.download(body) { _, _ -> } }.isFailure)
            assertNull("Unauthenticated plaintext must never be made available", store.cached(body))
            assertFalse(File(context.noBackupFilesDir, "attachments/downloaded").listFiles().orEmpty().any { it.isFile })

            val vector = EncryptedAttachment.parse("aesgcm://example.org/a#" + "00".repeat(44))!!
            val encrypted = ByteArrayOutputStream()
            cryptAttachment(ByteArray(16).inputStream(), encrypted, vector, true)
            assertEquals("cea7403d4d606b6e074ec5d3baf39d18d0d1c8a799996bf0265b98b5d48ab919", encrypted.toByteArray().hex())
        } finally {
            store.clear()
            source.delete()
            server.shutdown()
        }
    }
}
