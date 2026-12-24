package dev.avery.muon

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow

/** Where a row's double-size tile stands; [Plain] has none. */
internal enum class TileRowKind { Plain, BigStart, BigEnd }

/**
 * One row of tiles in reading order. With a double-size one, the others stand beside it two deep: the upper line,
 * then the lower, with the big one before both ([TileRowKind.BigStart]) or between them ([TileRowKind.BigEnd]).
 */
internal class TileRow<A>(val kind: TileRowKind, val items: List<A>)

/** How many tiles a row with a big one holds, [columns] wide. */
internal fun bigRowSize(columns: Int): Int = 1 + 2 * (columns - 2)

/**
 * [items] in rows [columns] wide, at least 2. A row holding one of more than one song makes the one with the most
 * songs big, on the side it was nearer, so no album leaves its place in the order for it. A big row is never left
 * with holes: too few items at the end stand in plain rows.
 */
internal fun <A> mixedRows(items: List<A>, columns: Int, songs: (A) -> Int): List<TileRow<A>> {
    val rows = ArrayList<TileRow<A>>(items.size / columns + 1)
    val size = bigRowSize(columns)
    var at = 0
    while (at < items.size) {
        val near = if (items.size - at >= size) items.subList(at, at + size) else emptyList()
        val big = near.indices.maxByOrNull { songs(near[it]) }?.takeIf { songs(near[it]) > 1 }
        if (big == null) {
            val end = minOf(items.size, at + columns)
            rows += TileRow(TileRowKind.Plain, items.subList(at, end))
            at = end
        } else {
            val others = near.filterIndexed { i, _ -> i != big }
            rows += if (big == 0) TileRow(TileRowKind.BigStart, near)
                else TileRow(TileRowKind.BigEnd, others.take(columns - 2) + near[big] + others.drop(columns - 2))
            at += size
        }
    }
    return rows
}

/** Tiles all of one size, a step larger than [columns] would make them. */
internal fun evenColumns(columns: Int): Int = (columns * 2 / 3).coerceAtLeast(2)

/** How many artists stand side by side: the two on top, those under them, and all the rest. */
internal data class ArtistColumns(val first: Int, val second: Int, val rest: Int)

/** Two, three and four on a phone; more where [widthDp] has room, and fewer once large text needs it. */
internal fun artistColumns(widthDp: Float, fontScale: Float): ArtistColumns {
    fun fit(cell: Float, least: Int) = (widthDp / (cell * crowding(fontScale))).toInt().coerceAtLeast(least)
    return ArtistColumns(fit(165f, 2), fit(110f, 2), fit(84f, 2))
}

internal fun albumColumns(widthDp: Float, fontScale: Float): Int = (widthDp / (112f * crowding(fontScale))).toInt().coerceAtLeast(2)

internal fun playlistColumns(widthDp: Float, fontScale: Float): Int = (widthDp / (165f * crowding(fontScale))).toInt().coerceAtLeast(1)

// Up to here a label's own ellipsis is enough.
private fun crowding(fontScale: Float) = (fontScale / 1.3f).coerceAtLeast(1f)

/** [podium] puts the first ones largest, for an order that ranks them; otherwise all are the middle size. */
internal fun <A> artistTiers(artists: List<A>, podium: Boolean, columns: ArtistColumns): List<List<A>> {
    if (!podium) return artists.chunked(columns.second)
    val first = artists.take(columns.first)
    val second = artists.drop(columns.first).take(columns.second)
    return listOf(first, second).filter { it.isNotEmpty() } + artists.drop(columns.first + columns.second).chunked(columns.rest)
}

/** The first item of each row, by its place in the whole list. */
internal fun rowStarts(sizes: List<Int>): IntArray = sizes.runningFold(0, Int::plus).dropLast(1).toIntArray()

/** The row holding [item]. */
internal fun IntArray.rowOf(item: Int): Int = binarySearch(item).let { if (it >= 0) it else -it - 2 }.coerceAtLeast(0)

/**
 * Turning the phone deals the same items into other rows, so row 40 is no longer where it was: this finds the row
 * the first item on screen went to. [lead] items stand above the rows.
 */
@Composable
internal fun KeepPlace(state: LazyListState, lead: Int, starts: IntArray, columns: Int) {
    var item by rememberSaveable { mutableIntStateOf(0) }
    var dealt by rememberSaveable { mutableIntStateOf(columns) }
    LaunchedEffect(state, lead, starts, columns) {
        if (dealt != columns) {
            if (item > 0) state.scrollToItem(lead + starts.rowOf(item))
            dealt = columns
        }
        snapshotFlow { state.firstVisibleItemIndex - lead }.collect { row ->
            // The same item until the list is scrolled, so turning back returns to the same row.
            if (row < 0 || starts.rowOf(item) != row) item = starts.getOrElse(row) { 0 }
        }
    }
}
