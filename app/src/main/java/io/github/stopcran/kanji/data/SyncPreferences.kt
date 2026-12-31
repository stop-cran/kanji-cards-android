package io.github.stopcran.kanji.data

import android.content.SharedPreferences
import io.github.stopcran.kanji.core.content.RepoSource

/** Legacy sync hints only; accepted content/catalog metadata remains in its Room transaction. */
class SyncPreferences internal constructor(
    private val prefs: SharedPreferences,
    private val onGrammarEpochChanged: (String, Int) -> Unit,
) {
    fun grammarParserEpoch(sourceId: String): Int = prefs.getInt("$GRAMMAR_EPOCH$sourceId", 0)

    internal fun grammarSources(): Set<String> =
        prefs.all.keys.filter { it.startsWith(GRAMMAR_EPOCH) }.mapTo(hashSetOf()) { it.removePrefix(GRAMMAR_EPOCH) }

    fun setGrammarParserEpoch(sourceId: String, epoch: Int) {
        putEpoch(GRAMMAR_EPOCH, sourceId, epoch)
        onGrammarEpochChanged(sourceId, epoch)
    }

    fun sceneParserEpoch(sourceId: String): Int = prefs.getInt("sceneParserEpoch:$sourceId", 0)
    fun listeningParserEpoch(sourceId: String): Int = prefs.getInt("listeningParserEpoch:$sourceId", 0)
    fun counterParserEpoch(sourceId: String): Int = prefs.getInt("counterParserEpoch:$sourceId", 0)

    fun setSceneParserEpoch(sourceId: String, epoch: Int) = putEpoch("sceneParserEpoch:", sourceId, epoch)
    fun setListeningParserEpoch(sourceId: String, epoch: Int) = putEpoch("listeningParserEpoch:", sourceId, epoch)
    fun setCounterParserEpoch(sourceId: String, epoch: Int) = putEpoch("counterParserEpoch:", sourceId, epoch)

    fun baseLanguage(sourceId: String): String? = prefs.getString("baseLanguage:$sourceId", null)

    /** Binds a repository to its first accepted language; a branch cannot silently switch editions. */
    @Synchronized
    fun bindBaseLanguage(sourceId: String, language: String): Boolean {
        require(language in setOf("en", "ru"))
        val accepted = baseLanguage(sourceId)
        if (accepted != null && accepted != language) return false
        prefs.edit().putString("baseLanguage:$sourceId", language).commit()
        return true
    }

    private fun putEpoch(prefix: String, sourceId: String, epoch: Int) {
        require(epoch >= 0) { "Parser epoch must not be negative." }
        prefs.edit().putInt("$prefix$sourceId", epoch).apply()
    }

    fun syncedCommit(source: RepoSource): String? = prefs.getString("sha:${key(source)}", null)
    fun setSyncedCommit(source: RepoSource, sha: String) = prefs.edit().putString("sha:${key(source)}", sha).apply()
    fun clearSyncedCommit(source: RepoSource) = prefs.edit().remove("sha:${key(source)}").apply()

    fun headEtag(source: RepoSource): Pair<String, String>? =
        prefs.getString("etag:${key(source)}", null)?.split('|')?.takeIf { it.size == 2 }?.let { it[0] to it[1] }

    fun setHeadEtag(source: RepoSource, etag: String, sha: String) =
        prefs.edit().putString("etag:${key(source)}", "$etag|$sha").apply()

    fun fallbackAttemptMs(source: RepoSource): Long = prefs.getLong("fallback:${key(source)}", 0)
    fun setFallbackAttemptMs(source: RepoSource, ms: Long) = prefs.edit().putLong("fallback:${key(source)}", ms).apply()

    /** Network-attempt hint, not accepted content or revision authority. */
    internal fun lastAutomaticAttemptMs(source: RepoSource): Long? =
        prefs.getLong("automaticCheck:${key(source)}", -1).takeIf { it >= 0 }

    internal fun recordAutomaticAttempt(source: RepoSource, nowMs: Long) {
        prefs.edit().putLong("automaticCheck:${key(source)}", nowMs).apply()
    }

    private fun key(source: RepoSource) = "${source.id}@${source.branch}"

    private companion object {
        const val GRAMMAR_EPOCH = "grammarParserEpoch:"
    }
}
