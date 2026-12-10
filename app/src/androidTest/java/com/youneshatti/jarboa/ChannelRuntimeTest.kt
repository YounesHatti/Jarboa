package com.youneshatti.jarboa

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.youneshatti.jarboa.data.channel.ChannelStore
import com.youneshatti.jarboa.data.security.OmemoTrustStore
import com.youneshatti.jarboa.data.xmpp.ChannelPubSub
import com.youneshatti.jarboa.data.xmpp.SmackXmppClient
import com.youneshatti.jarboa.domain.model.AccountConfig
import com.youneshatti.jarboa.domain.model.ChannelPost
import com.youneshatti.jarboa.ui.ChannelsController
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jivesoftware.smack.XMPPException.XMPPErrorException
import org.jivesoftware.smack.packet.StanzaError.Condition
import org.jivesoftware.smackx.pubsub.PubSubManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.jxmpp.jid.impl.JidCreate

@RunWith(AndroidJUnit4::class)
class ChannelRuntimeTest {
    @Test
    fun publicAnnouncementsAndExplicitFollowerVisibility(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun client() = SmackXmppClient(OmemoTrustStore(context), File(context.noBackupFilesDir, "omemo"))
        val author = client()
        val follower = client()
        val reader = client()
        val store = ChannelStore(context)
        val channels = ChannelsController(store, ChannelPubSub(follower), this)
        try {
            author.connect(AccountConfig("channel-author@jarboa.test", "10.0.2.2"), "ci-channel-author-password".toCharArray())
            follower.connect(AccountConfig("channel-follower@jarboa.test", "10.0.2.2"), "ci-channel-follower-password".toCharArray())
            reader.connect(AccountConfig("channel-reader@jarboa.test", "10.0.2.2"), "ci-channel-reader-password".toCharArray())
            val publisher = ChannelPubSub(author)
            val observer = ChannelPubSub(reader)
            val channel = publisher.create("Jarboa announcements fixture")
            val post = ChannelPost("test-announcement", "One public test announcement", System.currentTimeMillis())
            publisher.publish(channel.address, post)
            publisher.publish(channel.address, post)
            assertEquals(channel.copy(posts = listOf(post)), observer.load(channel.address))
            val writeFailure = runCatching { observer.publish(channel.address, post.copy(text = "Unauthorized edit")) }.exceptionOrNull()
            assertEquals(Condition.forbidden, (writeFailure as? XMPPErrorException)?.stanzaError?.condition)

            channels.open(channel.address.link)
            val opened = withTimeout(35_000) { channels.state.first { !it.working } }
            assertNull(opened.error)
            assertEquals(channel.address, opened.feed?.address)
            channels.followPrivately()
            val privateState = withTimeout(15_000) { channels.state.first { !it.working } }
            assertNull(privateState.error)
            val privateFollow = checkNotNull(privateState.currentFollow)
            assertNull(privateFollow.profileNode)
            assertEquals(listOf(privateFollow), ChannelStore(context).load())
            assertTrue(observer.visibleFollowers(channel.address).isEmpty())
            author.withChannelConnection { connection ->
                val manager = PubSubManager.getInstanceFor(connection, JidCreate.domainBareFrom(channel.address.service))
                assertTrue(manager.getLeafNode(channel.address.node).subscriptionsAsOwner.isEmpty())
            }

            channels.followVisibly("Visible fixture name")
            val visibleState = withTimeout(35_000) { channels.state.first { !it.working } }
            assertNull(visibleState.error)
            val visible = checkNotNull(visibleState.currentFollow)
            assertEquals("Visible fixture name", visible.displayName)
            assertEquals(listOf("Visible fixture name"), observer.visibleFollowers(channel.address))
            val hideFailure = runCatching { observer.hideProfile(channel.address, checkNotNull(visible.profileNode)) }.exceptionOrNull()
            assertEquals(Condition.forbidden, (hideFailure as? XMPPErrorException)?.stanzaError?.condition)

            channels.followPrivately()
            val hiddenState = withTimeout(35_000) { channels.state.first { !it.working } }
            assertNull(hiddenState.error)
            assertEquals(false, hiddenState.currentFollow?.visibilityPending)
            assertTrue(observer.visibleFollowers(channel.address).isEmpty())
            assertNull(ChannelStore(context).load().single().displayName)
            assertEquals(listOf(post), observer.load(channel.address).posts)
        } finally {
            channels.reset()
            store.clear()
            reader.disconnect()
            follower.disconnect()
            author.disconnect()
        }
    }
}
