package io.github.stopcran.kanji.ui

import android.app.UiAutomation
import android.graphics.Bitmap
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class MarkdownLayoutTest {
    @get:Rule val rule = createComposeRule()

    @Test fun listItemsExposeOnlyUnambiguousDestinationsAndKeepInlineTapRegions() {
        val list = """
            1. [Not a link](../private/no.md)
              10. [Open **article**](one.md) and read the rest of the item.
            2. [Third](three.md) or [Fourth](four.md)
            - [First](one.md) or [Second](two.md)
        """.trimIndent()
        val opened = mutableListOf<String>()
        rule.setContent { MaterialTheme { MarkdownView(list, "articles/list.md", { opened.add(it) }, Modifier.width(220.dp)) } }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val single = "Open article and read the rest of the item."
        val multi = "First or Second"
        fun item(text: String): AccessibilityNodeInfo {
            fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? = if (node.text?.toString() == text) node
                else (0 until node.childCount).firstNotNullOfOrNull { node.getChild(it)?.let(::find) }
            return requireNotNull(find(automation.rootInActiveWindow)) { "No accessible item: $text" }
        }
        fun readingStop(body: AccessibilityNodeInfo, marker: String): AccessibilityNodeInfo {
            val row = requireNotNull(body.parent)
            val label = (0 until row.childCount).mapNotNull { row.getChild(it) }.single { it.text?.toString()?.trim() == marker }
            assertFalse(AccessibilityNodeInfoCompat.wrap(label).isScreenReaderFocusable)
            assertFalse(AccessibilityNodeInfoCompat.wrap(body).isScreenReaderFocusable)
            assertTrue(AccessibilityNodeInfoCompat.wrap(row).isScreenReaderFocusable)
            return row
        }
        rule.waitForIdle()
        automation.waitForIdle(250, 5000)
        val clickAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK
        val rejected = item("Not a link")
        assertFalse(clickAction in readingStop(rejected, "1.").actionList)
        val rejectedText = rejected.text
        assertTrue(rejectedText !is Spanned || rejectedText.getSpans(0, rejectedText.length, ClickableSpan::class.java).isEmpty())
        val actionable = readingStop(item(single), "10.")
        assertTrue(clickAction in actionable.actionList)
        assertTrue(actionable.performAction(clickAction.id))
        rule.runOnIdle { assertEquals(listOf("articles/one.md"), opened); opened.clear() }

        val orderedChoices = "Third or Fourth"
        val orderedRow = readingStop(item(orderedChoices), "2.")
        assertFalse(clickAction in orderedRow.actionList)
        val orderedActions = orderedRow.actionList.filter { it.label?.toString()?.startsWith("Open link: ") == true }
        assertEquals(listOf("Open link: Third", "Open link: Fourth"), orderedActions.map { it.label.toString() })
        for ((label, path) in listOf("Open link: Third" to "articles/three.md", "Open link: Fourth" to "articles/four.md")) {
            val row = readingStop(item(orderedChoices), "2.")
            val action = row.actionList.single { it.label?.toString() == label }
            assertTrue(row.performAction(action.id))
            rule.runOnIdle { assertEquals(listOf(path), opened); opened.clear() }
        }

        val choices = item(multi)
        val choicesRow = readingStop(choices, "•")
        assertFalse(clickAction in choicesRow.actionList)
        val customActions = choicesRow.actionList.filter { it.label?.toString()?.startsWith("Open link: ") == true }
        assertEquals(listOf("Open link: First", "Open link: Second"), customActions.map { it.label.toString() })
        for ((label, path) in listOf("Open link: First" to "articles/one.md", "Open link: Second" to "articles/two.md")) {
            val row = readingStop(item(multi), "•")
            val action = row.actionList.single { it.label?.toString() == label }
            assertTrue(row.performAction(action.id))
            rule.runOnIdle { assertEquals(listOf(path), opened); opened.clear() }
        }
        val text = choices.text as Spanned
        val links = text.getSpans(0, text.length, ClickableSpan::class.java).sortedBy { text.getSpanStart(it) }
        assertEquals(listOf("First", "Second"), links.map { text.subSequence(text.getSpanStart(it), text.getSpanEnd(it)).toString() })
        val multiNode = rule.onNodeWithText(multi, useUnmergedTree = true)
        val multiLayouts = mutableListOf<TextLayoutResult>()
        multiNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(multiLayouts) }
        val multiLayout = multiLayouts.single()
        for ((word, path) in listOf("First" to "articles/one.md", "Second" to "articles/two.md")) {
            multiNode.performTouchInput { click(multiLayout.getBoundingBox(multi.indexOf(word)).center) }
            rule.runOnIdle { assertEquals(listOf(path), opened); opened.clear() }
        }

        val node = rule.onNodeWithText(single, useUnmergedTree = true)
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertTrue(layout.lineCount > 1)
        assertEquals(0, layout.getLineForOffset(single.indexOf("Open")))
        assertEquals(layout.getBoundingBox(single.indexOf("Open")).left, layout.getBoundingBox(layout.getLineStart(1)).left, 2f)
        rule.onNodeWithText("10. ", useUnmergedTree = true).performTouchInput { click() }
        rule.runOnIdle { assertTrue("Marker tap opened $opened", opened.isEmpty()) }
        node.performTouchInput { click(layout.getBoundingBox(single.indexOf("item")).center) }
        rule.runOnIdle { assertTrue("Unlinked prose tap opened $opened", opened.isEmpty()) }
        for (word in listOf("Open", "article")) {
            node.performTouchInput { click(layout.getBoundingBox(single.indexOf(word)).center) }
            rule.runOnIdle { assertEquals(listOf("articles/one.md"), opened); opened.clear() }
        }
    }

    @Test fun tableColumnsStayReadableAtTheActualSystemTextScale() {
        val table = """
            | Expression | A useful literal interpretation | Natural English |
            | --- | --- | --- |
            | 日本語を勉強すること | the activity of studying Japanese | studying Japanese |
            | 窓を開けたまま | in the unchanged state resulting from opening the window | with the window left open |
            | 私が知っているかぎり | within the limits of what I know | as far as I know |
        """.trimIndent()
        rule.setContent { MaterialTheme { Page("Article table", onBack = {}) { MarkdownView(table, "articles/table.md", {}) } } }
        val layouts = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText("Expression").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
        assertTrue(!layouts.single().hasVisualOverflow)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val output = File(context.getExternalFilesDir(null), "article-table-${context.resources.configuration.fontScale}.png")
        output.outputStream().use {
            rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        rule.onNodeWithText("as far as I know").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("日本語を勉強すること").performScrollTo().assertIsDisplayed()
    }
}
