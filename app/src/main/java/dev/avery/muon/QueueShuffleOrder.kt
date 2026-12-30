package dev.avery.muon

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ShuffleOrder
import java.util.Random

/**
 * Media3's default places the chosen song, and any song added later, at a random point. Here:
 *
 * - a new queue starts with the chosen song, so a tap never leaves only a few songs after it;
 * - an inserted song follows the song just before it, so *Play next* holds with shuffle on too;
 * - an appended song goes to the end, as *Add to queue* promises;
 * - a move carries each song's place with it, and a removal leaves the rest in order;
 * - replaced songs keep their places. Media3 replaces a range by inserting the new songs after it, then
 *   removing it, so removing as many songs as were just inserted after them brings back the order before.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class QueueShuffleOrder private constructor(private val shuffled: IntArray, private val random: Random,
    private val inserted: Insertion? = null, private val waiting: List<Int>? = null) : ShuffleOrder {
    private class Insertion(val before: IntArray, val at: Int, val count: Int)

    private val placeInShuffle = IntArray(shuffled.size).also { place -> shuffled.forEachIndexed { at, index -> place[index] = at } }

    constructor(random: Random = Random()) : this(IntArray(0), random)

    /** Queue indices, first to last. */
    fun order(): List<Int> = shuffled.toList()

    override fun getLength(): Int = shuffled.size
    override fun getNextIndex(index: Int): Int = placeInShuffle[index].let { if (it + 1 < shuffled.size) shuffled[it + 1] else C.INDEX_UNSET }
    override fun getPreviousIndex(index: Int): Int = placeInShuffle[index].let { if (it > 0) shuffled[it - 1] else C.INDEX_UNSET }
    override fun getLastIndex(): Int = if (shuffled.isEmpty()) C.INDEX_UNSET else shuffled.last()
    override fun getFirstIndex(): Int = if (shuffled.isEmpty()) C.INDEX_UNSET else shuffled.first()

    override fun cloneAndSet(insertionCount: Int, startIndex: Int): ShuffleOrder =
        if (waiting != null && waiting.size == insertionCount) restored(waiting) else startingWith(insertionCount, startIndex, random)

    override fun cloneAndInsert(insertionIndex: Int, insertionCount: Int): ShuffleOrder {
        if (shuffled.isEmpty()) return startingWith(insertionCount, C.INDEX_UNSET, random)
        val added = IntArray(insertionCount) { insertionIndex + it }
        val at = when {
            insertionIndex >= shuffled.size -> shuffled.size
            insertionIndex == 0 -> placeInShuffle[0]
            else -> placeInShuffle[insertionIndex - 1] + 1
        }
        val kept = IntArray(shuffled.size) { shuffled[it].let { index -> if (index >= insertionIndex) index + insertionCount else index } }
        return QueueShuffleOrder(kept.copyOfRange(0, at) + added + kept.copyOfRange(at, kept.size), next(),
            Insertion(shuffled, insertionIndex, insertionCount))
    }

    override fun cloneAndRemove(indexFrom: Int, indexToExclusive: Int): ShuffleOrder {
        val removed = indexToExclusive - indexFrom
        if (inserted != null && inserted.at == indexToExclusive && inserted.count == removed)
            return QueueShuffleOrder(inserted.before, next())
        val kept = shuffled.filter { it < indexFrom || it >= indexToExclusive }
            .map { if (it >= indexToExclusive) it - removed else it }
        return QueueShuffleOrder(kept.toIntArray(), next())
    }

    override fun cloneAndMove(indexFrom: Int, indexToExclusive: Int, newIndexFrom: Int): ShuffleOrder {
        val moved = (indexFrom until indexToExclusive).toList()
        val queue = (0 until shuffled.size).filter { it !in indexFrom until indexToExclusive }.toMutableList()
        queue.addAll(newIndexFrom, moved)
        val renumbered = IntArray(shuffled.size).also { queue.forEachIndexed { now, before -> it[before] = now } }
        return QueueShuffleOrder(IntArray(shuffled.size) { renumbered[shuffled[it]] }, next())
    }

    override fun cloneAndClear(): ShuffleOrder = QueueShuffleOrder(IntArray(0), next())

    private fun next() = Random(random.nextLong())

    companion object {
        /** Throws unless [order] is a permutation of its indices. */
        fun restored(order: List<Int>): QueueShuffleOrder {
            require(order.toSet() == order.indices.toSet())
            return QueueShuffleOrder(order.toIntArray(), Random())
        }

        /** For an empty player: the next queue set gets [order] instead of a fresh shuffle, if it is as long. */
        fun waitingWith(order: List<Int>) = QueueShuffleOrder(IntArray(0), Random(), waiting = order)

        /** [startIndex] comes first; out of range leaves the shuffle unconstrained. */
        fun startingWith(length: Int, startIndex: Int, random: Random = Random()): QueueShuffleOrder {
            val shuffled = IntArray(length)
            for (i in 0 until length) {
                val swap = random.nextInt(i + 1)
                shuffled[i] = shuffled[swap]
                shuffled[swap] = i
            }
            if (startIndex in 0 until length) {
                val at = shuffled.indexOf(startIndex)
                shuffled[at] = shuffled[0]
                shuffled[0] = startIndex
            }
            return QueueShuffleOrder(shuffled, Random(random.nextLong()))
        }
    }
}
