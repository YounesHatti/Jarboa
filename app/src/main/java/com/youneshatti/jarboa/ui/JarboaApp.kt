package com.youneshatti.jarboa.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.youneshatti.jarboa.BuildConfig
import com.youneshatti.jarboa.MainViewModel
import com.youneshatti.jarboa.ComposerDraft
import com.youneshatti.jarboa.R
import com.youneshatti.jarboa.data.message.replyQuote
import com.youneshatti.jarboa.domain.model.Conversation
import com.youneshatti.jarboa.domain.model.ContactSubscriptionState
import com.youneshatti.jarboa.domain.model.DirectMessage
import com.youneshatti.jarboa.domain.model.MessageEncryption
import com.youneshatti.jarboa.domain.model.MessageStatus
import com.youneshatti.jarboa.domain.model.OmemoContactSecurity
import com.youneshatti.jarboa.domain.model.OmemoContactStatus
import com.youneshatti.jarboa.domain.model.OmemoDeviceInfo
import com.youneshatti.jarboa.domain.model.OmemoSessionStatus
import com.youneshatti.jarboa.domain.model.OmemoTrustLevel
import com.youneshatti.jarboa.domain.model.XmppConnectionState
import com.youneshatti.jarboa.domain.model.XmppContact
import com.youneshatti.jarboa.domain.validation.JidValidationResult
import com.youneshatti.jarboa.domain.validation.XmppAddressValidator
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

@Composable
fun JarboaApp(viewModel: MainViewModel) {
    val signedIn by viewModel.signedIn.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        if (signedIn) {
            HomeScreen(viewModel = viewModel, busy = busy)
        } else {
            SignInScreen(busy = busy, onSignIn = viewModel::signIn, viewModel = viewModel)
        }
    }

    error?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::dismissError,
            title = { Text("Jarboa could not complete that action") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = viewModel::dismissError) { Text("OK") } },
        )
    }
}

@Composable
private fun SignInScreen(
    busy: Boolean,
    onSignIn: (String, String, String, String) -> Unit,
    viewModel: MainViewModel,
) {
    var jid by rememberSaveable { mutableStateOf("") }
    // Passwords must not enter Android's saved-instance-state Bundle.
    var password by remember { mutableStateOf("") }
    var showServerSettings by rememberSaveable { mutableStateOf(false) }
    var serverHost by rememberSaveable { mutableStateOf("") }
    var serverPort by rememberSaveable { mutableStateOf("5222") }

    LazyColumn(
        modifier = Modifier.fillMaxSize()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        item {
            JarboaMark()
            Spacer(Modifier.height(28.dp))
            Text("JARBOA", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
            Text(
                "A focused XMPP messenger for Android and GrapheneOS.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(32.dp))
            OutlinedTextField(
                value = jid,
                onValueChange = { jid = it },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                singleLine = true,
                label = { Text("XMPP address") },
                placeholder = { Text("name@example.org") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                singleLine = true,
                label = { Text("Password") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = { onSignIn(jid, password, serverHost, serverPort) },
                ),
            )
            TextButton(
                onClick = { showServerSettings = !showServerSettings },
                enabled = !busy,
                modifier = Modifier.padding(top = 4.dp),
            ) {
                Text(if (showServerSettings) "Hide server settings" else "Custom server settings")
            }
            if (showServerSettings) {
                OutlinedTextField(
                    value = serverHost,
                    onValueChange = { serverHost = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true,
                    label = { Text("Host override (optional)") },
                    placeholder = { Text("xmpp.example.org") },
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = serverPort,
                    onValueChange = { serverPort = it.filter(Char::isDigit).take(5) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true,
                    label = { Text("Port") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { onSignIn(jid, password, serverHost, serverPort) },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                enabled = !busy,
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                } else {
                    Text("Connect securely")
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "TLS certificate validation is required. Sending stays blocked until OMEMO is ready.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ConnectionReport(viewModel)
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun JarboaMark() {
    Image(
        painter = painterResource(R.drawable.ic_jarboa_artwork),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier.width(180.dp).aspectRatio(1009f / 748f),
    )
}

private enum class HomeTab(val title: String, val glyph: String) {
    CHATS("Chats", "●"),
    CHANNELS("Channels", "≋"),
    CONTACTS("Contacts", "◇"),
    SETTINGS("Settings", "≡"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(viewModel: MainViewModel, busy: Boolean) {
    var tabName by rememberSaveable { mutableStateOf(HomeTab.CHATS.name) }
    var showNewChat by rememberSaveable { mutableStateOf(false) }
    val tab = HomeTab.valueOf(tabName)
    val selectedConversation by viewModel.selectedConversation.collectAsStateWithLifecycle()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val conversationStateHolder = rememberSaveableStateHolder()

    if (selectedConversation != null) {
        val jid = selectedConversation!!
        conversationStateHolder.SaveableStateProvider(jid) {
            ConversationScreen(
                jid = jid,
                viewModel = viewModel,
                connectionState = connectionState,
                busy = busy,
            )
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(tab.title, fontWeight = FontWeight.Bold)
                        ConnectionLabel(connectionState)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
            )
        },
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF0D0D0D)) {
                HomeTab.entries.forEach { item ->
                    NavigationBarItem(
                        selected = item == tab,
                        onClick = { tabName = item.name },
                        icon = { Text(item.glyph, fontWeight = FontWeight.Black) },
                        label = { Text(item.title) },
                    )
                }
            }
        },
        floatingActionButton = {
            if (tab == HomeTab.CHATS || tab == HomeTab.CONTACTS) {
                FloatingActionButton(onClick = { showNewChat = true }) { Text("+", style = MaterialTheme.typography.headlineSmall) }
            }
        },
        containerColor = Color.Black,
    ) { padding ->
        when (tab) {
            HomeTab.CHATS -> ChatsScreen(
                conversations = conversations,
                onConversation = viewModel::openConversation,
                onNewChat = { showNewChat = true },
                modifier = Modifier.padding(padding),
            )
            HomeTab.CONTACTS -> ContactsScreen(
                contacts = contacts,
                onContact = viewModel::openConversation,
                onAddContact = { showNewChat = true },
                modifier = Modifier.padding(padding),
            )
            HomeTab.CHANNELS -> ChannelsScreen(viewModel.channels, busy, Modifier.padding(padding))
            HomeTab.SETTINGS -> SettingsScreen(
                viewModel = viewModel,
                state = connectionState,
                busy = busy,
                modifier = Modifier.padding(padding),
            )
        }
    }

    if (showNewChat) {
        NewChatDialog(
            onDismiss = { showNewChat = false },
            onOpen = { jid ->
                viewModel.openConversation(jid)
                showNewChat = false
            },
        )
    }
}

@Composable
private fun ConnectionLabel(state: XmppConnectionState) {
    val label = when (state) {
        is XmppConnectionState.Connected -> "Connected · ${state.boundJid}"
        XmppConnectionState.Connecting -> "Connecting"
        XmppConnectionState.Authenticating -> "Authenticating"
        is XmppConnectionState.Reconnecting -> "Reconnecting in ${state.secondsUntilRetry}s"
        is XmppConnectionState.Failed -> "Connection needs attention"
        XmppConnectionState.Disconnected -> "Offline"
        XmppConnectionState.SignedOut -> "Signed out"
    }
    val color = if (state is XmppConnectionState.Connected) Color(0xFFB9F6CA) else MaterialTheme.colorScheme.onSurfaceVariant
    Text(label, color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun ChatsScreen(
    conversations: List<Conversation>,
    onConversation: (String) -> Unit,
    onNewChat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (conversations.isEmpty()) {
        PhasePlaceholder(
            title = "No conversations yet",
            detail = "Start a direct chat with a full XMPP address.",
            actionLabel = "New chat",
            onAction = onNewChat,
            modifier = modifier,
        )
        return
    }
    LazyColumn(modifier = modifier.fillMaxSize()) {
        items(conversations, key = Conversation::jid) { conversation ->
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onConversation(conversation.jid) }.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(conversation.displayName.take(1).uppercase(), fontWeight = FontWeight.Black)
                }
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(conversation.displayName, fontWeight = FontWeight.Bold, maxLines = 1)
                        Text(formatListTime(conversation.latestTimestamp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        conversation.latestPreview,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (conversation.unreadCount > 0) {
                    Spacer(Modifier.width(10.dp))
                    Surface(shape = CircleShape, color = Color.White, contentColor = Color.Black) {
                        Text(conversation.unreadCount.coerceAtMost(99).toString(), modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        }
    }
}

@Composable
private fun ContactsScreen(
    contacts: List<XmppContact>,
    onContact: (String) -> Unit,
    onAddContact: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (contacts.isEmpty()) {
        PhasePlaceholder(
            title = "No contacts yet",
            detail = "Add a full XMPP address. Jarboa will request a mutual contact subscription for better OMEMO interoperability.",
            actionLabel = "Add contact",
            onAction = onAddContact,
            modifier = modifier,
        )
        return
    }
    LazyColumn(modifier = modifier.fillMaxSize()) {
        items(contacts, key = XmppContact::jid) { contact ->
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onContact(contact.jid) }.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(contact.displayName.take(1).uppercase(), fontWeight = FontWeight.Black)
                }
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(contact.displayName, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(
                        contact.jid,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        contact.subscriptionState.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = contact.subscriptionState.color,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        }
    }
}

private val ContactSubscriptionState.label: String
    get() = when (this) {
        ContactSubscriptionState.MUTUAL -> "Mutual contact"
        ContactSubscriptionState.REQUEST_SENT -> "Contact request sent"
        ContactSubscriptionState.ONE_WAY -> "One-way contact · waiting for mutual approval"
        ContactSubscriptionState.ADDED -> "Added · waiting for approval"
    }

private val ContactSubscriptionState.color: Color
    @Composable get() = if (this == ContactSubscriptionState.MUTUAL) {
        Color(0xFFB9F6CA)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationScreen(
    jid: String,
    viewModel: MainViewModel,
    connectionState: XmppConnectionState,
    busy: Boolean,
) {
    val messageFlow = remember(viewModel, jid) { viewModel.messages(jid) }
    val messages by messageFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val contactSecurity by viewModel.contactSecurity.collectAsStateWithLifecycle()
    val omemoState by viewModel.omemoState.collectAsStateWithLifecycle()
    val composerDrafts by viewModel.composerDrafts.collectAsStateWithLifecycle()
    val draft = composerDrafts[jid] ?: ComposerDraft()
    val replyToId = draft.replyToId
    val attachmentDraft by viewModel.attachmentDraft.collectAsStateWithLifecycle()
    val attachmentForChat = attachmentDraft?.takeIf { it.jid == jid }
    val voiceRecording by viewModel.voiceRecording.collectAsStateWithLifecycle()
    val recordingForChat = voiceRecording?.takeIf { it.jid == jid }
    val listState = rememberLazyListState()
    var jumpToId by remember(jid) { mutableStateOf<String?>(null) }
    var showSecurityDetails by rememberSaveable(jid) { mutableStateOf(false) }
    var keepAtLatest by rememberSaveable(jid) { mutableStateOf(true) }
    var previousMessageCount by rememberSaveable(jid) { mutableStateOf(0) }
    var automaticScroll by remember { mutableStateOf(false) }
    val security = contactSecurity?.takeIf { it.jid == jid } ?: OmemoContactSecurity.checking(jid)
    val canSend = !busy && security.canSend && connectionState is XmppConnectionState.Connected &&
        omemoState.status == OmemoSessionStatus.READY
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val replyTargets = remember(messages) { messages.filter(DirectMessage::canReplyTo).groupBy(DirectMessage::replyReferenceId) }
    val replyingTo = replyToId?.let { id -> messages.firstOrNull { it.id == id && it.canReplyTo } }
    val canSendDraft = !busy && draft.canSubmit(attachmentForChat, replyingTo?.id)

    fun sendDraft() {
        if (!canSendDraft) return
        viewModel.sendDraft(jid, replyingTo)
    }

    BackHandler(onBack = viewModel::closeConversation)

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to listState.canScrollForward }
            .collectLatest { (scrolling, canScrollForward) ->
                if (scrolling && !automaticScroll) keepAtLatest = !canScrollForward
            }
    }

    LaunchedEffect(messages.lastOrNull()?.id) {
        val latest = messages.lastOrNull() ?: return@LaunchedEffect
        val firstLoad = previousMessageCount == 0
        val sentByMe = messages.size > previousMessageCount && latest.outgoing
        if (firstLoad || keepAtLatest || sentByMe) {
            automaticScroll = true
            try {
                if (firstLoad) {
                    listState.scrollToItem(messages.lastIndex)
                } else {
                    listState.animateScrollToItem(messages.lastIndex)
                }
            } finally {
                automaticScroll = false
            }
            keepAtLatest = true
        }
        previousMessageCount = messages.size
        viewModel.markConversationRead(jid)
    }

    LaunchedEffect(imeBottom) {
        if (imeBottom > 0 && keepAtLatest && messages.isNotEmpty()) {
            automaticScroll = true
            try {
                listState.scrollToItem(messages.lastIndex)
            } finally {
                automaticScroll = false
            }
        }
    }

    LaunchedEffect(jumpToId) {
        val id = jumpToId ?: return@LaunchedEffect
        try {
            val index = messages.indexOfFirst { it.id == id }
            if (index >= 0) {
                keepAtLatest = false
                listState.animateScrollToItem(index)
                delay(900)
            }
        } finally {
            if (jumpToId == id) jumpToId = null
        }
    }

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                navigationIcon = { TextButton(onClick = viewModel::closeConversation) { Text("‹ Back") } },
                title = {
                    Column {
                        Text(jid.substringBefore('@'), fontWeight = FontWeight.Bold)
                        Text(jid, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
            )
        },
        bottomBar = {
            Column {
                if (recordingForChat != null) {
                    VoiceRecordingBar(recordingForChat, viewModel::finishVoiceNote, Modifier.navigationBarsPadding())
                    return@Column
                }
                val canAttach = !busy && !draft.saving && replyToId == null && voiceRecording == null
                attachmentDraft?.let { AttachmentDraftCard(jid, viewModel, it) }
                if (replyToId != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ReplyPreview(
                            author = replyingTo?.let { "Replying to ${it.replyAuthor}" } ?: "Reply",
                            quote = replyingTo?.let { replyQuote(it.body) } ?: "Original message unavailable",
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            enabled = !busy && !draft.saving,
                            onClick = { viewModel.editComposerDraft(jid) { it.copy(replyToId = null) } },
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Cancel reply")
                        }
                    }
                }
                if (draft.needsRetry && attachmentForChat == null) {
                    Text(
                        "Couldn’t save the message. Your draft is still here.",
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(12.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    AttachButton(jid, viewModel, canAttach)
                    OutlinedTextField(
                        value = draft.text,
                        textStyle = MaterialTheme.typography.bodyLarge.forChatContent(),
                        onValueChange = { text ->
                            viewModel.editComposerDraft(jid) { it.copy(text = text.take(4096), needsRetry = false) }
                        },
                        modifier = Modifier.weight(1f).focusRequester(focusRequester),
                        enabled = !busy,
                        readOnly = draft.saving,
                        label = if (attachmentForChat != null) ({ Text("Caption (optional)") }) else null,
                        placeholder = { if (attachmentForChat == null) Text("Message") },
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { sendDraft() }),
                    )
                    Spacer(Modifier.width(10.dp))
                    if (draft.text.isEmpty() && replyToId == null && attachmentForChat == null) {
                        VoiceRecordButton(
                            enabled = !busy && voiceRecording == null && attachmentDraft == null,
                            onStart = {
                                focus.clearFocus()
                                keyboard?.hide()
                                viewModel.startVoiceNote(jid)
                            },
                            onPermissionDenied = viewModel::microphonePermissionDenied,
                        )
                    } else {
                        Button(
                            onClick = ::sendDraft,
                            enabled = canSendDraft,
                            modifier = Modifier.height(56.dp),
                        ) { Text(if (draft.needsRetry) "Retry" else "Send") }
                    }
                }
            }
        },
        containerColor = Color.Black,
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            OmemoSecurityBanner(
                security = security,
                connected = connectionState is XmppConnectionState.Connected,
                onClick = { showSecurityDetails = true },
            )
            if (messages.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Start the conversation", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(messages, key = DirectMessage::id) { message ->
                        val original = message.reply?.let { reply ->
                            replyTargets[reply.targetId]?.singleOrNull {
                                it.id != message.id && (reply.senderJid == null || reply.senderJid == it.senderJid)
                            }
                        }
                        MessageBubble(
                            message = message,
                            canRetry = canSend,
                            onRetry = viewModel::retryMessage,
                            canCancel = !busy,
                            onCancel = viewModel::cancelQueuedMessage,
                            original = original,
                            highlighted = jumpToId == message.id,
                            onJump = { jumpToId = it },
                            onReply = if (recordingForChat == null && attachmentForChat == null && !busy && !draft.saving) {
                                {
                                    viewModel.editComposerDraft(jid) { it.copy(replyToId = message.id) }
                                    focusRequester.requestFocus()
                                    keyboard?.show()
                                }
                            } else null,
                            viewModel = viewModel,
                        )
                    }
                }
            }
        }
    }

    if (showSecurityDetails) {
        OmemoSecurityDialog(
            security = security,
            onDismiss = { showSecurityDetails = false },
            onRefresh = { viewModel.refreshContactSecurity(jid) },
            onTrust = { device, trust ->
                viewModel.setDeviceTrust(jid, device.deviceId, device.fingerprint, trust)
            },
        )
    }
}

@Composable
private fun OmemoSecurityBanner(security: OmemoContactSecurity, connected: Boolean, onClick: () -> Unit) {
    val (label, colors) = when {
        !connected ->
            "DISCONNECTED" to (Color(0xFF2A2418) to Color(0xFFFFE0A3))
        security.status == OmemoContactStatus.CHECKING ->
            "OMEMO · CHECKING DEVICES" to (Color(0xFF1E1E1E) to Color.White)
        security.hasChangedIdentity ->
            "OMEMO · KEY CHANGED · SENDING BLOCKED" to (Color(0xFF3A1515) to Color(0xFFFFB4AB))
        security.status == OmemoContactStatus.UNAVAILABLE ->
            "OMEMO UNAVAILABLE · SENDING BLOCKED" to (Color(0xFF2A2418) to Color(0xFFFFE0A3))
        security.usableDevices.isEmpty() ->
            "OMEMO · NO TRUSTED DEVICES · SENDING BLOCKED" to (Color(0xFF2A2418) to Color(0xFFFFE0A3))
        security.allUsableDevicesVerified ->
            "OMEMO · VERIFIED" to (Color(0xFF102319) to Color(0xFFB9F6CA))
        else ->
            "OMEMO · ENCRYPTED · DEVICES UNVERIFIED" to (Color(0xFF1E1E1E) to Color.White)
    }
    Surface(
        color = colors.first,
        contentColor = colors.second,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun OmemoSecurityDialog(
    security: OmemoContactSecurity,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onTrust: (OmemoDeviceInfo, OmemoTrustLevel) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("OMEMO devices") },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item {
                    Text(
                        security.detail ?: "Compare fingerprints with your contact using another trusted channel.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(security.devices, key = OmemoDeviceInfo::deviceId) { device ->
                    Column {
                        Text("Device ${device.deviceId} · ${device.trust.label}", fontWeight = FontWeight.Bold)
                        Text(
                            device.fingerprint.blocksOfEight(),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (device.trust == OmemoTrustLevel.CHANGED && device.previousFingerprint != null) {
                            Spacer(Modifier.height(5.dp))
                            Text(
                                "Previous: ${device.previousFingerprint.blocksOfEight()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFFFB4AB),
                            )
                        }
                        Row {
                            TextButton(
                                onClick = { onTrust(device, OmemoTrustLevel.VERIFIED) },
                                enabled = device.trust != OmemoTrustLevel.VERIFIED,
                            ) { Text(if (device.trust == OmemoTrustLevel.CHANGED) "Trust new key" else "Mark verified") }
                            TextButton(
                                onClick = { onTrust(device, OmemoTrustLevel.REJECTED) },
                                enabled = device.trust != OmemoTrustLevel.REJECTED,
                            ) { Text("Distrust") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = { TextButton(onClick = onRefresh) { Text("Refresh") } },
    )
}

@Composable
private fun MessageBubble(
    message: DirectMessage,
    canRetry: Boolean,
    onRetry: (DirectMessage) -> Unit,
    canCancel: Boolean,
    onCancel: (DirectMessage) -> Unit,
    original: DirectMessage?,
    highlighted: Boolean,
    onJump: (String) -> Unit,
    onReply: (() -> Unit)?,
    viewModel: MainViewModel,
) {
    val isAttachment = message.queuedAttachmentFileName != null || message.body.startsWith("aesgcm:", ignoreCase = true)
    val bubbleAlignment = if (message.outgoing) Alignment.CenterEnd else Alignment.CenterStart
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.outgoing) Arrangement.End else Arrangement.Start,
    ) {
        Box(Modifier.fillMaxWidth(0.82f), contentAlignment = bubbleAlignment) {
            ReplyableMessage(onReply?.takeIf { message.canReplyTo }) { onLongPress ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (message.outgoing) Color.White else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = if (message.outgoing) Color.Black else Color.White,
                    border = if (highlighted) BorderStroke(2.dp, Color.Gray) else null,
                ) {
                    Column(modifier = if (isAttachment) Modifier else Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        message.reply?.let { reply ->
                            val inset = if (isAttachment) Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            else Modifier.padding(bottom = 6.dp)
                            ReplyPreview(
                                author = original?.replyAuthor ?: reply.senderJid?.substringBefore('@') ?: "Reply",
                                quote = reply.quote ?: original?.let { replyQuote(it.body) } ?: "Original message unavailable",
                                modifier = Modifier.fillMaxWidth().then(inset),
                                onJump = original?.let { target -> { onJump(target.id) } },
                                onLongPress = onLongPress,
                            )
                        }
                        if (isAttachment) {
                            AttachmentContent(message, viewModel, onPhotoLongPress = onLongPress)
                        } else {
                            Text(
                                message.body,
                                modifier = Modifier.fillMaxWidth(),
                                style = MaterialTheme.typography.bodyLarge.forChatContent(),
                            )
                        }
                        val statusPadding = if (isAttachment) {
                            Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 8.dp)
                        } else Modifier
                        Row(
                            modifier = Modifier.align(Alignment.End).then(statusPadding),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (message.status == MessageStatus.SENT || message.status == MessageStatus.DELIVERED) {
                                Text(message.encryption.label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.width(7.dp))
                            }
                            Text(formatMessageTime(message.timestamp), style = MaterialTheme.typography.labelSmall)
                            if (message.outgoing) {
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    message.status.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (message.status == MessageStatus.FAILED) Color(0xFFB3261E) else Color.Unspecified,
                                )
                            }
                        }
                        val failed = message.outgoing && message.status == MessageStatus.FAILED
                        if (failed || message.canCancelSend) {
                            Row(Modifier.align(Alignment.End)) {
                                if (message.canCancelSend) {
                                    TextButton(onClick = { onCancel(message) }, enabled = canCancel) {
                                        Text(if (failed) "Remove" else "Cancel")
                                    }
                                }
                                if (failed) {
                                    TextButton(onClick = { onRetry(message) }, enabled = canRetry) {
                                        Text("Retry", color = if (canRetry) Color(0xFFB3261E) else Color.DarkGray)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val DirectMessage.replyAuthor: String
    get() = if (outgoing) "You" else senderJid.substringBefore('@')

private val MessageStatus.label: String
    get() = when (this) {
        MessageStatus.QUEUED -> "QUEUED"
        MessageStatus.PENDING -> "SENDING…"
        MessageStatus.SENT -> "SENT"
        MessageStatus.DELIVERED -> "DELIVERED"
        MessageStatus.FAILED -> "SEND FAILED"
    }

private val MessageEncryption.label: String
    get() = when (this) {
        MessageEncryption.LEGACY_PLAINTEXT -> "LEGACY PLAINTEXT"
        MessageEncryption.UNENCRYPTED_INCOMING -> "UNENCRYPTED"
        MessageEncryption.OMEMO_UNVERIFIED -> "OMEMO"
        MessageEncryption.OMEMO_VERIFIED -> "OMEMO VERIFIED"
        MessageEncryption.OMEMO_KEY_CHANGED -> "OMEMO KEY CHANGED"
    }

private val OmemoTrustLevel.label: String
    get() = when (this) {
        OmemoTrustLevel.UNVERIFIED -> "unverified"
        OmemoTrustLevel.VERIFIED -> "verified"
        OmemoTrustLevel.REJECTED -> "distrusted"
        OmemoTrustLevel.CHANGED -> "key changed"
    }

@Composable
private fun SettingsScreen(
    viewModel: MainViewModel,
    state: XmppConnectionState,
    busy: Boolean,
    modifier: Modifier = Modifier,
) {
    val hidden by viewModel.hideNotificationContent.collectAsStateWithLifecycle()
    val omemoState by viewModel.omemoState.collectAsStateWithLifecycle()
    var showThirdPartyNotices by rememberSaveable { mutableStateOf(false) }
    LazyColumn(modifier = modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            SettingsCard("Connection") {
                ConnectionLabel(state)
                Spacer(Modifier.height(6.dp))
                Text("TLS is required and certificate hostnames are validated.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                ConnectionReport(viewModel)
            }
        }
        item {
            SettingsCard("Notification privacy") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Hide sender and message text on the lock screen", modifier = Modifier.weight(1f))
                    Switch(checked = hidden, onCheckedChange = viewModel::setHideNotificationContent)
                }
            }
        }
        item {
            SettingsCard("Encryption status") {
                Text(
                    when (omemoState.status) {
                        OmemoSessionStatus.READY -> "OMEMO is active for direct chats."
                        OmemoSessionStatus.INITIALIZING -> "OMEMO is initializing."
                        OmemoSessionStatus.FAILED -> "OMEMO needs attention."
                        OmemoSessionStatus.INACTIVE -> "OMEMO is inactive while signed out or offline."
                    },
                )
                Spacer(Modifier.height(6.dp))
                omemoState.detail?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                omemoState.diagnosticCode?.let { code ->
                    Text("Diagnostic code: $code", style = MaterialTheme.typography.bodySmall)
                }
                omemoState.diagnosticReport?.let { report ->
                    Text(
                        "Technical report (safe to share)",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(report, style = MaterialTheme.typography.bodySmall)
                }
                omemoState.ownFingerprint?.let { fingerprint ->
                    Text("This device", fontWeight = FontWeight.Bold)
                    Text(fingerprint.blocksOfEight(), style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    "Jarboa never falls back to plaintext for outgoing messages.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (omemoState.status == OmemoSessionStatus.FAILED) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = viewModel::retryEncryption,
                        enabled = !busy && state is XmppConnectionState.Connected,
                    ) {
                        Text(if (busy) "Retrying…" else "Retry encryption")
                    }
                    Text(
                        "Retries securely without erasing your account or messages.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item {
            SettingsCard("About") {
                Text("Jarboa ${BuildConfig.VERSION_NAME}")
                Text("GPL-3.0-or-later · no Google Play services", color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { showThirdPartyNotices = true }) { Text("Third-party notices") }
            }
        }
        item {
            OutlinedButton(onClick = viewModel::signOut, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("Sign out and erase local data")
            }
            val channels by viewModel.channels.state.collectAsStateWithLifecycle()
            if (channels.saved.any { it.displayName != null || it.visibilityPending }) {
                Text("Switch visible follows to private before signing out to remove those public names.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    if (showThirdPartyNotices) {
        val context = LocalContext.current
        val notices = remember {
            context.assets.open("third_party_notices.txt").bufferedReader().use { it.readText() }
        }
        AlertDialog(
            onDismissRequest = { showThirdPartyNotices = false },
            title = { Text("Third-party notices") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    item { Text(notices, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(onClick = { showThirdPartyNotices = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun ConnectionReport(viewModel: MainViewModel) {
    val report by viewModel.connectionDiagnostics.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var copied by remember(report) { mutableStateOf(false) }
    if (report.isNotBlank()) {
        TextButton(onClick = {
            val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@TextButton
            clipboard.setPrimaryClip(
                ClipData.newPlainText(
                    "Jarboa connection report",
                    "Diagnostic report · Jarboa ${BuildConfig.VERSION_NAME}\n\n$report",
                ),
            )
            copied = true
        }) {
            Text(if (copied) "Connection report copied" else "Copy connection report")
        }
        TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "Hide connection report" else "Show connection report")
        }
        if (expanded) {
            Text("Diagnostic report · Jarboa ${BuildConfig.VERSION_NAME}", fontWeight = FontWeight.Bold)
            Text(
                "Kept only while the app is running. No messages, addresses, passwords, file URLs or keys. Use Copy connection report to copy all the text; nothing is sent automatically.",
                style = MaterialTheme.typography.bodySmall,
            )
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(report, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.fillMaxWidth().padding(18.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun PhasePlaceholder(
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Box(modifier = modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(20.dp))
                Button(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

@Composable
private fun NewChatDialog(onDismiss: () -> Unit, onOpen: (String) -> Unit) {
    var jid by rememberSaveable { mutableStateOf("") }
    var validationError by remember { mutableStateOf<String?>(null) }
    fun submit() {
        when (val result = XmppAddressValidator.validate(jid)) {
            is JidValidationResult.Valid -> onOpen(result.normalizedJid)
            is JidValidationResult.Invalid -> validationError = result.message
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add contact") },
        text = {
            OutlinedTextField(
                value = jid,
                onValueChange = {
                    jid = it
                    validationError = null
                },
                singleLine = true,
                label = { Text("XMPP address") },
                placeholder = { Text("person@example.org") },
                isError = validationError != null,
                supportingText = validationError?.let { message -> { Text(message) } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
        },
        confirmButton = { TextButton(onClick = { submit() }) { Text("Add & open") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private val listTimeFormatter = DateTimeFormatter.ofPattern("MMM d")
private val messageTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

private fun formatListTime(timestamp: Long): String = Instant.ofEpochMilli(timestamp)
    .atZone(ZoneId.systemDefault())
    .format(listTimeFormatter)

private fun formatMessageTime(timestamp: Long): String = Instant.ofEpochMilli(timestamp)
    .atZone(ZoneId.systemDefault())
    .format(messageTimeFormatter)

private fun String.blocksOfEight(): String = chunked(8).joinToString(" ")
