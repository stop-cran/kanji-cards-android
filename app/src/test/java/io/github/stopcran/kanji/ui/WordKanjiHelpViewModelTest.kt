package io.github.stopcran.kanji.ui

import android.app.Application
import androidx.room.Room
import androidx.room.withTransaction
import io.github.stopcran.kanji.Services
import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.srs.Fsrs
import io.github.stopcran.kanji.core.srs.ReviewRecording
import io.github.stopcran.kanji.core.words.WordDirection
import io.github.stopcran.kanji.core.words.WordStacks
import io.github.stopcran.kanji.core.words.WordQueues
import io.github.stopcran.kanji.core.words.wordIntakeWeight
import io.github.stopcran.kanji.data.AppDatabase
import io.github.stopcran.kanji.data.ImageEntity
import io.github.stopcran.kanji.data.KanjiEntity
import io.github.stopcran.kanji.data.ReviewLogEntity
import io.github.stopcran.kanji.data.ReviewStateEntity
import io.github.stopcran.kanji.data.ReadingWordIntentEntity
import io.github.stopcran.kanji.data.Settings
import io.github.stopcran.kanji.data.WordEntity
import io.github.stopcran.kanji.data.WordSceneEntity
import io.github.stopcran.kanji.data.newAllowance
import io.github.stopcran.kanji.data.joinSep
import io.github.stopcran.kanji.data.sceneWebp
import io.github.stopcran.kanji.data.wordMeaningUnlocked
import io.github.stopcran.kanji.data.toSrs
import io.github.stopcran.kanji.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import java.time.Instant
import java.time.Clock
import java.time.ZoneOffset
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class WordKanjiHelpViewModelTest {
    private lateinit var db: AppDatabase
    private lateinit var services: Services
    private val source get() = services.settings.source.value.id
    private val stack = WordStacks.n5.id

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        services = Services(db, Settings(context), context)
        services.settings.setWeekPlan("FFFFFFF")
        services.settings.setN4Unlocked(true)
        services.settings.setWordStack(stack)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun install() = runBlocking {
        db.content().insertKanji(mapOf("音" to 5, "開" to 4, "難" to 3, "京" to null).map { (kanji, level) ->
            KanjiEntity(source, kanji, "Character meaning", level, "", null, null, null, "", "", "", "", null, 0)
        })
        for ((index, word) in listOf("卵音", "難音", "開音", "京音").withIndex()) {
            val image = "images/word-$index.webp"
            val bytes = sceneWebp(index)
            db.content().insertWords(listOf(
                WordEntity(source, word, "よみ$index", "Meaning $index", "wago", word.map { it.toString() }.joinSep(),
                    "onomatopoeia", "Secret article", 5,
                    image = image, imageScene = "Scene"),
            ))
            db.content().insertImages(listOf(ImageEntity(source, image.removePrefix("images/"), bytes)))
            db.content().insertScenes(listOf(
                WordSceneEntity(source, word, "scene", "Sense", image, "Scene $index", true, ContentParser.rawSha256(bytes), 0),
            ))
        }
    }

    private fun question(vm: WordQuizViewModel): WordQuizUi.Question = runBlocking {
        withTimeout(10_000) { while (vm.ui is WordQuizUi.Loading) delay(10) }
        (vm.ui as? WordQuizUi.Study)?.let { vm.startQuestion(it) }
        vm.ui as WordQuizUi.Question
    }

    @Test
    fun unlockedKanjiAreUnionedOnlyAfterEachIdentityAndSourceIsEvaluated() = runBlocking {
        val day = 86_400_000L
        suspend fun log(src: String, stack: String, word: String, at: Long) {
            db.reviews().putLog(ReviewLogEntity(0, src, stack, word, "Quiz", 3, at))
        }
        for ((stack, word) in listOf("jlpt-n5" to "電", "all" to "車", "starter" to "茶")) {
            log(source, stack, word, day)
            log(source, stack, word, day * 3)
        }
        log(source, "all", "分", day)
        log(source, "starter", "分", day * 3)
        log("other/source", "all", "外", day)
        log("other/source", "all", "外", day * 3)
        assertEquals(setOf("電", "車", "茶"), db.wordMeaningUnlocked(services.settings, source))
        assertEquals(setOf("外"), db.wordMeaningUnlocked(services.settings, "other/source"))
    }

    @Test
    fun ordinaryReadingIntakeUsesSelectedSourcesUnlockedKanji() = runBlocking {
        install()
        gate(modes = listOf("WordJpEn"))
        services.settings.setDailyNewCards(1)
        val day = 86_400_000L
        for ((src, kanji) in listOf(source to "難", "other/source" to "京")) {
            for (at in listOf(day, day * 3)) {
                db.reviews().putLog(ReviewLogEntity(0, src, "all", kanji, "Quiz", 3, at))
            }
        }
        val ids = db.content().words(source).map { it.word }
        val gateStates = db.reviews().states(source, stack, "WordJpEn").associate { it.kanji to it.toSrs() }
        fun first(seed: Int, known: Set<String>) = WordQueues.build(
            WordDirection.Reading, ids, emptyMap(), gateStates, Instant.now(), 1, rnd = Random(seed),
            freshWeight = { wordIntakeWeight(it, known) },
        ).single().kanji
        val seed = (0..100).first { first(it, setOf("難")) != first(it, emptySet()) && first(it, setOf("難")) != first(it, setOf("京")) }
        val vm = WordQuizViewModel(services, random = Random(seed))
        vm.ensureStarted(WordDirection.Reading, false)
        assertEquals(first(seed, setOf("難")), question(vm).word.word)
        vm.leaveSession()
        db.withTransaction {}
        assertEquals(4, db.reviews().allLog().size)
    }

    @Test
    fun studyAcknowledgementPreservesTakenWordAndDoesNotRecordOrConsumeSelection() = runBlocking {
        install()
        db.reading().putWordIntent(ReadingWordIntentEntity(source, "京音", "selected", 1))
        val vm = WordQuizViewModel(services)
        vm.ensureStarted(WordDirection.JpToEn, false)
        withTimeout(10_000) { while (vm.ui is WordQuizUi.Loading) delay(10) }
        val study = vm.ui as WordQuizUi.Study
        assertEquals("京音", study.word.word)
        vm.ensureStarted(WordDirection.JpToEn, false)
        assertSame(study, vm.ui)
        val allowance = db.newAllowance(services.settings, source, Instant.now()).remaining
        vm.startQuestion(study)
        val q = vm.ui as WordQuizUi.Question
        assertSame(study.word, q.word)
        assertEquals(study.remaining, q.remaining)
        assertEquals(study.font, q.font)
        vm.startQuestion(study)
        assertSame(q, vm.ui)
        db.withTransaction {}
        assertTrue(db.reviews().allLog().isEmpty())
        assertTrue(db.reviews().allStates().isEmpty())
        assertEquals("selected", db.reading().wordIntents(source).single().token)
        assertEquals(allowance, db.newAllowance(services.settings, source, Instant.now()).remaining)
        vm.pick(NO_ANSWER, origin = q)
        advance(vm)
        repeat(3) {
            val next = question(vm)
            vm.pick(next.word.word, origin = next)
            advance(vm)
        }
        val retry = vm.ui as WordQuizUi.Question
        assertEquals(study.word.word, retry.word.word)
    }

    @Test
    fun inferableAndStartedWordsSkipStudyAndExtraNewWordsDoNot() = runBlocking {
        install()
        val day = 86_400_000L
        for (kanji in listOf("京", "音")) {
            db.reviews().putLog(ReviewLogEntity(0, source, "all", kanji, "Quiz", 3, day))
            db.reviews().putLog(ReviewLogEntity(0, source, "all", kanji, "Quiz", 3, day * 3))
        }
        db.reading().putWordIntent(ReadingWordIntentEntity(source, "京音", "selected", 1))
        val inferable = WordQuizViewModel(services)
        inferable.ensureStarted(WordDirection.JpToEn, false)
        withTimeout(10_000) { while (inferable.ui is WordQuizUi.Loading) delay(10) }
        assertTrue(inferable.ui is WordQuizUi.Question)
        db.reading().putWordIntent(ReadingWordIntentEntity(source, "卵音", "selected2", 0))
        db.reviews().putState(ReviewStateEntity(source, stack, "卵音", "WordJpEn", "Review", 3.0, 5.0, 999, 500, 2, 0))
        val started = WordQuizViewModel(services)
        started.ensureStarted(WordDirection.JpToEn, false)
        withTimeout(10_000) { while (started.ui is WordQuizUi.Loading) delay(10) }
        assertEquals("卵音", (started.ui as WordQuizUi.Question).word.word)
        db.reading().consumeWordIntent(source, "卵音", "selected2")
        db.reading().consumeWordIntent(source, "京音", "selected")
        db.reading().putWordIntent(ReadingWordIntentEntity(source, "難音", "selected3", 1))
        val extra = WordQuizViewModel(services)
        extra.ensureStarted(WordDirection.JpToEn, true)
        withTimeout(10_000) { while (extra.ui is WordQuizUi.Loading) delay(10) }
        assertEquals("難音", (extra.ui as WordQuizUi.Study).word.word)
    }

    private fun advance(vm: WordQuizViewModel, guessed: Boolean = false) = runBlocking {
        vm.next(guessed)
        withTimeout(10_000) { db.withTransaction {} }
    }

    private fun gate(owner: String = stack, modes: List<String> = listOf("WordJpEn", "WordEnJp")) = runBlocking {
        for (word in db.content().words(source)) for (mode in modes) {
            db.reviews().putState(ReviewStateEntity(source, owner, word.word, mode, "Review", 3.0, 5.0, 999, 500, 2, 0))
        }
    }

    @Test
    fun selectedWordIsPrioritizedAndConsumedOnlyWithItsCapturedSourcesRecordedAnswer() = runBlocking {
        install()
        val capturedSource = source
        db.reading().putWordIntent(ReadingWordIntentEntity(source, "京音", "selected", 1))
        val vm = WordQuizViewModel(services)
        vm.ensureStarted(WordDirection.JpToEn, false)
        val q = question(vm)
        assertEquals("京音", q.word.word)
        assertEquals(1, db.reading().wordIntents(capturedSource).size)
        vm.pick(q.word.word, origin = q)
        assertEquals(1, db.reading().wordIntents(capturedSource).size)
        services.settings.setSource("https://github.com/other/content", "main")
        db.reading().putWordIntent(ReadingWordIntentEntity(source, q.word.word, "other-source", 2))
        advance(vm)
        assertTrue(db.reading().wordIntents(capturedSource).isEmpty())
        assertEquals("other-source", db.reading().wordIntents(source).single().token)
        assertEquals(capturedSource, db.reviews().allLog().single().sourceId)
        vm.leaveSession()
        db.withTransaction {}
    }

    @Test
    fun selectedWordsDeferVisiblyForWrongDeckMissingCardAndDirectionalGate() = runBlocking {
        install()
        db.content().insertWords(listOf(WordEntity(source, "上級", "じょうきゅう", "advanced", null, "", "", "Body", 4)))
        for (word in listOf("京音", "上級", "missing")) db.reading().putWordIntent(ReadingWordIntentEntity(source, word, word, 1))
        db.reviews().putState(ReviewStateEntity(source, stack, "卵音", "WordJpEn", "Review", 3.0, 5.0, 999, 500, 2, 0))
        val vm = WordQuizViewModel(services)
        vm.ensureStarted(WordDirection.EnToJp, false)
        question(vm)
        val reasons = vm.selectedWordDeferrals.associate { it.word to it.messageId }
        assertEquals(R.string.reading_selection_locked, reasons["京音"])
        assertEquals(R.string.reading_selection_deck, reasons["上級"])
        assertEquals(R.string.reading_selection_missing, reasons["missing"])
        assertEquals(3, db.reading().wordIntents(source).size)
        vm.leaveSession()
        db.withTransaction {}
        assertEquals(3, db.reading().wordIntents(source).size)
    }

    @Test
    fun readingHelpDoesNotWriteOrChangeGradingAndInvalidatesOldVoiceAndPopupCallbacks() = runBlocking {
        install()
        val vm = WordQuizViewModel(services)
        vm.ensureStarted(WordDirection.JpToEn, false)
        val q = question(vm)
        val budget = db.newAllowance(services.settings, source, Instant.now()).remaining
        val voice = vm.voiceGeneration
        vm.openReadingTip(q)
        val first = vm.readingTip!!
        vm.openReadingTip(q)
        val second = vm.readingTip!!
        assertNotSame(first, second)
        vm.closeReadingTip(first)
        assertSame(second, vm.readingTip)
        vm.pick(q.word.word, origin = q)
        assertSame(q, vm.ui)
        vm.ensureStarted(WordDirection.JpToEn, false)
        assertSame(second, vm.readingTip)
        vm.closeReadingTip(second)
        vm.pick(q.word.word, "old speech", q, voice)
        assertSame(q, vm.ui)
        db.withTransaction {}
        assertTrue(db.reviews().allLog().isEmpty())
        assertTrue(db.reviews().allStates().isEmpty())
        assertEquals(budget, db.newAllowance(services.settings, source, Instant.now()).remaining)
        vm.pick(q.word.word, origin = q)
        advance(vm)
        assertEquals(3, db.reviews().allLog().single().grade)
        assertEquals(setOf("WordJpEn"), db.reviews().allStates().map { it.mode }.toSet())
        vm.openReadingTip(q)
        vm.pick(q.word.word, origin = q)
        assertNull(vm.readingTip)
        assertTrue(question(vm).word.word != q.word.word)
    }

    @Test
    fun voiceRetryKeepsCapturedMetadataAndRejectsOldQuestionAnswerAndDismissal() = runBlocking {
        install()
        val originalSource = source
        val vm = WordQuizViewModel(services)
        vm.ensureStarted(WordDirection.JpToEn, false)
        val q = question(vm)
        vm.openReadingTip(q)
        val oldTip = vm.readingTip!!
        vm.closeReadingTip(oldTip)
        db.content().insertWords(db.content().words(source).map { it.copy(reading = "changed", title = "Changed meaning") })
        db.content().insertKanji(db.content().kanji(source).map { it.copy(jlpt = 5) })
        services.settings.setWordStack(WordStacks.all.id)
        assertTrue(services.settings.setSource("https://github.com/other/content", "main"))
        vm.pick(q.word.word, "heard", q, vm.voiceGeneration)
        val answer = vm.ui as WordQuizUi.Answer
        vm.retry(answer)
        val retry = question(vm)
        assertNotSame(q, retry)
        assertSame(q.word, retry.word)
        assertSame(q.options, retry.options)
        assertSame(q.kanjiHelp, retry.kanjiHelp)
        assertEquals(q.font, retry.font)
        vm.openReadingTip(retry)
        val tip = vm.readingTip!!
        assertEquals(q.word.reading, tip.help.reading)
        vm.closeReadingTip(oldTip)
        assertSame(tip, vm.readingTip)
        vm.closeReadingTip(tip)
        vm.pick(q.word.word, origin = q)
        vm.retry(answer)
        vm.next(origin = answer)
        assertSame(retry, vm.ui)
        vm.pick(retry.word.word, origin = retry)
        advance(vm, guessed = true)
        assertEquals(originalSource, db.reviews().allLog().single().sourceId)
        assertEquals(stack, db.reviews().allLog().single().stack)
        assertEquals(2, db.reviews().allLog().single().grade)
        services.settings.setSource("https://github.com/stop-cran/learning-japanese", "main")
        services.settings.setWordStack(stack)
        val fresh = WordQuizViewModel(services)
        fresh.ensureStarted(WordDirection.JpToEn, false)
        assertTrue(question(fresh).kanjiHelp.values.all { it.ranges.all { range -> range.level == null } })
        assertEquals("changed", question(fresh).word.reading)
    }

    @Test
    fun laterQuestionsAndReasksKeepTheirWholeRunSnapshot() = runBlocking {
        install()
        val vm = WordQuizViewModel(services)
        vm.ensureStarted(WordDirection.JpToEn, false)
        val first = question(vm)
        vm.pick(NO_ANSWER)
        advance(vm)
        db.content().insertWords(db.content().words(source).map { it.copy(reading = "changed") })
        db.content().insertKanji(db.content().kanji(source).map { it.copy(jlpt = 5) })
        repeat(3) {
            val next = question(vm)
            assertTrue(next.kanjiHelp.isNotEmpty())
            assertEquals(next.word.reading, next.kanjiHelp.getValue(next.word.word).reading)
            assertTrue(next.word.reading != "changed")
            vm.pick(next.word.word)
            advance(vm)
        }
        val repeat = question(vm)
        assertEquals(first.word, repeat.word)
        assertEquals(first.kanjiHelp, repeat.kanjiHelp)
        assertEquals(1, db.reviews().allLog().first().grade)
    }

    @Test
    fun everyJapaneseOptionIncludingPaddingGetsUniformHelpButNoPopup() = runBlocking {
        install()
        gate(owner = WordStacks.n4.id)
        val vm = WordQuizViewModel(services)
        vm.ensureStarted(WordDirection.EnToJp, true)
        val q = question(vm)
        assertEquals(q.options.map { it.word }.toSet(), q.kanjiHelp.keys)
        assertTrue(q.options.all { it.label == "${it.word} (${q.kanjiHelp.getValue(it.word).reading})" })
        vm.openReadingTip(q)
        assertNull(vm.readingTip)
        vm.pick(q.word.word)
        advance(vm)
        assertEquals(WordStacks.n4.id, db.reviews().allLog().single().stack)
        assertEquals("WordEnJp", db.reviews().allLog().single().mode)
    }

    @Test
    fun pictureDirectionsUsePromptOnlyOrOptionOnlyHelpAndKeepScenesOnRetry() {
        install()
        gate()
        for (direction in listOf(WordDirection.WordToPicture, WordDirection.Picture)) {
            val vm = WordQuizViewModel(services)
            vm.ensureStarted(direction, false)
            val q = question(vm)
            if (direction == WordDirection.WordToPicture) {
                assertEquals(setOf(q.word.word), q.kanjiHelp.keys)
                vm.openReadingTip(q)
                assertEquals(q.word.reading, vm.readingTip!!.help.reading)
                vm.closeReadingTip(vm.readingTip!!)
            } else {
                assertEquals(q.options.map { it.word }.toSet(), q.kanjiHelp.keys)
                vm.openReadingTip(q)
                assertNull(vm.readingTip)
            }
            vm.pick(q.word.word, "heard")
            vm.retry()
            val retry = question(vm)
            assertSame(q.picture, retry.picture)
            assertSame(q.kanjiHelp, retry.kanjiHelp)
        }
    }

    @Test
    fun readingExtraSkipsLearnedKanaIncludingPaddingWithoutDeletingItsHistory() = runBlocking {
        install()
        val kanji = db.content().words(source).map { it.word }.toSet()
        val kana = setOf("ネコ", "ピカピカ")
        db.content().insertWords(kana.map { word ->
            WordEntity(source, word, if (word == "ネコ") "ねこ" else "ぴかぴか", "Meaning $word", "wago", "", "", "Body", 5)
        })
        gate(owner = WordStacks.n4.id, modes = listOf("WordReading"))
        db.reviews().record(
            ReviewStateEntity(source, stack, "ネコ", "WordReading", "Review", 3.0, 5.0, 999, 500, 2, 0),
            ReviewLogEntity(0, source, stack, "ネコ", "WordReading", 3, 500),
        )
        val oldStates = db.reviews().allStates().filter { it.kanji in kana }
        val oldLog = db.reviews().allLog().filter { it.kanji in kana }
        val vm = WordQuizViewModel(services)
        vm.ensureStarted(WordDirection.Reading, true)
        val seen = mutableSetOf<String>()
        repeat(kanji.size) {
            val q = question(vm)
            assertTrue(q.word.word in kanji)
            seen += q.word.word
            vm.pick(q.word.reading, origin = q)
            advance(vm)
        }
        assertEquals(kanji, seen)
        assertTrue(vm.ui is WordQuizUi.Done)
        assertEquals(oldStates, db.reviews().allStates().filter { it.kanji in kana })
        assertEquals(oldLog, db.reviews().allLog().filter { it.kanji in kana })
        assertTrue(db.reviews().allLog().filter { it.kanji in kanji }.all { it.stack == WordStacks.n4.id })
    }

    @Test
    fun typedConfirmationStaysUncappedAndDoesNotRecordAtAnswerCheck() = runBlocking {
        install()
        gate()
        val at = Instant.now()
        val vm = WordQuizViewModel(services, ReviewRecording(Clock.fixed(at, ZoneOffset.UTC)))
        vm.ensureStarted(WordDirection.Type, false)
        withTimeout(10_000) { while (vm.ui is WordQuizUi.Loading) delay(10) }
        val q = vm.ui as WordQuizUi.TypeQuestion
        vm.onDraft(q.word.word)
        vm.submit()
        assertTrue(db.reviews().allLog().isEmpty())
        advance(vm)
        val log = db.reviews().allLog().single()
        val state = db.reviews().states(source, stack, WordDirection.Type.mode.name).single()
        assertEquals(at.toEpochMilli(), log.atMs)
        assertEquals(3, log.grade)
        assertTrue(state.stability > Fsrs.GUESSABLE_FIRST_SUCCESS_DAYS)
        vm.leaveSession()
        db.withTransaction {}
    }

    @Test
    fun authoredTypedAlternativeRecordsOneGoodOnlyForTheAskedWord() = runBlocking {
        val target = "ちょっと"
        val accepted = "少し"
        db.content().insertWords(listOf(
            WordEntity(source, target, target, "a little; somewhat", "adverb", "", "", "target body", 5,
                typingAlternatives = accepted),
            WordEntity(source, accepted, "すこし", "a little; a bit", "adverb", "", "", "out-of-deck alternate", 4),
            WordEntity(source, "今", "いま", "now", "noun", "", "", "in-deck distractor", 5),
        ))
        for (word in listOf(target, accepted)) {
            for (mode in listOf("WordJpEn", "WordEnJp")) {
                db.reviews().putState(ReviewStateEntity(source, stack, word, mode, "Review", 3.0, 5.0, 999, 500, 2, 0))
            }
            val due = if (word == target) 999L else Long.MAX_VALUE / 2
            db.reviews().putState(
                ReviewStateEntity(source, stack, word, "WordType", "Review", 3.0, 5.0, due, 500, 2, 0),
            )
        }
        val vm = WordQuizViewModel(services)
        vm.ensureStarted(WordDirection.Type, false)
        withTimeout(10_000) { while (vm.ui is WordQuizUi.Loading) delay(10) }
        val question = vm.ui as WordQuizUi.TypeQuestion
        assertEquals(target, question.word.word)
        vm.onDraft(accepted)
        vm.submit()
        val answer = vm.ui as WordQuizUi.TypeAnswer
        assertEquals(io.github.stopcran.kanji.core.words.TypedVerdict.Alternative, answer.result.verdict)
        assertTrue(db.reviews().allLog().isEmpty())

        vm.next(origin = answer)
        withTimeout(10_000) { db.withTransaction {} }
        assertEquals(listOf(target), db.reviews().allLog().map { it.kanji })
        assertEquals(3, db.reviews().allLog().single().grade)
        assertEquals(3, db.reviews().states(source, stack, "WordType").single { it.kanji == target }.reps)
        assertEquals(2, db.reviews().states(source, stack, "WordType").single { it.kanji == accepted }.reps)
        vm.leaveSession()
        db.withTransaction {}
    }

    @Test
    fun aboveLevelKanaTypingIsAFullAnswerOnlyWhenEveryKanjiIsAboveTheLevelDeck() = runBlocking {
        db.content().insertKanji(mapOf("音" to 5, "難" to 3, "京" to null).map { (kanji, level) ->
            KanjiEntity(source, kanji, "Character meaning", level, "", null, null, null, "", "", "", "", null, 0)
        })
        val above = "難京"
        val mixed = "音難"
        db.content().insertWords(listOf(
            WordEntity(source, above, "なんきょう", "hard capital", "noun", "", "", "above body", 5),
            WordEntity(source, mixed, "おとなん", "sound trouble", "noun", "", "", "mixed body", 5),
        ))
        suspend fun ask(deck: String, word: String): Pair<WordQuizUi.TypeQuestion, WordQuizViewModel> {
            services.settings.setWordStack(deck)
            for (w in listOf(above, mixed)) {
                for (mode in listOf("WordJpEn", "WordEnJp")) {
                    db.reviews().putState(ReviewStateEntity(source, deck, w, mode, "Review", 3.0, 5.0, 999, 500, 2, 0))
                }
                val due = if (w == word) 999L else Long.MAX_VALUE / 2
                db.reviews().putState(ReviewStateEntity(source, deck, w, "WordType", "Review", 3.0, 5.0, due, 500, 2, 0))
            }
            val vm = WordQuizViewModel(services)
            vm.ensureStarted(WordDirection.Type, false)
            withTimeout(10_000) { while (vm.ui is WordQuizUi.Loading) delay(10) }
            val q = vm.ui as WordQuizUi.TypeQuestion
            assertEquals(word, q.word.word)
            vm.onDraft(q.word.reading)
            vm.submit()
            return q to vm
        }
        suspend fun logs(deck: String) = db.reviews().allLog().filter { it.stack == deck && it.mode == "WordType" }

        val (accepted, fullVm) = ask(stack, above)
        assertTrue(accepted.kanaAccepted)
        val answer = fullVm.ui as WordQuizUi.TypeAnswer
        assertEquals(io.github.stopcran.kanji.core.words.TypedVerdict.KanaAccepted, answer.result.verdict)
        fullVm.next(origin = answer)
        withTimeout(10_000) { db.withTransaction {} }
        assertEquals(listOf(above to 3), logs(stack).map { it.kanji to it.grade })
        val done = fullVm.ui as WordQuizUi.Done
        assertEquals(1 to 1, done.answered to done.correct)
        fullVm.leaveSession()

        val (partial, mixedVm) = ask(stack, mixed)
        assertTrue(!partial.kanaAccepted)
        val mixedAnswer = mixedVm.ui as WordQuizUi.TypeAnswer
        assertEquals(io.github.stopcran.kanji.core.words.TypedVerdict.KanaOnly, mixedAnswer.result.verdict)
        mixedVm.next(origin = mixedAnswer)
        withTimeout(10_000) { db.withTransaction {} }
        assertEquals(listOf(above to 3, mixed to 2), logs(stack).map { it.kanji to it.grade })
        mixedVm.leaveSession()

        val (allDeck, allVm) = ask(WordStacks.all.id, above)
        assertTrue(!allDeck.kanaAccepted)
        assertEquals(io.github.stopcran.kanji.core.words.TypedVerdict.KanaOnly, (allVm.ui as WordQuizUi.TypeAnswer).result.verdict)
        allVm.leaveSession()
        db.withTransaction {}
    }

    @Test
    fun borrowedTypeWordKeepsPartialCreditInItsOwnerStack() = runBlocking {
        install()
        gate()
        val borrowed = "開難"
        db.content().insertWords(listOf(WordEntity(source, borrowed, "かいなん", "open trouble", "noun", "", "", "borrowed body", 5)))
        for (mode in listOf("WordJpEn", "WordEnJp", "WordType")) {
            db.reviews().putState(ReviewStateEntity(source, WordStacks.n4.id, borrowed, mode, "Review", 3.0, 5.0, 999, 500, 2, 0))
        }
        val vm = WordQuizViewModel(services)
        vm.ensureStarted(WordDirection.Type, true)
        withTimeout(10_000) { while (vm.ui is WordQuizUi.Loading) delay(10) }
        var seen = false
        while (!seen) {
            val q = vm.ui as WordQuizUi.TypeQuestion
            vm.onDraft(q.word.reading)
            vm.submit()
            val answer = vm.ui as WordQuizUi.TypeAnswer
            if (q.word.word == borrowed) {
                seen = true
                assertTrue(!q.kanaAccepted)
                assertEquals(io.github.stopcran.kanji.core.words.TypedVerdict.KanaOnly, answer.result.verdict)
            }
            vm.next(origin = answer)
            withTimeout(10_000) { db.withTransaction {} }
        }
        val log = db.reviews().allLog().single { it.kanji == borrowed }
        assertEquals(WordStacks.n4.id to 2, log.stack to log.grade)
        vm.leaveSession()
        db.withTransaction {}
    }

    @Test
    fun readingTypingAllAndThematicDecksDoNotOfferAnswerHelp() {
        install()
        gate()
        for (direction in listOf(WordDirection.Reading, WordDirection.Type)) {
            val vm = WordQuizViewModel(services)
            vm.ensureStarted(direction, false)
            if (direction == WordDirection.Reading) {
                val q = question(vm)
                assertTrue(q.kanjiHelp.isEmpty())
                vm.openReadingTip(q)
            } else {
                runBlocking { withTimeout(10_000) { while (vm.ui is WordQuizUi.Loading) delay(10) } }
                assertTrue(vm.ui is WordQuizUi.TypeQuestion)
                vm.onDraft("draft")
                assertEquals("draft", vm.draft)
            }
            assertNull(vm.readingTip)
        }
        for (deck in listOf(WordStacks.all, WordStacks.onomatopoeia)) {
            services.settings.setWordStack(deck.id)
            val vm = WordQuizViewModel(services)
            vm.ensureStarted(WordDirection.JpToEn, false)
            val q = question(vm)
            assertTrue(q.kanjiHelp.isEmpty())
            vm.openReadingTip(q)
            assertNull(vm.readingTip)
        }
    }
}
