package com.youneshatti.jarboa.ui

import com.youneshatti.jarboa.data.channel.ChannelStore
import com.youneshatti.jarboa.data.xmpp.CHANNEL_NAME_LIMIT
import com.youneshatti.jarboa.data.xmpp.CHANNEL_POST_LIMIT
import com.youneshatti.jarboa.data.xmpp.ChannelException
import com.youneshatti.jarboa.data.xmpp.ChannelPubSub
import com.youneshatti.jarboa.domain.model.ChannelAddress
import com.youneshatti.jarboa.domain.model.ChannelFeed
import com.youneshatti.jarboa.domain.model.ChannelPost
import com.youneshatti.jarboa.domain.model.SavedChannel
import com.youneshatti.jarboa.domain.model.newChannelNode
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jivesoftware.smack.XMPPException.XMPPErrorException
import org.jivesoftware.smack.packet.StanzaError.Condition

internal data class ChannelsState(
    val saved: List<SavedChannel> = emptyList(),
    val feed: ChannelFeed? = null,
    val followers: List<String>? = null,
    val postDraft: String = "",
    val working: Boolean = false,
    val error: String? = null,
) {
    val currentFollow: SavedChannel? get() = saved.firstOrNull { it.address == feed?.address }
}

internal class ChannelsController(
    private val store: ChannelStore,
    private val service: ChannelPubSub,
    private val scope: CoroutineScope,
) {
    private val current = MutableStateFlow(ChannelsState(saved = store.load()))
    val state = current.asStateFlow()
    private var operation: Job? = null
    private var pendingPost: Pair<ChannelAddress, ChannelPost>? = null

    fun open(link: String) {
        val address = ChannelAddress.parse(link)
        if (address == null) {
            current.update { it.copy(error = "Enter a Jarboa channel link.") }
            return
        }
        run {
            val feed = service.load(address)
            current.update { previous ->
                val draft = if (previous.feed?.address == address) previous.postDraft else ""
                previous.copy(feed = feed, followers = null, postDraft = draft)
            }
        }
    }

    fun create(title: String) {
        val name = title.trim()
        if (name.isEmpty() || name.length > CHANNEL_NAME_LIMIT) return
        run {
            val feed = service.create(name)
            save(SavedChannel(feed.address, feed.title, created = true))
            current.update { it.copy(feed = feed, followers = null, postDraft = "") }
        }
    }

    fun close() {
        if (!current.value.working) current.update { it.copy(feed = null, followers = null, postDraft = "", error = null) }
    }

    fun dismissError() { current.update { it.copy(error = null) } }

    fun editPost(text: String) { current.update { it.copy(postDraft = text) } }

    fun publish(text: String) {
        val feed = current.value.feed ?: return
        val body = text.trim()
        if (current.value.currentFollow?.created != true || body.isEmpty() || body.length > CHANNEL_POST_LIMIT) return
        run {
            val post = pendingPost?.takeIf { it.first == feed.address && it.second.text == body }?.second
                ?: ChannelPost(UUID.randomUUID().toString(), body, System.currentTimeMillis())
            pendingPost = feed.address to post
            service.publish(feed.address, post)
            pendingPost = null
            val posts = (listOf(post) + feed.posts.filterNot { it.id == post.id }).take(50)
            current.update { it.copy(feed = feed.copy(posts = posts), postDraft = "") }
        }
    }

    fun followPrivately() {
        val feed = current.value.feed ?: return
        run {
            val saved = current.value.currentFollow ?: SavedChannel(feed.address, feed.title)
            hidePublicProfile(saved)
            save(saved.copy(displayName = null, visibilityPending = false))
        }
    }

    fun followVisibly(displayName: String) {
        val feed = current.value.feed ?: return
        val name = displayName.trim()
        if (name.isEmpty() || name.length > CHANNEL_NAME_LIMIT || name.any(Char::isISOControl)) return
        run {
            val saved = current.value.currentFollow ?: SavedChannel(feed.address, feed.title)
            val profile = saved.profileNode ?: newChannelNode("jarboa-profile")
            // Persist the address before issuing a remote write. After an ambiguous timeout,
            // the user can still clear the same profile from this device.
            val pending = saved.copy(profileNode = profile, visibilityPending = true)
            save(pending)
            service.showProfile(feed.address, profile, name)
            save(pending.copy(displayName = name, visibilityPending = false))
        }
    }

    fun unfollow() {
        val saved = current.value.currentFollow ?: return
        if (saved.created) return
        run {
            hidePublicProfile(saved)
            replaceSaved(current.value.saved.filterNot { it.address == saved.address })
        }
    }

    fun loadFollowers() {
        val address = current.value.feed?.address ?: return
        run {
            val followers = service.visibleFollowers(address)
            current.update { it.copy(followers = followers) }
        }
    }

    fun closeFollowers() { current.update { it.copy(followers = null) } }

    suspend fun reset() {
        operation?.cancelAndJoin()
        operation = null
        pendingPost = null
        current.value = ChannelsState()
    }

    private suspend fun hidePublicProfile(saved: SavedChannel) {
        val profile = saved.profileNode ?: return
        if (saved.displayName == null && !saved.visibilityPending) return
        save(saved.copy(visibilityPending = true))
        service.hideProfile(saved.address, profile)
    }

    private suspend fun save(channel: SavedChannel) {
        val channels = current.value.saved
        val index = channels.indexOfFirst { it.address == channel.address }
        replaceSaved(if (index == -1) channels + channel else channels.toMutableList().apply { this[index] = channel })
    }

    private suspend fun replaceSaved(channels: List<SavedChannel>) = withContext(NonCancellable) {
        store.save(channels)
        current.update { it.copy(saved = channels, followers = null) }
    }

    private fun run(block: suspend () -> Unit) {
        if (operation?.isCompleted == false) return
        current.update { it.copy(working = true, error = null) }
        operation = scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = when (error) {
                    is ChannelException -> error.message
                    is XMPPErrorException -> when (error.stanzaError.condition) {
                        Condition.forbidden, Condition.not_authorized -> "This channel service denied the request."
                        Condition.item_not_found -> "This channel or profile could not be found."
                        else -> "The channel service could not complete the request."
                    }
                    else -> "The channel operation could not finish. Check your connection and try again."
                }
                current.update { it.copy(error = message) }
            } finally {
                current.update { it.copy(working = false) }
            }
        }
    }
}
