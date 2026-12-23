package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsFoldsTest {
    @Test fun aFoldThatFitsStaysPut() = assertEquals(0, foldReveal(top = 200, height = 300, shut = 0, scrolled = 0, room = 800))

    @Test fun aFoldPastTheBottomComesUpJustEnough() = assertEquals(250, foldReveal(top = 700, height = 350, shut = 0, scrolled = 0, room = 800))

    @Test fun aFoldTallerThanThePageKeepsItsHeader() = assertEquals(700, foldReveal(top = 700, height = 2000, shut = 0, scrolled = 0, room = 800))

    @Test fun theOneShuttingAboveIsMadeUpForByScrollingBack() =
        assertEquals(250, foldReveal(top = 700, height = 350, shut = 400, scrolled = 400, room = 800))

    @Test fun atTheTopTheTappedFoldRisesInstead() = assertEquals(0, foldReveal(top = 700, height = 350, shut = 400, scrolled = 0, room = 800))

    @Test fun aHeaderAlreadyPastTheTopIsNotPushedFurther() = assertEquals(0, foldReveal(top = -40, height = 2000, shut = 0, scrolled = 500, room = 800))
}
