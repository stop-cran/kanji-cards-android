package io.github.stopcran.kanji.ui

import android.app.UiAutomation
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.hardware.input.InputManager
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import io.github.stopcran.kanji.R
import io.github.stopcran.kanji.Services
import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.kana.KANA_SOURCE_ID
import io.github.stopcran.kanji.core.kana.KanaCatalog
import io.github.stopcran.kanji.core.kana.KanaMode
import io.github.stopcran.kanji.core.kana.KanaScript
import io.github.stopcran.kanji.core.srs.Grade
import io.github.stopcran.kanji.data.AppDatabase
import io.github.stopcran.kanji.data.ArticleEntity
import io.github.stopcran.kanji.data.ContentRows
import io.github.stopcran.kanji.data.KanaNoteEntity
import io.github.stopcran.kanji.data.ReviewStateEntity
import io.github.stopcran.kanji.data.Settings
import io.github.stopcran.kanji.data.SyncMetaEntity
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class KanaIntroductionFlowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun hiraganaWithNote() = introduction(KanaScript.Hiragana, true)
    @Test fun hiraganaWithoutNote() = introduction(KanaScript.Hiragana, false)
    @Test fun katakanaWithNote() = introduction(KanaScript.Katakana, true)
    @Test fun katakanaWithoutNote() = introduction(KanaScript.Katakana, false)
    @Test fun typedMissOffersTargetNote() = introduction(KanaScript.Hiragana, true, KanaMode.TypeKanaToRomaji)
    @Test fun hiraganaStudyThenTypeO() = introduction(KanaScript.Hiragana, false, KanaMode.TypeKanaToRomaji, typed = "o")
    @Test fun katakanaStudyThenTypeO() = introduction(KanaScript.Katakana, false, KanaMode.TypeKanaToRomaji, typed = "o")
    @Test fun traceDefersToUnaidedDrawWithoutRepeatingStudy() = introduction(KanaScript.Katakana, true, KanaMode.Draw)

    private fun introduction(script: KanaScript, withNote: Boolean, mode: KanaMode = KanaMode.QuizKanaToRomaji, typed: String? = null) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = "kana-introduction-${UUID.randomUUID()}"
        val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String, mode: Int) = target.getSharedPreferences(preferences, mode)
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val settings = Settings(context).also {
            it.setWeekPlan("FFFFFFF")
            it.setDailyNewCards(1)
            check(it.setSource("https://github.com/fixture/kana", if (withNote) "notes" else "legacy"))
        }
        val services = Services(db, settings, context)
        val vm = KanaStudyViewModel(services)
        val source = settings.source.value
        val glyph = with(KanaCatalog) { script.form(if (typed == null) "ぢ" else "を") }
        val quizMe = context.getString(R.string.got_it_quiz_me)
        val title = "Fixture note"
        val article = ArticleEntity(source.id, "kana-example", title, "# $title\n\n[Details](guide.md)\n\n[Blocked](../private/missing.md)")
        val document = mutableStateOf<String?>(null)
        val talkBack = InstrumentationRegistry.getArguments().getString("kanaTalkBack") == "true"
        try {
            runBlocking {
                val guide = ArticleEntity(source.id, "guide", "Guide", "Fixture destination")
                db.content().replaceContent(source.id, ContentRows(emptyList(), emptyList(), if (withNote) listOf(guide, article) else listOf(guide),
                    kanaNotes = if (withNote) listOf(KanaNoteEntity(source.id, glyph, article.slug)) else emptyList()),
                    SyncMetaEntity(source.id, "test", 0, 0, importedBranch = source.branch, contentRevision = "a".repeat(40),
                        articleParserEpoch = ContentParser.ARTICLE_PARSER_EPOCH))
                for (card in KanaCatalog.all(script).filterNot { it.kana == glyph }) {
                    db.reviews().putState(ReviewStateEntity(KANA_SOURCE_ID, script.id, card.kana, mode.name,
                        "Review", 10.0, 4.0, System.currentTimeMillis() + 86_400_000, 1, 2, 0))
                }
            }
            rule.setContent {
                MaterialTheme {
                    val path = document.value
                    if (path == null) KanaStudyScreen("kana-study:${script.id}:${mode.name}:fixture", {}, { _, _ -> },
                        { id, link -> assertEquals(source.id, id); document.value = link }, vm)
                    else DocRoute(services.documents, source.id, path, { document.value = null }, { document.value = it })
                }
            }
            rule.waitUntil(20_000) { vm.ui is KanaStudyUi.Study }
            rule.onNodeWithText(glyph).assertIsDisplayed()
            val romaji = context.getString(R.string.kana_study_romaji, if (typed == null) "di" else "wo")
            val alternate = context.getString(R.string.kana_study_also_accepted, typed ?: "ji")
            rule.onNodeWithText(romaji).assertIsDisplayed()
            rule.onNodeWithText(alternate).assertIsDisplayed()
            if (withNote) rule.waitUntil(10_000) { countText(title) == 1 }
            else rule.onNodeWithText(title).assertDoesNotExist()
            if (talkBack && mode == KanaMode.QuizKanaToRomaji) {
                assertTrue(context.resources.configuration.fontScale >= 1.3f)
                verifyReadingOrder(listOf(glyph, romaji, alternate) + (if (withNote) listOf(title) else emptyList()) + quizMe,
                    "kana193-${script.id}-${source.branch}.png")
            }
            if (withNote) {
                rule.onNodeWithText("Blocked").assertHasNoClickAction()
                rule.onNodeWithText("Details").performScrollTo().performClick()
                rule.waitUntil(10_000) { countText("Fixture destination") == 1 }
                assertEquals("articles/guide.md", document.value)
                rule.onNodeWithText(context.getString(R.string.back)).performClick()
                rule.onNodeWithText(glyph).assertIsDisplayed()
            }
            rule.onNodeWithText(quizMe).performScrollTo().performClick()
            when (mode) {
                KanaMode.Draw -> {
                    val trace = vm.ui as KanaStudyUi.DrawQuestion
                    assertEquals(glyph, trace.card.kana)
                    assertTrue(trace.trace)
                    rule.runOnIdle { vm.checkDrawing(emptyList(), 128f) }
                    rule.waitUntil(10_000) { vm.ui is KanaStudyUi.DrawAnswer }
                    rule.onNodeWithText(context.getString(R.string.read_the_article)).assertDoesNotExist()
                    rule.onNodeWithText(context.getString(R.string.next)).performScrollTo().performClick()
                    val recall = vm.ui as KanaStudyUi.DrawQuestion
                    assertEquals(trace.card, recall.card)
                    assertTrue(!recall.trace)
                    rule.onNodeWithText(context.getString(R.string.kana_remember)).performScrollTo().performClick()
                    rule.waitUntil(10_000) { vm.ui is KanaStudyUi.DrawAnswer }
                }
                KanaMode.TypeKanaToRomaji -> {
                    assertEquals(glyph, (vm.ui as KanaStudyUi.TypeQuestion).card.kana)
                    if (typed == null) {
                        rule.onNodeWithText(context.getString(R.string.kana_remember)).performScrollTo().performClick()
                    } else {
                        rule.onNode(hasSetTextAction()).performTextInput(typed)
                        rule.onNodeWithText(context.getString(R.string.check)).performScrollTo().performClick()
                        rule.onNodeWithText(context.getString(R.string.kana_correct)).performScrollTo().assertIsDisplayed()
                    }
                }
                else -> {
                    assertEquals(glyph, (vm.ui as KanaStudyUi.QuizQuestion).card.kana)
                    rule.onNodeWithText(context.getString(R.string.kana_dont_know)).performScrollTo().performClick()
                }
            }
            rule.onNodeWithText(title).assertDoesNotExist()
            val reveal = rule.onNodeWithText(context.getString(R.string.read_the_article))
            if (withNote) {
                rule.waitUntil(10_000) { countText(context.getString(R.string.read_the_article)) == 1 }
                reveal.performScrollTo().performClick()
                rule.onNodeWithText(title).performScrollTo().assertIsDisplayed()
            } else reveal.assertDoesNotExist()
            assertTrue(runBlocking {
                withTimeout(10_000) { services.kanaWrites.awaitPending() }
                db.reviews().allLog().isEmpty()
            })
            if (typed != null) {
                rule.onNodeWithText(context.getString(R.string.next)).performScrollTo().performClick()
                val log = runBlocking {
                    withTimeout(10_000) { services.kanaWrites.awaitPending() }
                    db.reviews().allLog().single()
                }
                assertEquals(KANA_SOURCE_ID, log.sourceId)
                assertEquals(script.id, log.stack)
                assertEquals(mode.name, log.mode)
                assertEquals(glyph, log.kanji)
                assertEquals(Grade.Good.value, log.grade)
            }
        } finally {
            rule.runOnIdle { vm.leaveSession() }
            runBlocking { withTimeout(10_000) { while (db.reviews().allSessions().any { it.endedAtMs == null }) delay(10) } }
            db.close()
            target.deleteSharedPreferences(preferences)
        }
    }

    private fun countText(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun verifyReadingOrder(labels: List<String>, screenshot: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val context = instrumentation.targetContext
        val manager = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        assertTrue(manager.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.id.startsWith("com.google.android.marvin.talkback/") })
        withTalkBackKeyboard(automation) { nextItem ->
            automation.waitForIdle(500, 5000)
            traverse(automation, labels, screenshot, nextItem)
        }
    }

    private fun traverse(automation: UiAutomation, labels: List<String>, screenshot: String, nextItem: () -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        fun collect(node: AccessibilityNodeInfo) {
            nodes += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(::collect)
        }
        collect(requireNotNull(automation.rootInActiveWindow))
        val ordered = nodes.mapNotNull { it.text?.toString() }.filter { it in labels }
        assertEquals(labels, ordered)
        fun focused() = automation.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        val heading = nodes.single { it.text?.toString() == context.getString(R.string.new_kana) }
        val actionLabel = nodes.single { it.text?.toString() == labels.last() }
        val action = generateSequence(actionLabel) { it.parent }.first { it.isClickable }
        assertTrue(heading.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS) || heading.isAccessibilityFocused)
        rule.waitUntil(5000) { focused() == heading }
        val visited = mutableListOf<String>()
        for (step in 1..16) {
            if (visited.lastOrNull() == labels.last()) break
            val before = focused()
            nextItem()
            rule.waitUntil(5000) { focused()?.let { it != before } == true }
            val node = requireNotNull(focused())
            val label = when (node) {
                action -> labels.last()
                else -> node.text?.toString() ?: node.contentDescription?.toString().orEmpty()
            }
            visited += label
            android.util.Log.i("KanaStudyTraversal", "$screenshot item $step: ${node.className} '$label'")
        }
        assertEquals("TalkBack next-item traversal: $visited", labels, visited.filter { it in labels })
        android.util.Log.i("KanaStudyTraversal", "$screenshot: $visited")
        File(context.cacheDir, screenshot).outputStream().use {
            requireNotNull(automation.takeScreenshot()).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    // Keep the keyboard attached so device changes cannot interrupt TalkBack between labels.
    private fun withTalkBackKeyboard(automation: UiAutomation, traverse: (() -> Unit) -> Unit) {
        val manager = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(InputManager::class.java)
        val keyboard = "Kana traversal fixture"
        val (output, input) = automation.executeShellCommandRw("uinput -")
        ParcelFileDescriptor.AutoCloseInputStream(output).use { result ->
            ParcelFileDescriptor.AutoCloseOutputStream(input).bufferedWriter().use { writer ->
                writer.appendLine("""{"id":1,"command":"register","name":"$keyboard","vid":6353,"pid":193,"bus":"USB","configuration":[{"type":100,"data":[1]},{"type":101,"data":[30,56,106]}]}""")
                writer.flush()
                rule.waitUntil(5000) { manager.inputDeviceIds.any { manager.getInputDevice(it)?.name == keyboard } }
                traverse {
                    writer.appendLine("""{"id":1,"command":"inject","events":[1,56,1,0,0,0,1,106,1,0,0,0]}""")
                    writer.appendLine("""{"id":1,"command":"delay","duration":80}""")
                    writer.appendLine("""{"id":1,"command":"inject","events":[1,106,0,0,0,0,1,56,0,0,0,0]}""")
                    writer.flush()
                }
            }
            val diagnostic = result.bufferedReader().readText()
            check(diagnostic.isBlank()) { diagnostic }
        }
    }
}
