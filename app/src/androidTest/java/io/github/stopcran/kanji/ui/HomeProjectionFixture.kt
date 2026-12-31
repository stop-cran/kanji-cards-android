package io.github.stopcran.kanji.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import io.github.stopcran.kanji.Services
import io.github.stopcran.kanji.data.RoomHomeRepository
import kotlinx.coroutines.flow.flowOf
import java.time.Clock

/** Collect the production projection against a fixture's Room database and clock, only while the fixture is composed. */
@Composable
internal fun rememberFixtureHomeData(services: Services, clock: Clock = Clock.systemDefaultZone()): HomeData = key(services, clock) {
    val producer = remember { HomeStateProducer(RoomHomeRepository(services.db, services.settings), flowOf(emptyMap()), clock) }
    val source by services.settings.source.collectAsState()
    val state by producer.states.collectAsState(HomeState.loading(source))
    state.takeIf { it.selection?.source == source }?.data ?: HomeData.loading(source.id)
}
