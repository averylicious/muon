package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class CoverFramesTest {
    @Test fun startsOnThePlaceholderAtRest() {
        val frames = CoverFrames<String>()
        assertNull(frames.shown.art)
        assertNull(frames.leaving)
        assertEquals(1f, frames.progress)
        assertEquals(0, frames.size)
    }

    @Test fun aFirstPictureFadesInOverThePlaceholder() {
        val frames = CoverFrames<String>()
        val placeholder = frames.shown
        frames.show("a", 128, fade = true)
        assertEquals("a", frames.shown.art)
        assertSame(placeholder, frames.leaving)
        assertEquals(0f, frames.progress)
        assertEquals(128, frames.size)
    }

    @Test fun aSecondFadeBeforeTheMidpointKeepsTheMoreVisibleOutgoingFrame() {
        val frames = CoverFrames<String>()
        val placeholder = frames.shown
        frames.show("a", 128, fade = true)
        frames.progress = 0.3f
        frames.show("b", 128, fade = true)
        assertEquals("b", frames.shown.art)
        assertSame(placeholder, frames.leaving)
        assertEquals(0f, frames.progress)
    }

    @Test fun aSecondFadePastTheMidpointFadesFromTheIncomingFrame() {
        val frames = CoverFrames<String>()
        frames.show("a", 128, fade = true)
        val a = frames.shown
        frames.progress = 0.7f
        frames.show("b", 128, fade = true)
        assertSame(a, frames.leaving)
        assertEquals(0f, frames.progress)
    }

    @Test fun anUpgradeWithoutAFadeEndsAnyFade() {
        val frames = CoverFrames<String>()
        frames.show("a", 128, fade = true)
        frames.progress = 0.4f
        frames.show("a large", 512, fade = false)
        assertEquals("a large", frames.shown.art)
        assertNull(frames.leaving)
        assertEquals(1f, frames.progress)
        assertEquals(512, frames.size)
    }

    @Test fun theSamePictureOnlyUpdatesTheSize() {
        val frames = CoverFrames<String>()
        val art = "a"
        frames.show(art, 128, fade = true)
        val shown = frames.shown
        frames.progress = 0.5f
        frames.show(art, 256, fade = true)
        assertSame(shown, frames.shown)
        assertEquals(0.5f, frames.progress)
        assertEquals(256, frames.size)
    }
}
