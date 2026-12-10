package com.youneshatti.jarboa.data.xmpp

import com.youneshatti.jarboa.domain.model.ChannelAddress
import com.youneshatti.jarboa.domain.model.ChannelFeed
import com.youneshatti.jarboa.domain.model.ChannelPost
import com.youneshatti.jarboa.domain.model.channelProfilePattern
import java.io.IOException
import org.jivesoftware.smack.XMPPException.XMPPErrorException
import org.jivesoftware.smack.packet.StandardExtensionElement
import org.jivesoftware.smack.packet.StanzaError.Condition
import org.jivesoftware.smackx.disco.ServiceDiscoveryManager
import org.jivesoftware.smackx.pubsub.AccessModel
import org.jivesoftware.smackx.pubsub.Item
import org.jivesoftware.smackx.pubsub.LeafNode
import org.jivesoftware.smackx.pubsub.PayloadItem
import org.jivesoftware.smackx.pubsub.PubSubManager
import org.jivesoftware.smackx.pubsub.PublishModel
import org.jivesoftware.smackx.xdata.packet.DataForm
import org.jxmpp.jid.impl.JidCreate

internal const val CHANNEL_NAMESPACE = "urn:jarboa:channel:1"
internal val channelPayloadElements = listOf("post", "profile", "follower")
internal const val CHANNEL_NAME_LIMIT = 80
internal const val CHANNEL_POST_LIMIT = 4096
private const val FOLLOWER_LIMIT = 100

internal class ChannelException(message: String) : IOException(message)

internal class ChannelPubSub(private val xmpp: SmackXmppClient) {
    suspend fun create(title: String): ChannelFeed = xmpp.withChannelConnection { connection ->
        val service = PubSubManager.getPubSubService(connection)
            ?: throw ChannelException("Your XMPP server did not advertise a public channel service.")
        val manager = PubSubManager.getInstanceFor(connection, service)
        val address = ChannelAddress.create(service.toString())
        manager.createPublicNode(address.followersNode, "Visible followers", PublishModel.open, FOLLOWER_LIMIT)
        try {
            manager.createPublicNode(address.node, title, PublishModel.publishers, 100)
        } catch (error: Exception) {
            runCatching { manager.deleteNode(address.followersNode) }
            throw error
        }
        ChannelFeed(address, title, emptyList())
    }

    suspend fun load(address: ChannelAddress): ChannelFeed = xmpp.withChannelConnection { connection ->
        val service = JidCreate.domainBareFrom(address.service)
        val manager = PubSubManager.getInstanceFor(connection, service)
        val info = ServiceDiscoveryManager.getInstanceFor(connection).discoverInfo(service, address.node)
        val metadataTitle = info.getExtensions(DataForm::class.java).firstNotNullOfOrNull {
            it.getField("pubsub#title")?.firstValue
        }
        val title = (metadataTitle ?: info.identities.firstOrNull { it.category == "pubsub" }?.name)
            ?.toString()?.take(CHANNEL_NAME_LIMIT)?.takeIf(String::isNotBlank) ?: "Public channel"
        val posts = manager.getLeafNode(address.node).getItems<Item>(50).mapNotNull { item ->
            val payload = item.channelPayload("post") ?: return@mapNotNull null
            val body = payload.text?.takeIf { it.isNotBlank() && it.length <= CHANNEL_POST_LIMIT }
                ?: return@mapNotNull null
            val timestamp = payload.getAttributeValue("time")?.toLongOrNull() ?: return@mapNotNull null
            val id = item.id ?: return@mapNotNull null
            ChannelPost(id, body, timestamp)
        }.sortedByDescending(ChannelPost::publishedAt)
        ChannelFeed(address, title, posts)
    }

    suspend fun publish(address: ChannelAddress, post: ChannelPost) = xmpp.withChannelConnection { connection ->
        val manager = PubSubManager.getInstanceFor(connection, JidCreate.domainBareFrom(address.service))
        val payload = StandardExtensionElement.builder("post", CHANNEL_NAMESPACE)
            .addAttribute("time", post.publishedAt.toString())
            .setText(post.text)
            .build()
        manager.getLeafNode(address.node).publish(PayloadItem(post.id, payload))
    }

    suspend fun showProfile(address: ChannelAddress, profile: String, name: String) =
        xmpp.withChannelConnection { connection ->
            require(channelProfilePattern.matches(profile))
            val manager = PubSubManager.getInstanceFor(connection, JidCreate.domainBareFrom(address.service))
            // The open directory carries references. Each display name lives in a separate
            // publisher-only node that its author can update or clear.
            val profileNode = try {
                manager.createPublicNode(profile, "Follower profile", PublishModel.publishers, 1)
            } catch (error: XMPPErrorException) {
                if (error.stanzaError.condition != Condition.conflict) throw error
                manager.getLeafNode(profile).also { it.nodeConfiguration }
            }
            val pointer = StandardExtensionElement.builder("follower", CHANNEL_NAMESPACE).build()
            manager.getLeafNode(address.followersNode).publish(PayloadItem(profile, pointer))
            profileNode.writeProfile(address, name)
        }

    suspend fun hideProfile(address: ChannelAddress, profile: String) = xmpp.withChannelConnection { connection ->
        require(channelProfilePattern.matches(profile))
        val manager = PubSubManager.getInstanceFor(connection, JidCreate.domainBareFrom(address.service))
        try {
            manager.getLeafNode(profile).writeProfile(address, name = null)
        } catch (error: XMPPErrorException) {
            if (error.stanzaError.condition != Condition.item_not_found) throw error
        }
    }

    suspend fun visibleFollowers(address: ChannelAddress): List<String> = xmpp.withChannelConnection(60_000) { connection ->
        val manager = PubSubManager.getInstanceFor(connection, JidCreate.domainBareFrom(address.service))
        val pointers = manager.getLeafNode(address.followersNode).getItems<Item>(FOLLOWER_LIMIT)
        pointers.distinctBy(Item::getId).mapNotNull { item ->
            val id = item.id?.takeIf(channelProfilePattern::matches) ?: return@mapNotNull null
            if (item.channelPayload("follower") == null) return@mapNotNull null
            val profile = try {
                manager.getLeafNode(id).getItems<Item>(listOf("profile")).singleOrNull()?.channelPayload("profile")
            } catch (error: XMPPErrorException) {
                when (error.stanzaError.condition) {
                    Condition.item_not_found, Condition.forbidden, Condition.not_authorized -> null
                    else -> throw error
                }
            }
            profile?.takeIf { it.getAttributeValue("channel") == address.node }
                ?.text?.takeIf { it.isNotBlank() && it.length <= CHANNEL_NAME_LIMIT }
        }
    }

    private fun PubSubManager.createPublicNode(id: String, title: String, model: PublishModel, limit: Int): LeafNode {
        val form = defaultConfiguration.fillableForm.apply {
            setTitle(title)
            setAccessModel(AccessModel.open)
            setPublishModel(model)
            setPersistentItems(true)
            setMaxItems(limit)
        }
        return createNode(id, form) as LeafNode
    }

    private fun LeafNode.writeProfile(address: ChannelAddress, name: String?) {
        val payload = StandardExtensionElement.builder("profile", CHANNEL_NAMESPACE)
            .addAttribute("channel", address.node)
            .setText(name.orEmpty())
            .build()
        publish(PayloadItem("profile", payload))
    }

    private fun Item.channelPayload(element: String): StandardExtensionElement? =
        ((this as? PayloadItem<*>)?.payload as? StandardExtensionElement)?.takeIf {
            it.elementName == element && it.namespace == CHANNEL_NAMESPACE
        }
}
