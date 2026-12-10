package com.youneshatti.jarboa.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.youneshatti.jarboa.data.xmpp.CHANNEL_NAME_LIMIT
import com.youneshatti.jarboa.data.xmpp.CHANNEL_POST_LIMIT
import com.youneshatti.jarboa.domain.model.SavedChannel
import java.text.DateFormat
import java.util.Date

private enum class ChannelDialog { CREATE, OPEN, FOLLOW, POST }

@Composable
internal fun ChannelsScreen(controller: ChannelsController, busy: Boolean, modifier: Modifier = Modifier) {
    val state by controller.state.collectAsStateWithLifecycle()
    val feed = state.feed
    val saved = state.currentFollow
    val enabled = !busy && !state.working
    val context = LocalContext.current
    var dialog by rememberSaveable { mutableStateOf<ChannelDialog?>(null) }

    BackHandler(feed != null, onBack = controller::close)
    Column(modifier.fillMaxSize()) {
        if (state.working) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (feed == null) {
            Row(Modifier.padding(horizontal = 8.dp)) {
                TextButton(onClick = { dialog = ChannelDialog.OPEN }, enabled = enabled) { Text("Open link") }
                TextButton(onClick = { dialog = ChannelDialog.CREATE }, enabled = enabled) { Text("Create channel") }
            }
            LazyColumn(Modifier.fillMaxSize()) {
                if (state.saved.isEmpty()) item {
                    Text("Follow a public channel from a link or create one to publish announcements.", Modifier.padding(16.dp))
                }
                items(state.saved, key = { it.address.link }) { channel ->
                    Column(
                        Modifier.fillMaxWidth().clickable(enabled = enabled) { controller.open(channel.address.link) }.padding(16.dp),
                    ) {
                        Text(channel.title, fontWeight = FontWeight.Bold)
                        Text(channel.followLabel, style = MaterialTheme.typography.labelMedium)
                    }
                    HorizontalDivider()
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = controller::close, enabled = enabled) { Text("‹ Back") }
                TextButton(onClick = { controller.open(feed.address.link) }, enabled = enabled) { Text("Refresh") }
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Jarboa channel", feed.address.link))
                }) { Text("Copy link") }
            }
            Text(feed.title, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.headlineSmall)
            Text("Public channel", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelMedium)
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { dialog = ChannelDialog.FOLLOW }, enabled = enabled) {
                    Text(if (saved == null) "Follow" else saved.followLabel)
                }
                TextButton(onClick = controller::loadFollowers, enabled = enabled) { Text("Followers") }
                if (saved?.created == true) {
                    Button(onClick = { dialog = ChannelDialog.POST }, enabled = enabled) { Text("Post") }
                }
            }
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (feed.posts.isEmpty()) item { Text("No announcements yet", Modifier.padding(8.dp)) }
                items(feed.posts, key = { it.id }) { post ->
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(post.text, style = MaterialTheme.typography.bodyLarge.forChatContent())
                            val time = remember(post.publishedAt) {
                                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(post.publishedAt))
                            }
                            Text(time, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }

    when (dialog) {
        ChannelDialog.OPEN -> ChannelInputDialog("Open channel", "Channel link", "Open", 320, onDismiss = { dialog = null }) {
            controller.open(it)
            dialog = null
        }
        ChannelDialog.CREATE -> ChannelInputDialog("Create public channel", "Channel name", "Create channel", CHANNEL_NAME_LIMIT, onDismiss = { dialog = null }) {
            controller.create(it)
            dialog = null
        }
        ChannelDialog.POST -> ChannelInputDialog("Public announcement", "Post", "Post publicly", CHANNEL_POST_LIMIT,
            onDismiss = { dialog = null }, initialText = state.postDraft, onTextChange = controller::editPost,
        ) {
            controller.publish(it)
            dialog = null
        }
        ChannelDialog.FOLLOW -> if (feed != null) FollowChannelDialog(saved, onDismiss = { dialog = null }, onSave = { name ->
            if (name == null) controller.followPrivately() else controller.followVisibly(name)
            dialog = null
        }, onUnfollow = { controller.unfollow(); dialog = null })
        null -> Unit
    }

    state.followers?.let { followers ->
        AlertDialog(
            onDismissRequest = controller::closeFollowers,
            title = { Text("Visible followers · ${followers.size}") },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    item { Text("People who chose to appear in this channel’s follower list.") }
                    items(followers) { name -> Text(name, Modifier.padding(vertical = 8.dp)) }
                }
            },
            confirmButton = { TextButton(onClick = controller::closeFollowers) { Text("Done") } },
        )
    }

    state.error?.let { error ->
        AlertDialog(
            onDismissRequest = controller::dismissError,
            title = { Text("Channel update") },
            text = { Text(error) },
            confirmButton = { TextButton(onClick = controller::dismissError) { Text("OK") } },
        )
    }
}

private val SavedChannel.followLabel: String
    get() = when {
        visibilityPending -> "Confirm visibility"
        displayName != null -> "Following visibly"
        else -> "Following privately"
    }

@Composable
private fun ChannelInputDialog(
    title: String,
    label: String,
    action: String,
    limit: Int,
    onDismiss: () -> Unit,
    initialText: String = "",
    onTextChange: (String) -> Unit = {},
    onSubmit: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it.take(limit)
                    onTextChange(text)
                },
                label = { Text(label) },
                singleLine = limit < CHANNEL_POST_LIMIT,
                maxLines = 5,
            )
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(text) }, enabled = text.isNotBlank()) { Text(action) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun FollowChannelDialog(
    saved: SavedChannel?,
    onDismiss: () -> Unit,
    onSave: (String?) -> Unit,
    onUnfollow: () -> Unit,
) {
    var visible by rememberSaveable { mutableStateOf(saved?.displayName != null && !saved.visibilityPending) }
    var name by rememberSaveable { mutableStateOf(saved?.displayName.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Follower visibility") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = !visible, onClick = { visible = false })
                    Text("Follow privately", Modifier.clickable { visible = false })
                }
                Text("The follow is saved on this phone. XMPP services can see requests for the channel’s posts.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = visible, onClick = { visible = true })
                    Text("Follow visibly", Modifier.clickable { visible = true })
                }
                Text("Anyone viewing the follower list can see your display name. The channel’s XMPP service receives your account address and controls whether it shares that address in publisher details.")
                if (visible) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.filterNot(Char::isISOControl).take(CHANNEL_NAME_LIMIT) },
                        label = { Text("Public display name") },
                        singleLine = true,
                    )
                }
                if (saved?.visibilityPending == true) {
                    Text("Your last visibility change is unconfirmed. Choose a setting to try again.")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name.trim().takeIf { visible }) }, enabled = !visible || name.isNotBlank()) {
                Text(if (visible) "Follow visibly" else "Follow privately")
            }
        },
        dismissButton = {
            Row {
                if (saved != null && !saved.created) TextButton(onClick = onUnfollow) { Text("Unfollow") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
