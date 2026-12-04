package io.github.stopcran.kanji.ui

import androidx.compose.ui.semantics.liveRegion
import io.github.stopcran.kanji.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.stopcran.kanji.data.splitSep


@Composable
fun QuizScreen(sessionKey: String, onBack: () -> Unit, onOpenDoc: (String) -> Unit, onPracticeMore: () -> Unit, vm: QuizViewModel = serviceViewModel(sessionKey) { QuizViewModel(it) }) {
    LaunchedEffect(sessionKey) { vm.ensureStarted(sessionKey.endsWith(":extra")) }
    val anchor = rememberOptionAnchor()
    Page(stringResource(R.string.quiz_title), onBack, scrollToTopOnBack = true, scroll = anchor.scroll) {
        when (val s = vm.ui) {
            QuizUi.Loading -> Text(stringResource(R.string.loading), Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite })
            is QuizUi.Empty -> Text(stringResource(s.messageId))
            is QuizUi.Done -> {
                Text(stringResource(R.string.session_complete), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                Text(stringResource(R.string.of_answers_correct, s.correct, s.answered))
                Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.done)) }
                OutlinedButton(onClick = onPracticeMore, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.practice_more)) }
            }
            is QuizUi.Study -> StudyState(s, vm, onOpenDoc)
            is QuizUi.Question -> {
                SessionRemaining(s.remaining)
                Text(s.card.kanji, fontSize = bigKanjiSize(120), fontFamily = s.font.family(), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.what_does_it_mean), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                AnchoredOptions(anchor.question()) {
                    s.options.forEach { o ->
                        OutlinedButton(onClick = { vm.pick(o.kanji) }, modifier = Modifier.fillMaxWidth()) { Text(o.title) }
                    }
                }
                DontKnowButton { vm.pick(NO_ANSWER) }
                VoiceButton(s.options.map { it.title }, { i, heard -> vm.pick(s.options[i].kanji, heard) }, language = vm.contentLanguage)
            }
            is QuizUi.Answer -> AnswerState(s, vm, anchor, onOpenDoc)
        }
    }
}

@Composable
private fun StudyState(s: QuizUi.Study, vm: QuizViewModel, onOpenDoc: (String) -> Unit) {
    SessionRemaining(s.remaining)
    Text(stringResource(R.string.new_kanji), style = MaterialTheme.typography.labelMedium)
    Text(s.card.kanji, fontSize = bigKanjiSize(120), fontFamily = s.font.family(), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    Text(s.card.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().semantics { heading() })
    val readings = listOf(s.card.onyomi.splitSep().take(3), s.card.kunyomi.splitSep().take(3)).filter { it.isNotEmpty() }.joinToString("  ·  ") { it.joinToString("  ") }
    if (readings.isNotEmpty()) Text(readings, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    Text(stringResource(R.string.take_a_moment_with_it), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    Button(onClick = vm::startQuestion, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.got_it_quiz_me)) }
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
    MarkdownView(s.card.body, "kanji/${s.card.kanji}.md", onOpenDoc)
}

@Composable
private fun AnswerState(s: QuizUi.Answer, vm: QuizViewModel, anchor: OptionAnchor, onOpenDoc: (String) -> Unit) {
    SessionRemaining(s.remaining)
    Text(s.card.kanji, fontSize = bigKanjiSize(120), fontFamily = s.font.family(), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    Text(
        when {
            s.correct -> stringResource(R.string.answer_correct)
            s.picked == NO_ANSWER -> stringResource(R.string.kanji_no_problem_answer, s.card.kanji, s.card.title)
            else -> stringResource(R.string.kanji_not_quite_answer, s.card.kanji, s.card.title)
        },
        color = if (s.correct) correctTextColor() else wrongTextColor(),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.fillMaxWidth().then(anchor.feedback()),
        textAlign = TextAlign.Center,
    )
    s.options.firstOrNull { it.kanji == s.picked && !s.correct }?.let {
        Text(stringResource(R.string.you_chose_that_is, it.title, it.kanji), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    }
    AnchoredOptions(anchor.answer()) {
        s.options.forEach { o ->
            AnswerOption(o.title, when {
                o.kanji == s.card.kanji -> Verdict.Correct
                o.kanji == s.picked -> Verdict.Wrong
                else -> Verdict.Neutral
            })
        }
    }
    s.heard?.let { VoiceHeard(it, vm::retry) }
    Text(stringResource(R.string.plain_value, s.card.title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { vm.next() }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.next)) }
        if (s.correct) OutlinedButton(onClick = { vm.next(guessed = true) }) { Text(stringResource(R.string.i_guessed)) }
    }
    ArticleSection(s.correct, "q:${s.card.kanji}:${s.picked}:${s.remaining}", s.card.body, "kanji/${s.card.kanji}.md", onOpenDoc)
    anchor.Reserve()
}
