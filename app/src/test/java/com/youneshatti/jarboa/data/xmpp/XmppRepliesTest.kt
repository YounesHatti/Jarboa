package com.youneshatti.jarboa.data.xmpp

import com.youneshatti.jarboa.data.attachment.EncryptedAttachment
import com.youneshatti.jarboa.data.message.replyQuote
import com.youneshatti.jarboa.domain.model.MessageReply
import org.jivesoftware.smack.packet.StanzaBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class XmppRepliesTest {
    private val original = MessageReply("original", "alice@jarboa.test", "مرحبا 👋")

    @Test
    fun quoteIsInTheEncryptedBodyInputAndUnicodeOffsetsRecoverTheReply() {
        val prefix = replyFallbackPrefix(original)
        val stanza = StanzaBuilder.buildMessage("reply").apply { addReplyExtensions(original, prefix) }.build()
        val decryptedBody = prefix + "Hello!"

        assertEquals("> مرحبا 👋\n\nHello!", decryptedBody)
        assertNull(stanza.body)
        assertFalse(stanza.toXML().toString().contains(original.quote!!))
        assertEquals(
            DecodedReply("Hello!", original),
            stanza.readReply(decryptedBody, "bob@jarboa.test", "alice@jarboa.test"),
        )
    }

    @Test
    fun outerMetadataCannotRemoveAnOrdinaryBodyOrPointOutsideTheConversation() {
        val ordinaryBody = "An ordinary message\nMore text"
        val stanza = StanzaBuilder.buildMessage("reply").apply {
            addReplyExtensions(original, "An ordinary message\n")
        }.build()
        assertEquals(
            DecodedReply(ordinaryBody, original.copy(quote = null)),
            stanza.readReply(ordinaryBody, "bob@jarboa.test", "alice@jarboa.test"),
        )
        val protectedBody = replyFallbackPrefix(original) + "Hello!"
        assertEquals(
            DecodedReply(protectedBody),
            stanza.readReply(protectedBody, "bob@jarboa.test", "charlie@jarboa.test"),
        )
    }

    @Test
    fun attachmentQuoteContainsNoDownloadUrlOrKey() {
        val photo = EncryptedAttachment.create("https://upload.jarboa.test/private.jpg").body
        val file = EncryptedAttachment.create("https://upload.jarboa.test/private.pdf").body
        val voice = EncryptedAttachment.create("https://upload.jarboa.test/private.m4a").body
        assertEquals("Photo", replyQuote(photo))
        assertEquals("Voice note", replyQuote(voice))
        assertEquals("Attachment", replyQuote(file))
        assertEquals("> Attachment\n\n", replyFallbackPrefix(original.copy(quote = "File $file")))
    }
}
