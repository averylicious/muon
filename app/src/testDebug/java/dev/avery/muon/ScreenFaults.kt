package dev.avery.muon

import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One thing on a screen, in dp. [seen] is what is left of [whole] after everything around it has cut it, and [touch] is null for
 * what is dragged, whose touch area Compose widens without reporting it. An [icon] has no words, whose edges would count rather
 * than its own.
 */
internal data class Piece(val id: Int, val name: String, val whole: Rect, val seen: Rect = whole, val touch: Rect? = null,
    val parents: Set<Int> = emptySet(), val tappable: Boolean = false, val icon: Boolean = false, val inList: Boolean = false,
    val lines: List<String> = emptyList(), val textCut: Boolean = false)

/** What a person would call broken in one window, one line each. */
internal fun faults(window: Rect, pieces: List<Piece>): List<String> {
    val shown = pieces.filter { it.seen.width > 1 && it.seen.height > 1 }
    val buttons = shown.filter { it.tappable && !(it.whole.width >= window.width && it.whole.height >= window.height) }
    return buildList {
        for (button in buttons) if (!button.inList) {
            if (abs(button.whole.width - button.seen.width) > 1 || abs(button.whole.height - button.seen.height) > 1) add("“${button.name}” is cut off")
            button.touch?.let { if (it.width < TOUCH || it.height < TOUCH) add("“${button.name}” is hard to hit, at ${it.width.toInt()} by ${it.height.toInt()} dp") }
        }
        for ((at, one) in buttons.withIndex()) for (other in buttons.drop(at + 1)) {
            if (one.id in other.parents || other.id in one.parents) continue
            val together = one.inList == other.inList
            // A list keeps its place under a page's header, and scrolls past under what floats at the bottom.
            val headed = together || (if (one.inList) other else one).whole.top < (if (one.inList) one else other).whole.top
            val across = min(one.seen.right, other.seen.right) - max(one.seen.left, other.seen.left)
            val down = min(one.seen.bottom, other.seen.bottom) - max(one.seen.top, other.seen.top)
            if (together && across > REACHES_OVER && down > REACHES_OVER) add("“${one.name}” and “${other.name}” are on top of each other")
            if (!one.icon || !other.icon) continue
            val off = when {
                headed && down <= 1 && down > -NEAR && across > 1 -> closest(one.whole.left - other.whole.left, one.whole.center.x - other.whole.center.x, one.whole.right - other.whole.right)
                together && across <= 1 && across > -NEAR && down > 1 -> closest(one.whole.top - other.whole.top, one.whole.center.y - other.whole.center.y, one.whole.bottom - other.whole.bottom)
                else -> 0f
            }
            if (off > 1 && off < CLEARLY_APART) add("“${one.name}” and “${other.name}” are almost in line, ${off.toInt()} dp off")
        }
        for (text in shown) {
            if (text.textCut) add("“${text.name}” doesn't fit its place")
            text.lines.zipWithNext { line, next ->
                if (line.lastOrNull()?.isLetterOrDigit() == true && next.firstOrNull()?.isLetterOrDigit() == true) add("“${text.name}” breaks inside a word: “$line | $next”")
            }
        }
    }.distinct()
}

private fun closest(vararg apart: Float) = apart.minOf(::abs)

private const val TOUCH = 47f
// A panel's handle reaches a little over its neighbor on purpose.
private const val REACHES_OVER = 8f
private const val NEAR = 24f
private const val CLEARLY_APART = 6f
