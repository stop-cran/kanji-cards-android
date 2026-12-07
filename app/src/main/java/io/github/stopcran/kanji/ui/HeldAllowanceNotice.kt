package io.github.stopcran.kanji.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.github.stopcran.kanji.R
import io.github.stopcran.kanji.core.srs.AllowanceHold
import io.github.stopcran.kanji.core.srs.AllowanceSection
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Why an ordinary session introduces fewer new items: the P2 hold (#163) keeps them for [sections] until [until]. */
data class HeldAllowanceNotice(val sections: List<AllowanceSection>, val until: LocalTime) {
    companion object {
        fun of(hold: AllowanceHold?): HeldAllowanceNotice? =
            hold?.takeIf { it.limitsNewItems && it.protectedSections.isNotEmpty() }?.let { HeldAllowanceNotice(it.protectedSections, it.releaseAt) }
    }
}

@Composable
private fun sectionName(section: AllowanceSection): String = stringResource(
    when (section) {
        AllowanceSection.Kanji -> R.string.allowance_section_kanji
        AllowanceSection.Words -> R.string.allowance_section_words
        AllowanceSection.Grammar -> R.string.allowance_section_grammar
        AllowanceSection.Counters -> R.string.allowance_section_counters
    },
)

/** The localized notice text: section names joined by resources and the release time in the composed locale's format. */
@Composable
internal fun heldAllowanceText(notice: HeldAllowanceNotice): String {
    val names = notice.sections.map { sectionName(it) }
    val joined = when (names.size) {
        1 -> stringResource(R.string.allowance_sections_one, names[0])
        2 -> stringResource(R.string.allowance_sections_two, names[0], names[1])
        else -> {
            val resources = LocalContext.current.resources
            val head = names.dropLast(1).reduce { a, b -> resources.getString(R.string.allowance_sections_list, a, b) }
            stringResource(R.string.allowance_sections_many, head, names.last())
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val time = notice.until.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))
    return pluralStringResource(R.plurals.allowance_reserved, names.size, joined, time)
}

/** The held-allowance line of a session's new-item area; nothing when no hold limits this session. */
@Composable
internal fun HeldAllowanceNote(notice: HeldAllowanceNotice?) {
    notice ?: return
    Text(
        heldAllowanceText(notice),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    )
}
