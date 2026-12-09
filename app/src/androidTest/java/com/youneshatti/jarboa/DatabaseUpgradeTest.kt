package com.youneshatti.jarboa

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.youneshatti.jarboa.data.local.ConversationEntity
import com.youneshatti.jarboa.data.local.JarboaDatabase
import com.youneshatti.jarboa.data.local.MessageEntity
import com.youneshatti.jarboa.data.message.MessageRepository
import com.youneshatti.jarboa.domain.model.MessageEncryption
import com.youneshatti.jarboa.domain.model.MessageReply
import com.youneshatti.jarboa.domain.model.MessageStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseUpgradeTest {
    @Test
    fun queuedMessageSurvivesReopeningAndCancelStopsAtClaim() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "ci-queue.db"
        val sender = "alice@jarboa.test"
        val recipient = "bob@jarboa.test"
        context.deleteDatabase(name)
        try {
            val original = Room.databaseBuilder(context, JarboaDatabase::class.java, name).build()
            val queued = try {
                val messages = MessageRepository(original)
                val keep = messages.prepareOutgoing(recipient, sender, "Keep this text", queued = true)
                val cancel = messages.prepareOutgoing(recipient, sender, "Cancel this text", queued = true)
                messages.cancelQueuedMessage(cancel)
                assertNull(original.messageDao().findByStanzaId(cancel.id))
                keep
            } finally {
                original.close()
            }
            val reopened = Room.databaseBuilder(context, JarboaDatabase::class.java, name).build()
            try {
                val messages = MessageRepository(reopened)
                messages.markInterruptedSendsFailed()
                assertEquals(queued, messages.firstQueuedMessage(sender))
                assertEquals("Keep this text", reopened.conversationDao().find(recipient)?.latestPreview)
                assertTrue(messages.claimQueuedMessage(queued.id))
                messages.cancelQueuedMessage(queued)
                assertEquals(MessageStatus.PENDING, reopened.messageDao().findByStanzaId(queued.id)?.status)
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test
    fun interruptedSendsKeepTheirPayloadAndCanBeClaimedOnce() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, JarboaDatabase::class.java).build()
        val dao = database.messageDao()
        val jid = "bob@jarboa.test"
        val pending = MessageEntity(
            id = "interrupted", stanzaId = "interrupted", conversationJid = jid, senderJid = "alice@jarboa.test",
            body = "Interrupted reply", timestamp = 1L, outgoing = true, status = MessageStatus.PENDING,
            encryption = MessageEncryption.OMEMO_UNVERIFIED,
            reply = MessageReply("original", jid, "Previous message"),
        )
        try {
            database.conversationDao().upsert(ConversationEntity(jid, "Bob", "", 1L, 0))
            dao.upsert(pending)
            dao.upsert(pending.copy(id = "delivered", stanzaId = "delivered", status = MessageStatus.DELIVERED))

            dao.markInterruptedSendsFailed()
            assertEquals(pending.copy(status = MessageStatus.FAILED), dao.findByStanzaId("interrupted"))
            assertEquals(MessageStatus.DELIVERED, dao.findByStanzaId("delivered")?.status)

            val firstTap = async { dao.markPendingForRetry(pending.id) }
            val secondTap = async { dao.markPendingForRetry(pending.id) }
            assertEquals(listOf(0, 1), awaitAll(firstTap, secondTap).sorted())
            assertEquals(pending, dao.findByStanzaId("interrupted"))
            dao.markDelivered("interrupted")
            dao.markFailed(pending.id)
            assertEquals(MessageStatus.DELIVERED, dao.findByStanzaId("interrupted")?.status)
        } finally {
            database.close()
        }
    }

    @Test
    fun preOmemoHistoryIsPreservedAndNeverRelabeledEncrypted() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "ci-upgrade.db"
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name)
        file.parentFile!!.mkdirs()
        // The v0.1.4/v0.2.10 entity schema, including its keys and indexes.
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            old.execSQL("CREATE TABLE conversations (jid TEXT NOT NULL PRIMARY KEY, displayName TEXT NOT NULL, latestPreview TEXT NOT NULL, latestTimestamp INTEGER NOT NULL, unreadCount INTEGER NOT NULL)")
            old.execSQL("CREATE TABLE messages (id TEXT NOT NULL PRIMARY KEY, stanzaId TEXT, conversationJid TEXT NOT NULL, senderJid TEXT NOT NULL, body TEXT NOT NULL, timestamp INTEGER NOT NULL, outgoing INTEGER NOT NULL, status TEXT NOT NULL, FOREIGN KEY(conversationJid) REFERENCES conversations(jid) ON UPDATE NO ACTION ON DELETE CASCADE)")
            old.execSQL("CREATE INDEX index_messages_conversationJid_timestamp ON messages(conversationJid, timestamp)")
            old.execSQL("CREATE UNIQUE INDEX index_messages_stanzaId ON messages(stanzaId)")
            old.execSQL("INSERT INTO conversations VALUES ('bob@jarboa.test','Bob','Existing message',1,0)")
            old.execSQL("INSERT INTO messages VALUES ('old-id','old-stanza','bob@jarboa.test','alice@jarboa.test','Existing message',1,1,'SENT')")
            old.version = 1
        }
        val upgraded = Room.databaseBuilder(context, JarboaDatabase::class.java, name)
            .addMigrations(JarboaDatabase.MIGRATION_1_2, JarboaDatabase.MIGRATION_2_3, JarboaDatabase.MIGRATION_3_4).build()
        try {
            val message = upgraded.messageDao().findByStanzaId("old-stanza")
            assertNotNull(message)
            assertEquals("Existing message", message!!.body)
            assertEquals(MessageEncryption.LEGACY_PLAINTEXT, message.encryption)
            assertNull(message.reply)
            assertNull(message.queuedAttachmentFileName)
            assertEquals("Bob", upgraded.conversationDao().find("bob@jarboa.test")!!.displayName)
            val reply = MessageReply("old-stanza", "alice@jarboa.test", "Existing message")
            upgraded.messageDao().upsert(
                message.copy(id = "reply-id", stanzaId = "reply-stanza", body = "A reply", reply = reply),
            )
            val stored = upgraded.messageDao().findByStanzaId("reply-stanza")
            assertEquals("A reply", stored?.body)
            assertEquals(reply, stored?.reply)
            assertEquals("Existing message", upgraded.messageDao().findByStanzaId("old-stanza")?.body)
        } finally {
            upgraded.close()
            context.deleteDatabase(name)
        }
    }
}
