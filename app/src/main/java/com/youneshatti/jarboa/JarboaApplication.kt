package com.youneshatti.jarboa

import android.app.Application
import androidx.room.Room
import com.youneshatti.jarboa.data.local.JarboaDatabase
import com.youneshatti.jarboa.data.message.MessageRepository
import com.youneshatti.jarboa.data.message.replyQuote
import com.youneshatti.jarboa.data.security.OmemoTrustStore
import com.youneshatti.jarboa.data.security.SecureAccountStore
import com.youneshatti.jarboa.data.xmpp.FALLBACK_NAMESPACE
import com.youneshatti.jarboa.data.xmpp.OmemoBootstrap
import com.youneshatti.jarboa.data.xmpp.ReplyFallbackProvider
import com.youneshatti.jarboa.data.xmpp.SmackXmppClient
import com.youneshatti.jarboa.data.xmpp.XmppEvent
import com.youneshatti.jarboa.domain.model.AccountConfig
import com.youneshatti.jarboa.domain.model.DirectMessage
import com.youneshatti.jarboa.domain.model.MessageReply
import com.youneshatti.jarboa.domain.model.OmemoSessionStatus
import com.youneshatti.jarboa.domain.model.XmppConnectionState
import com.youneshatti.jarboa.notifications.JarboaNotifier
import com.youneshatti.jarboa.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jivesoftware.smack.android.AndroidSmackInitializer
import org.jivesoftware.smack.provider.ProviderManager
import org.jxmpp.jid.impl.JidCreate
import java.io.File

class JarboaApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        AndroidSmackInitializer.initialize(this)
        ProviderManager.addExtensionProvider("fallback", FALLBACK_NAMESPACE, ReplyFallbackProvider())
        container = AppContainer(this)
    }
}

class AppContainer(application: Application) {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val savedAccountConnectMutex = Mutex()
    private val incomingMessageMutex = Mutex()
    @Volatile private var visibleConversation: String? = null
    private val omemoDirectory = File(application.noBackupFilesDir, "omemo")
    private val omemoTrustStore = OmemoTrustStore(application)

    private val database = Room.databaseBuilder(
        application,
        JarboaDatabase::class.java,
        "jarboa.db",
    ).addMigrations(JarboaDatabase.MIGRATION_1_2, JarboaDatabase.MIGRATION_2_3).build()

    val accountStore = SecureAccountStore(application)
    val settingsStore = SettingsStore(application)
    val messageRepository = MessageRepository(database)
    private val recoverInterruptedSends = applicationScope.async {
        messageRepository.markInterruptedSendsFailed()
    }
    val attachmentStore = com.youneshatti.jarboa.data.attachment.AttachmentStore(application)
    val xmppClient = SmackXmppClient(omemoTrustStore, omemoDirectory)
    private val notifier = JarboaNotifier(application, settingsStore)

    init {
        notifier.createChannels()
        applicationScope.launch {
            xmppClient.events.collect { event ->
                when (event) {
                    is XmppEvent.IncomingMessage -> incomingMessageMutex.withLock {
                        val isNew = messageRepository.recordIncoming(
                            senderJid = event.senderJid,
                            stanzaId = event.stanzaId,
                            body = event.body,
                            timestamp = event.timestamp,
                            encryption = event.encryption,
                            senderDeviceId = event.senderDeviceId,
                            senderFingerprint = event.senderFingerprint,
                            originId = event.originId,
                            reply = event.reply,
                        )
                        if (visibleConversation == event.senderJid) {
                            messageRepository.markConversationRead(event.senderJid)
                            notifier.cancelIncoming(event.senderJid)
                        } else if (isNew) {
                            notifier.notifyIncoming(event.senderJid, com.youneshatti.jarboa.data.attachment.attachmentPreview(event.body))
                        }
                    }
                    is XmppEvent.DeliveryReceipt -> messageRepository.markDelivered(event.stanzaId)
                }
            }
        }
    }

    suspend fun signIn(config: AccountConfig, password: CharArray) {
        val connectionPassword = password.copyOf()
        try {
            xmppClient.connect(config, connectionPassword)
            try {
                withContext(Dispatchers.IO) { accountStore.save(config, password) }
            } catch (error: Throwable) {
                xmppClient.disconnect()
                throw error
            }
        } finally {
            connectionPassword.fill('\u0000')
            password.fill('\u0000')
        }
    }

    suspend fun connectSavedAccount(): Boolean = savedAccountConnectMutex.withLock {
        if (xmppClient.connectionState.value is XmppConnectionState.Connected) return@withLock true
        val stored = accountStore.load() ?: return@withLock false
        try {
            xmppClient.connect(stored.config, stored.password)
            true
        } finally {
            stored.password.fill('\u0000')
        }
    }

    /**
     * Retry on the authenticated session, reconnecting only when the transport is offline.
     */
    suspend fun retryEncryption(): Boolean {
        if (xmppClient.connectionState.value is XmppConnectionState.Connected) {
            return xmppClient.retryEncryption()
        }
        val stored = accountStore.load() ?: return false
        return try {
            xmppClient.connect(stored.config, stored.password)
            xmppClient.omemoState.value.status == OmemoSessionStatus.READY
        } finally {
            stored.password.fill('\u0000')
        }
    }

    suspend fun sendMessage(
        recipientJid: String,
        body: String,
        replyTo: DirectMessage? = null,
        onStored: () -> Unit,
    ) {
        recoverInterruptedSends.await()
        val senderJid = when (val current = xmppClient.connectionState.value) {
            is XmppConnectionState.Connected -> current.boundJid
            else -> accountStore.loadConfig()?.jid ?: error("No signed-in account.")
        }
        val reply = replyTo?.let { target ->
            require(target.conversationJid == recipientJid && target.canReplyTo) {
                "The original message is unavailable in this chat."
            }
            MessageReply(requireNotNull(target.replyReferenceId), target.senderJid, replyQuote(target.body))
        }
        // Transfer ownership of the draft only after the transaction commits, even if the
        // activity closes or sign-out cancels the send during that transaction.
        currentCoroutineContext().ensureActive()
        val local = withContext(NonCancellable) {
            messageRepository.prepareOutgoing(recipientJid, senderJid, body, reply).also { onStored() }
        }
        sendStoredMessage(local)
    }

    suspend fun retryMessage(message: DirectMessage) {
        require(message.outgoing) { "Only outgoing messages can be retried." }
        recoverInterruptedSends.await()
        // Claim the existing row before sending so repeated taps cannot start two attempts.
        currentCoroutineContext().ensureActive()
        val claimed = withContext(NonCancellable) { messageRepository.markPendingForRetry(message.id) }
        if (claimed) sendStoredMessage(message)
    }

    private suspend fun sendStoredMessage(message: DirectMessage) {
        try {
            val result = xmppClient.sendDirectMessage(message.conversationJid, message.body, message.id, message.reply)
            withContext(NonCancellable) { messageRepository.markSent(message.id, result.encryption) }
        } catch (error: Throwable) {
            withContext(NonCancellable) { messageRepository.markFailed(message.id) }
            throw error
        }
    }

    fun setVisibleConversation(jid: String?) {
        visibleConversation = jid
        if (jid != null) applicationScope.launch { markConversationRead(jid) }
    }

    suspend fun markConversationRead(jid: String) = incomingMessageMutex.withLock {
        if (visibleConversation != jid) return@withLock
        messageRepository.markConversationRead(jid)
        notifier.cancelIncoming(jid)
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        val account = accountStore.loadConfig()
        xmppClient.disconnect()
        account?.let { OmemoBootstrap.purgeLocalDevices(JidCreate.entityBareFrom(it.jid)) }
        accountStore.clear()
        database.clearAllTables()
        attachmentStore.clear()
        omemoTrustStore.clear()
        check(omemoDirectory.deleteRecursively() || !omemoDirectory.exists()) {
            "Jarboa could not erase its local OMEMO keys."
        }
        check(omemoDirectory.mkdirs() || omemoDirectory.isDirectory) {
            "Jarboa could not recreate its private OMEMO key directory."
        }
        notifier.cancelAll()
    }
}
