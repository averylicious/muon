package dev.avery.muon

import kotlin.math.abs

/** What the wide panel shows besides its controls. */
enum class PanelView { Cover, Lyrics, Queue }

/** The panel's three arrangements. Lyrics and Up next share [List]. */
internal enum class PanelLook { Cover, List, Slim }

internal enum class PanelPart { Art, Title, Seek, Lyrics, Queue, Previous, Play, Next }

/** In dp within the panel. [corners] run clockwise from the top start one; [shown] is 0 for a part an arrangement leaves out. */
internal data class PanelPlace(val left: Float, val top: Float, val width: Float, val height: Float, val corners: List<Float> = NO_CORNERS, val shown: Float = 1f) {
    fun toward(end: PanelPlace, way: Float): PanelPlace {
        fun mix(from: Float, to: Float) = from + (to - from) * way
        return PanelPlace(mix(left, end.left), mix(top, end.top), mix(width, end.width).coerceAtLeast(0f), mix(height, end.height).coerceAtLeast(0f),
            List(4) { mix(corners[it], end.corners[it]).coerceAtLeast(0f) }, mix(shown, end.shown).coerceIn(0f, 1f))
    }
}

private val NO_CORNERS = List(4) { 0f }

internal const val PANEL_WIDE = 272f
internal const val PANEL_SLIM = 84f
private const val PANEL_MIDDLE = (PANEL_WIDE + PANEL_SLIM) / 2f
private const val FLING_DP = 400f

private const val EDGE = 12f
private const val GAP = 4f
private const val OUTER = 24f
private const val INNER = 12f
private const val LIST_ART = 64f
private const val LIST_TOP = EDGE + LIST_ART + 8f
private const val SEEK_TOUCH = 48f

/** Every part's place in a panel of [width] by [height] whose title and artist take [title]. The cover gives way when it is short or being narrowed. */
internal fun panelPlaces(look: PanelLook, width: Float, height: Float, title: Float): Map<PanelPart, PanelPlace> {
    val room = (width - 2 * EDGE).coerceAtLeast(1f)
    val places = HashMap<PanelPart, PanelPlace>()
    fun row(top: Float, tall: Float, vararg parts: Pair<PanelPart, Float>) {
        val share = (room - GAP * (parts.size - 1)).coerceAtLeast(1f) / parts.sumOf { it.second.toDouble() }.toFloat()
        var left = EDGE
        parts.forEachIndexed { i, (part, weight) ->
            val start = if (i == 0) OUTER else INNER
            val end = if (i == parts.lastIndex) OUTER else INNER
            places[part] = PanelPlace(left, top, weight * share, tall, if (part == PanelPart.Play) List(4) { 16f } else listOf(start, end, end, start))
            left += weight * share + GAP
        }
    }
    when (look) {
        PanelLook.Cover -> {
            val buttons = height - EDGE - 52f
            val seek = buttons - 26f
            val art = minOf(room - 58f, seek - 14f - 7f - title - 9f - EDGE).coerceAtLeast(32f)
            places[PanelPart.Art] = PanelPlace(EDGE, EDGE, art, art)
            val beside = PanelPlace(EDGE + art + 6f, EDGE, (room - art - 6f).coerceAtLeast(0f), (art - GAP) / 2f, listOf(20f, 20f, INNER, INNER))
            places[PanelPart.Lyrics] = beside
            places[PanelPart.Queue] = beside.copy(top = EDGE + (art + GAP) / 2f, corners = listOf(INNER, INNER, 20f, 20f))
            places[PanelPart.Title] = PanelPlace(EDGE, EDGE + art + 9f, room, title)
            places[PanelPart.Seek] = PanelPlace(EDGE, seek - SEEK_TOUCH / 2f, room, SEEK_TOUCH)
            row(buttons, 52f, PanelPart.Previous to 73f, PanelPart.Play to 94f, PanelPart.Next to 73f)
        }
        PanelLook.List -> {
            val buttons = height - EDGE - 48f
            places[PanelPart.Art] = PanelPlace(EDGE, EDGE, LIST_ART, LIST_ART)
            places[PanelPart.Title] = PanelPlace(EDGE + LIST_ART + INNER, EDGE + (LIST_ART - title) / 2f, (room - LIST_ART - INNER).coerceAtLeast(0f), title)
            places[PanelPart.Seek] = PanelPlace(EDGE, buttons - 24f - SEEK_TOUCH / 2f, room, SEEK_TOUCH)
            row(buttons, 48f, PanelPart.Lyrics to 43f, PanelPart.Previous to 43f, PanelPart.Play to 60f, PanelPart.Next to 43f, PanelPart.Queue to 43f)
        }
        PanelLook.Slim -> {
            val side = PANEL_SLIM - 2 * EDGE
            val left = (width - side) / 2f
            val ring = PanelPlace(left, EDGE + side + 20f, side, side, List(4) { side / 2f })
            // Under the ring, as low as they fit.
            val tall = ((height - EDGE - ring.top - side - 8f - 2 * GAP) / 3f).coerceIn(36f, 52f)
            fun button(fromBottom: Int, corners: List<Float>) = PanelPlace(left, height - EDGE - tall - fromBottom * (tall + GAP), side, tall, corners)
            places[PanelPart.Art] = PanelPlace(left, EDGE, side, side)
            places[PanelPart.Title] = PanelPlace(left, EDGE + side + 6f, side, title, shown = 0f)
            places[PanelPart.Play] = ring
            places[PanelPart.Next] = button(2, listOf(20f, 20f, INNER, INNER))
            places[PanelPart.Previous] = button(2, listOf(20f, 20f, INNER, INNER)).copy(shown = 0f)
            places[PanelPart.Lyrics] = button(1, List(4) { INNER })
            places[PanelPart.Queue] = button(0, listOf(INNER, INNER, 20f, 20f))
            places[PanelPart.Seek] = PanelPlace(left, height - EDGE - SEEK_TOUCH - 52f, side, SEEK_TOUCH, shown = 0f)
        }
    }
    return places
}

private const val PRESSED_WIDER = 0.2f
private const val PRESSED_CORNER = 6f
private val PANEL_BUTTONS = setOf(PanelPart.Lyrics, PanelPart.Queue, PanelPart.Previous, PanelPart.Play, PanelPart.Next)

/** The buttons beside [pressed] make room for it, and its corners tighten. [way] is 1 while it is held. */
internal fun giveWay(places: Map<PanelPart, PanelPlace>, pressed: PanelPart, way: Float): Map<PanelPart, PanelPlace> {
    val at = places[pressed]?.takeIf { it.shown > 0f } ?: return places
    val row = places.filter { (part, place) -> part in PANEL_BUTTONS && place.shown > 0f && place.top == at.top }.entries.sortedBy { it.value.left }
    val others = row.filter { it.key != pressed }.sumOf { it.value.width.toDouble() }.toFloat()
    val extra = if (others > 0f) at.width * PRESSED_WIDER * way else 0f
    val moved = HashMap(places)
    var left = row.first().value.left
    for ((part, place) in row) {
        val width = if (part == pressed) place.width + extra else place.width * (1f - extra / others)
        moved[part] = place.copy(left = left, width = width,
            corners = if (part == pressed) place.corners.map { it + (minOf(it, PRESSED_CORNER) - it) * way } else place.corners)
        left += width + GAP
    }
    return moved
}

/** Where lyrics and Up next go in [PanelLook.List]. */
internal fun panelListPlace(width: Float, height: Float): PanelPlace =
    PanelPlace(0f, LIST_TOP, width, (height - EDGE - 48f - 24f - 14f - LIST_TOP).coerceAtLeast(0f))

/** Whether a panel let go at [width], its edge moving at [speed] dp a second towards the slim side, ends up slim. */
internal fun settlesSlim(width: Float, speed: Float): Boolean = if (abs(speed) > FLING_DP) speed > 0f else width < PANEL_MIDDLE
