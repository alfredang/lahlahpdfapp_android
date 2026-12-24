package com.tertiaryinfotech.lahlahpdf

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.tertiaryinfotech.lahlahpdf.data.Previews
import com.tertiaryinfotech.lahlahpdf.model.InkAnn
import com.tertiaryinfotech.lahlahpdf.model.MarkupAnn
import com.tertiaryinfotech.lahlahpdf.pdf.PdfFiles
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import java.io.File

@OptIn(ExperimentalTestApi::class)
class SigningFlowTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val rule = createAndroidComposeRule<MainActivity>()

    /** Starts from a fresh install. */
    @get:Rule val chain: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            File(context.filesDir, "documents").deleteRecursively()
            File(context.filesDir, "signatures").deleteRecursively()
            context.getSharedPreferences("app", 0).edit().clear().commit()
        }
    }).around(rule)

    /** Screenshots for the store listing and for checking the look. */
    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(1200)
        val dir = File(context.getExternalFilesDir(null), "shots").apply { mkdirs() }
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Pictures load in the background and sit inside tappable cards, so look in the unmerged tree. */
    private fun waitForTag(tag: String, count: Int) =
        rule.waitUntil(60_000) { rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size >= count }

    private fun wait(matcher: SemanticsMatcher) = rule.waitUntilAtLeastOneExists(matcher, 60_000)

    @Test fun highlightDrawSignatureAndSign() {
        wait(hasText("Sample Agreement"))
        waitForTag("thumbnail", 1)
        shot("1-library")
        rule.onNodeWithText("Sample Agreement").performClick()
        wait(hasText("Sign"))
        Thread.sleep(3000) // page image and text

        rule.onNodeWithText("Highlight").performClick()
        wait(hasText("Drag across text to highlight it"))
        rule.onNodeWithTag("pdfCanvas").performTouchInput {
            // The first line of "2. Fees": 288 points down a 842-point page that fills the width.
            val y = width * (288f / 595f)
            swipe(androidx.compose.ui.geometry.Offset(width * 0.12f, y), androidx.compose.ui.geometry.Offset(width * 0.8f, y), 400)
        }
        rule.onNodeWithText("Done").performClick()

        rule.onNodeWithText("Sign").performClick()
        wait(hasText("Draw signature"))
        rule.onNodeWithText("Draw signature").performClick()
        wait(hasTestTag("signaturePad"))
        rule.onNodeWithTag("signaturePad").performTouchInput {
            fun at(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(width * x, height * y)
            down(at(0.12f, 0.7f))
            listOf(0.2f to 0.3f, 0.28f to 0.25f, 0.27f to 0.5f, 0.24f to 0.75f, 0.36f to 0.5f, 0.42f to 0.42f, 0.4f to 0.62f, 0.5f to 0.45f, 0.54f to 0.6f, 0.62f to 0.4f, 0.64f to 0.62f, 0.76f to 0.45f, 0.9f to 0.5f)
                .forEach { (x, y) -> moveTo(at(x, y)) }
            up()
        }
        shot("2-signature")
        rule.onNodeWithText("Save").performClick()

        wait(hasText("Tap where your signature should go"))
        rule.onNodeWithTag("pdfCanvas").performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.3f, width * (655f / 595f))) }
        wait(hasText("Drag to move"))
        shot("3-signed")
        rule.onNodeWithText("Done").performClick()

        rule.onNodeWithContentDescription("Find").performClick()
        rule.onNodeWithTag("searchField").performTextInput("session")
        rule.onNodeWithTag("searchField").performImeAction()
        wait(hasText("1/5"))
        shot("4-search")
        rule.onNodeWithContentDescription("Close search").performClick()

        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Pages").performClick()
        wait(hasText("Page 2"))
        waitForTag("pageThumbnail", 2)
        shot("5-pages")
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        wait(hasContentDescription("Back"))
        Thread.sleep(800)
        rule.onNodeWithContentDescription("Back").performClick()
        wait(hasText("Combine"))
        Thread.sleep(3000)

        // What was saved is what was drawn.
        val saved = PdfFiles.import(File(context.filesDir, "documents/Sample Agreement.pdf"), "", File(context.cacheDir, "check"))
        assertEquals(1, saved.anns.count { it is MarkupAnn })
        assertEquals(1, saved.anns.count { it is InkAnn && it.signature })

        // The document list shows the signature, not the PDF as it was before.
        val pdf = File(context.filesDir, "documents/Sample Agreement.pdf")
        assertEquals(listOf(Previews.file(context.cacheDir, pdf)), Previews.folder(context.cacheDir).listFiles()?.toList())
        waitForTag("thumbnail", 1)
        shot("9-library-signed")

        rule.onNodeWithText("Signatures").performClick()
        wait(hasText("My signature"))
        shot("6-signatures")
        rule.onNodeWithText("About").performClick()
        wait(hasText("Tertiary Infotech Academy Pte. Ltd."))
        shot("7-about")
        rule.onNodeWithText("Feedback").performClick()
        wait(hasText("Send via WhatsApp"))
        shot("8-feedback")
    }
}
