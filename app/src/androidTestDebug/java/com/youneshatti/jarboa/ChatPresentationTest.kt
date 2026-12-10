package com.youneshatti.jarboa

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.size
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.viewModelScope
import com.youneshatti.jarboa.notifications.JarboaNotifier
import com.youneshatti.jarboa.data.attachment.EncryptedAttachment
import com.youneshatti.jarboa.data.attachment.VoiceNotePlayer
import com.youneshatti.jarboa.domain.model.AccountConfig
import com.youneshatti.jarboa.domain.model.MessageStatus
import com.youneshatti.jarboa.ui.PhotoAttachment
import com.youneshatti.jarboa.ui.JarboaApp
import com.youneshatti.jarboa.ui.ReplyableMessage
import com.youneshatti.jarboa.ui.VoiceNotePlayback
import com.youneshatti.jarboa.ui.forChatContent
import com.youneshatti.jarboa.ui.theme.JarboaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ChatPresentationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @get:Rule val compose = createComposeRule()

    @Test
    fun sendAndCancelWorkWhileOffline() = runBlocking {
        val application = context.applicationContext as JarboaApplication
        val container = application.container
        assertFalse(container.accountStore.hasAccount())
        container.accountStore.save(AccountConfig("alice@jarboa.test"), "test-only".toCharArray())
        val viewModel = MainViewModel(application, container)
        try {
            compose.setContent { JarboaTheme { JarboaApp(viewModel) } }
            compose.runOnIdle { viewModel.openConversation("queue@jarboa.test") }
            compose.onNodeWithText("DISCONNECTED").assertIsDisplayed()
            compose.onNode(hasSetTextAction()).performTextInput("Text queued offline")
            compose.onNodeWithText("Send").assertIsEnabled().performClick()
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithText("QUEUED").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Cancel").assertIsEnabled().performClick()
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithText("Text queued offline").fetchSemanticsNodes().isEmpty()
            }
        } finally {
            viewModel.viewModelScope.cancel()
            container.signOut()
        }
    }

    @Test
    fun composerSendsOnePhotoAndCaptionWhileOffline() = runBlocking {
        val application = context.applicationContext as JarboaApplication
        val container = application.container
        val recipient = "photo-caption@jarboa.test"
        assertFalse(container.accountStore.hasAccount())
        val photo = checkNotNull(context.contentResolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "jarboa-caption-fixture.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            },
        ))
        container.accountStore.save(AccountConfig("alice@jarboa.test"), "test-only".toCharArray())
        val viewModel = MainViewModel(application, container)
        try {
            val fixture = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
            try {
                checkNotNull(context.contentResolver.openOutputStream(photo)).use {
                    check(fixture.compress(Bitmap.CompressFormat.JPEG, 90, it))
                }
            } finally { fixture.recycle() }
            compose.setContent { JarboaTheme { JarboaApp(viewModel) } }
            compose.runOnIdle {
                viewModel.openConversation(recipient)
                viewModel.selectAttachment(recipient, photo, photo = true)
            }
            compose.waitUntil(5_000) { viewModel.attachmentDraft.value?.selected != null }
            compose.onNodeWithText("Caption (optional)").assertIsDisplayed()
            compose.onNodeWithText("Send attachment").assertDoesNotExist()
            compose.onNodeWithText("Send").assertIsEnabled()
            compose.onNode(hasSetTextAction()).performTextInput("Photo caption queued offline")
            compose.onNodeWithText("Send").performClick()
            compose.waitUntil(5_000) { viewModel.attachmentDraft.value == null }
            val (attachment, caption) = container.messageRepository.messages(recipient).first().also { rows ->
                assertEquals(2, rows.size)
                assertTrue(rows.all { it.status == MessageStatus.QUEUED })
            }
            assertNotNull(attachment.queuedAttachmentFileName)
            assertEquals(attachment.id, caption.reply?.targetId)
            assertEquals("Photo caption queued offline", caption.body)
            compose.onNodeWithText("Caption (optional)").assertDoesNotExist()
        } finally {
            viewModel.viewModelScope.cancel()
            container.signOut()
            context.contentResolver.delete(photo, null, null)
        }
    }

    @Test
    fun disconnectedSendsRetainTextAndUploadedVoiceNoteForRetry() = runBlocking {
        val container = (context.applicationContext as JarboaApplication).container
        assertFalse(container.accountStore.hasAccount())
        val recipient = "retry@jarboa.test"
        val sender = "alice@jarboa.test"
        container.accountStore.save(AccountConfig(sender), "test-only".toCharArray())
        try {
            val body = EncryptedAttachment.create("https://upload.jarboa.test/fixture.m4a").body
            val messages = listOf("An interrupted send", body)
            for (payload in messages) {
                val previous = container.messageRepository.prepareOutgoing(recipient, sender, payload)
                container.messageRepository.markFailed(previous.id)
                val message = container.messageRepository.messages(recipient).first().single { it.body == payload }
                assertEquals(MessageStatus.FAILED, message.status)

                val failed = runCatching { container.retryMessage(message) }.exceptionOrNull()
                assertEquals("The XMPP connection is offline.", failed?.message)
                val retried = container.messageRepository.messages(recipient).first().single { it.body == payload }
                assertEquals(message, retried)
            }
        } finally {
            container.signOut()
        }
    }

    @Test
    fun voiceNotePlaysAndPausesInTheChat() {
        val file = File.createTempFile("voice-fixture-", ".wav", context.cacheDir)
        file.writeTestAudio()
        val playbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val player = VoiceNotePlayer(context, playbackScope)
        try {
            compose.setContent {
                JarboaTheme {
                    VoiceNotePlayback(file, player.state, onToggle = { player.toggle(file) })
                }
            }
            compose.onNodeWithContentDescription("Play voice note").performClick()
            compose.waitUntil(timeoutMillis = 5_000) { player.state.value?.playing == true }
            compose.waitUntil(timeoutMillis = 5_000) { (player.state.value?.positionMillis ?: 0) > 0 }
            compose.onNodeWithContentDescription("Pause voice note").assertIsDisplayed().performClick()
            compose.runOnIdle {
                val playback = checkNotNull(player.state.value)
                assertFalse(playback.playing)
                assertTrue(playback.durationMillis >= 7_900)
                assertTrue(playback.positionMillis > 0)
            }
            compose.onNodeWithContentDescription("Play voice note").assertIsDisplayed()
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { player.stop() }
            playbackScope.cancel()
            file.delete()
        }
    }

    @Test
    fun swipeAndLongPressReplyWithoutTakingOverVerticalScrolling() {
        var replies = 0
        lateinit var listState: LazyListState
        compose.setContent {
            JarboaTheme {
                listState = rememberLazyListState()
                LazyColumn(Modifier.height(240.dp), state = listState) {
                    item {
                        ReplyableMessage(onReply = { replies++ }) {
                            Text("Original message", Modifier.width(220.dp).height(96.dp))
                        }
                    }
                    items(10) { Text("Older message $it", Modifier.height(64.dp)) }
                }
            }
        }

        val bubble = compose.onNodeWithText("Original message")
        bubble.performTouchInput {
            swipe(Offset(width * 0.25f, centerY), Offset(width * 0.35f, centerY))
        }
        bubble.performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(0, replies) }

        bubble.performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(1, replies) }
        bubble.performTouchInput { longClick() }
        compose.onNodeWithText("Reply").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(2, replies) }

        bubble.performTouchInput { swipeUp() }
        compose.runOnIdle {
            assertTrue(listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0)
            assertEquals(2, replies)
        }
    }

    @Test
    fun portraitPhotoUsesCompactPreviewAndOpensViewerWithSaveAction() {
        val file = File.createTempFile("portrait-fixture-", ".png", context.cacheDir)
        try {
            val fixture = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)
            try {
                fixture.eraseColor(android.graphics.Color.GRAY)
                file.outputStream().use { check(fixture.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                fixture.recycle()
            }

            var requestedSave = false
            var requestedReply = false
            compose.setContent {
                JarboaTheme {
                    Column(Modifier.width(300.dp)) {
                        ReplyableMessage(onReply = { requestedReply = true }) { onLongPress ->
                            Column {
                                PhotoAttachment(file, onSave = { requestedSave = true }, onLongPress = onLongPress)
                            }
                        }
                    }
                }
            }
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithContentDescription("Decrypted photo").fetchSemanticsNodes().isNotEmpty()
            }
            val preview = compose.onNodeWithContentDescription("Decrypted photo")
            val previewSize = preview.getUnclippedBoundsInRoot().size
            assertTrue(previewSize.width < 300.dp)
            assertEquals(0.75f, previewSize.width.value / previewSize.height.value, 0.01f)
            compose.onNodeWithText("Save a copy").assertDoesNotExist()

            preview.performTouchInput { longClick() }
            compose.onNodeWithText("Reply").assertIsDisplayed().performClick()
            compose.runOnIdle { assertTrue(requestedReply) }
            preview.performClick()
            compose.onNodeWithText("Save a copy").assertIsDisplayed().performClick()
            compose.runOnIdle { assertTrue(requestedSave) }
            compose.onNodeWithText("Close").performClick()
            compose.onNodeWithText("Save a copy").assertDoesNotExist()
        } finally {
            file.delete()
        }
    }

    @Test
    fun notificationTargetsAreDistinctAndReusableForEachChat() {
        val first = JarboaNotifier.launchIntent(context, "alice@example.org")
        val second = JarboaNotifier.launchIntent(context, "bob@example.org")
        assertFalse(first.filterEquals(second))
        assertFalse(first.filterEquals(JarboaNotifier.launchIntent(context, null)))
        assertTrue(first.filterEquals(JarboaNotifier.launchIntent(context, "alice@example.org")))
        assertEquals("alice@example.org", first.getStringExtra(JarboaNotifier.EXTRA_CONVERSATION))
        assertTrue(first.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertTrue(first.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
        assertEquals(MainActivity::class.java.name, first.component!!.className)
    }

    @Test
    fun arabicAndEnglishResolveByContentOnEitherPhoneLayout() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for (layout in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
                val measurer = TextMeasurer(createFontFamilyResolver(context), Density(1f), layout)
                val style = TextStyle(fontSize = 18.sp).forChatContent()
                for (text in listOf("مرحبا بالعالم", "مرحبا Jarboa 123")) {
                    val result = measurer.measure(text, style, constraints = Constraints(minWidth = 400, maxWidth = 400))
                    assertEquals(ResolvedTextDirection.Rtl, result.getParagraphDirection(0))
                    assertTrue(result.getLineLeft(0) > 0f)
                    assertEquals(400f, result.getLineRight(0), 1f)
                }
                val english = measurer.measure("Hello مرحبا", style, constraints = Constraints(minWidth = 400, maxWidth = 400))
                assertEquals(ResolvedTextDirection.Ltr, english.getParagraphDirection(0))
                assertEquals(0f, english.getLineLeft(0), 1f)
            }
        }
    }
}
