package com.youneshatti.jarboa.domain.model

import java.util.UUID

internal data class ChannelAddress(val service: String, val node: String) {
    val link: String get() = "xmpp:$service?;node=$node"
    val followersNode: String get() = "$node-followers"

    companion object {
        private const val LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
        private val linkPattern = Regex("xmpp:($LABEL(?:\\.$LABEL)*)\\?;node=(jarboa-channel-[a-f0-9]{32})")

        fun parse(link: String): ChannelAddress? {
            val (service, node) = linkPattern.matchEntire(link.trim())?.destructured ?: return null
            return if (service.length <= 253) ChannelAddress(service, node) else null
        }

        fun create(service: String): ChannelAddress = ChannelAddress(service, newChannelNode("jarboa-channel"))
    }
}

internal fun newChannelNode(prefix: String): String = "$prefix-${UUID.randomUUID().toString().replace("-", "")}"

internal val channelProfilePattern = Regex("jarboa-profile-[a-f0-9]{32}")

internal data class ChannelPost(val id: String, val text: String, val publishedAt: Long)

internal data class ChannelFeed(val address: ChannelAddress, val title: String, val posts: List<ChannelPost>)

internal data class SavedChannel(
    val address: ChannelAddress,
    val title: String,
    val created: Boolean = false,
    val profileNode: String? = null,
    val displayName: String? = null,
    val visibilityPending: Boolean = false,
)
