package com.youneshatti.jarboa.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.youneshatti.jarboa.domain.model.MessageEncryption
import kotlinx.coroutines.flow.Flow

// An attachment caption is a queued reply. It can only leave after its file has been sent.
private const val READY_TO_SEND = """
    queued.outgoing = 1 AND queued.status = 'QUEUED'
    AND (queued.voiceNoteFileName IS NULL OR queued.body != '')
    AND NOT EXISTS (
        SELECT 1 FROM messages AS attachment
        WHERE attachment.id = queued.reply_targetId
        AND attachment.conversationJid = queued.conversationJid
        AND attachment.senderJid = queued.senderJid
        AND attachment.outgoing = 1 AND attachment.voiceNoteFileName IS NOT NULL
        AND attachment.status NOT IN ('SENT', 'DELIVERED')
    )
"""

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationJid = :jid ORDER BY timestamp ASC, rowid ASC")
    fun observeForConversation(jid: String): Flow<List<MessageEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM messages AS queued WHERE $READY_TO_SEND)")
    fun observeQueuedMessagesAvailable(): Flow<Boolean>

    @Query("SELECT queued.* FROM messages AS queued WHERE queued.senderJid = :senderJid AND $READY_TO_SEND ORDER BY queued.rowid LIMIT 1")
    suspend fun firstQueuedMessage(senderJid: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE senderJid = :senderJid AND outgoing = 1 AND status = 'QUEUED' AND voiceNoteFileName IS NOT NULL AND body = '' ORDER BY rowid LIMIT 1")
    fun observeNextAttachmentToUpload(senderJid: String): Flow<MessageEntity?>

    @Query("SELECT voiceNoteFileName FROM messages WHERE outgoing = 1 AND voiceNoteFileName IS NOT NULL AND status IN ('QUEUED', 'PENDING', 'FAILED')")
    suspend fun queuedAttachmentFiles(): List<String>

    @Query("UPDATE messages SET body = :body WHERE id = :id AND outgoing = 1 AND status = 'QUEUED' AND voiceNoteFileName IS NOT NULL AND body = ''")
    suspend fun recordAttachmentUpload(id: String, body: String): Int

    @Query("UPDATE messages SET status = 'FAILED' WHERE id = :id AND outgoing = 1 AND status = 'QUEUED' AND voiceNoteFileName IS NOT NULL AND body = ''")
    suspend fun markAttachmentUploadFailed(id: String)

    @Query("UPDATE messages SET status = 'QUEUED' WHERE id = :id AND outgoing = 1 AND status = 'FAILED' AND voiceNoteFileName IS NOT NULL AND body = ''")
    suspend fun requeueAttachmentUpload(id: String)

    @Query("SELECT * FROM messages WHERE conversationJid = :jid ORDER BY timestamp DESC, rowid DESC LIMIT 1")
    suspend fun latestInConversation(jid: String): MessageEntity?

    @Upsert
    suspend fun upsert(message: MessageEntity)

    @Query("SELECT * FROM messages WHERE stanzaId = :stanzaId LIMIT 1")
    suspend fun findByStanzaId(stanzaId: String): MessageEntity?

    @Query("UPDATE messages SET status = CASE WHEN status = 'PENDING' THEN 'SENT' ELSE status END, encryption = :encryption, voiceNoteFileName = NULL WHERE id = :id AND status IN ('PENDING', 'DELIVERED')")
    suspend fun markSent(id: String, encryption: MessageEncryption)

    @Query("UPDATE messages SET status = 'FAILED' WHERE id = :id AND status = 'PENDING'")
    suspend fun markFailed(id: String)

    @Query("UPDATE messages SET status = 'FAILED' WHERE outgoing = 1 AND status = 'PENDING'")
    suspend fun markInterruptedSendsFailed()

    @Query("UPDATE messages SET status = 'PENDING' WHERE id = :id AND outgoing = 1 AND status = 'FAILED' AND (voiceNoteFileName IS NULL OR body != '')")
    suspend fun markPendingForRetry(id: String): Int

    @Query("UPDATE messages SET status = 'PENDING' WHERE id = :id AND outgoing = 1 AND status = 'QUEUED' AND (voiceNoteFileName IS NULL OR body != '')")
    suspend fun claimQueuedMessage(id: String): Int

    @Query("UPDATE messages SET status = 'FAILED' WHERE id = :id AND outgoing = 1 AND status = 'QUEUED'")
    suspend fun markQueuedFailed(id: String)

    @Query("DELETE FROM messages WHERE id = :id AND outgoing = 1 AND (status = 'QUEUED' OR (status = 'FAILED' AND voiceNoteFileName IS NOT NULL AND body = ''))")
    suspend fun cancelQueuedMessage(id: String): Int

    @Query("""
        DELETE FROM messages WHERE conversationJid = :jid AND senderJid = :senderJid
        AND outgoing = 1 AND status = 'QUEUED' AND reply_targetId = :attachmentId
    """)
    suspend fun cancelAttachmentCaption(attachmentId: String, jid: String, senderJid: String)

    @Query("UPDATE messages SET status = 'DELIVERED' WHERE stanzaId = :stanzaId AND outgoing = 1 AND status != 'QUEUED' AND (voiceNoteFileName IS NULL OR body != '')")
    suspend fun markDelivered(stanzaId: String)
}
