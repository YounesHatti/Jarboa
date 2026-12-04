package com.youneshatti.jarboa

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.youneshatti.jarboa.notifications.JarboaNotifier
import com.youneshatti.jarboa.ui.PhotoAttachment
import com.youneshatti.jarboa.ui.forChatContent
import com.youneshatti.jarboa.ui.theme.JarboaTheme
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
            compose.setContent {
                JarboaTheme {
                    Column(Modifier.width(300.dp)) {
                        PhotoAttachment(file, onSave = { requestedSave = true })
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
