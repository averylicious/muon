package dev.avery.muon

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.ComposeShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Shader
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp

/**
 * [shape] as a picture [side] pixels wide, to cut covers with. Clipping to a path costs the GPU a mask per cover
 * per frame, too much for a screenful of them scrolling; sampling this costs little more than a square cover.
 */
internal class ShapeMask(val shape: Shape, side: Int) {
    private val side = side.coerceAtLeast(1)
    private var drawn: Bitmap? = null

    /** False where it would be stretched enough to blur its edge, as in a flight to a larger picture. */
    fun fits(size: Size): Boolean = maxOf(size.width, size.height) <= side * 1.1f

    fun DrawScope.path(size: Size): Path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@path)) }

    private fun DrawScope.bitmap(): Bitmap = drawn ?: Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also {
        android.graphics.Canvas(it).drawPath(path(Size(side.toFloat(), side.toFloat())).asAndroidPath(), Paint(Paint.ANTI_ALIAS_FLAG))
        drawn = it
    }

    /** One cover cut by this mask; keeps its shader from frame to frame. */
    inner class Cover {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var art: ImageBitmap? = null
        private var at = Size.Zero

        fun DrawScope.draw(cover: ImageBitmap) {
            if (cover !== art || size != at) {
                paint.shader = ComposeShader(cropped(cover.asAndroidBitmap(), size), stretched(bitmap(), size), PorterDuff.Mode.DST_IN)
                art = cover
                at = size
            }
            drawIntoCanvas { it.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint) }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun rememberArtistMasks(side: Dp): List<ShapeMask> {
    val shapes = listOf(MaterialShapes.Cookie9Sided.toShape(), MaterialShapes.Cookie4Sided.toShape(),
        MaterialShapes.Cookie12Sided.toShape(), MaterialShapes.Cookie6Sided.toShape())
    val px = with(LocalDensity.current) { side.roundToPx().coerceAtLeast(1) }
    return remember(shapes, px) { shapes.map { ShapeMask(it, px) } }
}

internal fun List<ShapeMask>.forArtist(key: String): ShapeMask = this[Math.floorMod(key.hashCode(), size)]

/** Single cached cookie mask for [key] at [side], matching [artistShape]. */
@Composable
internal fun rememberArtistMask(key: String, side: Dp): ShapeMask {
    val shape = artistShape(key)
    val px = with(LocalDensity.current) { side.roundToPx().coerceAtLeast(1) }
    return remember(shape, px) { ShapeMask(shape, px) }
}

// As [centerCrop].
private fun cropped(art: Bitmap, size: Size): Shader {
    val scale = maxOf(size.width / art.width, size.height / art.height)
    return BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        setLocalMatrix(Matrix().apply {
            setScale(scale, scale)
            postTranslate((size.width - art.width * scale) / 2f, (size.height - art.height * scale) / 2f)
        })
    }
}

private fun stretched(mask: Bitmap, size: Size): Shader = BitmapShader(mask, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
    setLocalMatrix(Matrix().apply { setScale(size.width / mask.width, size.height / mask.height) })
}
