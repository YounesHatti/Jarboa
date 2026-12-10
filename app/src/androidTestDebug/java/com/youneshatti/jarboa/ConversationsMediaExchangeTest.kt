package com.youneshatti.jarboa

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.youneshatti.jarboa.data.attachment.EncryptedAttachment
import com.youneshatti.jarboa.data.attachment.SelectedAttachment
import com.youneshatti.jarboa.domain.model.AccountConfig
import com.youneshatti.jarboa.domain.model.MessageEncryption
import com.youneshatti.jarboa.domain.model.MessageStatus
import com.youneshatti.jarboa.domain.model.OmemoSessionStatus
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Runs only in the disposable two-client workflow against its own test server. */
@RunWith(AndroidJUnit4::class)
class ConversationsMediaExchangeTest {
    @Test
    fun exchangeEncryptedFilesWithConversations(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val container = (context.applicationContext as JarboaApplication).container
        val peer = "bob@jarboa.test"
        try {
            container.signIn(AccountConfig("alice@jarboa.test", "10.0.2.2", 5222), "ci-alice-password".toCharArray())
            withTimeout(45_000) { container.xmppClient.omemoState.first { it.status == OmemoSessionStatus.READY } }
            val fixture = File(context.noBackupFilesDir, "attachments/staged/interop.txt")
            fixture.writeText("Encrypted smoke test file from Jarboa\n")
            val caption = "Jarboa encrypted caption fixture"
            val sent = container.queueAttachment(peer, SelectedAttachment(fixture, "fixture.txt", "txt"), caption)
            val messages = container.messageRepository.messages(peer)
            withTimeout(75_000) {
                messages.first { rows ->
                    val delivered = rows.filter { it.status == MessageStatus.SENT || it.status == MessageStatus.DELIVERED }
                    delivered.any { it.id == sent.id } && delivered.any { it.reply?.targetId == sent.id && it.body == caption }
                }
            }
            Log.i("JarboaInterop", "Captioned file sent")

            val media = withTimeout(120_000) {
                messages.first { rows ->
                    rows.any { !it.outgoing && it.encryption != MessageEncryption.UNENCRYPTED_INCOMING && EncryptedAttachment.parse(it.body) != null }
                }.first { !it.outgoing && it.encryption != MessageEncryption.UNENCRYPTED_INCOMING && EncryptedAttachment.parse(it.body) != null }
            }
            val received = container.attachmentStore.download(media.body) { _, _ -> }
            assertArrayEquals("Encrypted smoke test file from Conversations\n".toByteArray(), received.readBytes())
            Log.i("JarboaInterop", "Received and decrypted the Conversations file")
        } finally {
            container.signOut()
        }
    }
}
