/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.utils.oem.hyperisland

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.constants.PlayerBackgroundStyle
import moe.rukamori.archivetune.ui.theme.PlayerBackgroundColorUtils
import moe.rukamori.archivetune.ui.theme.extractThemeSeedPalette
import moe.rukamori.archivetune.ui.theme.renderDynamicAppBackdropSnapshot
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

data class HyperIslandArtworkTheme(
    val cacheKey: String,
    val roundedArtwork: Bitmap,
    val dynamicBackdrop: Bitmap,
    val highlightColorHex: String,
    val bgColorHex: String,
    val bgColorDarkHex: String,
    val accentArgb: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HyperIslandArtworkTheme) return false
        return cacheKey == other.cacheKey
    }

    override fun hashCode(): Int = cacheKey.hashCode()
}

/**
 * Generates HyperIsland artwork themes using ArchiveTune's exact Kawarp [renderDynamicAppBackdropSnapshot]
 * pipeline and [extractThemeSeedPalette], guaranteeing a 1:1 colour match with the app-wide
 * [moe.rukamori.archivetune.ui.theme.DynamicAppBackdrop] and zero SystemUI lag.
 */
object HyperIslandDynamicBackdropRenderer {
    private const val ARTWORK_SIZE_PX = 144
    private const val BACKDROP_WIDTH_PX = 640
    private const val BACKDROP_HEIGHT_PX = 300
    private const val BACKDROP_CORNER_RADIUS_PX = 36f

    suspend fun render(
        cacheKey: String,
        sourceBitmap: Bitmap,
        @Suppress("UNUSED_PARAMETER") backgroundStyle: PlayerBackgroundStyle,
    ): HyperIslandArtworkTheme =
        withContext(Dispatchers.Default) {
            val safeSource =
                if (sourceBitmap.config == Bitmap.Config.HARDWARE) {
                    sourceBitmap.copy(Bitmap.Config.ARGB_8888, false)
                } else {
                    sourceBitmap
                }
            val seedPalette = safeSource.extractThemeSeedPalette()
            val primaryCompose = seedPalette.primary
            val comfortablePrimary =
                PlayerBackgroundColorUtils.ensureComfortableColor(
                    primaryCompose,
                    minBrightness = 0.24f,
                    maxBrightness = 0.62f,
                    minSaturation = 0.38f,
                )
            val accentArgb = brightenForPillHighlight(primaryCompose.toArgb())
            val darkBgArgb = PlayerBackgroundColorUtils.darkenColor(comfortablePrimary, 0.34f).toArgb()
            val lightBgArgb = PlayerBackgroundColorUtils.darkenColor(comfortablePrimary, 0.50f).toArgb()

            val roundedArt = createRoundedSquareBitmap(safeSource, ARTWORK_SIZE_PX, cornerRadiusFraction = 0.24f)
            val rawBackdrop =
                renderDynamicAppBackdropSnapshot(
                    artwork = safeSource,
                    width = BACKDROP_WIDTH_PX,
                    height = BACKDROP_HEIGHT_PX,
                    timeSec = 2.4f,
                )
            val kawarpBackdrop = createRoundedRectBitmap(rawBackdrop, cornerRadiusPx = BACKDROP_CORNER_RADIUS_PX)
            if (kawarpBackdrop !== rawBackdrop && !rawBackdrop.isRecycled) {
                rawBackdrop.recycle()
            }

            if (safeSource !== sourceBitmap && !safeSource.isRecycled) {
                safeSource.recycle()
            }

            HyperIslandArtworkTheme(
                cacheKey = cacheKey,
                roundedArtwork = roundedArt,
                dynamicBackdrop = kawarpBackdrop,
                highlightColorHex = toHexRgb(accentArgb),
                bgColorHex = toHexRgb(lightBgArgb),
                bgColorDarkHex = toHexRgb(darkBgArgb),
                accentArgb = accentArgb,
            )
        }

    internal fun oscillate(
        min: Float,
        max: Float,
        progress: Float,
        phase: Float,
    ): Float {
        val v = sin(2.0 * PI * (progress + phase)).toFloat()
        return min + (max - min) * ((v + 1f) * 0.5f)
    }

    fun toHexRgb(argb: Int): String =
        String.format(Locale.US, "#%06X", argb and 0xFFFFFF)

    private fun brightenForPillHighlight(argb: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(argb, hsv)
        hsv[1] = hsv[1].coerceIn(0.45f, 0.92f)
        hsv[2] = hsv[2].coerceIn(0.72f, 0.96f)
        return Color.HSVToColor(hsv)
    }

    private fun createRoundedSquareBitmap(
        source: Bitmap,
        targetSize: Int,
        cornerRadiusFraction: Float,
    ): Bitmap {
        val output = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val rect = RectF(0f, 0f, targetSize.toFloat(), targetSize.toFloat())
        val radius = targetSize * cornerRadiusFraction

        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)

        val minDim = minOf(source.width, source.height).coerceAtLeast(1)
        val left = (source.width - minDim) / 2
        val top = (source.height - minDim) / 2
        val srcRect = Rect(left, top, left + minDim, top + minDim)
        val dstRect = Rect(0, 0, targetSize, targetSize)
        canvas.drawBitmap(source, srcRect, dstRect, paint)
        return output
    }

    private fun createRoundedRectBitmap(
        source: Bitmap,
        cornerRadiusPx: Float,
    ): Bitmap {
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val rect = RectF(0f, 0f, source.width.toFloat(), source.height.toFloat())
        canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(source, 0f, 0f, paint)
        return output
    }
}
