package dev.avery.muon

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** An Ogg Opus song as ffmpeg sends it: one page a second, each stamped with the time it ends at. */
internal fun oggSong(durationMs: Long, pageBytes: Int = 1_000): ByteArray {
    val pages = (durationMs / 1000).toInt()
    return ByteArray((pages + 1) * pageBytes) { (it % 7).toByte() }.also { song ->
        for (page in 0..pages) {
            val at = page * pageBytes
            "OggS".forEachIndexed { i, letter -> song[at + i] = letter.code.toByte() }
            song[at + 4] = 0
            val samples = (if (page == pages) durationMs else page * 1000L) * 48
            for (byte in 0 until 8) song[at + 6 + byte] = (samples shr (8 * byte)).toByte()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class WholeSongSourceTest {
    @get:Rule val folder = TemporaryFolder()
    private val song = oggSong(200_000)

    @Test fun aWholeSongPassesWithinASecondOfItsListedLength() {
        for (listed in listOf(200_000L, 200_900L, 190_000L, 0L)) assertArrayEquals(song, save(listed, song))
    }

    @Test fun aCutOrEmptySongFails() {
        for (cut in listOf(0, 10, 60_000, 60_013, song.size - 2_500)) assertThrows("cut at $cut", IOException::class.java) {
            save(200_000, song.copyOf(cut))
        }
        assertThrows("not a song", IOException::class.java) { save(0, ByteArray(300)) }
    }

    @Test fun aRetryFinishesACutSong() {
        for (cut in listOf(60_000, 60_005)) assertArrayEquals("cut at $cut", song, save(200_000, song.copyOf(cut), song))
        assertArrayEquals("only part of a page left", song, save(200_000, song.copyOf(song.size - 3), song, lostAt = 0))
    }

    @Test fun aSongListedTooLongIsKeptOnceARetryBringsNothingMore() {
        assertArrayEquals(song, save(260_000, song, song))
        assertThrows("still empty", IOException::class.java) { save(260_000, ByteArray(0), ByteArray(0)) }
    }

    // Writes to a cache as a download does, one try for each answer; throws the last try's failure.
    private fun save(listedMs: Long, vararg answers: ByteArray, lostAt: Int = -1): ByteArray {
        val database = StandaloneDatabaseProvider(RuntimeEnvironment.getApplication())
        val cache = SimpleCache(folder.newFolder(), NoOpCacheEvictor(), database)
        try {
            var tries = 0
            val source = CacheDataSource.Factory().setCache(cache)
                .setUpstreamDataSourceFactory { WholeSongSource(Unsized({ answers[tries++] }, { tries - 1 == lostAt }), listedMs) }
                .createDataSourceForDownloading()
            val spec = DataSpec.Builder().setUri("http://127.0.0.1/api1/fileopus/1").setKey("song").build()
            val writer = CacheWriter(source, spec, null, null)
            repeat(answers.size) { attempt ->
                val failure = runCatching { writer.cache() }.exceptionOrNull() ?: return@repeat
                if (attempt == answers.lastIndex) throw failure
            }
            assertEquals(SavedCoverage.Full, savedAudioState(cache, "song").coverage)
            return cache.getCachedSpans("song").map { requireNotNull(it.file).readBytes() }.reduce(ByteArray::plus)
        } finally { cache.release(); database.close() }
    }

    // Like Tauon through OkHttpDataSource: never says how long the answer is. [lost]: the connection breaks at its end.
    private class Unsized(private val answer: () -> ByteArray, private val lost: () -> Boolean) : BaseDataSource(true) {
        private var bytes = ByteArray(0)
        private var at = 0
        override fun open(dataSpec: DataSpec): Long {
            bytes = answer(); at = dataSpec.position.toInt()
            return C.LENGTH_UNSET.toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (at >= bytes.size) return if (lost()) throw IOException("Connection lost") else C.RESULT_END_OF_INPUT
            val count = minOf(length, bytes.size - at, 700)
            System.arraycopy(bytes, at, buffer, offset, count); at += count
            return count
        }
        override fun getUri(): Uri? = null
        override fun close() = Unit
    }
}
