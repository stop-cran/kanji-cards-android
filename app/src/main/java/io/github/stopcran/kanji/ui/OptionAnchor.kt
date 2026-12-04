package io.github.stopcran.kanji.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Keeps a choice quiz's options at their screen position when the answer appears (#152). Result text stays above the options;
 * instead of letting it push them down, the page scrolls by the difference once per answer, never so far that the result line
 * (a direct child of [Page]'s content, marked by [feedback]) leaves the top of the viewport (#114). A short answer page gets a
 * temporary bottom reserve so it can scroll that far. Whatever follows the answer returns to the question's scroll position.
 */
class OptionAnchor(val scroll: ScrollState) {
    private var questionTop = 0f
    private var questionScroll = 0
    private var armed = false
    private var answerTop: Float? = null
    private var feedbackTop: Int? = null
    private var restore: Int? = null
    private var pending: Int? = null
    internal var reserve by mutableIntStateOf(0)
        private set
    private var lead by mutableIntStateOf(0)

    /** Marks the question's options block; its latest position counts, including scrolling before the tap. */
    fun question(): Modifier = Modifier.onGloballyPositioned { coordinates ->
        questionTop = coordinates.positionInRoot().y
        questionScroll = scroll.value
        answerTop = null
        feedbackTop = null
        pending = null
        reserve = 0
        lead = 0
        armed = true
    }

    /**
     * Marks the answer's options block, laid out like the question's. When less text precedes it than preceded the question's
     * and the page cannot scroll back far enough, blank space above the options keeps them in place.
     */
    fun answer(): Modifier = Modifier.onGloballyPositioned { coordinates ->
        if (armed) {
            answerTop = coordinates.positionInRoot().y
            apply()
        }
    }.layout { measurable, constraints ->
        val top = lead
        val placeable = measurable.measure(constraints.offset(vertical = -top))
        layout(placeable.width, placeable.height + top) { placeable.place(0, top) }
    }

    /** Marks the result line, which must stay visible. */
    fun feedback(): Modifier = Modifier.onGloballyPositioned { coordinates ->
        if (armed) {
            feedbackTop = coordinates.positionInParent().y.roundToInt()
            apply()
        }
    }

    private fun apply() {
        val top = answerTop ?: return
        val limit = feedbackTop ?: return
        armed = false
        val wanted = scroll.value + (top - questionTop).roundToInt()
        if (wanted < 0) lead = -wanted
        val target = minOf(wanted, limit).coerceAtLeast(0)
        restore = questionScroll
        if (target > scroll.maxValue) {
            pending = target
            reserve = target - scroll.maxValue
        } else scroll.dispatchRawDelta((target - scroll.value).toFloat())
    }

    private fun reserved() {
        val target = pending ?: return
        // Content shorter than the viewport leaves slack, so the first reserve can fall short.
        if (target > scroll.maxValue) {
            reserve += target - scroll.maxValue
            return
        }
        pending = null
        scroll.dispatchRawDelta((target - scroll.value).toFloat())
    }

    /**
     * Blank space at the end of the answer page, only while a short page needs it to keep the options in place. Every answer
     * layout composes it once; leaving the answer for whatever follows (question, intro card, summary) undoes the anchoring scroll.
     */
    @Composable
    fun Reserve() {
        DisposableEffect(this) {
            onDispose {
                // A leaving screen has already saved its scroll position, so this only affects the next state of a live screen.
                restore?.let { target ->
                    restore = null
                    scroll.dispatchRawDelta((target - scroll.value).toFloat())
                }
                pending = null
                reserve = 0
            }
        }
        val height = reserve
        if (height > 0) {
            val dp = with(LocalDensity.current) { height.toDp() }
            Spacer(Modifier.height(dp).onGloballyPositioned { reserved() })
        }
    }
}

@Composable
fun rememberOptionAnchor(scroll: ScrollState = rememberScrollState()): OptionAnchor = remember(scroll) { OptionAnchor(scroll) }

/** The options of a choice quiz, spaced like [Page]'s content so wrapping them does not move them. */
@Composable
fun AnchoredOptions(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}
