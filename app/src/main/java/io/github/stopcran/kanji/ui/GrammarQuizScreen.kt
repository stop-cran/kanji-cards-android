package io.github.stopcran.kanji.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import io.github.stopcran.kanji.R
import io.github.stopcran.kanji.KanjiApp
import io.github.stopcran.kanji.core.content.RepoSource
import io.github.stopcran.kanji.core.grammar.GrammarPracticeTarget
import io.github.stopcran.kanji.data.grammarChanges
import kotlinx.coroutines.flow.collectLatest

@Composable
fun GrammarQuizScreen(
    sessionKey: String,
    onBack: () -> Unit,
    onOpenDoc: (String, String, String?) -> Unit,
    onPracticeMore: () -> Unit,
    onOpenTopic: (GrammarPracticeTarget) -> Unit,
    onBrowse: () -> Unit,
    target: GrammarPracticeTarget? = null,
    interrupted: Boolean = false,
    vm: GrammarQuizViewModel = serviceViewModel(sessionKey) { GrammarQuizViewModel(it, target = target) },
) {
    LaunchedEffect(sessionKey) { vm.ensureStarted(sessionKey.endsWith(":extra"), interrupted) }
    if (target != null) GrammarPreviewUpdates(vm, sessionKey)
    val holder = rememberSaveableStateHolder()
    val article = vm.lookupArticle
    val details = target != null && vm.approvedPractice == null
    val returningToTopic = target != null && !details
    BackHandler(enabled = returningToTopic) { onPracticeMore() }
    holder.SaveableStateProvider(when {
        article != null -> "vocabulary:${article.word}"
        details -> "details"
        else -> "question:$sessionKey"
    }) {
        if (article != null) {
            GrammarVocabularyArticle(article, vm::closeLookupArticle) { onOpenDoc(vm.sourceId, it, null) }
        } else if (details) {
            GrammarTopicDetails(vm, requireNotNull(target), sessionKey, onBack, onOpenDoc, onOpenTopic, onBrowse)
        } else {
            GrammarSessionBody(vm, sessionKey, if (returningToTopic) onPracticeMore else onBack, onOpenDoc, onPracticeMore)
        }
    }
}

@Composable
private fun GrammarPreviewUpdates(vm: GrammarQuizViewModel, sessionKey: String) {
    val app = LocalContext.current.applicationContext as KanjiApp
    val source by app.settings.source.collectAsState()
    val preferences by app.settings.grammarPreferences.collectAsState()
    val daily by app.settings.dailyNewCards.collectAsState()
    val week by app.settings.weekPlan.collectAsState()
    LaunchedEffect(sessionKey, source, preferences[source.id], daily, week) {
        app.db.grammarChanges(source.id).collectLatest { vm.refreshTargeted() }
    }
}

@Composable
private fun GrammarTopicDetails(
    vm: GrammarQuizViewModel,
    target: GrammarPracticeTarget,
    sessionKey: String,
    onBack: () -> Unit,
    onOpenDoc: (String, String, String?) -> Unit,
    onOpenTopic: (GrammarPracticeTarget) -> Unit,
    onBrowse: () -> Unit,
) {
    val app = LocalContext.current.applicationContext as KanjiApp
    val source = remember(target) { requireNotNull(RepoSource.parse("https://github.com/${target.sourceId}", target.branch)) }
    val (actions, message) = rememberGrammarMapActions(app, source, { destination ->
        val next = destination.target()
        if (next == null) onBrowse() else onOpenTopic(next)
    }, { path, label -> onOpenDoc(target.sourceId, path, label) })
    val state = vm.ui
    val loaded = when (state) {
        is GrammarUi.Preview -> GrammarMapState.Ready(requireNotNull(vm.practiceDetails))
        is GrammarUi.Empty -> GrammarMapState.Unavailable(grammarMessageText(state.message))
        else -> GrammarMapState.Loading
    }
    GrammarRoadmapPage(loaded, GrammarMapDestination.from(target), actions, onBack, message) {
        if (state is GrammarUi.Preview) GrammarPracticePreviewContent(state, sessionKey, embedded = true) { vm.startTargeted(it, state) }
    }
}

@Composable
private fun GrammarSessionBody(
    vm: GrammarQuizViewModel,
    sessionKey: String,
    onBack: () -> Unit,
    onOpenDoc: (String, String, String?) -> Unit,
    onPracticeMore: () -> Unit,
) {
    GrammarVocabularyHelp(vm)
    val state = vm.ui
    val answer = state as? GrammarUi.Answer
    key(state) { Page(if (vm.target == null) stringResource(R.string.home_grammar) else stringResource(R.string.grammar_topic_practice), onBack,
        ime = true, scrollToTopOnBack = true,
        footer = if (answer != null) { { GrammarAnswerActions(answer, vm) } } else null,
    ) {
        if (answer != null) {
            Text(
                if (answer.correct) stringResource(R.string.grammar_correct) else stringResource(R.string.grammar_not_quite),
                color = if (answer.correct) correctTextColor() else wrongTextColor(),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
        }
        vm.approvedPractice?.let { Text(stringResource(R.string.grammar_practising_topic, it.label)) }
        if (vm.practiceOverride) Text(stringResource(R.string.grammar_session_exception), style = MaterialTheme.typography.bodySmall)
        vm.focus?.let { GrammarFocusSummary(it, activeSession = true) }
        if (state !is GrammarUi.Empty) vm.focusNotice.forEach { Text(grammarMessageText(it), style = MaterialTheme.typography.bodySmall) }
        when (state) {
            GrammarUi.Loading -> Text(stringResource(R.string.grammar_exercise_loading), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            is GrammarUi.Preview -> GrammarPracticePreviewContent(state, sessionKey) { vm.startTargeted(it, state) }
            is GrammarUi.Empty -> {
                HeldAllowanceNote(vm.heldNotice)
                Text(grammarMessageText(state.message))
            }
            is GrammarUi.Done -> {
                Text(stringResource(R.string.grammar_session_complete), style = MaterialTheme.typography.headlineSmall)
                Text(stringResource(R.string.grammar_answers_correct, state.correct, state.answered))
                if (vm.target == null) Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.done)) }
                OutlinedButton(onClick = onPracticeMore, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (vm.target == null) R.string.practice_more else R.string.grammar_practice_topic_again))
                }
            }
            is GrammarUi.Choose -> {
                SessionRemaining(state.remaining, vm.heldNotice)
                GrammarPrompt(vm, state.exercise)
                Text(
                    if (state.choices.correctOptionIds.size > 1) stringResource(R.string.grammar_choose_any_correct)
                    else stringResource(R.string.grammar_choose_fitting_answer),
                    Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                )
                state.options.forEach { option ->
                    OutlinedButton(onClick = { vm.pick(option.id, state) }, modifier = Modifier.fillMaxWidth()) { Text(option.label) }
                }
                DontKnowButton { vm.pick(null, state) }
            }
            is GrammarUi.Type -> {
                SessionRemaining(state.remaining, vm.heldNotice)
                GrammarPrompt(vm, state.exercise)
                Text(stringResource(R.string.grammar_type_missing), Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                TypeAnswer(vm)
            }
            is GrammarUi.Answer -> {
                GrammarPrompt(vm, state.exercise, state.completion)
                if (state.response.isNotEmpty()) {
                    Text(stringResource(R.string.grammar_your_answer, state.responseLabel), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                }
                GrammarOptionFeedback(state)
                Text(state.exercise.evidence, style = MaterialTheme.typography.bodyMedium)
                Text(state.exercise.explanation, style = MaterialTheme.typography.bodyLarge)
                val reference = vm.articleReference(state.exercise.id)
                OutlinedButton(onClick = { onOpenDoc(vm.sourceId, reference.path, reference.topic) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.grammar_read_topic, reference.topic))
                }
            }
        }
    } }
}

@Composable
private fun GrammarAnswerActions(answer: GrammarUi.Answer, vm: GrammarQuizViewModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { vm.next(origin = answer) }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.next)) }
        if (answer.correct && answer.type == "choose") {
            OutlinedButton(onClick = { vm.next(guessed = true, origin = answer) }) { Text(stringResource(R.string.i_guessed)) }
        }
    }
}

@Composable
internal fun GrammarOptionFeedback(state: GrammarUi.Answer) {
    state.options.forEach { option ->
        val correct = option.id in state.correctOptionIds
        val selectedWrong = !correct && state.type == "choose" && option.id == state.response
        val answer = when {
            correct -> stringResource(R.string.grammar_correct_prefix, option.label)
            selectedWrong -> stringResource(R.string.grammar_your_answer_prefix, option.label)
            else -> option.label
        }
        val color = when {
            correct -> correctTextColor()
            selectedWrong -> wrongTextColor()
            else -> MaterialTheme.colorScheme.onSurface
        }
        Text("$answer — ${option.rationale}", color = color, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun TypeAnswer(vm: GrammarQuizViewModel) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    OutlinedTextField(
        value = vm.draft,
        onValueChange = vm::onDraft,
        singleLine = true,
        textStyle = MaterialTheme.typography.headlineSmall,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { vm.check() }),
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { vm.check() }, enabled = vm.draft.isNotBlank(), modifier = Modifier.weight(1f)) { Text(stringResource(R.string.grammar_check)) }
        DontKnowButton(Modifier.weight(1f)) { vm.check(giveUp = true) }
    }
}
