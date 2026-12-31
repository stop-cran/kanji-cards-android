package io.github.stopcran.kanji.data

import io.github.stopcran.kanji.core.content.RepoSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** One small, source-tagged admission snapshot for ordinary navigation; no per-source memory cache. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ContentAdmissionStore(db: AppDatabase, settings: Settings, scope: CoroutineScope) {
    private val dao = db.content()
    val current = settings.source.flatMapLatest { source ->
        dao.observeContentAdmission(source.id).distinctUntilChanged().map { source to it }
    }.stateIn(scope, SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000, replayExpirationMillis = 0), null)

    fun observe(source: RepoSource) = current.map { it?.takeIf { (selected, _) -> selected == source }?.second }
        .filterNotNull().distinctUntilChanged()
}
