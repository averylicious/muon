package dev.avery.muon

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.media3.common.MediaItem
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** The two halves of how Now Playing looks. */
internal enum class PlayerPage(val label: String) { Backdrop("Backdrop"), Lyrics("Lyrics") }

/**
 * Now Playing at its real size, scaled down, over its real backdrop, wearing the cover of [item] if a song is on. Sideways the backdrop
 * fills the window, under a stack of the cover and the tray. Nothing is stored until Apply.
 */
@Composable
internal fun PlayerPreview(appearance: AppearanceSettings, item: MediaItem?, close: () -> Unit) {
    val lab = appearance.playerLab
    var style by rememberSaveable { mutableStateOf(appearance.backdropStyle) }
    var closed by rememberSaveable { mutableStateOf(lab.closed) }
    var half by rememberSaveable { mutableStateOf(PlayerPage.Backdrop) }
    val window = LocalWindowInfo.current.containerSize
    val sideways = with(LocalDensity.current) { sidewaysLayout(window.width.toDp().value, window.height.toDp().value) }
    var cover by remember { mutableStateOf<Rect?>(null) }
    val page: @Composable () -> Unit = { PreviewPage("Now Playing", changed = style != appearance.backdropStyle || closed != lab.closed, close, apply = {
        appearance.chooseBackdropStyle(style)
        appearance.changePlayerLab(lab.copy(closed = closed))
        close()
    }, stage = {
        if (sideways) StackStage(item, lab.copy(closed = closed), it) { at -> cover = Rect(at.positionInWindow(), at.size.toSize()) }
        else PlayerStage(appearance, item, style, lab.copy(closed = closed), it)
    }, behind = { if (sideways) WindowBackdrop(appearance, item, style, window) { cover } }) { modifier ->
        PreviewCard(modifier) {
            if (lab.new) PreviewTabs(PlayerPage.entries, half, { it.label }) { half = it }
            // Pictures of one height, so the player above stays the same size from page to page.
            when (half) {
                PlayerPage.Backdrop -> BackdropPictures(style, CLOSED_LYRICS_PICTURE) { style = it }
                PlayerPage.Lyrics -> ClosedLyricsPictures(closed) { closed = it }
            }
        }
    } }
    if (sideways) ArtworkTheme(item) { CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) { page() } } else page()
}

// From edge to edge of the [window], which the page itself keeps clear of the system's bars and the camera.
@Composable
private fun WindowBackdrop(appearance: AppearanceSettings, item: MediaItem?, style: BackdropStyle, window: IntSize, cover: () -> Rect?) {
    val insets = ScaffoldDefaults.contentWindowInsets
    Box(Modifier.layout { measurable, constraints ->
        val placeable = measurable.measure(Constraints.fixed(window.width, window.height))
        val left = insets.getLeft(this, layoutDirection)
        val top = insets.getTop(this)
        layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(-left, -top) }
    }.background(MaterialTheme.colorScheme.background)) { PreviewedBackdrop(appearance, item, style, cover) }
}

@Composable
private fun PreviewedBackdrop(appearance: AppearanceSettings, item: MediaItem?, style: BackdropStyle, cover: () -> Rect?) =
    Crossfade(style, animationSpec = motionMedium(), label = "previewed backdrop") { shown ->
        // As if a song were on, or a paused one would leave little to see. Without its lower blur, which
        // the system draws from the screen and not from a page that fades and scales.
        PlayerBackdrop(appearance, item?.mediaMetadata?.artworkUri?.toString(), playing = true, style = shown, lowerBlur = false, coverPlace = cover)
    }

// The tray in front of the cover, a little to its side. It steps down while the lyrics are on the cover, which it would hide.
@Composable
private fun StackStage(item: MediaItem?, lab: PlayerLab, modifier: Modifier, coverPlaced: (LayoutCoordinates) -> Unit) = BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
    val sung = rememberSampleLyrics(lab)
    val side = (maxHeight - TrayTall + TrayLap).coerceIn(0.dp, 320.dp)
    val shrunk = side / maxHeight
    val lap by animateDpAsState(if (lab.lyricsOnCover(sung.tapped)) TrayLap else TrayLapWide, motionSpatial(), label = "tray step")
    Box(Modifier.size(minOf(TrayAside + TrayWide, maxWidth), side - TrayLap + TrayTall)) {
        CoverStandIn(item, lab.copy(coverTextSp = lab.coverTextSp * shrunk, coverGapDp = lab.coverGapDp * shrunk), sung, Modifier.size(side).onGloballyPositioned(coverPlaced))
        Surface(Modifier.padding(start = TrayAside).fillMaxWidth().height(TrayTall).offset { IntOffset(0, (side - lap).roundToPx()) }, RoundedCornerShape(28.dp),
            MaterialTheme.colorScheme.surface, shadowElevation = 8.dp) {
            Box(Modifier.padding(start = 16.dp, end = 16.dp)) { TrayStandIn(lab, sung, Modifier.fillMaxWidth()) }
        }
    }
}

private val TrayTall = 88.dp
private val TrayWide = 320.dp
private val TrayAside = 72.dp
private val TrayLap = 8.dp
private val TrayLapWide = 44.dp

/** The phone held upright, whichever way it is turned. */
internal fun upright(window: IntSize): IntSize = IntSize(minOf(window.width, window.height), maxOf(window.width, window.height))

/** How large something of [whole] size is drawn to fit [room]. */
internal fun fitting(whole: IntSize, room: IntSize): Float = minOf(room.width.toFloat() / whole.width, room.height.toFloat() / whole.height)

@Composable
private fun PlayerStage(appearance: AppearanceSettings, item: MediaItem?, style: BackdropStyle, lab: PlayerLab, modifier: Modifier) {
    val phone = upright(LocalWindowInfo.current.containerSize)
    val edge = MaterialTheme.colorScheme.outlineVariant
    Box(modifier, contentAlignment = Alignment.Center) {
        ArtworkTheme(item) {
            val colors = MaterialTheme.colorScheme
            var whole by remember { mutableStateOf<LayoutCoordinates?>(null) }
            var cover by remember { mutableStateOf<Rect?>(null) }
            var tray by remember { mutableFloatStateOf(Float.NaN) }
            fun LayoutCoordinates.here(): Rect? = whole?.takeIf { it.isAttached }?.localBoundingBoxOf(this, clipBounds = false)
            Box(Modifier.layout { measurable, constraints ->
                val drawn = fitting(phone, IntSize(constraints.maxWidth, constraints.maxHeight))
                val placeable = measurable.measure(Constraints.fixed(phone.width, phone.height))
                layout((phone.width * drawn).roundToInt(), (phone.height * drawn).roundToInt()) {
                    placeable.placeWithLayer(0, 0) {
                        scaleX = drawn
                        scaleY = drawn
                        transformOrigin = TransformOrigin(0f, 0f)
                        shape = PhoneShape
                        clip = true
                    }
                }
            }.onGloballyPositioned { whole = it }.background(colors.background).border(2.5.dp, edge, PhoneShape)) {
                PreviewedBackdrop(appearance, item, style) { cover }
                Box(Modifier.fillMaxSize().drawBehind {
                    if (tray.isNaN()) return@drawBehind
                    val corner = CornerRadius(28.dp.toPx())
                    drawRoundRect(colors.surface.copy(alpha = 0.88f), Offset(0f, tray), Size(size.width, size.height - tray + corner.y), corner)
                })
                CompositionLocalProvider(LocalContentColor provides colors.onBackground) {
                    PlayerStandIn(item, lab, coverPlaced = { cover = it.here() }, trayPlaced = { tray = it.here()?.top ?: Float.NaN })
                }
            }
        }
    }
}

private val PhoneShape = RoundedCornerShape(48.dp)

// Everything that differs from song to song is a plain line, but for the cover, which the backdrop is made from, and the lyrics.
@Composable
private fun PlayerStandIn(item: MediaItem?, lab: PlayerLab, coverPlaced: (LayoutCoordinates) -> Unit, trayPlaced: (LayoutCoordinates) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val sung = rememberSampleLyrics(lab)
    Column(Modifier.fillMaxSize().padding(WindowInsets.systemBars.asPaddingValues()).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.fillMaxWidth().height(48.dp)) {
            Box(Modifier.size(32.dp, 4.dp).align(Alignment.Center).background(colors.onSurfaceVariant, CircleShape))
            ButtonStandIn("collapse", 40.dp, 40.dp, Modifier.align(Alignment.CenterStart))
            Box(Modifier.size(48.dp).align(Alignment.CenterEnd), contentAlignment = Alignment.Center) { MuonIcon("more", Modifier.size(20.dp)) }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            CoverStandIn(item, lab, sung, Modifier.widthIn(max = 400.dp).aspectRatio(1f).onGloballyPositioned(coverPlaced))
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PlaceholderLine(180.dp, 22.dp, 0.85f, Modifier.align(Alignment.Start))
            PlaceholderLine(110.dp, 13.dp, 0.45f, Modifier.align(Alignment.Start))
        }
        Column(Modifier.fillMaxWidth()) {
            TrackStandIn(0.54f, 16.dp, 40.dp, Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { repeat(2) { Box(Modifier.width(26.dp)) { PlaceholderLine(26.dp, 8.dp, 0.5f) } } }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            ButtonStandIn("shuffle", 56.dp, TransportHeight)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ButtonStandIn("previous", TransportSideWidth, TransportHeight, icon = 24.dp)
                ButtonStandIn("pause", PlaySide, PlaySide, shape = playButtonShape(true), icon = 32.dp, container = colors.primary, ink = colors.onPrimary)
                ButtonStandIn("next", TransportSideWidth, TransportHeight, icon = 24.dp)
            }
            ButtonStandIn("repeat", 56.dp, TransportHeight)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            MuonIcon("volume-low", Modifier.size(18.dp))
            TrackStandIn(0.3f, 16.dp, 44.dp, Modifier.weight(1f))
            MuonIcon("volume", Modifier.size(18.dp))
        }
        TrayStandIn(lab, sung, Modifier.fillMaxWidth().onGloballyPositioned(trayPlaced))
    }
}

// The line being sung, and whether a tap has moved the lyrics to the cover.
private class SampleLyrics {
    var line by mutableIntStateOf(0)
    var tapped by mutableStateOf(false)
}

@Composable
private fun rememberSampleLyrics(lab: PlayerLab): SampleLyrics {
    val sung = remember(lab.closed) { SampleLyrics() }
    LaunchedEffect(sung) { while (true) { delay(SAMPLE_LINE_MS); sung.line = (sung.line + 1) % SAMPLE_LYRICS.size } }
    return sung
}

@Composable
private fun CoverStandIn(item: MediaItem?, lab: PlayerLab, sung: SampleLyrics, modifier: Modifier) {
    val tap = if (lab.new && lab.tapsCover(sideways = false)) Modifier.clickable(interactionSource = null, indication = null, onClickLabel = "Show or hide lyrics") { sung.tapped = !sung.tapped }
        .semantics { contentDescription = "Album artwork" } else Modifier
    Box(modifier.clip(CoverShape).then(tap)) {
        Artwork(item?.mediaMetadata?.artworkUri?.toString(), Modifier.fillMaxSize(), item?.coverSeed() ?: 0)
        androidx.compose.animation.AnimatedVisibility(lab.new && lab.lyricsOnCover(sung.tapped), enter = fadeIn(motionShort()), exit = fadeOut(motionShort())) {
            CoverLyrics(SAMPLE_LYRICS, sung.line, lab) { 0f }
        }
    }
}

@Composable
private fun TrayStandIn(lab: PlayerLab, sung: SampleLyrics, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(8.dp))
        Box(Modifier.size(32.dp, 4.dp).background(colors.onSurfaceVariant.copy(alpha = 0.6f), CircleShape))
        AnimatedContent(lab.new && lab.lyricsInTray(sung.tapped), Modifier.padding(top = 6.dp), transitionSpec = {
            val up = if (targetState) -1 else 1
            (slideInVertically(motionSpatialFull()) { it / 2 * up } + fadeIn(motionMedium())) togetherWith
                (slideOutVertically(motionSpatialFull()) { -it / 2 * up } + fadeOut(motionMedium())) using null
        }, label = "previewed tray") { singing ->
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (singing) LyricStack(SAMPLE_LYRICS, sung.line, count = 2, style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
                    nextScale = 0.8f, gap = 2.dp, color = colors.primary, nextColor = colors.onSurfaceVariant, maxLines = 1, centred = true, wrapInPlace = true,
                    modifier = Modifier.weight(1f).fillMaxHeight().padding(start = 4.dp))
                else Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CoverPlaceholder(Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)), seed = 2)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlaceholderLine(120.dp, 13.dp, 0.8f)
                        PlaceholderLine(84.dp, 9.dp, 0.45f)
                    }
                }
                ButtonStandIn(if (singing) "queue" else "lyrics", 48.dp, 48.dp)
            }
        }
    }
}

@Composable
private fun ButtonStandIn(name: String, width: Dp, height: Dp, modifier: Modifier = Modifier, shape: Shape = CircleShape, icon: Dp = 20.dp,
    container: Color = MaterialTheme.colorScheme.secondaryContainer, ink: Color = MaterialTheme.colorScheme.onSecondaryContainer) =
    Box(modifier.size(width, height).background(container, shape), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides ink) { MuonIcon(name, Modifier.size(icon)) }
    }

// A slider's look at [at] of its length.
@Composable
private fun TrackStandIn(at: Float, thick: Dp, thumb: Dp, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.height(thumb).drawBehind {
        val x = size.width * at
        val gap = 8.dp.toPx()
        val tall = thick.toPx()
        val top = (size.height - tall) / 2f
        drawRoundRect(colors.primary, Offset(0f, top), Size(x - gap, tall), CornerRadius(tall / 2f))
        drawRoundRect(colors.secondaryContainer, Offset(x + gap, top), Size(size.width - x - gap, tall), CornerRadius(tall / 2f))
        drawRoundRect(colors.primary, Offset(x - 2.dp.toPx(), 0f), Size(4.dp.toPx(), size.height), CornerRadius(2.dp.toPx()))
    })
}

private const val SAMPLE_LINE_MS = 2200L

// Muon's own words, as a song may have none. Repeated, so they rarely start over.
private val SAMPLE_LYRICS = listOf("Leave the porch light burning", "I am halfway down the hill", "Every window hums our name", "And the night is holding still",
    "So turn the quiet over", "Let it play the other side").let { verse -> List(verse.size * 20) { LyricLine(it * SAMPLE_LINE_MS, verse[it % verse.size]) } }
