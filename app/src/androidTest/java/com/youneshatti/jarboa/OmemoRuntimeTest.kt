package com.youneshatti.jarboa

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.pdf.PdfDocument
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.youneshatti.jarboa.data.attachment.EncryptedAttachment
import com.youneshatti.jarboa.data.attachment.AttachmentHttp
import com.youneshatti.jarboa.data.attachment.AttachmentStore
import com.youneshatti.jarboa.data.attachment.SelectedAttachment
import com.youneshatti.jarboa.data.attachment.UploadSlot
import com.youneshatti.jarboa.data.attachment.cryptAttachment
import com.youneshatti.jarboa.data.local.JarboaDatabase
import com.youneshatti.jarboa.data.security.OmemoTrustStore
import com.youneshatti.jarboa.data.xmpp.SmackXmppClient
import com.youneshatti.jarboa.data.xmpp.XmppEvent
import com.youneshatti.jarboa.domain.model.AccountConfig
import com.youneshatti.jarboa.domain.model.FailureReason
import com.youneshatti.jarboa.domain.model.MessageEncryption
import com.youneshatti.jarboa.domain.model.MessageReply
import com.youneshatti.jarboa.domain.model.MessageStatus
import com.youneshatti.jarboa.domain.model.OmemoSessionStatus
import com.youneshatti.jarboa.domain.model.OmemoTrustLevel
import com.youneshatti.jarboa.domain.model.XmppConnectionState
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Executes the app's real XMPP client in an R8-optimized APK, against an isolated TLS server. */
@RunWith(AndroidJUnit4::class)
class OmemoRuntimeTest {
    @Test
    fun offlineQueueDrainsOnceInOrderAfterEncryptedReconnect() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val application = context.applicationContext as JarboaApplication
        assertFalse(application.container.accountStore.hasAccount())
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val fileServer = MockWebServer()
        fileServer.useHttps(serverTls.sslSocketFactory(), false)
        fileServer.start()
        val cancelledUpload = CompletableDeferred<Unit>()
        val http = AttachmentHttp(OkHttpClient.Builder()
            .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager)
            .protocols(listOf(Protocol.HTTP_1_1))
            .readTimeout(90, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: IOException) {
                    if (call.isCanceled()) cancelledUpload.complete(Unit)
                }
            })
            .build())
        val storage = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir() = File(context.cacheDir, "ci-photo-queue-files")
        }
        val store = AttachmentStore(storage, http)
        val container = AppContainer(application, store) { name, _ ->
            UploadSlot(fileServer.url("/put/$name").toString(), fileServer.url("/get/$name").toString(), emptyMap())
        }
        val peer = SmackXmppClient(OmemoTrustStore(context), File(context.noBackupFilesDir, "omemo"))
        val sender = AccountConfig("queue-sender@jarboa.test", "10.0.2.2", 5222)
        val recipient = AccountConfig("queue-peer@jarboa.test", "10.0.2.2", 5222)
        val received = Channel<XmppEvent.IncomingMessage>(Channel.UNLIMITED)
        val reader = launch(start = CoroutineStart.UNDISPATCHED) {
            peer.events.filterIsInstance<XmppEvent.IncomingMessage>().collect {
                if (it.senderJid == sender.jid) received.send(it)
            }
        }
        try {
            container.signIn(sender, "ci-queue-sender-password".toCharArray())
            awaitReady(container.xmppClient)
            container.xmppClient.disconnect()

            val first = container.queueTextMessage(recipient.jid, "Queue fixture first")
            val cancelled = container.queueTextMessage(recipient.jid, "Queue fixture cancelled")
            val last = container.queueTextMessage(recipient.jid, "Queue fixture last")
            container.messageRepository.cancelQueuedMessage(cancelled)
            val discarded = store.createVoiceNoteFile().also { it.writeTestAudio() }
            val cancelledVoice = container.queueAttachment(
                recipient.jid, SelectedAttachment(discarded, "Voice note", "m4a"), caption = "Queue fixture discarded caption",
            )
            val discardedName = requireNotNull(cancelledVoice.queuedAttachmentFileName)
            assertNotNull(store.queuedAttachment(discardedName))
            container.cancelQueuedMessage(cancelledVoice)
            assertNull(store.queuedAttachment(discardedName))

            val recording = store.createVoiceNoteFile().also { it.writeTestAudio() }
            val queuedVoice = container.queueAttachment(recipient.jid, SelectedAttachment(recording, "Voice note", "m4a"))
            // Model a confirmed upload saved before the XMPP session came back.
            val upload = EncryptedAttachment.create("https://upload.jarboa.test/queued.m4a").body
            assertTrue(container.messageRepository.recordAttachmentUpload(queuedVoice.id, upload))
            val uploadedVoice = queuedVoice.copy(body = upload)
            val chat = container.messageRepository.messages(recipient.jid)
            assertEquals(listOf(first, last, uploadedVoice), chat.first())
            assertEquals(MessageStatus.QUEUED, first.status)

            peer.connect(recipient, "ci-queue-peer-password".toCharArray())
            awaitReady(peer)
            assertNull(withTimeoutOrNull(500) { received.receive() })
            assertTrue(container.connectSavedAccount())
            for (expected in listOf(first, last, uploadedVoice)) {
                val actual = withTimeout(30_000) { received.receive() }
                assertEquals(expected.id, actual.originId)
                assertEquals(expected.body, actual.body)
                assertEquals(MessageEncryption.OMEMO_UNVERIFIED, actual.encryption)
            }
            withTimeout(30_000) {
                chat.first { rows ->
                    rows.size == 3 && rows.all { it.status == MessageStatus.SENT || it.status == MessageStatus.DELIVERED } &&
                        rows.none { it.queuedAttachmentFileName != null }
                }
            }

            // Hold the first photo upload open while the same chat sends another text.
            container.xmppClient.disconnect()
            val photoFile = File(storage.noBackupFilesDir, "attachments/staged/fixture-photo")
            val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
            try {
                photoFile.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally { bitmap.recycle() }
            val expectedPhoto = photoFile.readBytes()
            val photoCaption = "Queue fixture photo caption\nصباح الخير"
            val photo = container.queueAttachment(
                recipient.jid, SelectedAttachment(photoFile, "Photo.jpg", "jpg"), caption = photoCaption,
            )
            val caption = chat.first().single { it.reply?.targetId == photo.id }
            assertEquals(photoCaption, caption.body)
            assertEquals(MessageStatus.QUEUED, caption.status)
            val localPhoto = requireNotNull(store.queuedAttachment(requireNotNull(photo.queuedAttachmentFileName)))
            assertArrayEquals(expectedPhoto, localPhoto.readBytes())
            assertEquals(0, fileServer.requestCount)
            fileServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            fileServer.enqueue(MockResponse().setResponseCode(201))
            assertTrue(container.connectSavedAccount())
            val firstPut = requireNotNull(withContext(Dispatchers.IO) { fileServer.takeRequest(30, TimeUnit.SECONDS) })
            assertEquals("PUT", firstPut.method)
            assertEquals(photo.id, container.queuedUploadProgress.value?.messageId)

            val textDuringUpload = container.queueTextMessage(recipient.jid, "Queue fixture during photo")
            val textReceived = withTimeout(30_000) { received.receive() }
            assertEquals(textDuringUpload.id, textReceived.originId)
            assertEquals(textDuringUpload.body, textReceived.body)
            assertEquals(MessageEncryption.OMEMO_UNVERIFIED, textReceived.encryption)
            assertEquals(1, fileServer.requestCount)

            container.xmppClient.disconnect()
            withTimeout(15_000) { cancelledUpload.await() }
            assertEquals(photo, chat.first().single { it.id == photo.id })
            assertTrue(localPhoto.isFile)

            assertTrue(container.connectSavedAccount())
            val deliveredPhoto = withTimeout(30_000) { received.receive() }
            assertEquals(photo.id, deliveredPhoto.originId)
            assertEquals(MessageEncryption.OMEMO_UNVERIFIED, deliveredPhoto.encryption)
            val attachment = requireNotNull(EncryptedAttachment.parse(deliveredPhoto.body))
            assertTrue(attachment.isImage)
            val secondPut = requireNotNull(withContext(Dispatchers.IO) { fileServer.takeRequest(10, TimeUnit.SECONDS) })
            assertNotEquals(firstPut.path, secondPut.path)
            assertEquals(2, fileServer.requestCount)
            val ciphertext = secondPut.body.readByteArray()
            assertFalse(ciphertext.contentEquals(expectedPhoto))
            val decrypted = ByteArrayOutputStream()
            cryptAttachment(ciphertext.inputStream(), decrypted, attachment, encrypt = false)
            assertArrayEquals(expectedPhoto, decrypted.toByteArray())
            val deliveredCaption = withTimeout(30_000) { received.receive() }
            assertEquals(caption.id, deliveredCaption.originId)
            assertEquals(photoCaption, deliveredCaption.body)
            assertEquals(MessageReply(photo.id, sender.jid, "Photo"), deliveredCaption.reply)
            assertEquals(MessageEncryption.OMEMO_UNVERIFIED, deliveredCaption.encryption)

            container.xmppClient.disconnect()
            val emptyFile = File(storage.noBackupFilesDir, "attachments/staged/empty.txt")
            emptyFile.writeBytes(ByteArray(0))
            val empty = container.queueAttachment(
                recipient.jid, SelectedAttachment(emptyFile, "empty.txt", "txt"), caption = "Queue fixture upload failed caption",
            )
            val emptyQueuedFile = requireNotNull(store.queuedAttachment(requireNotNull(empty.queuedAttachmentFileName)))
            assertEquals(0L, emptyQueuedFile.length())
            container.messageRepository.markAttachmentUploadFailed(empty.id)
            val failed = chat.first().single { it.id == empty.id }
            assertTrue(failed.canCancelSend)
            assertEquals(MessageStatus.QUEUED, chat.first().single { it.reply?.targetId == empty.id }.status)
            container.cancelQueuedMessage(failed)
            assertFalse(emptyQueuedFile.exists())
            assertTrue(chat.first().none { it.id == empty.id || it.reply?.targetId == empty.id })

            val pdfFile = File(storage.noBackupFilesDir, "attachments/staged/private-fixture.pdf")
            val document = PdfDocument()
            try {
                val page = document.startPage(PdfDocument.PageInfo.Builder(120, 180, 1).create())
                document.finishPage(page)
                pdfFile.outputStream().use(document::writeTo)
            } finally { document.close() }
            val expectedPdf = pdfFile.readBytes()
            val pdf = container.queueAttachment(recipient.jid, SelectedAttachment(pdfFile, "private-fixture.pdf", "pdf"))
            assertEquals(MessageStatus.QUEUED, pdf.status)
            assertEquals(2, fileServer.requestCount)

            fileServer.enqueue(MockResponse().setResponseCode(201))
            assertTrue(container.connectSavedAccount())
            val deliveredPdf = withTimeout(30_000) { received.receive() }
            assertEquals(pdf.id, deliveredPdf.originId)
            assertEquals(MessageEncryption.OMEMO_UNVERIFIED, deliveredPdf.encryption)
            assertEquals("attachment.pdf", EncryptedAttachment.parse(deliveredPdf.body)?.fileName)
            val pdfPut = requireNotNull(withContext(Dispatchers.IO) { fileServer.takeRequest(10, TimeUnit.SECONDS) })
            assertEquals("PUT", pdfPut.method)
            assertEquals("application/octet-stream", pdfPut.getHeader("Content-Type"))
            assertFalse(pdfPut.path.orEmpty().contains("private-fixture"))
            val encryptedPdf = pdfPut.body.readByteArray()
            assertFalse(encryptedPdf.contentEquals(expectedPdf))
            fileServer.enqueue(MockResponse().setBody(Buffer().write(encryptedPdf)))
            val receivingStore = AttachmentStore(object : ContextWrapper(context) {
                override fun getNoBackupFilesDir() = File(context.cacheDir, "ci-received-pdf")
            }, http)
            try {
                val downloadedPdf = receivingStore.download(deliveredPdf.body) { _, _ -> }
                assertArrayEquals(expectedPdf, downloadedPdf.readBytes())
            } finally { receivingStore.clear() }

            val devices = container.xmppClient.loadContactSecurity(recipient.jid).devices
            try {
                devices.forEach {
                    container.xmppClient.setDeviceTrust(recipient.jid, it.deviceId, it.fingerprint, OmemoTrustLevel.REJECTED)
                }
                val rejected = container.queueTextMessage(recipient.jid, "Queue fixture rejected")
                withTimeout(30_000) { chat.first { rows -> rows.any { it.id == rejected.id && it.status == MessageStatus.FAILED } } }
                assertNull(withTimeoutOrNull(1_000) { received.receive() })
            } finally {
                devices.forEach {
                    container.xmppClient.setDeviceTrust(recipient.jid, it.deviceId, it.fingerprint, OmemoTrustLevel.VERIFIED)
                }
            }
        } finally {
            reader.cancel()
            container.xmppClient.disconnect()
            peer.disconnect()
            container.accountStore.clear()
            // Leave the shared OMEMO store in place for the other runtime fixtures.
            val database = Room.databaseBuilder(context, JarboaDatabase::class.java, "jarboa.db").build()
            try { database.conversationDao().delete(recipient.jid) } finally { database.close() }
            store.clear()
            fileServer.shutdown()
        }
    }

    @Test
    fun cryptoStorageFailureKeepsLoginConnectedAndSendingBlocked() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val invalidStore = File(context.noBackupFilesDir, "ci-not-a-directory")
        invalidStore.writeText("test fixture")
        val client = SmackXmppClient(OmemoTrustStore(context), invalidStore)
        try {
            client.connect(AccountConfig("alice@jarboa.test", "10.0.2.2", 5222), "ci-alice-password".toCharArray())
            assertTrue(client.connectionState.value.toString(), client.connectionState.value is XmppConnectionState.Connected)
            assertEquals(OmemoSessionStatus.FAILED, client.omemoState.value.status)
            assertFalse(client.retryEncryption())
            assertTrue(client.connectionState.value is XmppConnectionState.Connected)
            assertTrue(runCatching { client.sendDirectMessage("bob@jarboa.test", "Must never be sent", "ci-blocked") }.isFailure)
        } finally {
            client.disconnect()
            invalidStore.delete()
        }
    }

    @Test
    fun wrongPasswordAndWrongCertificateAreRejected() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = SmackXmppClient(OmemoTrustStore(context), File(context.noBackupFilesDir, "omemo"))
        try {
            val password = "wrong-password".toCharArray()
            assertTrue(runCatching { client.connect(AccountConfig("alice@jarboa.test", "10.0.2.2", 5222), password) }.isFailure)
            assertEquals(FailureReason.AUTHENTICATION, (client.connectionState.value as XmppConnectionState.Failed).reason)
            assertTrue(password.all { it == '\u0000' })
            val report = client.connectionDiagnostics.value
            assertTrue(report.contains("CONNECT_FAILED"))
            assertTrue(report.contains("SASLErrorException"))
            assertFalse(report.contains("wrong-password"))
            assertFalse(report.contains("alice@jarboa.test"))
            // The CA is trusted by the CI-only variant, but its certificate names jarboa.test.
            assertTrue(runCatching { client.connect(AccountConfig("alice@wrong.test", "10.0.2.2", 5222), "unused".toCharArray()) }.isFailure)
            assertEquals(FailureReason.TLS, (client.connectionState.value as XmppConnectionState.Failed).reason)
        } finally {
            client.disconnect()
        }
    }

    @Test
    fun loginEncryptReceiveReconnectAndRejectUntrustedDevices() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.noBackupFilesDir, "omemo")
        val alice = SmackXmppClient(OmemoTrustStore(context), directory)
        val bob = SmackXmppClient(OmemoTrustStore(context), directory)
        fun config(name: String) = AccountConfig("$name@jarboa.test", "10.0.2.2", 5222)
        try {
            alice.connect(config("alice"), "ci-alice-password".toCharArray())
            bob.connect(config("bob"), "ci-bob-password".toCharArray())
            awaitReady(alice)
            awaitReady(bob)
            assertTrue(alice.connectionState.value.toString(), alice.connectionState.value is XmppConnectionState.Connected)
            assertTrue(bob.connectionState.value.toString(), bob.connectionState.value is XmppConnectionState.Connected)
            assertEquals(alice.omemoState.value.toString(), OmemoSessionStatus.READY, alice.omemoState.value.status)
            assertEquals(bob.omemoState.value.toString(), OmemoSessionStatus.READY, bob.omemoState.value.status)
            val fingerprint = alice.omemoState.value.ownFingerprint
            val bobReceived = async {
                withTimeout(30_000) { bob.events.filterIsInstance<XmppEvent.IncomingMessage>().first { it.stanzaId == "ci-forward" } }
            }
            val sent = alice.sendDirectMessage("bob@jarboa.test", "Encrypted hello from Alice", "ci-forward")
            assertEquals(MessageEncryption.OMEMO_UNVERIFIED, sent.encryption)
            val original = bobReceived.await()
            assertEquals("Encrypted hello from Alice", original.body)
            assertEquals(MessageEncryption.OMEMO_UNVERIFIED, original.encryption)
            assertEquals("ci-forward", original.originId)
            val aliceReceived = async {
                withTimeout(30_000) { alice.events.filterIsInstance<XmppEvent.IncomingMessage>().first { it.stanzaId == "ci-reply" } }
            }
            val reply = MessageReply(requireNotNull(original.originId), original.senderJid, original.body)
            bob.sendDirectMessage("alice@jarboa.test", "Encrypted reply from Bob", "ci-reply", reply)
            val receivedReply = aliceReceived.await()
            assertEquals("Encrypted reply from Bob", receivedReply.body)
            assertEquals(MessageEncryption.OMEMO_UNVERIFIED, receivedReply.encryption)
            assertEquals(reply, receivedReply.reply)

            // Exercise Smack's real upload discovery and slot parser after R8 optimization.
            val slot = alice.requestUploadSlot("ci-file.jpg", 1234)
            assertTrue(alice.connectionDiagnostics.value.contains("UPLOAD_SLOT_RECEIVED"))
            assertFalse(alice.connectionDiagnostics.value.contains("ci-file.jpg"))
            assertFalse(alice.connectionDiagnostics.value.contains(slot.putUrl.toString()))
            assertTrue(slot.putUrl.startsWith("https://"))
            assertTrue(slot.getUrl.startsWith("https://"))
            // A malformed discovery entry must not disconnect the session or hide valid
            // upload capabilities. The fixture also proves extension/size limits survive.
            withTimeout(5_000) {
                alice.connectionDiagnostics.first { it.contains("DISCO_INVALID_FEATURE_VAR") }
            }
            assertFalse(alice.connectionDiagnostics.value.contains("STANZA_PARSE_FAILED"))
            assertFalse(alice.connectionDiagnostics.value.contains("CONNECTION_ERROR"))
            assertTrue(alice.connectionState.value is XmppConnectionState.Connected)
            assertEquals(OmemoSessionStatus.READY, alice.omemoState.value.status)
            assertTrue(runCatching { alice.requestUploadSlot("ci-too-large.jpg", 26214417) }.isFailure)
            assertTrue(alice.connectionState.value is XmppConnectionState.Connected)
            val delayedSlot = async { alice.requestUploadSlot("ci-delayed.jpg", 1234) }
            delay(500)
            assertFalse("The slow-slot fixture must be active", delayedSlot.isCompleted)
            withTimeout(2_500) {
                assertTrue(alice.loadContactSecurity("bob@jarboa.test").canSend)
                alice.sendDirectMessage("bob@jarboa.test", "Text during upload", "ci-upload-concurrent")
            }
            assertFalse("Messaging must finish before the delayed upload slot", delayedSlot.isCompleted)
            assertTrue(delayedSlot.await().putUrl.startsWith("https://"))
            val attachment = com.youneshatti.jarboa.data.attachment.EncryptedAttachment.create(slot.getUrl)
            val mediaReceived = async {
                withTimeout(30_000) { bob.events.filterIsInstance<XmppEvent.IncomingMessage>().first { it.stanzaId == "ci-attachment" } }
            }
            alice.sendDirectMessage("bob@jarboa.test", attachment.body, "ci-attachment")
            val media = mediaReceived.await()
            assertEquals(attachment.body, media.body)
            assertEquals(MessageEncryption.OMEMO_UNVERIFIED, media.encryption)

            alice.disconnect()
            bob.sendDirectMessage("alice@jarboa.test", "While Alice was offline", "ci-offline")
            val offline = async {
                withTimeout(30_000) { alice.events.filterIsInstance<XmppEvent.IncomingMessage>().first { it.stanzaId == "ci-offline" } }
            }
            alice.connect(config("alice"), "ci-alice-password".toCharArray())
            awaitReady(alice)
            assertEquals("While Alice was offline", offline.await().body)
            assertEquals(alice.omemoState.value.toString(), OmemoSessionStatus.READY, alice.omemoState.value.status)
            assertEquals("Reconnecting must retain the identity", fingerprint, alice.omemoState.value.ownFingerprint)
            val afterReconnect = async {
                withTimeout(30_000) { bob.events.filterIsInstance<XmppEvent.IncomingMessage>().first { it.stanzaId == "ci-reconnect" } }
            }
            alice.sendDirectMessage("bob@jarboa.test", "After reconnect", "ci-reconnect")
            assertEquals("After reconnect", afterReconnect.await().body)
            assertTrue(alice.retryEncryption())
            assertTrue(alice.connectionState.value is XmppConnectionState.Connected)
            assertEquals(fingerprint, alice.omemoState.value.ownFingerprint)

            val devices = alice.loadContactSecurity("bob@jarboa.test")
            assertTrue(devices.toString(), devices.canSend)
            devices.devices.forEach {
                alice.setDeviceTrust("bob@jarboa.test", it.deviceId, it.fingerprint, OmemoTrustLevel.REJECTED)
            }
            val rejected = runCatching { alice.sendDirectMessage("bob@jarboa.test", "Must never be sent", "ci-blocked") }
            assertTrue("Rejected devices must block sending", rejected.isFailure)
        } finally {
            alice.disconnect()
            bob.disconnect()
        }
    }

    @Test
    fun temporaryOwnBundleFailureRecoversWithoutReopeningChatOrSigningInAgain() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.noBackupFilesDir, "omemo")
        val client = SmackXmppClient(OmemoTrustStore(context), directory)
        val peer = SmackXmppClient(OmemoTrustStore(context), directory)
        try {
            client.connect(AccountConfig("recovery@jarboa.test", "10.0.2.2", 5222), "ci-recovery-password".toCharArray())
            assertTrue("Login must finish independently of OMEMO", client.connectionState.value is XmppConnectionState.Connected)
            val failure = withTimeout(30_000) { client.omemoState.first { it.status == OmemoSessionStatus.FAILED } }
            assertEquals("OMEMO-INIT-SERVER", failure.diagnosticCode)
            assertTrue(runCatching { client.sendDirectMessage("alice@jarboa.test", "Must never be sent", "ci-blocked") }.isFailure)
            // No retryEncryption(), contact lookup, navigation, or foreground event here.
            awaitReady(client)
            assertTrue(client.connectionState.value is XmppConnectionState.Connected)
            val fingerprint = client.omemoState.value.ownFingerprint
            peer.connect(AccountConfig("alice@jarboa.test", "10.0.2.2", 5222), "ci-alice-password".toCharArray())
            awaitReady(peer)
            val received = async {
                withTimeout(30_000) { peer.events.filterIsInstance<XmppEvent.IncomingMessage>().first { it.stanzaId == "ci-auto-recovery" } }
            }
            client.sendDirectMessage("alice@jarboa.test", "Recovered encrypted session", "ci-auto-recovery")
            assertEquals("Recovered encrypted session", received.await().body)
            assertEquals(MessageEncryption.OMEMO_UNVERIFIED, received.await().encryption)
            client.disconnect()
            client.connect(AccountConfig("recovery@jarboa.test", "10.0.2.2", 5222), "ci-recovery-password".toCharArray())
            awaitReady(client)
            assertEquals("Recovery must preserve the local identity", fingerprint, client.omemoState.value.ownFingerprint)
        } finally {
            client.disconnect()
            peer.disconnect()
        }
    }

    private suspend fun awaitReady(client: SmackXmppClient) {
        withTimeout(60_000) { client.omemoState.first { it.status == OmemoSessionStatus.READY } }
    }
}
