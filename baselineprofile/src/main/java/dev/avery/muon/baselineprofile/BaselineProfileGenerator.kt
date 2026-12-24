package dev.avery.muon.baselineprofile

import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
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
        rule.collect(packageName = TARGET, includeInStartupProfile = true) {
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
        visit("Albums", "Back to albums", "The album page")
        visit("Artists", "Back to artists", "The artist page")
        tap(By.text("Playlists"), "Playlists")
        // A few playlists fit without scrolling, so the tile is found by its Play button, in its cover's corner.
        val play = need(By.descStartsWith("Play "), "A playlist").visibleBounds
        device.click(play.left - play.width(), play.top - play.height())
        look("Back to playlists", "The playlist page")

        // Search and Settings tabs, so floating/frosted bars and secondary tabs compile ahead of time.
        tap(By.text("Search"), "The Search tab")
        need(By.text(LIBRARY_COUNTS), "Search")
        scroll()
        tap(By.text("Settings"), "The Settings tab")
        need(By.text("Tauon desktop"), "Settings")
        scroll()
        tap(By.text("Library"), "The Library tab")
        tap(By.text("Songs"), "Songs")

        first("song").longClick()
        need(By.desc("Close sheet"), "The song menu")
        device.waitForIdle()
        device.pressBack()
        gone(By.desc("Close sheet"), "The song menu")

        // Start a song, open Now Playing via the mini player, visit Up next and Lyrics, then pause and close.
        first("song").click()
        need(By.desc("Pause"), "Pause, after starting a song,", PLAYBACK)
        val mini = need(By.descStartsWith("Mini-player"), "The mini-player").visibleBounds
        device.click(mini.left + mini.width() / 3, mini.centerY())
        need(By.desc("Collapse the player"), "Now Playing")

        tap(By.desc("More options for this song"), "The player's menu button")
        need(By.text("Play again next"), "The player's menu")
        device.waitForIdle()
        device.pressBack()
        gone(By.text("Play again next"), "The player's menu")

        // Buttons with an icon on the cover, and a switch with words once a view is open.
        tap(By.desc("Up next"), "Up next")
        need(By.hasChild(By.text("Up next")).selected(true), "Up next queue view")
        device.findObjects(By.pkg(TARGET).scrollable(true)).maxByOrNull { it.visibleBounds.area() }?.let { queue ->
            queue.setGestureMargin(device.displayWidth / 5)
            queue.fling(Direction.DOWN)
            queue.fling(Direction.UP)
            device.waitForIdle()
        }
        tap(By.text("Lyrics"), "Lyrics")
        need(By.hasChild(By.text("Lyrics")).selected(true), "Lyrics view")
        device.waitForIdle()
        device.pressBack()
        need(By.desc("Lyrics"), "Now Playing, back from Lyrics,")

        check(pause()) { "Now Playing had no Pause button" }
        gone(By.desc("Pause"), "Pause, after pausing,")
        swipeBack()
        gone(By.desc("Collapse the player"), "Now Playing")
    }

    private fun grantLocalNetwork() {
        if (Build.VERSION.SDK_INT < 37) return
        device.executeShellCommand("pm grant --user current $TARGET $LOCAL_NETWORK")
        val packages = InstrumentationRegistry.getInstrumentation().context.packageManager
        check(packages.checkPermission(LOCAL_NETWORK, TARGET) == PackageManager.PERMISSION_GRANTED) {
            "$TARGET was not granted $LOCAL_NETWORK: is Muon Benchmark installed?"
        }
    }

    private fun visit(view: String, back: String, page: String) {
        tap(By.text(view), view)
        scroll()
        first(view).click()
        look(back, page)
        need(By.text(view), "The library, back from ${page.lowercase()},")
    }

    // Short pages have nothing to scroll.
    private fun look(back: String, page: String) {
        need(By.desc(back), page)
        device.waitForIdle()
        if (device.hasObject(By.pkg(TARGET).scrollable(true))) scroll()
        swipeBack()
        gone(By.desc(back), page)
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

    private fun tap(selector: BySelector, what: String) {
        need(selector, what).click()
        device.waitForIdle()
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

    private fun need(selector: BySelector, what: String, timeout: Long = WAIT): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector.pkg(TARGET)), timeout)) { "$what did not appear within ${timeout / 1000} s" }

    private fun gone(selector: BySelector, what: String) =
        check(device.wait(Until.gone(selector.pkg(TARGET)), WAIT)) { "$what was still showing after ${WAIT / 1000} s" }

    private fun Rect.area() = width() * height()
}
