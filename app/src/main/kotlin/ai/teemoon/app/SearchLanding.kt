package ai.teemoon.app

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import ai.teemoon.chat.search.TranscriptDeepLink
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object MatchedWord {
    data class Place(val text: Int, val offset: Int)

    fun nearest(texts: List<String>, word: String, fraction: Double): Place? {
        if (word.isEmpty()) return null
        val expected = fraction * texts.sumOf { it.length }
        var before = 0
        return texts.flatMapIndexed { index, text ->
            val start = before
            before += text.length
            generateSequence(text.indexOf(word, ignoreCase = true)) { text.indexOf(word, it + 1, ignoreCase = true) }
                .takeWhile { it >= 0 }.map { Place(index, it) to abs(start + it - expected) }.toList()
        }.minByOrNull { it.second }?.first
    }
}

class SearchLanding(private val list: LazyListState, private val view: View, private val listTopInRoot: () -> Float, private val contextAbovePx: Float) {
    suspend fun landOn(row: Int, target: TranscriptDeepLink.Target, keepFor: Long) = coroutineScope {
        var dragged = false
        val watch = launch { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) dragged = true } }
        list.scrollToItem(row)
        val until = SystemClock.uptimeMillis() + keepFor
        do {
            distance(row, target)?.let { list.scrollBy(it) }
            delay(50)
        } while (!dragged && !list.isScrollInProgress && SystemClock.uptimeMillis() < until)
        watch.cancel()
    }

    private fun distance(row: Int, target: TranscriptDeepLink.Target): Float? {
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == row } ?: return null
        val rowTop = item.offset.toFloat()
        if (item.size <= info.viewportEndOffset - info.afterContentPadding) return rowTop
        val line = lineTop(rowTop, rowTop + item.size, target) ?: (rowTop + (target.fraction * item.size).toFloat())
        return maxOf(rowTop, line - contextAbovePx)
    }

    private fun lineTop(rowTop: Float, rowBottom: Float, target: TranscriptDeepLink.Target): Float? {
        val origin = listTopInRoot() + list.layoutInfo.beforeContentPadding
        val drawn = (view as? RootForTest)?.semanticsOwner?.unmergedRootSemanticsNode?.let(::texts).orEmpty().filter { it.positionInRoot.y - origin in rowTop..rowBottom }
        val place = MatchedWord.nearest(drawn.map(::textOf), target.word, target.fraction) ?: return null
        val node = drawn[place.text]
        val layout = mutableListOf<TextLayoutResult>().also { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }.firstOrNull() ?: return null
        return node.positionInRoot.y - origin + layout.getLineTop(layout.getLineForOffset(place.offset))
    }

    private fun texts(node: SemanticsNode): List<SemanticsNode> = when {
        SemanticsProperties.TestTag in node.config && node.config[SemanticsProperties.TestTag] == TRANSCRIPT_TAG -> withText(node)
        else -> node.children.flatMap(::texts)
    }

    private fun withText(node: SemanticsNode): List<SemanticsNode> =
        listOfNotNull(node.takeIf { SemanticsActions.GetTextLayoutResult in it.config && SemanticsProperties.Text in it.config }) + node.children.flatMap(::withText)

    private fun textOf(node: SemanticsNode) = node.config[SemanticsProperties.Text].joinToString("") { it.text }

    companion object {
        const val TRANSCRIPT_TAG = "chat.transcript"
        const val CONTEXT_ABOVE_DP = 90f
        const val KEEP_MS = 1_000L
    }
}
