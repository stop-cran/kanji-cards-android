package io.github.stopcran.kanji.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import io.github.stopcran.kanji.core.kana.KANA_SOURCE_ID
import io.github.stopcran.kanji.core.reading.ReadingCard
import io.github.stopcran.kanji.core.reading.ReadingKind
import kotlinx.coroutines.flow.Flow

/** List-valued columns are stored joined with this separator (never occurs in front-matter values). */
const val SEP = "\u001F"

fun List<String>.joinSep(): String = joinToString(SEP)
fun String.splitSep(): List<String> = if (isEmpty()) emptyList() else split(SEP)

@Entity(tableName = "kanji", primaryKeys = ["sourceId", "kanji"])
data class KanjiEntity(
    val sourceId: String,
    val kanji: String,
    val title: String,
    val jlpt: Int?,
    val tags: String,
    val strokeCount: Int?,
    val radical: String?,
    val phonetic: String?,
    val onyomi: String,
    val kunyomi: String,
    val distractors: String,
    val body: String,
    val strokesJson: String?,
    val position: Int,
    val quizOnyomi: String? = null,
    val quizKunyomi: String? = null,
    @ColumnInfo(defaultValue = "''") val quizExclusions: String = "",
)

@Entity(tableName = "words", primaryKeys = ["sourceId", "word"])
data class WordEntity(
    val sourceId: String,
    val word: String,
    val reading: String,
    val title: String,
    val type: String?,
    val kanji: String,
    val tags: String,
    val body: String,
    val jlpt: Int? = null,
    @ColumnInfo(defaultValue = "''") val quizExclusions: String = "",
    @ColumnInfo(defaultValue = "''") val quizDistractors: String = "",
    val image: String? = null,
    val imageScene: String? = null,
    val quizImage: String? = image,
    /** Typed-answer-only spelling hint; null when the content supplies none. */
    val typingHint: String? = null,
    /** Exact word IDs accepted only for this word's Type prompt; joined with the existing list separator. */
    @ColumnInfo(defaultValue = "''") val typingAlternatives: String = "",
)

/** A verified scene picture (WebP bytes), replaced together with the rest of the snapshot. */
@Entity(tableName = "word_images", primaryKeys = ["sourceId", "name"])
class ImageEntity(val sourceId: String, val name: String, val bytes: ByteArray)

@Entity(tableName = "word_scenes", primaryKeys = ["sourceId", "word", "id"])
data class WordSceneEntity(
    val sourceId: String,
    val word: String,
    val id: String,
    val sense: String,
    val image: String,
    val description: String,
    val quizEligible: Boolean,
    val imageHash: String,
    val position: Int,
)

@Entity(tableName = "articles", primaryKeys = ["sourceId", "slug"])
data class ArticleEntity(val sourceId: String, val slug: String, val title: String, val body: String)

@Entity(tableName = "kana_notes", primaryKeys = ["sourceId", "kana"])
data class KanaNoteEntity(val sourceId: String, val kana: String, val slug: String)

@Entity(tableName = "article_entries", primaryKeys = ["sourceId", "entry"])
data class ArticleEntryEntity(val sourceId: String, val entry: String, val slug: String)

/** One counters/<id>.json file stored as its original JSON; decoded by the counter quiz. */
@Entity(tableName = "counters", primaryKeys = ["sourceId", "id"])
data class CounterEntity(val sourceId: String, val id: String, val json: String, val position: Int)

/** One grammar exercise set stored in its validated, versioned JSON form. */
@Entity(tableName = "grammar_sets", primaryKeys = ["sourceId", "id"])
data class GrammarEntity(val sourceId: String, val id: String, val json: String, val position: Int)

@Entity(tableName = "grammar_focus")
data class GrammarFocusEntity(@PrimaryKey val sourceId: String, val revision: Long, val json: String)

/** Local-only response detail for the same single SRS answer in review_log. */
@Entity(
    tableName = "grammar_responses",
    indices = [Index(value = ["sourceId", "stack", "relationshipId"]), Index(value = ["exerciseId"])],
)
data class GrammarResponseEntity(
    @PrimaryKey val reviewLogId: Long,
    val sourceId: String,
    val stack: String,
    val exerciseId: String,
    val constructionId: String,
    val relationshipId: String,
    val promptType: String,
    val response: String,
    val correct: Boolean,
    val choiceSnapshot: String? = null,
)

/** Scheduling state per (content source, stack, kanji, mode); survives content updates and card edits. */
@Entity(tableName = "review_state", primaryKeys = ["sourceId", "stack", "kanji", "mode", "reading"])
data class ReviewStateEntity(
    val sourceId: String,
    val stack: String,
    val kanji: String,
    val mode: String,
    val phase: String,
    val stability: Double,
    val difficulty: Double,
    val dueMs: Long,
    val lastReviewMs: Long?,
    val reps: Int,
    val lapses: Int,
    /** Match key of the reading for the kanji readings modes; '' for every other mode. */
    @ColumnInfo(defaultValue = "''") val reading: String = "",
)

data class DurableReviewKey(val stack: String, val kanji: String, val mode: String, val reading: String)

/** Latest canonical answer to [kanji] in [mode] within a window (Counter cross-mode spacing, #164). */
/** First charges by the mode that made them (#163): the latest one and how many happened since the day start. */
data class ModeIntroductions(val mode: String, val lastAtMs: Long, val today: Int)

/** The latest study_sessions start per mode (#163). */
data class ModeStart(val mode: String, val lastAtMs: Long)

data class RecentModeAnswer(val kanji: String, val mode: String, val atMs: Long)

@Entity(
    tableName = "review_log",
    indices = [
        Index(value = ["sourceId", "stack", "kanji", "mode"]), Index(value = ["atMs"]), Index(value = ["sessionId"]),
        Index(value = ["sourceId", "stack", "mode", "atMs"]),
    ],
)
data class ReviewLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceId: String,
    val stack: String,
    val kanji: String,
    val mode: String,
    val grade: Int,
    val atMs: Long,
    @ColumnInfo(defaultValue = "''") val reading: String = "",
    val sessionId: String? = null,
    /** Null for historical or non-reading events; otherwise the prior per-reading state at recording time. */
    val previousReadingStarted: Boolean? = null,
)

@Entity(
    tableName = "jlpt_transition_checks",
    indices = [Index(value = ["sourceId", "dueMs"]), Index(value = ["sourceId", "kanji", "mode", "reading"])],
)
data class JlptTransitionCheckEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceId: String,
    val triggerKanji: String,
    val kanji: String,
    val mode: String,
    val reading: String,
    val dueMs: Long,
    val originalDueMs: Long,
    val completedAtMs: Long? = null,
    val cancelledAtMs: Long? = null,
)

@Entity(tableName = "study_sessions")
data class StudySessionEntity(
    @PrimaryKey val id: String,
    val sourceId: String,
    val stack: String,
    val mode: String,
    val extra: Boolean,
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val endReason: String? = null,
    val answered: Int? = null,
    val correct: Int? = null,
)

@Entity(tableName = "sync_meta", primaryKeys = ["sourceId"])
data class SyncMetaEntity(
    val sourceId: String,
    val contentVersion: String,
    val syncedAtMs: Long,
    val problems: Int,
    val grammarProblem: String? = null,
    val listeningProblem: String? = null,
    val grammarCurriculumJson: String? = null,
    val grammarCurriculumProblem: String? = null,
    @ColumnInfo(defaultValue = "0") val kanjiReadingParserEpoch: Int = 0,
    @ColumnInfo(defaultValue = "'en'") val baseLanguage: String = "en",
    @ColumnInfo(defaultValue = "'ja'") val targetLanguage: String = "ja",
    @ColumnInfo(defaultValue = "0") val kanjiMeaningParserEpoch: Int = 0,
    @ColumnInfo(defaultValue = "0") val readingParserEpoch: Int = 0,
    val readingProblem: String? = null,
    val contentRevision: String? = null,
    @ColumnInfo(defaultValue = "0") val wordParserEpoch: Int = 0,
    /** Effective-content fingerprints (#165 §2.4): `fv` is null exactly when no fingerprint was written. */
    val fv: String? = null,
    val fpg: String? = null,
    val fpc: String? = null,
    @ColumnInfo(defaultValue = "0") val articleParserEpoch: Int = 0,
    val importedBranch: String? = null,
)

/** Durable source authority for the last accepted candidate or intentional built-in selection. */
@Entity(tableName = "accepted_source")
data class AcceptedSourceEntity(
    @PrimaryKey val slot: Int = 1,
    val token: String,
    val sourceId: String,
    val url: String,
    val branch: String,
    val baseLanguage: String,
    val head: String,
    val grammarParserEpoch: Int,
    val counterParserEpoch: Int,
    val sceneParserEpoch: Int,
    val listeningParserEpoch: Int,
    val acceptedAtMs: Long,
)

@Dao
interface SourceAcceptanceDao {
    @Query("SELECT * FROM accepted_source WHERE slot = 1")
    suspend fun current(): AcceptedSourceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(value: AcceptedSourceEntity)
}

/**
 * Everything a content snapshot stores for one source. Media lists may be [LazyRows] over a read-through snapshot: Room
 * inserts them in [MEDIA_INSERT_BATCH]-row batches, so an import never holds every media file in memory (#149).
 */
data class ContentRows(
    val kanji: List<KanjiEntity>,
    val words: List<WordEntity>,
    val articles: List<ArticleEntity>,
    val counters: List<CounterEntity> = emptyList(),
    val images: List<ImageEntity> = emptyList(),
    val grammar: List<GrammarEntity> = emptyList(),
    val scenes: List<WordSceneEntity> = emptyList(),
    val listening: List<ListeningEntity> = emptyList(),
    val audio: List<ListeningAudioEntity> = emptyList(),
    val reading: List<ReadingEntity> = emptyList(),
    val readingImages: List<ReadingImageEntity> = emptyList(),
    val kanaNotes: List<KanaNoteEntity> = emptyList(),
    val articleEntries: List<ArticleEntryEntity> = emptyList(),
)

/** Rows built on access from [keys]; with a read-through media map each row's bytes are read only when Room inserts it. */
internal class LazyRows<K, T>(private val keys: List<K>, private val row: (K) -> T) : AbstractList<T>() {
    override val size: Int get() = keys.size
    override fun get(index: Int): T = row(keys[index])
}

/** Media rows per insert: per-file caps (at most 512 KiB of audio) bound a batch to a few MiB. */
internal const val MEDIA_INSERT_BATCH = 16

private fun <T> List<T>.inBatches(): Sequence<List<T>> = asSequence().chunked(MEDIA_INSERT_BATCH)

data class ContentAdmission(val ready: Boolean, val baseLanguage: String?)
data class KanjiLevel(val kanji: String, val jlpt: Int?)

private const val CONTENT_EXISTS =
    "EXISTS(SELECT 1 FROM sync_meta WHERE sourceId = :sourceId) " +
        "OR EXISTS(SELECT 1 FROM kanji WHERE sourceId = :sourceId) " +
        "OR EXISTS(SELECT 1 FROM words WHERE sourceId = :sourceId) " +
        "OR EXISTS(SELECT 1 FROM articles WHERE sourceId = :sourceId) " +
        "OR EXISTS(SELECT 1 FROM counters WHERE sourceId = :sourceId) " +
        "OR EXISTS(SELECT 1 FROM grammar_sets WHERE sourceId = :sourceId) " +
        "OR EXISTS(SELECT 1 FROM listening_passages WHERE sourceId = :sourceId) " +
        "OR EXISTS(SELECT 1 FROM listening_tasks WHERE sourceId = :sourceId)"

@Dao
interface ContentDao {
    @Query("SELECT * FROM kanji WHERE sourceId = :sourceId ORDER BY position")
    fun observeKanji(sourceId: String): Flow<List<KanjiEntity>>

    /** Home-screen variant: no article body; strokesJson is only '' (present) or NULL (absent). */
    @Query(
        "SELECT sourceId, kanji, title, jlpt, tags, strokeCount, radical, phonetic, onyomi, kunyomi, distractors, " +
            "'' AS body, CASE WHEN strokesJson IS NULL THEN NULL ELSE '' END AS strokesJson, position, quizOnyomi, quizKunyomi, quizExclusions " +
            "FROM kanji WHERE sourceId = :sourceId ORDER BY position"
    )
    fun observeKanjiLite(sourceId: String): Flow<List<KanjiEntity>>

    @Query(
        "SELECT sourceId, word, reading, title, type, kanji, tags, '' AS body, jlpt, quizExclusions, quizDistractors, image, imageScene, quizImage, " +
            "typingHint, typingAlternatives FROM words WHERE sourceId = :sourceId ORDER BY word"
    )
    fun observeWordsLite(sourceId: String): Flow<List<WordEntity>>

    @Query(
        "SELECT sourceId, word, reading, title, type, kanji, tags, '' AS body, jlpt, quizExclusions, quizDistractors, image, imageScene, quizImage, " +
            "typingHint, typingAlternatives FROM words WHERE sourceId = :sourceId ORDER BY word"
    )
    suspend fun wordsLite(sourceId: String): List<WordEntity>

    /** Same as [kanji] without the article body or stroke data (used by background work). */
    @Query(
        "SELECT sourceId, kanji, title, jlpt, tags, strokeCount, radical, phonetic, onyomi, kunyomi, distractors, " +
            "'' AS body, CASE WHEN strokesJson IS NULL THEN NULL ELSE '' END AS strokesJson, position, quizOnyomi, quizKunyomi, quizExclusions " +
            "FROM kanji WHERE sourceId = :sourceId ORDER BY position",
    )
    suspend fun kanjiLite(sourceId: String): List<KanjiEntity>

    @Query("SELECT * FROM kanji WHERE sourceId = :sourceId ORDER BY position")
    suspend fun kanji(sourceId: String): List<KanjiEntity>

    /** Exercise rows keep the captured article, but do not materialize stroke paths. */
    @Query(
        "SELECT sourceId, kanji, title, jlpt, tags, strokeCount, radical, phonetic, onyomi, kunyomi, distractors, " +
            "body, NULL AS strokesJson, position, quizOnyomi, quizKunyomi, quizExclusions FROM kanji WHERE sourceId = :sourceId ORDER BY position",
    )
    suspend fun kanjiForQuiz(sourceId: String): List<KanjiEntity>

    @Query("SELECT kanji, jlpt FROM kanji WHERE sourceId = :sourceId")
    suspend fun kanjiLevels(sourceId: String): List<KanjiLevel>

    @Query("SELECT * FROM kanji WHERE sourceId = :sourceId AND kanji = :kanji")
    suspend fun kanjiCard(sourceId: String, kanji: String): KanjiEntity?

    @Query("SELECT * FROM words WHERE sourceId = :sourceId ORDER BY word")
    suspend fun words(sourceId: String): List<WordEntity>

    @Query("SELECT * FROM words WHERE sourceId = :sourceId ORDER BY word")
    fun observeWords(sourceId: String): Flow<List<WordEntity>>

    @Query("SELECT * FROM words WHERE sourceId = :sourceId AND word = :word")
    suspend fun word(sourceId: String, word: String): WordEntity?

    @Query("SELECT * FROM words WHERE sourceId = :sourceId AND word IN (:ids)")
    suspend fun referencedWords(sourceId: String, ids: List<String>): List<WordEntity>

    @Query("SELECT * FROM articles WHERE sourceId = :sourceId AND slug = :slug")
    suspend fun article(sourceId: String, slug: String): ArticleEntity?

    @Query(
        "SELECT a.* FROM kana_notes n JOIN articles a USING(sourceId, slug) JOIN sync_meta m USING(sourceId) " +
            "WHERE n.sourceId = :sourceId AND n.kana = :kana AND m.importedBranch = :branch " +
            "AND m.contentRevision = :revision AND m.baseLanguage = :language AND m.articleParserEpoch >= " +
            io.github.stopcran.kanji.core.content.ContentParser.KANA_NOTE_PARSER_EPOCH +
            " AND NOT EXISTS (SELECT 1 FROM accepted_source WHERE sourceId != :sourceId OR branch != :branch)",
    )
    fun observeKanaNote(sourceId: String, branch: String, revision: String, language: String, kana: String): Flow<ArticleEntity?>

    @Query(
        "SELECT a.* FROM article_entries e JOIN articles a USING(sourceId, slug) JOIN sync_meta m USING(sourceId) " +
            "WHERE e.sourceId = :sourceId AND e.entry = :entry AND m.importedBranch = :branch " +
            "AND m.baseLanguage = :language AND m.articleParserEpoch >= " +
            io.github.stopcran.kanji.core.content.ContentParser.ARTICLE_ENTRY_PARSER_EPOCH +
            " AND NOT EXISTS (SELECT 1 FROM accepted_source WHERE sourceId != :sourceId OR branch != :branch)",
    )
    fun observeArticleEntry(sourceId: String, branch: String, language: String, entry: String): Flow<ArticleEntity?>

    @Query("SELECT COUNT(*) FROM words WHERE sourceId = :sourceId")
    fun observeWordCount(sourceId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM words WHERE sourceId = :sourceId")
    suspend fun wordCount(sourceId: String): Int

    @Query("SELECT COUNT(*) FROM kanji WHERE sourceId = :sourceId")
    suspend fun kanjiCount(sourceId: String): Int

    @Query("SELECT * FROM sync_meta WHERE sourceId = :sourceId")
    fun observeMeta(sourceId: String): Flow<SyncMetaEntity?>

    /** Metadata can be cleared by an upgrade while usable saved content remains. */
    @Query("SELECT " + CONTENT_EXISTS)
    fun observeContentReady(sourceId: String): Flow<Boolean>

    @Query(
        "SELECT " + CONTENT_EXISTS + " AS ready, " +
            "(SELECT baseLanguage FROM sync_meta WHERE sourceId = :sourceId) AS baseLanguage",
    )
    fun observeContentAdmission(sourceId: String): Flow<ContentAdmission>

    @Query("SELECT * FROM sync_meta WHERE sourceId = :sourceId")
    suspend fun meta(sourceId: String): SyncMetaEntity?

    @Query("DELETE FROM kanji WHERE sourceId = :sourceId")
    suspend fun clearKanji(sourceId: String)

    @Query("DELETE FROM words WHERE sourceId = :sourceId")
    suspend fun clearWords(sourceId: String)

    @Query("DELETE FROM articles WHERE sourceId = :sourceId")
    suspend fun clearArticles(sourceId: String)

    @Query("DELETE FROM kana_notes WHERE sourceId = :sourceId")
    suspend fun clearKanaNotes(sourceId: String)

    @Query("DELETE FROM counters WHERE sourceId = :sourceId")
    suspend fun clearCounters(sourceId: String)

    @Query("DELETE FROM article_entries WHERE sourceId = :sourceId")
    suspend fun clearArticleEntries(sourceId: String)

    @Query("DELETE FROM grammar_sets WHERE sourceId = :sourceId")
    suspend fun clearGrammar(sourceId: String)

    @Query("DELETE FROM word_images WHERE sourceId = :sourceId")
    suspend fun clearImages(sourceId: String)

    @Query("SELECT bytes FROM word_images WHERE sourceId = :sourceId AND name = :name")
    suspend fun imageBytes(sourceId: String, name: String): ByteArray?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertImages(items: List<ImageEntity>)

    @Query("SELECT * FROM word_scenes WHERE sourceId = :sourceId ORDER BY word, position")
    suspend fun wordScenes(sourceId: String): List<WordSceneEntity>

    @Query("SELECT * FROM word_scenes WHERE sourceId = :sourceId AND word = :word ORDER BY position")
    fun observeWordScenes(sourceId: String, word: String): Flow<List<WordSceneEntity>>

    @Query("SELECT * FROM word_scenes WHERE sourceId = :sourceId AND word = :word ORDER BY position")
    suspend fun scenesForWord(sourceId: String, word: String): List<WordSceneEntity>

    @Query("DELETE FROM word_scenes WHERE sourceId = :sourceId")
    suspend fun clearScenes(sourceId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertScenes(items: List<WordSceneEntity>)

    @Query("DELETE FROM listening_passages WHERE sourceId = :sourceId")
    suspend fun clearListening(sourceId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertListening(items: List<ListeningEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertListeningAudio(items: List<ListeningAudioEntity>)

    @Query("DELETE FROM reading_texts WHERE sourceId = :sourceId")
    suspend fun clearReading(sourceId: String)

    @Query("DELETE FROM reading_images WHERE sourceId = :sourceId")
    suspend fun clearReadingImages(sourceId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReading(items: List<ReadingEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReadingImages(items: List<ReadingImageEntity>)

    @Query("SELECT * FROM counters WHERE sourceId = :sourceId ORDER BY position")
    suspend fun counters(sourceId: String): List<CounterEntity>

    @Query("SELECT COUNT(*) FROM counters WHERE sourceId = :sourceId")
    suspend fun counterCount(sourceId: String): Int

    @Query("SELECT * FROM grammar_sets WHERE sourceId = :sourceId ORDER BY position")
    suspend fun grammar(sourceId: String): List<GrammarEntity>

    @Query("SELECT COUNT(*) FROM grammar_sets WHERE sourceId = :sourceId")
    suspend fun grammarCount(sourceId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCounters(items: List<CounterEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGrammar(items: List<GrammarEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertKanji(items: List<KanjiEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWords(items: List<WordEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertArticles(items: List<ArticleEntity>)

    @Insert
    suspend fun insertKanaNotes(items: List<KanaNoteEntity>)

    @Insert
    suspend fun insertArticleEntries(items: List<ArticleEntryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMeta(meta: SyncMetaEntity)

    @Query("UPDATE grammar_focus SET revision = revision + 1 WHERE sourceId = :sourceId")
    suspend fun invalidateGrammarFocus(sourceId: String)

    @Query("DELETE FROM grammar_readiness_status WHERE sourceId = :sourceId")
    suspend fun invalidateGrammarReadiness(sourceId: String)

    /** Atomic swap: readers never see a half-imported snapshot, and a failure leaves the last-known-good content. */
    @Transaction
    suspend fun replaceContent(sourceId: String, rows: ContentRows, meta: SyncMetaEntity) {
        clearKanji(sourceId)
        clearWords(sourceId)
        clearArticles(sourceId)
        clearKanaNotes(sourceId)
        clearArticleEntries(sourceId)
        clearCounters(sourceId)
        clearGrammar(sourceId)
        clearImages(sourceId)
        clearScenes(sourceId)
        clearListening(sourceId)
        clearReading(sourceId)
        clearReadingImages(sourceId)
        insertKanji(rows.kanji)
        insertWords(rows.words)
        insertArticles(rows.articles)
        insertKanaNotes(rows.kanaNotes)
        insertArticleEntries(rows.articleEntries)
        insertCounters(rows.counters)
        insertGrammar(rows.grammar)
        rows.images.inBatches().forEach { insertImages(it) }
        insertScenes(rows.scenes)
        insertListening(rows.listening)
        rows.audio.inBatches().forEach { insertListeningAudio(it) }
        insertReading(rows.reading)
        rows.readingImages.inBatches().forEach { insertReadingImages(it) }
        putMeta(meta)
        invalidateGrammarFocus(sourceId)
        invalidateGrammarReadiness(sourceId)
    }
}

@Dao
interface ReviewDao {
    @Insert
    suspend fun insertSession(session: StudySessionEntity)

    @Query("SELECT * FROM study_sessions ORDER BY startedAtMs, id")
    suspend fun allSessions(): List<StudySessionEntity>

    @Query("SELECT * FROM study_sessions WHERE id = :id")
    suspend fun session(id: String): StudySessionEntity?

    @Query(
        "UPDATE study_sessions SET endedAtMs = :atMs, endReason = :reason, answered = :answered, correct = :correct " +
            "WHERE id = :id AND endedAtMs IS NULL",
    )
    suspend fun endSession(id: String, atMs: Long, reason: String, answered: Int, correct: Int): Int

    @Query("SELECT * FROM grammar_focus WHERE sourceId = :sourceId")
    suspend fun grammarFocus(sourceId: String): GrammarFocusEntity?

    @Query("SELECT * FROM grammar_focus WHERE sourceId = :sourceId")
    fun observeGrammarFocus(sourceId: String): Flow<GrammarFocusEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putGrammarFocus(focus: GrammarFocusEntity)

    @Query("SELECT EXISTS(SELECT 1 FROM review_state WHERE sourceId = :sourceId AND stack = 'grammar' AND mode = 'Grammar' " +
        "AND kanji = :exerciseId AND reading = '' AND phase != 'New')")
    suspend fun grammarStarted(sourceId: String, exerciseId: String): Boolean

    @Query(
        "SELECT l.id, l.kanji AS exerciseId, l.grade, l.atMs, d.constructionId, d.relationshipId, d.promptType, d.correct, " +
            "CASE WHEN d.sourceId = l.sourceId AND d.stack = l.stack AND d.exerciseId = l.kanji AND l.reading = '' " +
            "THEN 1 ELSE 0 END AS identityMatches FROM review_log l LEFT JOIN grammar_responses d ON d.reviewLogId = l.id " +
            "WHERE l.sourceId = :sourceId AND l.stack = 'grammar' AND l.mode = 'Grammar' AND l.atMs >= :sinceMs ORDER BY l.atMs, l.id",
    )
    suspend fun grammarEvidence(sourceId: String, sinceMs: Long): List<io.github.stopcran.kanji.core.grammar.GrammarEvent>

    @Query(
        "SELECT l.id, l.kanji AS exerciseId, l.grade, l.atMs, d.constructionId, d.relationshipId, d.promptType, d.correct, " +
            "CASE WHEN d.sourceId = l.sourceId AND d.stack = l.stack AND d.exerciseId = l.kanji AND l.reading = '' " +
            "THEN 1 ELSE 0 END AS identityMatches FROM review_log l LEFT JOIN grammar_responses d ON d.reviewLogId = l.id " +
            "WHERE l.sourceId = :sourceId AND l.stack = 'grammar' AND l.mode = 'Grammar' AND l.atMs <= :untilMs " +
            "AND l.atMs >= :afterMs AND (l.atMs > :afterMs OR l.id > :afterId) ORDER BY l.atMs, l.id LIMIT :limit",
    )
    suspend fun grammarEvidencePage(
        sourceId: String, afterMs: Long, afterId: Long, untilMs: Long, limit: Int,
    ): List<io.github.stopcran.kanji.core.grammar.GrammarEvent>

    @Query("SELECT COALESCE(MAX(id), 0) FROM review_log")
    suspend fun latestReviewId(): Long

    // Keep the inter-page change check on the canonical ID range, not a scan of the source's full history.
    @Query(
        "SELECT EXISTS(SELECT 1 FROM review_log NOT INDEXED WHERE id > :afterId " +
            "AND sourceId = :sourceId AND stack = 'grammar' AND mode = 'Grammar')",
    )
    suspend fun hasGrammarHistoryAfter(sourceId: String, afterId: Long): Boolean

    @Query("SELECT * FROM grammar_readiness WHERE sourceId = :sourceId AND policyVersion = :policyVersion")
    suspend fun grammarReadiness(sourceId: String, policyVersion: Int): List<GrammarReadinessEntity>

    @Query("SELECT * FROM grammar_readiness WHERE sourceId = :sourceId")
    fun observeGrammarReadiness(sourceId: String): Flow<List<GrammarReadinessEntity>>

    @Query("SELECT * FROM grammar_readiness_status WHERE sourceId = :sourceId")
    suspend fun grammarReadinessStatus(sourceId: String): GrammarReadinessStatusEntity?

    @Query("SELECT * FROM grammar_readiness_status WHERE sourceId = :sourceId")
    fun observeGrammarReadinessStatus(sourceId: String): Flow<GrammarReadinessStatusEntity?>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGrammarReadiness(values: List<GrammarReadinessEntity>)

    @Query(
        "DELETE FROM grammar_readiness WHERE sourceId = :sourceId AND groupId = :groupId AND facetId = :facetId " +
            "AND policyVersion = :policyVersion AND attainedAtMs = :atMs",
    )
    suspend fun deleteGrammarReadinessAt(sourceId: String, groupId: String, facetId: String, policyVersion: Int, atMs: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putGrammarReadinessStatus(value: GrammarReadinessStatusEntity)

    @Query("SELECT * FROM review_state WHERE sourceId = :sourceId AND stack = :stack AND mode = :mode")
    suspend fun states(sourceId: String, stack: String, mode: String): List<ReviewStateEntity>

    @Query("SELECT DISTINCT kanji FROM review_state WHERE sourceId = :sourceId AND stack = :stack")
    suspend fun startedItems(sourceId: String, stack: String): List<String>

    @Query(
        "UPDATE review_state SET dueMs = :dueMs WHERE sourceId = :sourceId AND stack = :stack AND kanji = :kanji " +
            "AND mode = :mode AND reading = :reading AND phase != 'New' AND dueMs > :dueMs",
    )
    @Suppress("LongParameterList")
    suspend fun advanceDue(sourceId: String, stack: String, kanji: String, mode: String, reading: String, dueMs: Long): Int

    @Query("SELECT * FROM jlpt_transition_checks WHERE sourceId = :sourceId AND cancelledAtMs IS NULL " +
        "AND (completedAtMs IS NULL OR dueMs >= :sinceMs)")
    suspend fun transitionChecks(sourceId: String, sinceMs: Long): List<JlptTransitionCheckEntity>

    @Query("SELECT * FROM jlpt_transition_checks WHERE sourceId = :sourceId AND completedAtMs IS NULL AND cancelledAtMs IS NULL")
    suspend fun pendingTransitionChecks(sourceId: String): List<JlptTransitionCheckEntity>

    @Query("SELECT * FROM jlpt_transition_checks ORDER BY id")
    suspend fun allTransitionChecks(): List<JlptTransitionCheckEntity>

    @Insert
    suspend fun insertTransitionCheck(check: JlptTransitionCheckEntity)

    @Query(
        "UPDATE jlpt_transition_checks SET completedAtMs = :atMs WHERE sourceId = :sourceId AND kanji = :kanji " +
            "AND mode = :mode AND reading = :reading AND completedAtMs IS NULL AND cancelledAtMs IS NULL",
    )
    suspend fun completeTransitionCheck(sourceId: String, kanji: String, mode: String, reading: String, atMs: Long)

    @Query(
        "UPDATE review_state SET dueMs = :originalDueMs WHERE sourceId = :sourceId AND stack = 'kanji-jlpt' " +
            "AND kanji = :kanji AND mode = :mode AND reading = :reading AND dueMs = :reservedDueMs",
    )
    @Suppress("LongParameterList")
    suspend fun restoreTransitionDue(
        sourceId: String, kanji: String, mode: String, reading: String, reservedDueMs: Long, originalDueMs: Long,
    ): Int

    @Query("UPDATE jlpt_transition_checks SET cancelledAtMs = :atMs WHERE id = :id AND completedAtMs IS NULL AND cancelledAtMs IS NULL")
    suspend fun cancelTransitionCheck(id: Long, atMs: Long): Int

    @Query("SELECT * FROM review_state WHERE sourceId = :sourceId AND mode = :mode")
    suspend fun statesAcrossStacks(sourceId: String, mode: String): List<ReviewStateEntity>

    @Query("SELECT * FROM review_state WHERE sourceId = :sourceId AND stack = :stack AND mode = :mode")
    fun observeStates(sourceId: String, stack: String, mode: String): Flow<List<ReviewStateEntity>>

    /** Started cards of [mode] in the other stacks of the source, ready to fill a short practice session. */
    @Query("SELECT * FROM review_state WHERE sourceId = :sourceId AND mode = :mode AND stack != :stack AND stack != 'all' AND phase != 'New'")
    suspend fun borrowable(sourceId: String, mode: String, stack: String): List<ReviewStateEntity>

    @Query("SELECT * FROM review_state")
    suspend fun allStates(): List<ReviewStateEntity>

    @Query("SELECT * FROM review_log ORDER BY atMs, id")
    suspend fun allLog(): List<ReviewLogEntity>

    @Query(
        "SELECT stack, kanji, mode, reading FROM review_log WHERE sourceId = :sourceId AND grade > 1 AND atMs <= :nowMs " +
            "GROUP BY stack, kanji, mode, reading HAVING MAX(atMs) - MIN(atMs) >= 86400000",
    )
    suspend fun durableReviewKeys(sourceId: String, nowMs: Long): List<DurableReviewKey>

    /** Canonical answers since [sinceMs] in modes other than [mode], latest per item and mode; review_log holds only canonical answers. */
    @Query(
        "SELECT kanji, mode, MAX(atMs) AS atMs FROM review_log WHERE sourceId = :sourceId AND stack = :stack AND mode != :mode " +
            "AND atMs >= :sinceMs GROUP BY kanji, mode",
    )
    suspend fun recentOtherModeAnswers(sourceId: String, stack: String, mode: String, sinceMs: Long): List<RecentModeAnswer>

    @Query("SELECT * FROM grammar_responses ORDER BY reviewLogId")
    suspend fun allGrammarResponses(): List<GrammarResponseEntity>

    @Query("SELECT MAX(atMs) FROM review_log")
    suspend fun lastReviewMs(): Long?

    @Query("SELECT COUNT(*) FROM review_log WHERE atMs >= :sinceMs")
    suspend fun reviewsSince(sinceMs: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putState(state: ReviewStateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putLog(log: ReviewLogEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: ReviewLogEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putGrammarResponse(response: GrammarResponseEntity)

    @Query("SELECT COUNT(*) FROM (SELECT kanji FROM review_log WHERE sourceId = :sourceId AND stack = :stack AND mode = :mode GROUP BY kanji HAVING MIN(atMs) >= :sinceMs)")
    suspend fun newCardsIntroducedSince(sourceId: String, stack: String, mode: String, sinceMs: Long): Int

    /** First-ever introductions in the shared pool: Kana skills and reading cards count separately per mode. */
    @Query("SELECT COUNT(*) FROM (SELECT MIN(id) AS firstId, MIN(atMs) AS firstAt FROM review_log WHERE sourceId = :sourceId GROUP BY " +
        "CASE WHEN stack IN ('kanji-jlpt', 'jlpt-n5', 'jlpt-n4', 'jlpt-n3', 'jlpt-n2', 'jlpt-n1') " +
        "AND mode IN ('Quiz', 'Draw', 'KanjiOn', 'KanjiKun') THEN 'kanji-jlpt' ELSE stack END, kanji, reading, " +
        "CASE WHEN sourceId = '$KANA_SOURCE_ID' OR reading != '' THEN mode ELSE '' END) intro " +
        "JOIN review_log initial_log ON initial_log.id = intro.firstId WHERE intro.firstAt >= :sinceMs AND " +
        "(initial_log.mode NOT IN ('KanjiOn', 'KanjiKun') OR initial_log.reading = '' OR COALESCE(initial_log.previousReadingStarted, 0) = 0)")
    suspend fun itemsIntroducedSince(sourceId: String, sinceMs: Long): Int

    /** [itemsIntroducedSince]'s charges grouped by the mode of the review that first charged them, for allowance holds (#163). */
    @Query("SELECT initial_log.mode AS mode, MAX(intro.firstAt) AS lastAtMs, " +
        "SUM(CASE WHEN intro.firstAt >= :startOfDayMs THEN 1 ELSE 0 END) AS today FROM (SELECT MIN(id) AS firstId, MIN(atMs) AS firstAt " +
        "FROM review_log WHERE sourceId = :sourceId GROUP BY " +
        "CASE WHEN stack IN ('kanji-jlpt', 'jlpt-n5', 'jlpt-n4', 'jlpt-n3', 'jlpt-n2', 'jlpt-n1') " +
        "AND mode IN ('Quiz', 'Draw', 'KanjiOn', 'KanjiKun') THEN 'kanji-jlpt' ELSE stack END, kanji, reading, " +
        "CASE WHEN sourceId = '$KANA_SOURCE_ID' OR reading != '' THEN mode ELSE '' END) intro " +
        "JOIN review_log initial_log ON initial_log.id = intro.firstId WHERE " +
        "(initial_log.mode NOT IN ('KanjiOn', 'KanjiKun') OR initial_log.reading = '' OR COALESCE(initial_log.previousReadingStarted, 0) = 0) " +
        "GROUP BY initial_log.mode")
    suspend fun introductionsByMode(sourceId: String, startOfDayMs: Long): List<ModeIntroductions>

    /** The latest session start per mode since [sinceMs], ordinary or extra, including starts with an empty queue (#163). */
    @Query("SELECT mode, MAX(startedAtMs) AS lastAtMs FROM study_sessions WHERE sourceId = :sourceId AND startedAtMs >= :sinceMs GROUP BY mode")
    suspend fun sessionStartsByMode(sourceId: String, sinceMs: Long): List<ModeStart>

    /** Items of [stack] already charged against the allowance: any first review with an empty reading, in any mode (#163). */
    @Query("SELECT DISTINCT kanji FROM review_log WHERE sourceId = :sourceId AND stack = :stack AND reading = ''")
    suspend fun chargedItems(sourceId: String, stack: String): List<String>

    /** Cards that were reviewed before and are due at [nowMs], in any mode. */
    @Query("SELECT COUNT(*) FROM review_state WHERE sourceId = :sourceId AND phase != 'New' AND dueMs <= :nowMs " +
        "AND (:excludedMode IS NULL OR mode != :excludedMode)")
    suspend fun dueCount(sourceId: String, nowMs: Long, excludedMode: String? = null): Int

    @Query("SELECT atMs FROM review_log WHERE sourceId = :sourceId AND atMs >= :sinceMs AND (:excludedMode IS NULL OR mode != :excludedMode)")
    suspend fun reviewTimesSince(sourceId: String, sinceMs: Long, excludedMode: String? = null): List<Long>

    @Query("SELECT atMs FROM review_log WHERE sourceId IN (:sourceIds) AND atMs >= :sinceMs AND atMs < :untilMs")
    fun observeReviewTimes(sourceIds: List<String>, sinceMs: Long, untilMs: Long): Flow<List<Long>>

    @Query("SELECT atMs FROM review_log WHERE sourceId IN (:sourceIds) AND atMs >= :sinceMs AND atMs < :untilMs")
    suspend fun reviewTimes(sourceIds: List<String>, sinceMs: Long, untilMs: Long): List<Long>

    /** Reading cards (kanji + reading) whose first review happened since [sinceMs]; each used a unit of the daily budget. */
    @Query("SELECT COUNT(*) FROM (SELECT MIN(id) AS firstId, MIN(atMs) AS firstAt FROM review_log WHERE sourceId = :sourceId AND " +
        "(stack = :stack OR (:stack = 'kanji-jlpt' AND stack IN ('jlpt-n5', 'jlpt-n4', 'jlpt-n3', 'jlpt-n2', 'jlpt-n1'))) " +
        "AND mode IN ('KanjiOn', 'KanjiKun') AND reading != '' GROUP BY mode, kanji, reading) intro " +
        "JOIN review_log initial_log ON initial_log.id = intro.firstId WHERE intro.firstAt >= :sinceMs AND " +
        "COALESCE(initial_log.previousReadingStarted, 0) = 0")
    suspend fun readingCardsIntroducedSince(sourceId: String, stack: String, sinceMs: Long): Int

    /** Every answer of one source and stack in any mode, oldest first: the input of [io.github.stopcran.kanji.core.unlock.MeaningUnlock]. */
    @Query("SELECT id, atMs, kanji, mode, grade FROM review_log WHERE sourceId = :sourceId AND " +
        "(stack = :stack OR (:stack = 'kanji-jlpt' AND stack IN ('jlpt-n5', 'jlpt-n4', 'jlpt-n3', 'jlpt-n2', 'jlpt-n1') " +
        "AND mode IN ('Quiz', 'Draw', 'KanjiOn', 'KanjiKun'))) ORDER BY atMs, id")
    suspend fun unlockLog(sourceId: String, stack: String): List<io.github.stopcran.kanji.core.unlock.LogEvent>

    /** Kanji whose first meaning answer (any grade) was logged at or after [sinceMs]: the ones a focus batch counts. */
    @Query("SELECT kanji FROM review_log WHERE sourceId = :sourceId AND " +
        "(stack = :stack OR (:stack = 'kanji-jlpt' AND stack IN ('jlpt-n5', 'jlpt-n4', 'jlpt-n3', 'jlpt-n2', 'jlpt-n1'))) " +
        "AND mode = 'Quiz' GROUP BY kanji HAVING MIN(atMs) >= :sinceMs")
    suspend fun meaningIntroducedSince(sourceId: String, stack: String, sinceMs: Long): List<String>

    @Transaction
    suspend fun record(state: ReviewStateEntity, log: ReviewLogEntity): Long {
        putState(state)
        return insertLog(log)
    }

    @Transaction
    suspend fun recordGrammar(state: ReviewStateEntity, log: ReviewLogEntity, response: GrammarResponseEntity): Long {
        putState(state)
        val logId = insertLog(log)
        putGrammarResponse(response.copy(reviewLogId = logId))
        return logId
    }
}

@Database(
    entities = [
        KanjiEntity::class, WordEntity::class, ArticleEntity::class, CounterEntity::class, ImageEntity::class,
        GrammarEntity::class, GrammarResponseEntity::class, GrammarFocusEntity::class,
        GrammarReadinessEntity::class, GrammarReadinessStatusEntity::class,
        WordSceneEntity::class,
        ListeningEntity::class, ListeningAudioEntity::class, ListeningEncounterEntity::class,
        ListeningTaskEntity::class, ListeningTaskAssetEntity::class, ListeningAssetPinEntity::class,
        ListeningTaskIdentityEntity::class, ListeningExposureEntity::class, ListeningTaskSyncEntity::class,
        ListeningTaskEncounterEntity::class, ListeningAssessmentEntity::class,
        ReviewStateEntity::class, ReviewLogEntity::class, JlptTransitionCheckEntity::class, StudySessionEntity::class, SyncMetaEntity::class,
        AcceptedSourceEntity::class,
        ReadingEntity::class, ReadingImageEntity::class, ReadingReaderEntity::class, ReadingReaderImageEntity::class, ReadingReaderWordEntity::class,
        ReadingWordIntentEntity::class, ReadingProgressEntity::class, ReadingQuizEntity::class,
        SchedulingEventEntity::class, SchedulingLedgerEntity::class, KanaNoteEntity::class, ArticleEntryEntity::class,
    ],
    version = 33,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun content(): ContentDao
    abstract fun reviews(): ReviewDao
    abstract fun listening(): ListeningDao
    abstract fun listeningTasks(): ListeningTaskDao
    abstract fun sourceAcceptance(): SourceAcceptanceDao
    abstract fun reading(): ReadingDao
    abstract fun schedulingEvents(): SchedulingEventDao
    abstract fun schedulingLedger(): SchedulingLedgerDao
    abstract fun shadow(): ShadowDao
}

/** Typing-only spelling hints (#153); the epoch forces a reimport so hints reach caches of unchanged revisions. */
val MIGRATION_26_27 = object : androidx.room.migration.Migration(26, 27) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE words ADD COLUMN typingHint TEXT")
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN wordParserEpoch INTEGER NOT NULL DEFAULT 0")
    }
}

/** Prompt-specific accepted word spellings (#155). The new metadata defaults empty for every existing word. */
val MIGRATION_27_28 = object : androidx.room.migration.Migration(27, 28) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE words ADD COLUMN typingAlternatives TEXT NOT NULL DEFAULT ''")
    }
}

/** Additive scheduling telemetry table (#165); no existing table or row changes. */
val MIGRATION_28_29 = object : androidx.room.migration.Migration(28, 29) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `scheduling_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`sessionId` TEXT, `decisionId` TEXT, `seq` INTEGER NOT NULL, `atMs` INTEGER NOT NULL, `localDate` TEXT NOT NULL, " +
                "`zone` TEXT NOT NULL, `kind` TEXT NOT NULL, `reviewLogId` INTEGER, `payloadVersion` INTEGER NOT NULL, " +
                "`payloadJson` TEXT NOT NULL)",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_scheduling_events_sessionId_seq` ON `scheduling_events` (`sessionId`, `seq`)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_scheduling_events_atMs` ON `scheduling_events` (`atMs`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_scheduling_events_reviewLogId` ON `scheduling_events` (`reviewLogId`)")
    }
}

/** Domain content fingerprints (#165 Phase B §2.4); existing caches stay null (`v`) until their next accepted replacement. */
val MIGRATION_29_30 = object : androidx.room.migration.Migration(29, 30) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN fv TEXT")
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN fpg TEXT")
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN fpc TEXT")
    }
}

/** Scheduling ledger (#165 Phase B §9.5 item 7): an additive table whose state row starts with null coverage. */
val MIGRATION_30_31 = object : androidx.room.migration.Migration(30, 31) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `scheduling_ledger` (`key` TEXT NOT NULL, `kind` TEXT NOT NULL, `date` TEXT, " +
                "`gapTo` TEXT, `zone` TEXT, `zc` INTEGER NOT NULL, `ev` INTEGER NOT NULL, `ofJson` TEXT NOT NULL, " +
                "`late` INTEGER NOT NULL, `idle` INTEGER NOT NULL, `ls` INTEGER NOT NULL, `lb` INTEGER NOT NULL, " +
                "`tlJson` TEXT NOT NULL, `coverageStart` TEXT, `prunedThrough` TEXT, PRIMARY KEY(`key`))",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_scheduling_ledger_kind_date` ON `scheduling_ledger` (`kind`, `date`)")
        db.execSQL(
            "INSERT INTO scheduling_ledger (`key`, kind, date, gapTo, zone, zc, ev, ofJson, late, idle, ls, lb, tlJson, " +
                "coverageStart, prunedThrough) VALUES ('state', 'state', NULL, NULL, NULL, 0, 0, '{}', 0, 0, 0, 0, '{}', NULL, NULL)",
        )
    }
}

val MIGRATION_31_32 = object : androidx.room.migration.Migration(31, 32) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN articleParserEpoch INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN importedBranch TEXT")
        db.execSQL("CREATE TABLE kana_notes (sourceId TEXT NOT NULL, kana TEXT NOT NULL, slug TEXT NOT NULL, PRIMARY KEY(sourceId, kana))")
    }
}

val MIGRATION_32_33 = object : androidx.room.migration.Migration(32, 33) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE article_entries (sourceId TEXT NOT NULL, entry TEXT NOT NULL, slug TEXT NOT NULL, " +
                "PRIMARY KEY(sourceId, entry))",
        )
    }
}

val MIGRATION_22_23 = object : androidx.room.migration.Migration(22, 23) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN contentRevision TEXT")
        db.execSQL(
            "CREATE TABLE reading_readers_v23 (sourceId TEXT NOT NULL, textId TEXT NOT NULL, branch TEXT NOT NULL, " +
                "revision TEXT, contentVersion TEXT NOT NULL, contentJson TEXT NOT NULL, contentHash TEXT NOT NULL, wordsJson TEXT NOT NULL, " +
                "openedAtMs INTEGER NOT NULL, sectionIndex INTEGER NOT NULL, scrollOffset INTEGER NOT NULL, furigana INTEGER NOT NULL, " +
                "completedAtMs INTEGER, captureId TEXT NOT NULL, PRIMARY KEY(sourceId, textId, captureId))",
        )
        db.execSQL(
            "INSERT INTO reading_readers_v23 SELECT sourceId, textId, branch, revision, contentVersion, contentJson, contentHash, " +
                "wordsJson, openedAtMs, sectionIndex, scrollOffset, furigana, completedAtMs, contentHash FROM reading_readers",
        )
        db.execSQL(
            "CREATE TABLE reading_reader_images_v23 (sourceId TEXT NOT NULL, textId TEXT NOT NULL, captureId TEXT NOT NULL, path TEXT NOT NULL, " +
                "sha256 TEXT NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY(sourceId, textId, captureId, path))",
        )
        db.execSQL(
            "INSERT INTO reading_reader_images_v23 SELECT i.sourceId, i.textId, r.contentHash, i.path, i.sha256, i.bytes " +
                "FROM reading_reader_images i JOIN reading_readers r ON i.sourceId = r.sourceId AND i.textId = r.textId",
        )
        db.execSQL("DROP TABLE reading_reader_images")
        db.execSQL("DROP TABLE reading_readers")
        db.execSQL("ALTER TABLE reading_readers_v23 RENAME TO reading_readers")
        db.execSQL("ALTER TABLE reading_reader_images_v23 RENAME TO reading_reader_images")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS reading_word_intents (sourceId TEXT NOT NULL, word TEXT NOT NULL, token TEXT NOT NULL, " +
                "requestedAtMs INTEGER NOT NULL, PRIMARY KEY(sourceId, word))",
        )
        createReadingQuizTables(db)
    }
}

val MIGRATION_21_22 = object : androidx.room.migration.Migration(21, 22) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN readingParserEpoch INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN readingProblem TEXT")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS reading_texts (sourceId TEXT NOT NULL, id TEXT NOT NULL, json TEXT NOT NULL, " +
                "contentHash TEXT NOT NULL, title TEXT NOT NULL, jlpt INTEGER NOT NULL, position INTEGER NOT NULL, PRIMARY KEY(sourceId, id))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS reading_images (sourceId TEXT NOT NULL, path TEXT NOT NULL, sha256 TEXT NOT NULL, " +
                "bytes BLOB NOT NULL, PRIMARY KEY(sourceId, path))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS reading_readers (sourceId TEXT NOT NULL, textId TEXT NOT NULL, branch TEXT NOT NULL, " +
                "revision TEXT, contentVersion TEXT NOT NULL, contentJson TEXT NOT NULL, contentHash TEXT NOT NULL, wordsJson TEXT NOT NULL, " +
                "openedAtMs INTEGER NOT NULL, sectionIndex INTEGER NOT NULL, scrollOffset INTEGER NOT NULL, furigana INTEGER NOT NULL, " +
                "completedAtMs INTEGER, PRIMARY KEY(sourceId, textId))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS reading_reader_images (sourceId TEXT NOT NULL, textId TEXT NOT NULL, path TEXT NOT NULL, " +
                "sha256 TEXT NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY(sourceId, textId, path))",
        )
    }
}

val MIGRATION_22_25 = object : androidx.room.migration.Migration(22, 25) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        val identity = db.query("SELECT identity_hash FROM room_master_table WHERE id = 42").use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        when (identity) {
            READING_22_IDENTITY -> Unit
            QUEUE_22_IDENTITY -> MIGRATION_21_25.migrate(db)
            else -> error("Unsupported version 22 database identity; migration refused")
        }
    }
}

val MIGRATION_21_25 = object : androidx.room.migration.Migration(21, 25) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        MIGRATION_21_22.migrate(db)
    }
}

val MIGRATION_20_21 = object : androidx.room.migration.Migration(20, 21) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE review_log ADD COLUMN previousReadingStarted INTEGER")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS jlpt_transition_checks (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "sourceId TEXT NOT NULL, triggerKanji TEXT NOT NULL, kanji TEXT NOT NULL, mode TEXT NOT NULL, " +
                "reading TEXT NOT NULL, dueMs INTEGER NOT NULL, originalDueMs INTEGER NOT NULL, " +
                "completedAtMs INTEGER, cancelledAtMs INTEGER)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_jlpt_transition_checks_sourceId_dueMs ON jlpt_transition_checks (sourceId, dueMs)")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_jlpt_transition_checks_sourceId_kanji_mode_reading " +
                "ON jlpt_transition_checks (sourceId, kanji, mode, reading)",
        )
        db.execSQL(
            "INSERT INTO review_state (sourceId, stack, kanji, mode, phase, stability, difficulty, dueMs, lastReviewMs, reps, lapses, reading) " +
                "SELECT s.sourceId, 'kanji-jlpt', s.kanji, s.mode, s.phase, s.stability, s.difficulty, s.dueMs, s.lastReviewMs, s.reps, s.lapses, s.reading " +
                "FROM review_state s WHERE s.stack IN ('jlpt-n5', 'jlpt-n4', 'jlpt-n3', 'jlpt-n2', 'jlpt-n1') " +
                "AND s.mode IN ('Quiz', 'Draw', 'KanjiOn', 'KanjiKun') AND NOT EXISTS (" +
                "SELECT 1 FROM review_state t WHERE t.sourceId = s.sourceId AND t.kanji = s.kanji AND t.mode = s.mode AND t.reading = s.reading " +
                "AND t.stack IN ('jlpt-n5', 'jlpt-n4', 'jlpt-n3', 'jlpt-n2', 'jlpt-n1') AND (" +
                "COALESCE(t.lastReviewMs, -1) > COALESCE(s.lastReviewMs, -1) OR " +
                "(COALESCE(t.lastReviewMs, -1) = COALESCE(s.lastReviewMs, -1) AND (" +
                "(CASE WHEN t.phase = 'New' THEN 0 ELSE 1 END) > (CASE WHEN s.phase = 'New' THEN 0 ELSE 1 END) OR " +
                "((CASE WHEN t.phase = 'New' THEN 0 ELSE 1 END) = (CASE WHEN s.phase = 'New' THEN 0 ELSE 1 END) AND " +
                "(t.reps > s.reps OR (t.reps = s.reps AND t.stack < s.stack)))))))",
        )
        db.execSQL(
            "DELETE FROM review_state WHERE stack IN ('jlpt-n5', 'jlpt-n4', 'jlpt-n3', 'jlpt-n2', 'jlpt-n1') " +
                "AND mode IN ('Quiz', 'Draw', 'KanjiOn', 'KanjiKun')",
        )
    }
}

val MIGRATION_19_20 = object : androidx.room.migration.Migration(19, 20) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE kanji ADD COLUMN quizExclusions TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN kanjiMeaningParserEpoch INTEGER NOT NULL DEFAULT 0")
    }
}

val MIGRATION_18_19 = object : androidx.room.migration.Migration(18, 19) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS accepted_source (slot INTEGER NOT NULL PRIMARY KEY, token TEXT NOT NULL, " +
                "sourceId TEXT NOT NULL, url TEXT NOT NULL, branch TEXT NOT NULL, baseLanguage TEXT NOT NULL, head TEXT NOT NULL, " +
                "grammarParserEpoch INTEGER NOT NULL, counterParserEpoch INTEGER NOT NULL, sceneParserEpoch INTEGER NOT NULL, " +
                "listeningParserEpoch INTEGER NOT NULL, acceptedAtMs INTEGER NOT NULL)",
        )
    }
}

val MIGRATION_16_17 = object : androidx.room.migration.Migration(16, 17) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE kanji ADD COLUMN quizOnyomi TEXT")
        db.execSQL("ALTER TABLE kanji ADD COLUMN quizKunyomi TEXT")
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN kanjiReadingParserEpoch INTEGER NOT NULL DEFAULT 0")
    }
}

val MIGRATION_17_18 = object : androidx.room.migration.Migration(17, 18) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN baseLanguage TEXT NOT NULL DEFAULT 'en'")
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN targetLanguage TEXT NOT NULL DEFAULT 'ja'")
    }
}

val MIGRATION_13_14 = object : androidx.room.migration.Migration(13, 14) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN grammarCurriculumJson TEXT")
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN grammarCurriculumProblem TEXT")
    }
}

val MIGRATION_11_12 = object : androidx.room.migration.Migration(11, 12) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE grammar_responses ADD COLUMN choiceSnapshot TEXT")
    }
}

val MIGRATION_10_11 = object : androidx.room.migration.Migration(10, 11) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE review_log ADD COLUMN sessionId TEXT")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_review_log_sessionId ON review_log (sessionId)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS study_sessions (id TEXT NOT NULL PRIMARY KEY, sourceId TEXT NOT NULL, stack TEXT NOT NULL, " +
                "mode TEXT NOT NULL, extra INTEGER NOT NULL, startedAtMs INTEGER NOT NULL, endedAtMs INTEGER, endReason TEXT, " +
                "answered INTEGER, correct INTEGER)",
        )
    }
}

val MIGRATION_9_10 = object : androidx.room.migration.Migration(9, 10) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE words ADD COLUMN quizImage TEXT")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS word_scenes (sourceId TEXT NOT NULL, word TEXT NOT NULL, id TEXT NOT NULL, " +
                "sense TEXT NOT NULL, image TEXT NOT NULL, description TEXT NOT NULL, quizEligible INTEGER NOT NULL, " +
                "imageHash TEXT NOT NULL, position INTEGER NOT NULL, PRIMARY KEY(sourceId, word, id))",
        )
        db.query(
            "SELECT w.sourceId, w.word, w.image, w.imageScene, i.bytes FROM words w " +
                "JOIN word_images i ON i.sourceId = w.sourceId AND i.name = substr(w.image, 8) " +
                "WHERE w.image IS NOT NULL AND w.imageScene IS NOT NULL",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val source = cursor.getString(0)
                val word = cursor.getString(1)
                val image = cursor.getString(2)
                db.execSQL(
                    "INSERT INTO word_scenes VALUES (?, ?, 'legacy', 'Illustrated usage', ?, ?, 1, ?, 0)",
                    arrayOf(source, word, image, cursor.getString(3),
                        io.github.stopcran.kanji.core.content.ContentParser.rawSha256(cursor.getBlob(4))),
                )
                db.execSQL("UPDATE words SET quizImage = ? WHERE sourceId = ? AND word = ?", arrayOf(image, source, word))
            }
        }
    }
}

val MIGRATION_8_9 = object : androidx.room.migration.Migration(8, 9) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS grammar_focus (sourceId TEXT NOT NULL, revision INTEGER NOT NULL, json TEXT NOT NULL, PRIMARY KEY(sourceId))")
        db.execSQL("ALTER TABLE sync_meta ADD COLUMN grammarProblem TEXT")
    }
}

/** Grammar practice content and local response details; existing scheduling records remain unchanged. */
val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS grammar_sets (sourceId TEXT NOT NULL, id TEXT NOT NULL, json TEXT NOT NULL, " +
                "position INTEGER NOT NULL, PRIMARY KEY(sourceId, id))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS grammar_responses (reviewLogId INTEGER NOT NULL, sourceId TEXT NOT NULL, stack TEXT NOT NULL, " +
                "exerciseId TEXT NOT NULL, constructionId TEXT NOT NULL, relationshipId TEXT NOT NULL, promptType TEXT NOT NULL, " +
                "response TEXT NOT NULL, correct INTEGER NOT NULL, PRIMARY KEY(reviewLogId))",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_grammar_responses_sourceId_stack_relationshipId ON grammar_responses (sourceId, stack, relationshipId)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_grammar_responses_exerciseId ON grammar_responses (exerciseId)")
        db.execSQL("DELETE FROM sync_meta")
    }
}

/** v1 had a single stack; its state becomes the "all" stack. */
val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE review_state_new (sourceId TEXT NOT NULL, stack TEXT NOT NULL, kanji TEXT NOT NULL, mode TEXT NOT NULL, " +
                "phase TEXT NOT NULL, stability REAL NOT NULL, difficulty REAL NOT NULL, dueMs INTEGER NOT NULL, lastReviewMs INTEGER, " +
                "reps INTEGER NOT NULL, lapses INTEGER NOT NULL, PRIMARY KEY(sourceId, stack, kanji, mode))",
        )
        db.execSQL(
            "INSERT INTO review_state_new SELECT sourceId, 'all', kanji, mode, phase, stability, difficulty, dueMs, lastReviewMs, reps, lapses FROM review_state",
        )
        db.execSQL("DROP TABLE review_state")
        db.execSQL("ALTER TABLE review_state_new RENAME TO review_state")
        db.execSQL("ALTER TABLE review_log ADD COLUMN stack TEXT NOT NULL DEFAULT 'all'")
    }
}

/** Keep content and review state; reimport even an unchanged snapshot to pick up previously ignored word metadata. */
val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE words ADD COLUMN jlpt INTEGER")
        db.execSQL("ALTER TABLE words ADD COLUMN quizExclusions TEXT NOT NULL DEFAULT ''")
        db.execSQL("DELETE FROM sync_meta")
    }
}

/** Curated word distractors: keep review state, reimport an unchanged snapshot so the new field is read. */
val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE words ADD COLUMN quizDistractors TEXT NOT NULL DEFAULT ''")
        db.execSQL("DELETE FROM sync_meta")
    }
}

/** Counter-usage cards: add their table and reimport an unchanged snapshot so existing installs pick them up. */
val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS counters (sourceId TEXT NOT NULL, id TEXT NOT NULL, json TEXT NOT NULL, " +
                "position INTEGER NOT NULL, PRIMARY KEY(sourceId, id))",
        )
        db.execSQL("DELETE FROM sync_meta")
    }
}

/** Word scene pictures: add the image columns and table, and reimport an unchanged snapshot so existing installs fetch them. */
val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE words ADD COLUMN image TEXT")
        db.execSQL("ALTER TABLE words ADD COLUMN imageScene TEXT")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS word_images (sourceId TEXT NOT NULL, name TEXT NOT NULL, bytes BLOB NOT NULL, " +
                "PRIMARY KEY(sourceId, name))",
        )
        db.execSQL("DELETE FROM sync_meta")
    }
}

/**
 * Kanji readings are scheduled per reading. The state of each (kanji, kind) is copied to every reading card of that kanji and kind;
 * the old per-kind rows go away. Orphaned states (kanji no longer in the corpus) and states of a kanji with no readings of that kind
 * are retired, because there is no reading card to carry them. Also adds the review_log indexes.
 */
val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE review_state_new (sourceId TEXT NOT NULL, stack TEXT NOT NULL, kanji TEXT NOT NULL, mode TEXT NOT NULL, " +
                "phase TEXT NOT NULL, stability REAL NOT NULL, difficulty REAL NOT NULL, dueMs INTEGER NOT NULL, lastReviewMs INTEGER, " +
                "reps INTEGER NOT NULL, lapses INTEGER NOT NULL, reading TEXT NOT NULL DEFAULT '', PRIMARY KEY(sourceId, stack, kanji, mode, reading))",
        )
        db.execSQL(
            "INSERT INTO review_state_new SELECT sourceId, stack, kanji, mode, phase, stability, difficulty, dueMs, lastReviewMs, reps, lapses, '' " +
                "FROM review_state WHERE mode NOT IN ('KanjiOn', 'KanjiKun')",
        )
        val legacy = ArrayList<Array<Any?>>()
        db.query(
            "SELECT s.sourceId, s.stack, s.kanji, s.mode, s.phase, s.stability, s.difficulty, s.dueMs, s.lastReviewMs, s.reps, s.lapses, k.onyomi, k.kunyomi " +
                "FROM review_state s JOIN kanji k ON k.sourceId = s.sourceId AND k.kanji = s.kanji WHERE s.mode IN ('KanjiOn', 'KanjiKun')",
        ).use { c ->
            while (c.moveToNext()) {
                val kind = if (c.getString(3) == "KanjiOn") ReadingKind.On else ReadingKind.Kun
                val card = ReadingCard(c.getString(2), c.getString(11).splitSep(), c.getString(12).splitSep())
                for (key in card.quizKeys(kind)) {
                    legacy += arrayOf(
                        c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getDouble(5), c.getDouble(6),
                        c.getLong(7), if (c.isNull(8)) null else c.getLong(8), c.getInt(9), c.getInt(10), key,
                    )
                }
            }
        }
        legacy.forEach {
            db.execSQL("INSERT OR REPLACE INTO review_state_new VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", it)
        }
        db.execSQL("DROP TABLE review_state")
        db.execSQL("ALTER TABLE review_state_new RENAME TO review_state")
        db.execSQL("ALTER TABLE review_log ADD COLUMN reading TEXT NOT NULL DEFAULT ''")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_review_log_sourceId_stack_kanji_mode ON review_log (sourceId, stack, kanji, mode)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_review_log_atMs ON review_log (atMs)")
    }
}
