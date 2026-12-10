package com.youneshatti.jarboa.data.message

import androidx.room.withTransaction
import com.youneshatti.jarboa.data.attachment.EncryptedAttachment
import com.youneshatti.jarboa.data.attachment.attachmentPreview
import com.youneshatti.jarboa.data.attachment.isAudioAttachmentExtension
import com.youneshatti.jarboa.data.attachment.isImageAttachmentExtension
import com.youneshatti.jarboa.data.local.ConversationEntity
import com.youneshatti.jarboa.data.local.JarboaDatabase
import com.youneshatti.jarboa.data.local.MessageEntity
import com.youneshatti.jarboa.domain.model.Conversation
import com.youneshatti.jarboa.domain.model.DirectMessage
import com.youneshatti.jarboa.domain.model.MessageEncryption
import com.youneshatti.jarboa.domain.model.MessageReply
import com.youneshatti.jarboa.domain.model.MessageStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

class MessageRepository(private val database: JarboaDatabase) {
    val conversations: Flow<List<Conversation>> = database.conversationDao().observeAll()
        .map { entities -> entities.map(ConversationEntity::toDomain) }

    val queuedMessagesAvailable: Flow<Boolean> = database.messageDao().observeQueuedMessagesAvailable()

    fun messages(jid: String): Flow<List<DirectMessage>> =
        database.messageDao().observeForConversation(jid).map { entities ->
            entities.map(MessageEntity::toDomain)
        }

    suspend fun hasConversation(jid: String): Boolean = database.conversationDao().find(jid) != null

    suspend fun prepareOutgoing(
        recipientJid: String,
        senderJid: String,
        body: String,
        reply: MessageReply? = null,
        queued: Boolean = false,
        queuedAttachmentFileName: String? = null,
        attachmentCaption: String = "",
    ): DirectMessage {
        require(queuedAttachmentFileName == null || (queued && body.isEmpty()))
        require(attachmentCaption.isBlank() || queuedAttachmentFileName != null)
        val timestamp = System.currentTimeMillis()
        val message = MessageEntity(
            id = UUID.randomUUID().toString(),
            stanzaId = null,
            conversationJid = recipientJid,
            senderJid = senderJid,
            body = body,
            timestamp = timestamp,
            outgoing = true,
            status = if (queued) MessageStatus.QUEUED else MessageStatus.PENDING,
            encryption = MessageEncryption.OMEMO_UNVERIFIED,
            reply = reply,
            queuedAttachmentFileName = queuedAttachmentFileName,
        )
        val messageWithStanzaId = message.copy(stanzaId = message.id)
        val caption = attachmentCaption.takeIf(String::isNotBlank)?.let { text ->
            val id = UUID.randomUUID().toString()
            message.copy(
                id = id,
                stanzaId = id,
                body = text,
                reply = MessageReply(message.id, senderJid, message.preview()),
                queuedAttachmentFileName = null,
            )
        }
        database.withTransaction {
            val existing = database.conversationDao().find(recipientJid)
            database.conversationDao().upsert(
                ConversationEntity(
                    jid = recipientJid,
                    displayName = existing?.displayName ?: recipientJid.substringBefore('@'),
                    latestPreview = (caption ?: message).preview(),
                    latestTimestamp = timestamp,
                    unreadCount = existing?.unreadCount ?: 0,
                ),
            )
            database.messageDao().upsert(messageWithStanzaId)
            if (caption != null) database.messageDao().upsert(caption)
        }
        return messageWithStanzaId.toDomain()
    }

    suspend fun recordIncoming(
        senderJid: String,
        stanzaId: String?,
        body: String,
        timestamp: Long,
        encryption: MessageEncryption,
        senderDeviceId: Int?,
        senderFingerprint: String?,
        originId: String? = null,
        reply: MessageReply? = null,
    ): Boolean {
        val message = MessageEntity(
            id = stanzaId ?: UUID.randomUUID().toString(),
            stanzaId = stanzaId,
            conversationJid = senderJid,
            senderJid = senderJid,
            body = body,
            timestamp = timestamp,
            outgoing = false,
            status = MessageStatus.DELIVERED,
            encryption = encryption,
            senderDeviceId = senderDeviceId,
            senderFingerprint = senderFingerprint,
            originId = originId,
            reply = reply,
        )
        return database.withTransaction {
            stanzaId?.let { id ->
                database.messageDao().findByStanzaId(id)?.let {
                    return@withTransaction false
                }
            }
            val existing = database.conversationDao().find(senderJid)
            database.conversationDao().upsert(
                ConversationEntity(
                    jid = senderJid,
                    displayName = existing?.displayName ?: senderJid.substringBefore('@'),
                    latestPreview = attachmentPreview(body),
                    latestTimestamp = timestamp,
                    unreadCount = (existing?.unreadCount ?: 0) + 1,
                ),
            )
            database.messageDao().upsert(message)
            true
        }
    }

    suspend fun markSent(id: String, encryption: MessageEncryption) =
        database.messageDao().markSent(id, encryption)

    suspend fun markFailed(id: String) = database.messageDao().markFailed(id)

    suspend fun markInterruptedSendsFailed() = database.messageDao().markInterruptedSendsFailed()

    suspend fun markPendingForRetry(id: String): Boolean =
        database.messageDao().markPendingForRetry(id) == 1

    suspend fun firstQueuedMessage(senderJid: String): DirectMessage? =
        database.messageDao().firstQueuedMessage(senderJid)?.toDomain()

    suspend fun claimQueuedMessage(id: String): Boolean =
        database.messageDao().claimQueuedMessage(id) == 1

    suspend fun markQueuedFailed(id: String) = database.messageDao().markQueuedFailed(id)

    fun observeNextAttachmentToUpload(senderJid: String): Flow<DirectMessage?> =
        database.messageDao().observeNextAttachmentToUpload(senderJid).map { it?.toDomain() }

    suspend fun queuedAttachmentFiles(): Set<String> = database.messageDao().queuedAttachmentFiles().toSet()

    suspend fun recordAttachmentUpload(id: String, body: String): Boolean {
        require(EncryptedAttachment.parse(body) != null)
        return database.messageDao().recordAttachmentUpload(id, body) == 1
    }

    suspend fun markAttachmentUploadFailed(id: String) = database.messageDao().markAttachmentUploadFailed(id)

    suspend fun requeueAttachmentUpload(id: String) = database.messageDao().requeueAttachmentUpload(id)

    suspend fun cancelQueuedMessage(message: DirectMessage): DirectMessage? = database.withTransaction {
        val messages = database.messageDao()
        val cancelled = messages.findByStanzaId(message.id) ?: return@withTransaction null
        if (messages.cancelQueuedMessage(message.id) != 1) return@withTransaction null
        if (cancelled.queuedAttachmentFileName != null) {
            messages.cancelAttachmentCaption(cancelled.id, cancelled.conversationJid, cancelled.senderJid)
        }
        val conversations = database.conversationDao()
        val jid = cancelled.conversationJid
        val conversation = conversations.find(jid) ?: return@withTransaction cancelled.toDomain()
        val latest = messages.latestInConversation(jid)
        if (latest == null) {
            conversations.delete(jid)
        } else {
            conversations.upsert(conversation.copy(
                latestPreview = latest.preview(),
                latestTimestamp = latest.timestamp,
            ))
        }
        cancelled.toDomain()
    }

    suspend fun markDelivered(stanzaId: String) {
        database.messageDao().markDelivered(stanzaId)
    }

    suspend fun markConversationRead(jid: String) {
        database.conversationDao().markRead(jid)
    }
}

private fun MessageEntity.preview(): String =
    queuedAttachmentFileName?.substringAfterLast('.')?.let { extension ->
        when {
            isImageAttachmentExtension(extension) -> "Photo"
            isAudioAttachmentExtension(extension) -> "Voice note"
            else -> "attachment.$extension"
        }
    } ?: attachmentPreview(body)

private fun ConversationEntity.toDomain() = Conversation(
    jid = jid,
    displayName = displayName,
    latestPreview = attachmentPreview(latestPreview),
    latestTimestamp = latestTimestamp,
    unreadCount = unreadCount,
)

private fun MessageEntity.toDomain() = DirectMessage(
    id = id,
    conversationJid = conversationJid,
    senderJid = senderJid,
    body = body,
    timestamp = timestamp,
    outgoing = outgoing,
    status = status,
    encryption = encryption,
    senderDeviceId = senderDeviceId,
    senderFingerprint = senderFingerprint,
    stanzaId = stanzaId,
    originId = originId,
    reply = reply,
    queuedAttachmentFileName = queuedAttachmentFileName,
)
