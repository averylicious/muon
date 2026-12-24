package dev.avery.muon.baselineprofile

import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

// "Muon Benchmark": the app's benchmark build, in a package of its own.
private const val TARGET = "dev.avery.muon.benchmark"
private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
private const val WAIT = 10_000L
private const val PLAYBACK = 30_000L
private const val TRY = 5_000L
private const val TRIES = 3

// The default goes on for up to 15 rounds, until they come out identical. A Pixel 8 nears throttling in the fourth.
private const val ROUNDS = 3

private val LIBRARY_COUNTS = Pattern.compile("[\\d,.]+ songs?, .*artists?")

/**
 * Records Muon's Baseline Profile from cold start, library browsing, Search, Settings, the menus, Now Playing,
 * Up next, Lyrics and the Back gestures. Every step asserts its destination so a skipped journey fails the run.
 * Media volume should be muted first.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule val rule = BaselineProfileRule()

    private val device: UiDevice = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    // UiAutomator turns auto-rotate on otherwise, and sideways Muon has another layout.
    @Before fun holdUpright() = device.setOrientationNatural()

    @Test fun generate() {
        check(Build.VERSION.SDK_INT >= 34) {
            "Recording needs API 34+: older Macrobenchmark compilation can erase the seeded Benchmark connection"
        }
        grantLocalNetwork()
        rule.collect(packageName = TARGET, maxIterations = ROUNDS, includeInStartupProfile = true) {
            pressHome()
            startActivityAndWait()
            check(device.wait(Until.hasObject(By.pkg(TARGET).text("Songs")), 60_000)) {
                "The library did not open within 60 s: is Muon Benchmark connected, and Tauon reachable?"
            }
            try {
                journeys()
            } catch (failure: Throwable) {
                runCatching { pause() }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
        }
    }

    private fun journeys() {
        scroll()
        visit("Albums", "Back to albums")
        visit("Artists", "Back to artists")
        choose("Playlists")
        look("Back to playlists") {
            // A few playlists fit without scrolling, so the tile is found by its Play button, in its cover's corner.
            val play = need(By.descStartsWith("Play "), "A playlist").visibleBounds
            device.click(play.left - play.width(), play.top - play.height())
        }

        // Search and Settings tabs, so floating/frosted bars and secondary tabs compile ahead of time.
        show(By.text(LIBRARY_COUNTS), "Search") { tab("Search").click() }
        scroll()
        show(By.text("Tauon desktop"), "Settings") { tab("Settings").click() }
        scroll()
        show(By.text("Songs"), "Library") { tab("Library").click() }
        choose("Songs")

        show(By.desc("Close sheet"), "The song menu") { first("song").longClick() }
        leave(By.desc("Close sheet"), "The song menu") { device.pressBack() }

        // Start a song, open Now Playing via the mini player, visit Up next and Lyrics, then pause and close.
        show(By.desc("Pause"), "Pause, after starting a song,", PLAYBACK) { first("song").click() }
        show(By.desc("Collapse the player"), "Now Playing") {
            val mini = need(By.descStartsWith("Mini-player"), "The mini-player").visibleBounds
            device.click(mini.left + mini.width() / 3, mini.centerY())
        }

        show(By.desc("More options for this song"), By.text("Play again next"), "The player's menu")
        leave(By.text("Play again next"), "The player's menu") { device.pressBack() }

        // Buttons with an icon on the cover, and a switch with words once a view is open.
        val queue = By.hasChild(By.text("Up next")).selected(true)
        val lyrics = By.hasChild(By.text("Lyrics")).selected(true)
        show(By.desc("Up next"), queue, "Up next queue view")
        device.findObjects(By.pkg(TARGET).scrollable(true)).maxByOrNull { it.visibleBounds.area() }?.let { list ->
            list.setGestureMargin(device.displayWidth / 5)
            list.fling(Direction.DOWN)
            list.fling(Direction.UP)
            device.waitForIdle()
        }
        show(By.text("Lyrics"), lyrics, "Lyrics view")
        leave(lyrics, "Lyrics view") { device.pressBack() }
        need(By.desc("Collapse the player"), "Now Playing, back from Lyrics,")

        leave(By.desc("Pause"), "Pause, after pausing,") { check(pause()) { "Now Playing had no Pause button" } }
        leave(By.desc("Collapse the player"), "Now Playing") { swipeBack() }
    }

    private fun grantLocalNetwork() {
        if (Build.VERSION.SDK_INT < 37) return
        device.executeShellCommand("pm grant --user current $TARGET $LOCAL_NETWORK")
        val packages = InstrumentationRegistry.getInstrumentation().context.packageManager
        check(packages.checkPermission(LOCAL_NETWORK, TARGET) == PackageManager.PERMISSION_GRANTED) {
            "$TARGET was not granted $LOCAL_NETWORK: is Muon Benchmark installed?"
        }
    }

    private fun visit(view: String, back: String) {
        choose(view)
        scroll()
        look(back) { first(view).click() }
    }

    // Right after Back, a tap is lost on the page that is still landing.
    private fun choose(name: String) = show(By.text(name), By.text(name).checked(true), name)

    // A tab shows its word or only its icon, depending on the scroll. The page's title can be the same word, higher up.
    private fun tab(name: String): UiObject2 {
        val shown = Condition<UiDevice, UiObject2?> { screen ->
            listOf(By.text(name), By.desc(name)).flatMap { screen.findObjects(mine(it)) }.maxByOrNull { it.visibleBounds.top }
        }
        return checkNotNull(device.wait(shown, WAIT)) { "The $name tab did not appear within ${WAIT / 1000} s" }
    }

    // Short pages have nothing to scroll.
    private fun look(back: String, enter: () -> Unit) {
        show(By.desc(back), "The page with $back", act = enter)
        if (device.hasObject(By.pkg(TARGET).scrollable(true))) scroll()
        leave(By.desc(back), "The page with $back") { swipeBack() }
    }

    private fun show(button: BySelector, shows: BySelector, what: String) = show(shows, what) { need(button, what).click() }

    // A touch while a list still glides only stops it, so what does nothing is done again.
    private fun show(shows: BySelector, what: String, timeout: Long = TRY, act: () -> Unit) {
        repeat(TRIES) {
            act()
            if (device.wait(Until.hasObject(mine(shows)), timeout)) {
                device.waitForIdle()
                return
            }
        }
        error("$what did not appear in $TRIES tries")
    }

    private fun leave(shown: BySelector, what: String, act: () -> Unit) {
        repeat(TRIES) {
            act()
            if (device.wait(Until.gone(mine(shown)), TRY)) {
                device.waitForIdle()
                return
            }
        }
        error("$what was still showing after $TRIES tries")
    }

    // Slow enough to be held on the way, so the page or the player is carried rather than only closed. Needs gesture navigation.
    private fun swipeBack() {
        val y = device.displayHeight / 2
        device.swipe(0, y, device.displayWidth * 2 / 3, y, 60)
        device.waitForIdle()
    }

    // Topmost row or tile in the main list, skipping the sort-order button.
    private fun first(what: String): UiObject2 {
        val minimumHeight = 40 * InstrumentationRegistry.getInstrumentation().context.resources.displayMetrics.density
        val rows = list().findObjects(By.clickable(true).enabled(true))
            .filter { it.visibleBounds.height() >= minimumHeight }
            .filterNot { it.contentDescription?.startsWith("Order:") == true }
        return checkNotNull(rows.minByOrNull { it.visibleBounds.top }) { "No $what to open in the list" }
    }

    private fun scroll() {
        val list = list()
        list.setGestureMargin(device.displayWidth / 5)
        repeat(2) { list.fling(Direction.DOWN) }
        list.fling(Direction.UP)
        device.waitForIdle()
    }

    // Largest scrollable on screen so the view-chips row is never picked instead of the list.
    private fun list(): UiObject2 = checkNotNull(
        device.wait(Until.findObjects(By.pkg(TARGET).scrollable(true)), WAIT)?.maxByOrNull { it.visibleBounds.area() }) {
        "No list appeared within ${WAIT / 1000} s"
    }

    // Largest Pause button so Now Playing's own wins over any other on screen.
    private fun pause(): Boolean {
        val button = device.findObjects(By.pkg(TARGET).desc("Pause")).maxByOrNull { it.visibleBounds.area() }
            ?: return false
        button.click()
        device.waitForIdle()
        return true
    }

    // Copied, as a selector takes its package only once and these are used again.
    private fun mine(selector: BySelector): BySelector = By.copy(selector).pkg(TARGET)

    private fun need(selector: BySelector, what: String, timeout: Long = WAIT): UiObject2 =
        checkNotNull(device.wait(Until.findObject(mine(selector)), timeout)) { "$what did not appear within ${timeout / 1000} s" }

    private fun Rect.area() = width() * height()
}
