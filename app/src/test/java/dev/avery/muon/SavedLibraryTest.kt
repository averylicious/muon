package dev.avery.muon

import androidx.media3.exoplayer.offline.Download
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(ExperimentalCoroutinesApi::class)
class SavedLibraryTest {
    private val collator = libraryCollator(Locale.US)

    private fun download(id: String, title: String?, artist: String = "Artist", album: String = "Album",
        added: Long = 0L, shelf: SavedShelf = SavedShelf.Phone, complete: Boolean = true, bytes: Long = 10L) =
        SavedEntry(requireNotNull(SavedRef.download(shelf, id, id)),
            title?.let { TauonTrack(1, it, artist, album, 1000, true, false) }, null,
            if (complete) Download.STATE_COMPLETED else Download.STATE_DOWNLOADING,
            if (complete) SavedCoverage.Full else SavedCoverage.Partial, bytes, false, addedMs = added)

    private fun played(key: String, title: String?, artist: String = "Artist", added: Long = 0L, bytes: Long = 5L) =
        SavedEntry(requireNotNull(SavedRef.played("$PLAYED_PREFIX$key")),
            title?.let { TauonTrack(2, it, artist, "Album", 1000, true, false) }, null, null,
            SavedCoverage.Full, bytes, false, addedMs = added)

    private fun titles(entries: List<SavedEntry>) = entries.map { it.title() }

    @Test fun filtersBySourceAndKeepsIncompleteCopiesListed() {
        val items = listOf(download("a", "Alpha"), played("b", "Beta"), download("c", "Gamma", complete = false))
        val all = filterAndSortSaved(items, "", SavedFilter.All, SavedSort.Title, collator)
        assertEquals(listOf("Alpha", "Beta", "Gamma"), titles(all))
        assertEquals(listOf("Alpha", "Gamma"), titles(filterAndSortSaved(items, "", SavedFilter.Downloads, SavedSort.Title, collator)))
        assertEquals(listOf("Beta"), titles(filterAndSortSaved(items, "", SavedFilter.Played, SavedSort.Title, collator)))
    }

    @Test fun searchMatchesTitleArtistAndAlbumLikeTheLiveLibraryAndFallsBackToTheShownTitle() {
        val items = listOf(download("a", "Night Drive", artist = "Kavinsky"), download("b", "Other", album = "Drive OST"),
            played("c", "Morning", artist = "Someone"), download("d", null))
        assertEquals(listOf("Night Drive", "Other"), titles(filterAndSortSaved(items, " drive ", SavedFilter.All, SavedSort.Title, collator)))
        assertEquals(listOf("Morning"), titles(filterAndSortSaved(items, "SOMEONE", SavedFilter.All, SavedSort.Title, collator)))
        // No readable tags: the row shows "Unknown saved song", so that is what it matches.
        assertEquals(listOf("Unknown saved song"), titles(filterAndSortSaved(items, "unknown", SavedFilter.All, SavedSort.Title, collator)))
        assertTrue(filterAndSortSaved(items, "drive", SavedFilter.Played, SavedSort.Title, collator).isEmpty())
        // The same predicate as searchTracks, applied to each copy's tags.
        val songs = items.mapNotNull { it.displaySong }
        assertEquals(searchTracks(songs, "drive").map { it.title },
            titles(searchSaved(items.filter { it.displaySong != null }, "drive")))
    }

    @Test fun titleOrderUsesTheCollatorAndPutsUnknownTitlesLast() {
        val items = listOf(download("z", "zebra"), download("u", null), download("e", "Élan"), download("a", "apple"),
            download("e2", "eagle"))
        assertEquals(listOf("apple", "eagle", "Élan", "zebra", "Unknown saved song"),
            titles(sortSavedEntries(items, SavedSort.Title, collator)))
    }

    @Test fun artistOrderGroupsByArtistThenTitleWithBlankArtistsLast() {
        val items = listOf(download("1", "Song B", artist = "Beta"), download("2", "Song A", artist = "Beta"),
            download("3", "Zed", artist = "alpha"), download("4", "Any", artist = " "))
        assertEquals(listOf("Zed", "Song A", "Song B", "Any"), titles(sortSavedEntries(items, SavedSort.Artist, collator)))
    }

    @Test fun recentOrderIsNewestFirstWithTitleBreakingTies() {
        val items = listOf(download("old", "Old", added = 100), played("new", "New", added = 300),
            download("tie-b", "Tie B", added = 200), download("tie-a", "Tie A", added = 200), download("unknown", "Unknown time"))
        assertEquals(listOf("New", "Tie A", "Tie B", "Old", "Unknown time"), titles(sortSavedEntries(items, SavedSort.Recent, collator)))
    }

    @Test fun sameTagsOnDifferentCopiesStayDistinctAndInAStableOrder() {
        val phone = download("same", "Same")
        val card = download("same", "Same", shelf = SavedShelf.Card)
        val once = sortSavedEntries(listOf(card, phone), SavedSort.Title, collator)
        assertEquals(once, sortSavedEntries(listOf(phone, card), SavedSort.Title, collator))
        assertEquals(2, once.map { it.ref.handle }.toSet().size)
    }

    @Test fun queueOrderIsExactlyTheFilteredSortedScreenOrder() {
        val items = listOf(download("c", "Charlie", added = 1), played("a", "Alpha", added = 3), download("b", "Bravo", added = 2),
            download("x", "Broken", complete = false), download("d", "Delta", artist = "Other", added = 4))
        val shown = filterAndSortSaved(items, "", SavedFilter.All, SavedSort.Recent, collator)
        assertEquals(listOf("Delta", "Alpha", "Bravo", "Charlie", "Broken"), titles(shown))
        val tapped = requireNotNull(prepareSavedQueue(shown, shown[2].ref))
        val playable = shown.filter { it.complete }
        assertEquals(playable.map { it.ref.handle }, tapped.items.map { it.mediaId })
        assertEquals(2, tapped.startIndex)
        // Searching narrows the queue to what is shown, still in screen order.
        val searched = filterAndSortSaved(items, "artist", SavedFilter.Downloads, SavedSort.Title, collator)
        val plan = requireNotNull(prepareSavedQueue(searched, searched.first().ref))
        assertEquals(searched.filter { it.complete }.map { it.ref.handle }, plan.items.map { it.mediaId })
        // An incomplete row never queues, and never stands in for another copy.
        assertNull(prepareSavedQueue(shown, items[3].ref))
    }

    @Test fun playAllQueuesEveryCompleteShownCopyInOrderOrFromARandomStart() {
        val shown = listOf(download("b", "Bravo"), download("x", "Broken", complete = false), played("a", "Alpha"))
        val plan = requireNotNull(prepareSavedPlayAll(shown))
        assertEquals(listOf(shown[0].ref.handle, shown[2].ref.handle), plan.items.map { it.mediaId })
        assertEquals(0, plan.startIndex)
        assertEquals(1, requireNotNull(prepareSavedPlayAll(shown) { it - 1 }).startIndex)
        assertEquals(1, requireNotNull(prepareSavedPlayAll(shown) { 99 }).startIndex)
        assertNull(prepareSavedPlayAll(listOf(shown[1])))
        assertNull(prepareSavedPlayAll(emptyList()))
    }

    @Test fun readyKeepsSameIdPhoneAndCardCopiesApartAndCountsTheWholeLibrary() {
        val phone = download("legacy", "Same", bytes = 100)
        val card = download("legacy", "Same (Live)", shelf = SavedShelf.Card, bytes = 200)
        val partial = download("partial", "Partial", complete = false, bytes = 1)
        val cached = played("p", "Cached", bytes = 50)
        val ready = savedLibraryReady(listOf(phone, card, partial, cached, phone))
        assertEquals(listOf(phone, card, partial, cached), ready.items)
        assertEquals(3, ready.downloadCount)
        assertEquals(1, ready.playedCount)
        assertEquals(3, ready.completeCount)
        assertEquals(301L, ready.downloadBytes)
        assertEquals(50L, ready.playedBytes)
    }

    @Test fun preferredOriginIsTheMostCommonWithTiesToTheFirstInTitleOrder() {
        fun from(id: String, title: String, origin: String?) = download(id, title).copy(from = origin)
        assertEquals("http://b:7814", preferredSavedOrigin(listOf(from("1", "Zed", "http://a:7814"),
            from("2", "Bee", "http://b:7814"), from("3", "Cee", "http://b:7814"))))
        assertEquals("http://b:7814", preferredSavedOrigin(listOf(from("1", "Zed", "http://a:7814"), from("2", "Bee", "http://b:7814"))))
        assertNull(preferredSavedOrigin(listOf(from("1", "Zed", null))))
    }

    private fun TestScope.newLibrary(reads: MutableList<List<SavedEntry>>, fail: () -> Boolean = { false }): Pair<SavedLibrary, () -> Int> {
        var calls = 0
        val library = SavedLibrary(backgroundScope, StandardTestDispatcher(testScheduler), settleMs = 1_500) {
            calls++
            if (fail()) throw java.io.IOException("Injected shelf failure")
            reads.removeAt(0)
        }
        return library to { calls }
    }

    @Test fun loadsOnRequestAndKeepsTheLastGoodListWhenAQuietReadFails() = runTest {
        val first = listOf(download("a", "Alpha"))
        var failing = false
        val (library, calls) = newLibrary(mutableListOf(first)) { failing }
        assertEquals(SavedLibraryState.Loading, library.state.value)
        assertEquals(savedLibraryReady(first), library.load())
        failing = true
        library.refresh(quiet = true); advanceTimeBy(SAVED_CHANGES_SETTLE_MS + 1); runCurrent()
        assertEquals(savedLibraryReady(first), library.state.value)
        assertEquals(2, calls())
        // An explicit refresh reports the failure.
        assertEquals(SavedLibraryState.Failed(SAVED_READ_FAILED), library.load())
    }

    @Test fun quietRefreshesSettleIntoOneReadAndAnExplicitOneEndsTheWait() = runTest {
        val later = listOf(download("b", "Bravo"))
        val (library, calls) = newLibrary(mutableListOf(listOf(download("a", "Alpha")), later, later))
        library.load()
        repeat(5) { library.refresh(quiet = true); advanceTimeBy(1_000) }
        assertEquals(1, calls())
        advanceTimeBy(1_501); runCurrent()
        assertEquals(2, calls())
        assertEquals(savedLibraryReady(later), library.state.value)
        library.refresh(quiet = true); advanceTimeBy(100)
        assertEquals(savedLibraryReady(later), library.load())
        assertEquals(3, calls())
        advanceUntilIdle()
        assertEquals(3, calls())
    }

    @Test fun aCopyBeingDeletedLeavesTheListAtOnceAndComesBackIfItIsStillThere() = runTest {
        val alpha = download("a", "Alpha"); val beta = download("b", "Beta")
        val library = SavedLibrary(backgroundScope, StandardTestDispatcher(testScheduler)) { listOf(alpha, beta) }
        fun shown() = titles((library.state.value as SavedLibraryState.Ready).items)
        library.refresh(); runCurrent()
        library.deleting(alpha)
        assertEquals(listOf("Beta"), shown())
        advanceTimeBy(SAVED_CHANGES_SETTLE_MS + 1); runCurrent()
        assertEquals(listOf("Alpha", "Beta"), shown())
    }

    @Test fun aChangeDuringAReadIsReadAgainAfterIt() = runTest {
        val newer = listOf(download("b", "Bravo"))
        lateinit var library: SavedLibrary
        var calls = 0
        library = SavedLibrary(backgroundScope, StandardTestDispatcher(testScheduler)) {
            calls++
            if (calls == 1) { library.refresh(quiet = true); listOf(download("a", "Alpha")) } else newer
        }
        assertTrue(library.load() is SavedLibraryState.Ready)
        advanceTimeBy(SAVED_CHANGES_SETTLE_MS + 1); runCurrent()
        assertEquals(2, calls)
        assertEquals(savedLibraryReady(newer), library.state.value)
    }
}
