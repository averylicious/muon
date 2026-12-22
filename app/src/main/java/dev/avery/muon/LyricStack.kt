package dev.avery.muon

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt

private val LyricEasing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
private const val LYRIC_MOVE_MILLIS = 550
private const val LYRIC_FADE_MILLIS = 400

// How far a line travels while it is unseen, above the stack or below it.
private val LyricTravel = 14.dp

/**
 * How far each line's bottom edge sits above the bottom of the stack, for lines of [heights] from the first
 * shown to the last, each already scaled. The last is always at the bottom, so short lines leave no hole there.
 */
internal fun lyricRises(heights: List<Float>, gap: Float): List<Float> {
    val rises = MutableList(heights.size) { 0f }
    for (i in heights.size - 2 downTo 0) rises[i] = rises[i + 1] + heights[i + 1] + gap
    return rises
}

/** The last line with words. A song often ends on an empty line that only marks where the singing stops. */
internal fun lastWords(lines: List<LyricLine>): Int = lines.indexOfLast { it.text.isNotBlank() }

/** Lyrics on the cover are gone by the distance that commits a swipe, so what is left never belongs to another song. */
internal fun coverLyricsAlpha(swiped: Float): Float = (1f - abs(swiped) / SWIPE_FRACTION).coerceIn(0f, 1f)

/**
 * The line being sung with the next ones under it, [count] in all, resting on the bottom unless [centred].
 * A change of line is one move: the next grows into the current one's place while the old one leaves above.
 */
@Composable
internal fun LyricStack(lines: List<LyricLine>, now: Int, count: Int, style: TextStyle, nextScale: Float, gap: Dp,
    color: Color, nextColor: Color, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, restBlur: Dp = 0.dp,
    halo: Shadow? = null, centred: Boolean = false) {
    val heights = remember(lines) { mutableStateMapOf<Int, Int>() }
    val density = LocalDensity.current
    val travel = with(density) { LyricTravel.toPx() }
    // Before the first line starts, the first lines wait as next ones.
    val first = now.coerceAtLeast(0)
    val last = (first + count - 1).coerceAtMost(lines.lastIndex)
    fun scale(i: Int) = if (i == now) 1f else nextScale
    val shownHeights = (first..last).map { (heights[it] ?: 0) * scale(it) }
    var room by remember { mutableIntStateOf(0) }
    val lift = if (centred && shownHeights.isNotEmpty())
        ((room - lyricRises(shownHeights, with(density) { gap.toPx() }).first() - shownHeights.first()) / 2f).coerceAtLeast(0f) else 0f
    val rises = lyricRises(shownHeights, with(density) { gap.toPx() }).map { it + lift }
    val words = remember(lines) { lastWords(lines) }
    Box(modifier.onSizeChanged { room = it.height }.clearAndSetSemantics {}, contentAlignment = Alignment.BottomStart) {
        // The key straight in the loop: with a condition between them each line is new at every change, and nothing moves.
        for (i in (first - 1).coerceAtLeast(0)..(last + 1).coerceAtMost(lines.lastIndex)) key(i) {
            val shown = i in first..last
            val rise by animateFloatAsState(when {
                shown -> rises[i - first]
                rises.isEmpty() -> 0f
                i < first -> rises.first() + (heights[first] ?: 0) * scale(first) + travel
                else -> -travel
            }, tween(LYRIC_MOVE_MILLIS, easing = LyricEasing), label = "lyric place")
            val size by animateFloatAsState(scale(i), tween(LYRIC_MOVE_MILLIS, easing = LyricEasing), label = "lyric size")
            val visible by animateFloatAsState(if (shown) 1f else 0f, tween(LYRIC_FADE_MILLIS), label = "lyric fade")
            val ink by animateColorAsState(if (i == now) color else nextColor, tween(LYRIC_FADE_MILLIS), label = "lyric ink")
            // One line that would be cut short gets the room its smaller size leaves; a wrapped one keeps its
            // wrapping, or it would reflow as it grows.
            val share = if (maxLines == 1) scale(i) else 1f
            Box(Modifier.layout { measurable, constraints ->
                val line = measurable.measure(constraints.copy(minWidth = 0, maxWidth = (constraints.maxWidth / share).roundToInt()))
                layout(constraints.maxWidth, line.height) { line.place(0, 0) }
            }.onSizeChanged { heights[i] = it.height }
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0f, 1f)
                    translationY = -rise
                    scaleX = size; scaleY = size
                    alpha = visible
                }.then(if (i != now && restBlur > 0.dp && Expressive.blur) Modifier.blur(restBlur, BlurredEdgeTreatment.Unbounded) else Modifier)) {
                val text = lines[i].text.ifBlank { if (i > words) "" else "♪" }
                // A text style holds one shadow, and white words on a white cover need a wide one and a tight one.
                if (halo != null) Text(text, color = Color.Transparent, style = style.copy(shadow = halo), maxLines = maxLines, overflow = TextOverflow.Ellipsis)
                Text(text, color = ink, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Fills the cover's card. [offset] is how far the card has been dragged, in pixels. */
@Composable
internal fun CoverLyrics(lines: List<LyricLine>, now: Int, lab: PlayerLab, offset: () -> Float) {
    // The card is rebuilt for every song, so this also brings a new song's lyrics in after its cover has landed.
    val arrival = remember { Animatable(0f) }
    LaunchedEffect(Unit) { arrival.animateTo(1f, tween(LYRIC_FADE_MILLIS)) }
    val dp = with(LocalDensity.current) { 1.dp.toPx() }
    // Never opaque: Android then takes the text's own alpha for the shadow, and the halo's text is transparent.
    val ink = Color.Black.copy(alpha = lab.coverShadow.coerceAtMost(0.99f))
    LyricStack(lines, now, lab.coverLines, nextScale = lab.coverNextScale, gap = 6.dp,
        style = MaterialTheme.typography.titleLarge.copy(fontSize = lab.coverTextSp.sp, lineHeight = (lab.coverTextSp * 1.22f).sp,
            fontWeight = FontWeight.Bold, shadow = Shadow(ink, Offset(0f, dp), 3 * dp)),
        halo = Shadow(ink, Offset(0f, 2 * dp), 14 * dp), restBlur = lab.coverRestBlurDp.dp,
        color = Color.White, nextColor = Color.White.copy(alpha = lab.coverRestAlpha),
        modifier = Modifier.fillMaxSize()
            .graphicsLayer { alpha = arrival.value * if (lab.coverSwipe == CoverSwipe.Fade) coverLyricsAlpha(offset() / size.width) else 1f }
            .padding(start = 18.dp, end = 18.dp, bottom = lab.coverGapDp.dp))
}
