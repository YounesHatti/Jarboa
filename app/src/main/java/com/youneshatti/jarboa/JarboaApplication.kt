package com.youneshatti.jarboa

import android.app.Application
import androidx.room.Room
import com.youneshatti.jarboa.data.attachment.AttachmentStore
import com.youneshatti.jarboa.data.attachment.SelectedAttachment
import com.youneshatti.jarboa.data.attachment.uploadQueuedVoiceNote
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
import com.youneshatti.jarboa.domain.model.MessageEncryption
import com.youneshatti.jarboa.domain.model.MessageReply
import com.youneshatti.jarboa.domain.model.OmemoSessionStatus
import com.youneshatti.jarboa.domain.model.XmppConnectionState
import com.youneshatti.jarboa.notifications.JarboaNotifier
import com.youneshatti.jarboa.settings.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
    private val queuedDispatchMutex = Mutex()
    private val voiceUploadMutex = Mutex()
    @Volatile private var visibleConversation: String? = null
    private val omemoDirectory = File(application.noBackupFilesDir, "omemo")
    private val omemoTrustStore = OmemoTrustStore(application)

    private val database = Room.databaseBuilder(
        application,
        JarboaDatabase::class.java,
        "jarboa.db",
    ).addMigrations(JarboaDatabase.MIGRATION_1_2, JarboaDatabase.MIGRATION_2_3, JarboaDatabase.MIGRATION_3_4).build()

    val accountStore = SecureAccountStore(application)
    val settingsStore = SettingsStore(application)
    val messageRepository = MessageRepository(database)
    val attachmentStore = AttachmentStore(application)
    private val recoverInterruptedSends = applicationScope.async {
        messageRepository.markInterruptedSendsFailed()
        attachmentStore.pruneQueuedVoiceNotes(messageRepository.queuedVoiceNoteFiles())
    }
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
        applicationScope.launch {
            combine(xmppClient.connectionState, xmppClient.omemoState) { connection, omemo ->
                if (connection is XmppConnectionState.Connected && omemo.status == OmemoSessionStatus.READY) {
                    readyQueueAccount()
                } else null
            }.distinctUntilChanged().collectLatest { jid ->
                if (jid == null) return@collectLatest
                try {
                    recoverInterruptedSends.await()
                    messageRepository.observeNextVoiceNoteToUpload(jid).distinctUntilChanged().collectLatest voiceNote@{ message ->
                        if (message == null) return@voiceNote
                        voiceUploadMutex.withLock {
                            if (readyQueueAccount() != jid) return@withLock
                            try {
                                uploadQueuedVoiceNote(
                                    message, messageRepository, attachmentStore,
                                    canSend = {
                                        if (readyQueueAccount() != jid) throw CancellationException("XMPP session changed")
                                        xmppClient.loadContactSecurity(message.conversationJid).canSend
                                    },
                                    requestSlot = xmppClient::requestUploadSlot,
                                )
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                if (readyQueueAccount() == jid) messageRepository.markVoiceNoteUploadFailed(message.id)
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A storage error leaves queued recordings intact for the next connection.
                }
            }
        }
        applicationScope.launch {
            combine(
                xmppClient.connectionState, xmppClient.omemoState, messageRepository.queuedMessagesAvailable,
            ) { connection, omemo, waiting ->
                waiting && connection is XmppConnectionState.Connected && omemo.status == OmemoSessionStatus.READY
            }.collect { ready ->
                if (!ready) return@collect
                try {
                    recoverInterruptedSends.await()
                    while (queuedDispatchMutex.withLock { sendNextQueuedMessage() }) {
                        // Read the next row afresh because the user can cancel while this one sends.
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Storage failures leave the queue available for the next connection or database change.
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
        sendStoredMessage(storeOutgoingMessage(recipientJid, body, replyTo, queued = false, onStored = onStored))
    }

    internal suspend fun queueTextMessage(
        recipientJid: String,
        body: String,
        replyTo: DirectMessage? = null,
        onStored: () -> Unit = {},
    ): DirectMessage = storeOutgoingMessage(recipientJid, body, replyTo, queued = true, onStored = onStored)

    internal suspend fun queueVoiceNote(
        recipientJid: String,
        selected: SelectedAttachment,
        onStored: () -> Unit = {},
    ): DirectMessage {
        recoverInterruptedSends.await()
        val senderJid = outgoingAccountJid()
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            val fileName = attachmentStore.storeQueuedVoiceNote(selected)
            val message = try {
                messageRepository.prepareOutgoing(
                    recipientJid, senderJid, body = "", queued = true, voiceNoteFileName = fileName,
                )
            } catch (failure: Throwable) {
                withContext(Dispatchers.IO) { attachmentStore.queuedVoiceNote(fileName)?.delete() }
                throw failure
            }
            onStored()
            withContext(Dispatchers.IO) { selected.file.delete() }
            message
        }
    }

    internal suspend fun cancelQueuedMessage(message: DirectMessage): Unit = withContext(NonCancellable) {
        val cancelled = messageRepository.cancelQueuedMessage(message) ?: return@withContext
        val fileName = cancelled.voiceNoteFileName ?: return@withContext
        withContext(Dispatchers.IO) {
            attachmentStore.queuedVoiceNote(fileName)?.delete()
            if (cancelled.body.isNotEmpty()) attachmentStore.cached(cancelled.body)?.delete()
        }
    }

    private fun outgoingAccountJid(): String =
        (xmppClient.connectionState.value as? XmppConnectionState.Connected)?.boundJid
            ?: accountStore.loadConfig()?.jid ?: error("No signed-in account.")

    private suspend fun storeOutgoingMessage(
        recipientJid: String,
        body: String,
        replyTo: DirectMessage?,
        queued: Boolean,
        onStored: () -> Unit,
    ): DirectMessage {
        recoverInterruptedSends.await()
        val senderJid = outgoingAccountJid()
        val reply = replyTo?.let { target ->
            require(target.conversationJid == recipientJid && target.canReplyTo) {
                "The original message is unavailable in this chat."
            }
            MessageReply(requireNotNull(target.replyReferenceId), target.senderJid, replyQuote(target.body))
        }
        // Transfer ownership of the draft only after the transaction commits, even if the
        // activity closes or sign-out cancels the send during that transaction.
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            messageRepository.prepareOutgoing(recipientJid, senderJid, body, reply, queued).also { onStored() }
        }
    }

    suspend fun retryMessage(message: DirectMessage) {
        require(message.outgoing) { "Only outgoing messages can be retried." }
        recoverInterruptedSends.await()
        if (message.voiceNoteFileName != null && message.body.isEmpty()) {
            messageRepository.requeueVoiceNoteUpload(message.id)
            return
        }
        // Claim the existing row before sending so repeated taps cannot start two attempts.
        currentCoroutineContext().ensureActive()
        val claimed = withContext(NonCancellable) { messageRepository.markPendingForRetry(message.id) }
        if (claimed) sendStoredMessage(message)
    }

    private suspend fun sendStoredMessage(message: DirectMessage) {
        try {
            val result = xmppClient.sendDirectMessage(message.conversationJid, message.body, message.id, message.reply)
            markStoredMessageSent(message, result.encryption)
        } catch (error: Throwable) {
            withContext(NonCancellable) { messageRepository.markFailed(message.id) }
            throw error
        }
    }

    private suspend fun markStoredMessageSent(message: DirectMessage, encryption: MessageEncryption) {
        withContext(NonCancellable) {
            messageRepository.markSent(message.id, encryption)
            message.voiceNoteFileName?.let { fileName ->
                withContext(Dispatchers.IO) { attachmentStore.queuedVoiceNote(fileName)?.delete() }
            }
        }
    }

    private fun readyQueueAccount(): String? {
        val connected = xmppClient.connectionState.value as? XmppConnectionState.Connected ?: return null
        return connected.boundJid.takeIf {
            xmppClient.omemoState.value.status == OmemoSessionStatus.READY && accountStore.loadConfig()?.jid == it
        }
    }

    private suspend fun sendNextQueuedMessage(): Boolean {
        val jid = readyQueueAccount() ?: return false
        val message = messageRepository.firstQueuedMessage(jid) ?: return false
        var claimed = false
        try {
            val result = xmppClient.sendDirectMessage(message.conversationJid, message.body, message.id, message.reply) {
                withContext(NonCancellable) {
                    claimed = readyQueueAccount() == jid && messageRepository.claimQueuedMessage(message.id)
                }
                claimed
            } ?: return readyQueueAccount() == jid
            markStoredMessageSent(message, result.encryption)
        } catch (cancelled: CancellationException) {
            if (claimed) withContext(NonCancellable) { messageRepository.markFailed(message.id) }
            throw cancelled
        } catch (_: Exception) {
            if (claimed) {
                withContext(NonCancellable) { messageRepository.markFailed(message.id) }
            } else {
                if (readyQueueAccount() != jid) return false
                messageRepository.markQueuedFailed(message.id)
            }
        }
        return true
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

    suspend fun signOut() = queuedDispatchMutex.withLock {
        withContext(Dispatchers.IO) {
            val account = accountStore.loadConfig()
            xmppClient.disconnect()
            voiceUploadMutex.withLock {
                account?.let { OmemoBootstrap.purgeLocalDevices(JidCreate.entityBareFrom(it.jid)) }
                accountStore.clear()
                database.clearAllTables()
                attachmentStore.clear()
            }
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
}
