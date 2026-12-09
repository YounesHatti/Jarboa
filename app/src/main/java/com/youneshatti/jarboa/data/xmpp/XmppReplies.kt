package com.youneshatti.jarboa.data.xmpp

import com.youneshatti.jarboa.data.message.replyQuote
import com.youneshatti.jarboa.domain.model.MessageReply
import com.youneshatti.jarboa.domain.model.isReplyReferenceId
import org.jivesoftware.smack.packet.MessageBuilder
import org.jivesoftware.smack.packet.StandardExtensionElement
import org.jivesoftware.smack.packet.Stanza
import org.jivesoftware.smack.packet.XmlEnvironment
import org.jivesoftware.smack.parsing.StandardExtensionElementProvider
import org.jivesoftware.smack.provider.ExtensionElementProvider
import org.jivesoftware.smack.util.XmlStringBuilder
import org.jivesoftware.smack.xml.XmlPullParser
import org.jivesoftware.smackx.fallback_indication.element.FallbackIndicationElement
import org.jivesoftware.smackx.sid.element.OriginIdElement
import org.jxmpp.jid.impl.JidCreate

internal const val REPLY_NAMESPACE = "urn:xmpp:reply:0"
internal const val FALLBACK_NAMESPACE = "urn:xmpp:fallback:0"

private class ReplyFallback(val element: StandardExtensionElement) : FallbackIndicationElement() {
    override fun toXML(xmlEnvironment: XmlEnvironment?): XmlStringBuilder = element.toXML(xmlEnvironment)
}

// Smack 4.4's provider treats fallback as an empty marker. Keep the XML while returning
// a compatible element for Smack's existing FallbackIndicationManager.
internal class ReplyFallbackProvider : ExtensionElementProvider<FallbackIndicationElement>() {
    override fun parse(
        parser: XmlPullParser,
        initialDepth: Int,
        xmlEnvironment: XmlEnvironment,
    ): FallbackIndicationElement =
        ReplyFallback(StandardExtensionElementProvider.INSTANCE.parse(parser, initialDepth, xmlEnvironment))
}

/** Legacy OMEMO encrypts the body. Keep the human-readable quote inside that body. */
internal fun replyFallbackPrefix(reply: MessageReply?): String =
    reply?.quote?.let { "> ${replyQuote(it)}\n\n" }.orEmpty()

internal fun MessageBuilder.addReplyExtensions(reply: MessageReply, fallbackPrefix: String) {
    require(isReplyReferenceId(reply.targetId))
    val reference = StandardExtensionElement.builder("reply", REPLY_NAMESPACE)
        .addAttribute("id", reply.targetId)
    reply.senderJid?.let { reference.addAttribute("to", it) }
    addExtension(reference.build())
    if (fallbackPrefix.isNotEmpty()) {
        val range = StandardExtensionElement.builder("body", FALLBACK_NAMESPACE)
            .addAttribute("start", "0")
            .addAttribute("end", fallbackPrefix.codePointCount(0, fallbackPrefix.length).toString())
            .build()
        val fallback = StandardExtensionElement.builder("fallback", FALLBACK_NAMESPACE)
            .addAttribute("for", REPLY_NAMESPACE).addElement(range).build()
        addExtension(ReplyFallback(fallback))
    }
}

internal fun Stanza.replyOriginId(): String? =
    getExtensions(OriginIdElement::class.java).singleOrNull()?.id?.takeIf(::isReplyReferenceId)

internal data class DecodedReply(val body: String, val reply: MessageReply? = null)

internal fun Stanza.readReply(body: String, peerJid: String, ownJid: String?): DecodedReply {
    val reference = getExtensions("reply", REPLY_NAMESPACE).singleOrNull() as? StandardExtensionElement
        ?: return DecodedReply(body)
    val targetId = reference.getAttributeValue("id")?.takeIf(::isReplyReferenceId) ?: return DecodedReply(body)
    val sender = reference.getAttributeValue("to")?.let { jid ->
        val bare = runCatching { JidCreate.from(jid).asBareJid().toString() }.getOrNull()
        // References only resolve against the two participants in this direct chat.
        if (bare == null || (bare != peerJid && bare != ownJid)) return DecodedReply(body)
        bare
    }
    val reply = MessageReply(targetId, sender, quote = null)
    val fallback = getExtensions("fallback", FALLBACK_NAMESPACE)
        .filterIsInstance<ReplyFallback>()
        .map(ReplyFallback::element)
        .singleOrNull { it.getAttributeValue("for") == REPLY_NAMESPACE }
    val range = fallback?.getElements("body", FALLBACK_NAMESPACE)?.singleOrNull()
        ?: return DecodedReply(body, reply)
    val end = range.getAttributeValue("end")?.toIntOrNull()
    if (range.getAttributeValue("start") != "0" || end == null || end !in 1..minOf(body.length, 4096)) {
        return DecodedReply(body, reply)
    }
    val endIndex = runCatching { body.offsetByCodePoints(0, end) }.getOrNull()
        ?: return DecodedReply(body, reply)
    val prefix = body.substring(0, endIndex)
    val text = body.substring(endIndex)
    // Treat the outer range as a hint. It may only move a leading quote block into the preview.
    val quoteLines = prefix.trimEnd('\n', '\r').lines()
    if (!prefix.endsWith('\n') || text.isBlank() || quoteLines.any { !it.startsWith('>') }) {
        return DecodedReply(body, reply)
    }
    val quote = quoteLines.joinToString(" ") { it.drop(1).trimStart() }
    return DecodedReply(text, reply.copy(quote = replyQuote(quote)))
}
