package com.youneshatti.jarboa.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.youneshatti.jarboa.domain.model.MessageEncryption
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationJid = :jid ORDER BY timestamp ASC, rowid ASC")
    fun observeForConversation(jid: String): Flow<List<MessageEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE outgoing = 1 AND status = 'QUEUED')")
    fun observeQueuedMessagesAvailable(): Flow<Boolean>

    @Query("SELECT * FROM messages WHERE senderJid = :senderJid AND outgoing = 1 AND status = 'QUEUED' ORDER BY rowid LIMIT 1")
    suspend fun firstQueuedMessage(senderJid: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE conversationJid = :jid ORDER BY timestamp DESC, rowid DESC LIMIT 1")
    suspend fun latestInConversation(jid: String): MessageEntity?

    @Upsert
    suspend fun upsert(message: MessageEntity)

    @Query("SELECT * FROM messages WHERE stanzaId = :stanzaId LIMIT 1")
    suspend fun findByStanzaId(stanzaId: String): MessageEntity?

    @Query("UPDATE messages SET status = 'SENT', encryption = :encryption WHERE id = :id AND status = 'PENDING'")
    suspend fun markSent(id: String, encryption: MessageEncryption)

    @Query("UPDATE messages SET status = 'FAILED' WHERE id = :id AND status = 'PENDING'")
    suspend fun markFailed(id: String)

    @Query("UPDATE messages SET status = 'FAILED' WHERE outgoing = 1 AND status = 'PENDING'")
    suspend fun markInterruptedSendsFailed()

    @Query("UPDATE messages SET status = 'PENDING' WHERE id = :id AND outgoing = 1 AND status = 'FAILED'")
    suspend fun markPendingForRetry(id: String): Int

    @Query("UPDATE messages SET status = 'PENDING' WHERE id = :id AND outgoing = 1 AND status = 'QUEUED'")
    suspend fun claimQueuedMessage(id: String): Int

    @Query("UPDATE messages SET status = 'FAILED' WHERE id = :id AND outgoing = 1 AND status = 'QUEUED'")
    suspend fun markQueuedFailed(id: String)

    @Query("DELETE FROM messages WHERE id = :id AND outgoing = 1 AND status = 'QUEUED'")
    suspend fun cancelQueuedMessage(id: String): Int

    @Query("UPDATE messages SET status = 'DELIVERED' WHERE stanzaId = :stanzaId AND outgoing = 1 AND status != 'QUEUED'")
    suspend fun markDelivered(stanzaId: String)
}
