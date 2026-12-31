package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelPlacesTest {
    // From a small phone held sideways to a tall one, with usual and large text.
    private val sizes = listOf(296f, 320f, 342f, 366f, 420f).flatMap { height -> listOf(44f, 62f).map { height to it } }

    private fun each(check: (String, PanelLook, Float, Float, Map<PanelPart, PanelPlace>) -> Unit) {
        for (look in PanelLook.entries) for ((height, title) in sizes) {
            val width = if (look == PanelLook.Slim) PANEL_SLIM else PANEL_WIDE
            check("$look $height $title", look, width, height, panelPlaces(look, width, height, title))
        }
    }

    @Test fun everyPartHasAPlaceInside() = each { name, _, width, height, places ->
        assertEquals(name, PanelPart.entries.toSet(), places.keys)
        for ((part, at) in places) if (at.shown > 0f) {
            assertTrue("$name $part", at.left >= 11.9f && at.left + at.width <= width - 11.9f)
            assertTrue("$name $part", at.top >= 11.9f && at.top + at.height <= height - 11.9f)
        }
    }

    @Test fun shownPartsDoNotOverlap() = each { name, _, _, _, places ->
        // The seek bar's touch area is taller than its track, and may reach under its neighbours.
        val shown = places.filter { it.value.shown > 0f && it.key != PanelPart.Seek }.toList()
        for ((a, one) in shown) for ((b, two) in shown) if (a < b) {
            val apart = one.left + one.width <= two.left + 0.1f || two.left + two.width <= one.left + 0.1f ||
                one.top + one.height <= two.top + 0.1f || two.top + two.height <= one.top + 0.1f
            assertTrue("$name $a over $b", apart)
        }
    }

    @Test fun theListEndsAboveTheSeekBar() {
        for ((height, title) in sizes) {
            val list = panelListPlace(PANEL_WIDE, height)
            val places = panelPlaces(PanelLook.List, PANEL_WIDE, height, title)
            assertTrue(list.top >= places.getValue(PanelPart.Art).run { top + this.height })
            assertTrue(list.top + list.height <= places.getValue(PanelPart.Seek).run { top + this.height / 2f - 14f })
            assertTrue(list.height >= 100f)
        }
    }

    @Test fun narrowingShrinksTheCoverAndKeepsTheButtonsInside() {
        var last = Float.MAX_VALUE
        for (width in 272 downTo 180 step 4) {
            val places = panelPlaces(PanelLook.Cover, width.toFloat(), 342f, 44f)
            val art = places.getValue(PanelPart.Art).width
            assertTrue(art <= last); last = art
            for (part in PanelPart.entries) assertTrue("$width $part", places.getValue(part).run { left + this.width <= width - 11.9f })
        }
    }

    @Test fun aMoveStartsAndEndsWhereItShould() {
        val from = panelPlaces(PanelLook.Cover, PANEL_WIDE, 342f, 44f).getValue(PanelPart.Lyrics)
        val to = panelPlaces(PanelLook.Slim, PANEL_SLIM, 342f, 44f).getValue(PanelPart.Lyrics)
        assertEquals(from, from.toward(to, 0f))
        assertEquals(to.left, from.toward(to, 1f).left, 0.001f)
        assertEquals(1f, from.toward(to.copy(shown = 0f), -0.2f).shown, 0f)
    }

    @Test fun aFlingDecidesOverTheDistance() {
        assertTrue(settlesSlim(260f, 900f))
        assertFalse(settlesSlim(100f, -900f))
        assertTrue(settlesSlim(150f, 0f))
        assertFalse(settlesSlim(200f, 100f))
    }

    @Test fun aPressedButtonGrowsAndItsRowKeepsItsWidth() = each { name, _, _, _, places ->
        for (part in listOf(PanelPart.Previous, PanelPart.Play, PanelPart.Lyrics)) if (places.getValue(part).shown > 0f) {
            val pressed = giveWay(places, part, 1f)
            val row = places.filterKeys { it != PanelPart.Art && it != PanelPart.Title && it != PanelPart.Seek }
                .filterValues { it.shown > 0f && it.top == places.getValue(part).top }.keys
            fun width(of: Map<PanelPart, PanelPlace>) = row.sumOf { of.getValue(it).width.toDouble() }
            assertEquals("$name $part", width(places), width(pressed), 0.01)
            if (row.size > 1) assertTrue("$name $part", pressed.getValue(part).width > places.getValue(part).width)
            pressed.getValue(part).corners.zip(places.getValue(part).corners) { held, rest -> assertTrue("$name $part", held <= rest) }
            assertEquals("$name $part", places, giveWay(places, part, 0f))
        }
    }
}
