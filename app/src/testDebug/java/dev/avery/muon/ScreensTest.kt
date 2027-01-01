package dev.avery.muon

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

/** Opens the whole app in every shape, goes through its screens as a person would, and looks for what a person would call broken ([faults]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ScreensTest {
    // One dp is one pixel in all of them. bars are the status and navigation bars, camera the cutout.
    private enum class Shape(val qualifiers: String, val bars: Insets, val camera: Insets, val text: Float = 1f, val direction: LayoutDirection = LayoutDirection.Ltr) {
        Upright(UPRIGHT, UPRIGHT_BARS, UPRIGHT_CAMERA),
        Sideways(SIDEWAYS, SIDEWAYS_BARS, SIDEWAYS_CAMERA),
        SidewaysThreeButtons(SIDEWAYS, Insets.of(0, 24, 48, 0), SIDEWAYS_CAMERA),
        LargeText(UPRIGHT, UPRIGHT_BARS, UPRIGHT_CAMERA, text = 2f),
        SidewaysLargeText(SIDEWAYS, SIDEWAYS_BARS, SIDEWAYS_CAMERA, text = 2f),
        RightToLeft(UPRIGHT, UPRIGHT_BARS, UPRIGHT_CAMERA, direction = LayoutDirection.Rtl),
        SidewaysRightToLeft(SIDEWAYS, SIDEWAYS_BARS, SIDEWAYS_CAMERA, direction = LayoutDirection.Rtl),
    }

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val tauon = Tauon()
    // Takes calls and never answers, as a desktop that is asleep.
    private val asleep = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val pictures = File("build/reports/screens").apply { mkdirs() }
    private lateinit var native: ExoPlayer
    private lateinit var session: MediaSession
    private lateinit var controller: MediaController
    private val found = LinkedHashMap<String, MutableList<String>>()
    private val lost = mutableListOf<String>()

    private lateinit var shape: Shape
    private lateinit var activity: ActivityController<ComponentActivity>
    private lateinit var clock: BroadcastFrameClock
    private var at = ""
    private var now = 0L

    @Before fun startPlayerAndSaveSongs() {
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
        val endpoint = ServerEndpoint.parse(tauon.origin)
        val songs = SONGS.mapIndexed { i, (title, artist, album) -> TauonTrack(i + 1L, title, artist, album, 180_000L + i * 7_000, true, i == 0) }
        native = ExoPlayer.Builder(app).build()
        native.setMediaItems(songs.take(8).map { it.mediaItem(endpoint) })
        session = MediaSession.Builder(app, native).setCallback(PlaybackSessionCallback(shufflePlayer = native)).build()
        val connection = MediaController.Builder(app, session.token).buildAsync()
        until("the player") { connection.isDone }
        controller = connection.get(1, TimeUnit.SECONDS)
        CoroutineScope(Dispatchers.Main).launch { OfflineStore.await(app) }
        until("its offline songs") { OfflineStore.current() != null }
        val saving = OfflineStore.current()!!.phone.manager
        saving.requirements = Requirements(0)
        OfflineStore.add(app, endpoint, songs.take(6))
        saving.resumeDownloads()
        until("six songs saved") { saving.downloadIndex.getDownloads(Download.STATE_COMPLETED).use { it.count } == 6 }
    }

    @After fun stop() {
        if (::controller.isInitialized) controller.release()
        if (::session.isInitialized) session.release()
        if (::native.isInitialized) native.release()
        tauon.close(); asleep.close()
    }

    @Test fun everyScreenHoldsTogetherInEveryShape() {
        for (shape in Shape.entries) {
            this.shape = shape
            RuntimeEnvironment.setQualifiers(shape.qualifiers)
            RuntimeEnvironment.setFontScale(shape.text)
            open(tauon.origin, loaded = true) { library(); offline(); search(); settings(); player() }
            open("") {
                look("ConnectScreen, none found")
                tap("Enter address"); look("ConnectScreen, address")
            }
            open("http://127.0.0.1:${asleep.localPort}") {
                look("ConnectScreen, reconnecting")
                tap("Use another server"); look("ConnectScreen, another server")
            }
        }
        if (lost.isEmpty() && found.isEmpty()) return
        fail((lost + found.map { (fault, where) -> "$fault\n    ${where.joinToString("; ")}" })
            .joinToString("\n", "Pictures of every screen are in app/build/reports/screens (in CI, the reports download).\n"))
    }

    private fun library() {
        tap("Songs"); look("LibraryTop, songs")
        hold("Marigold"); look("SongActionsSheet"); tap("Close sheet")
        tap("Albums"); look("LibraryTop, albums")
        tap("Small Hours"); look("AlbumPage"); tap("Back to albums")
        tap("Artists"); look("LibraryTop, artists")
        tap("Juniper Vale"); look("ArtistPage"); tap("Back to artists")
        tap("Playlists"); look("LibraryTop, playlists")
        tap("Sunday Morning"); look("PlaylistPage"); tap("Back to playlists")
        tap("Songs")
    }

    private fun offline() {
        tap("Offline songs only"); look("OfflineLibrary, songs")
        tap("Albums"); look("OfflineLibrary, albums")
        tap("Night Drive"); look("SavedGroupPage"); tap("Back to albums")
        tap("Songs"); tap("Offline songs only")
    }

    private fun search() {
        tap("Search"); look("SearchScreen")
        if (actions(SemanticsActions.SetText).isEmpty()) tap("Search")
        type("paper"); look("SearchScreen, results")
        // The field stands where the tabs were.
        activity.get().onBackPressedDispatcher.onBackPressed(); settle(45)
    }

    private fun settings() {
        tap("Settings"); look("SettingsScreen")
        for (fold in listOf("Tauon desktop", "Bottom bars", "Now Playing", "Volume leveling", "Synced lyrics", "Storage")) { tap(fold); look("SettingsScreen, $fold") }
        tap("Clear data"); look("MuonDialog"); tap("Cancel")
        tap("Open-source licenses"); look("LicensesSheet"); tap("Close sheet")
        tap("Bottom bars"); tap("Customize"); look("BarsEditor"); tap("Cancel")
        tap("Now Playing"); tap("Preview"); look("PlayerPreview"); tap("Cancel")
    }

    private fun player() {
        tap("Library")
        tap("Mini player|Open Now Playing|Album artwork"); look("NowPlayingOverlay")
        tap("Lyrics"); look("LyricsScreen")
        tap("Up next"); look("QueueScreen")
    }

    private fun open(origin: String, loaded: Boolean = false, walk: () -> Unit) {
        app.getSharedPreferences("connection", Context.MODE_PRIVATE).edit().putString("origin", origin).commit()
        val model = LibraryModel(app)
        if (loaded) until("the library") { !model.busy && model.allTracks.isNotEmpty() }
        clock = BroadcastFrameClock()
        // Compose keeps one frame clock and one watcher of its state for the whole process, and both stop with the first test that used them.
        val frames = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + clock)
        val recomposer = Recomposer(frames.coroutineContext)
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        frames.launch { recomposer.runRecomposeAndApplyChanges() }
        WindowCompat.setDecorFitsSystemWindows(activity.get().window, false)
        val bars = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, shape.bars.top, 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, shape.bars.right, shape.bars.bottom))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), shape.camera).build()
        val phone = FrameLayout(activity.get())
        ViewCompat.setOnApplyWindowInsetsListener(phone) { _, _ -> bars }
        phone.addView(ComposeView(activity.get()).apply {
            setParentCompositionContext(recomposer)
            setContent { CompositionLocalProvider(LocalLayoutDirection provides shape.direction) { MuonApp(controller, null, model) } }
        })
        activity.get().setContentView(phone)
        ViewCompat.dispatchApplyWindowInsets(phone, bars)
        at = "opening"
        settle(60)
        try { walk() } finally {
            activity.pause().stop().destroy()
            recomposer.cancel(); frames.cancel()
        }
    }

    private fun look(name: String) {
        at = name
        for (root in roots()) {
            val top = root.semanticsOwner.unmergedRootSemanticsNode
            for (fault in faults(top.boundsInRoot, pieces(top))) found.getOrPut(fault) { mutableListOf() } += "$shape $name"
        }
        val windows = windows()
        val picture = Bitmap.createBitmap(windows[0].width, windows[0].height, Bitmap.Config.ARGB_8888)
        // A part drawn with a hardware-only effect cannot be drawn here; the rest of the picture still helps.
        for (window in windows) runCatching { window.draw(Canvas(picture)) }
        File(pictures, "$shape ${name.replace(",", "")}.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun pieces(root: SemanticsNode): List<Piece> = buildList {
        fun walk(node: SemanticsNode, parents: Set<Int>, inList: Boolean, spokenFor: Boolean) {
            val config = node.config
            // Hidden from TalkBack whole: a page behind another, or a decoration.
            if (config.isClearingSemantics && config.none()) return
            val texts = mutableListOf<TextLayoutResult>()
            config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(texts)
            val text = texts.firstOrNull()
            val words = text?.layoutInput?.text?.text.orEmpty()
            val shortened = text != null && (0 until text.lineCount).any(text::isLineEllipsized)
            val click = SemanticsActions.OnClick in config
            add(Piece(node.id, name(node).ifEmpty { "a button with no name" }, whole(node), node.boundsInRoot, node.touchBoundsInRoot.takeIf { click }, parents,
                tappable = !spokenFor && (click || SemanticsActions.SetProgress in config), icon = maxOf(node.size.width, node.size.height) <= AN_ICON && flat(node).none { SemanticsActions.GetTextLayoutResult in it.config }, inList = inList,
                lines = text?.let { t -> (0 until t.lineCount).map { words.substring(t.getLineStart(it), t.getLineEnd(it)) } }.orEmpty(),
                textCut = text != null && (text.multiParagraph.height > text.size.height + 1 || text.multiParagraph.didExceedMaxLines && !shortened || shortened && NAMES.none { it in words })))
            for (child in node.children) walk(child, parents + node.id, inList || SemanticsActions.ScrollBy in config, spokenFor || config.isClearingSemantics)
        }
        walk(root, emptySet(), inList = false, spokenFor = false)
    }

    // Compose gives the size before a drawing shrinks it, as the player in its preview.
    private fun whole(node: SemanticsNode): Rect {
        val whole = Rect(node.positionInRoot, Size(node.size.width.toFloat(), node.size.height.toFloat()))
        val seen = node.boundsInRoot
        val shrunk = seen.width / whole.width
        return if (shrunk < 0.98f && abs(shrunk - seen.height / whole.height) < 0.02f) seen else whole
    }

    private fun name(node: SemanticsNode): String = said(node).ifEmpty { node.children.map(::name).filter(String::isNotEmpty) }.joinToString(", ").take(48)

    private fun said(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private fun tap(label: String) = act(label, "tap") { node -> node.config.getOrNull(SemanticsActions.OnClick)?.action?.let { { it() } } }
    private fun hold(label: String) = act(label, "hold") { node -> node.config.getOrNull(SemanticsActions.OnLongClick)?.action?.let { { it() } } }
    private fun type(words: String) = act("", "type $words into") { node -> node.config.getOrNull(SemanticsActions.SetText)?.action?.let { { it(AnnotatedString(words)) } } }

    // The last window first, so a sheet's button wins over the same words on the page under it.
    private fun act(label: String, verb: String, action: (SemanticsNode) -> (() -> Boolean)?) {
        val all = everything().filter { action(it) != null }
        val node = label.split('|').firstNotNullOfOrNull { wanted ->
            all.firstOrNull { said(it).any { said -> said == wanted } } ?: all.firstOrNull { wanted.isEmpty() || said(it).any { said -> said.startsWith(wanted) } }
        }
        if (node == null) lost += "$shape: nothing to $verb “$label” after $at. There was: ${all.flatMap(::said).distinct().joinToString(" | ").take(600)}"
        else { action(node)?.invoke(); settle(45) }
    }

    private fun everything() = roots().reversed().flatMap { flat(it.semanticsOwner.rootSemanticsNode) }
    private fun actions(key: SemanticsPropertyKey<*>) = everything().filter { key in it.config }
    private fun flat(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flat)

    private fun windows(): List<View> = ReflectionHelpers.getField<List<View>>(
        ReflectionHelpers.callStaticMethod(Class.forName("android.view.WindowManagerGlobal"), "getInstance"), "mViews").toList()

    private fun roots(): List<RootForTest> = buildList {
        fun walk(view: View) {
            if (view is RootForTest) add(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        windows().forEach(::walk)
    }

    private fun settle(count: Int) = repeat(count) {
        now += FRAME_MS * 1_000_000
        Snapshot.sendApplyNotifications()
        clock.sendFrame(now)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME_MS))
        // Nothing is drawn between the pictures, and drawing is when Compose lays out what changed without changing size.
        roots().forEach(RootForTest::measureAndLayoutForTest)
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(2)
        } while (System.nanoTime() < end)
        fail("Muon never got $what")
    }

    private class Tauon : Closeable {
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${server.localPort}"
        private val tracks = JSONArray(SONGS.mapIndexed { i, (title, artist, album) -> JSONObject().put("id", i + 1).put("title", title)
            .put("artist", artist).put("album", album).put("duration", 180_000 + i * 7_000).put("has_lyrics", i == 0).put("can_download", true) })
        private val worker = thread(isDaemon = true, name = "screens-tauon") {
            try {
                while (true) server.accept().use { peer ->
                    peer.soTimeout = 2_000
                    val reader = peer.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val path = runCatching { reader.readLine() }.getOrNull()?.split(' ')?.getOrNull(1) ?: return@use
                    while (!reader.readLine().isNullOrEmpty()) { }
                    val body = when {
                        path == "/api1/version" -> JSONObject().put("version", 1)
                        path == "/api1/playlists" -> JSONObject().put("playlists", JSONArray(LISTS.mapIndexed { i, name ->
                            JSONObject().put("id", "${i + 1}").put("name", name).put("count", SONGS.size) }))
                        path.startsWith("/api1/tracklist/") -> JSONObject().put("tracks", tracks)
                        path.startsWith("/api1/fileopus/") -> "not really a song"
                        path.startsWith("/api1/lyrics/") -> JSONObject().put("lyrics_text", LYRICS)
                        else -> null
                    }?.toString()?.toByteArray()
                    val head = if (body == null) "HTTP/1.1 404 Not Found" else "HTTP/1.1 200 OK"
                    peer.getOutputStream().run {
                        write("$head\r\nContent-Length: ${body?.size ?: 0}\r\nConnection: close\r\n\r\n".toByteArray())
                        body?.let(::write); flush()
                    }
                }
            } catch (_: IOException) { }
        }
        override fun close() { server.close(); worker.join(3_000) }
    }

    private companion object {
        const val FRAME_MS = 32L
        const val AN_ICON = 72
        const val UPRIGHT = "w411dp-h914dp-port-mdpi"
        const val SIDEWAYS = "w914dp-h411dp-land-mdpi"
        val UPRIGHT_BARS: Insets = Insets.of(0, 48, 0, 24)
        val UPRIGHT_CAMERA: Insets = Insets.of(0, 48, 0, 0)
        val SIDEWAYS_BARS: Insets = Insets.of(0, 24, 0, 24)
        val SIDEWAYS_CAMERA: Insets = Insets.of(48, 0, 0, 0)

        val SONGS = listOf(
            Triple("Glass Harbor", "Paper Lanterns", "Night Drive"),
            Triple("The Long Way Around the Lighthouse, Slowly", "Paper Lanterns, Mira Okafor", "Night Drive"),
            Triple("Ember", "Mira Okafor", "Ember"),
            Triple("Static Garden", "The Quiet Engines", "Everything We Forgot to Say Out Loud (Extended Edition)"),
            Triple("Undertow", "The Quiet Engines", "Everything We Forgot to Say Out Loud (Extended Edition)"),
            Triple("Two Moons", "Paper Lanterns", "Night Drive"),
            Triple("Salt & Cedar", "Juniper Vale", "Low Tide"),
            Triple("Overpass", "Juniper Vale", "Low Tide"),
            Triple("Afterglow", "Sable & June", "Afterglow"),
            Triple("Fieldnotes", "Sable & June", "Small Hours"),
            Triple("Kite Weather", "Sable & June", "Small Hours"),
            Triple("Marigold", "Sable & June", "Small Hours"),
        )
        val LISTS = listOf("Sunday Morning", "For the long way home, windows down", "Night Bus")
        // Names may end in dots where there is little room, and so may the search field's hint; every other word has to be read whole.
        val NAMES = SONGS.flatMap { it.toList() } + LISTS + SEARCH_HINT
        val LYRICS = (1..14).joinToString("\n") { "[00:${(it * 4).toString().padStart(2, '0')}.00]Line $it goes out with the tide and the harbor lights" }
    }
}
