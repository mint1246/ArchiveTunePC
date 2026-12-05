package moe.rukamori.archivetune.desktop.lyrics.anim

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

class KawarpShaderTest {
    @Test fun `kawarp shader compiles`() {
        val effect = RuntimeEffect.makeForShader(kawarpShaderSource())
        assertNotNull(effect, "SkSL failed to compile")
        effect.close()
    }

    @Test fun `kawarpRenderSize preserves aspect ratio and caps max dimension`() {
        assertEquals(256 to 107, kawarpRenderSize(3440f, 1440f))
        assertEquals(256 to 144, kawarpRenderSize(1920f, 1080f))
        assertEquals(144 to 256, kawarpRenderSize(1080f, 1920f))
        assertEquals(120 to 80, kawarpRenderSize(120f, 80f))
    }

    @Test fun `low-res kawarp filter matches full-res shader and renders much faster`() {
        val effect = RuntimeEffect.makeForShader(kawarpShaderSource())
        val colourField = Bitmap().use { bmp ->
            bmp.allocPixels(ImageInfo.makeN32Premul(128, 128))
            Canvas(bmp).use { canvas ->
                Paint().use { p ->
                    p.color = Color.makeRGB(40, 120, 220)
                    canvas.drawRect(Rect.makeXYWH(0f, 0f, 64f, 128f), p)
                    p.color = Color.makeRGB(210, 60, 150)
                    canvas.drawRect(Rect.makeXYWH(64f, 0f, 64f, 128f), p)
                }
            }
            Image.makeFromBitmap(bmp)
        }
        val childShader = colourField.makeShader(
            FilterTileMode.CLAMP,
            FilterTileMode.CLAMP,
            SamplingMode.LINEAR,
            null,
        )
        val width = 1280
        val height = 720
        val fullBmp = Bitmap().apply { allocPixels(ImageInfo.makeN32Premul(width, height)) }
        val lowBmp = Bitmap().apply { allocPixels(ImageInfo.makeN32Premul(width, height)) }
        val translatedBmp = Bitmap().apply { allocPixels(ImageInfo.makeN32Premul(width, height + 100)) }
        try {
            val fullStart = System.nanoTime()
            Surface.makeRasterN32Premul(width, height).use { surface ->
                Paint().use { paint ->
                    RuntimeShaderBuilder(effect).use { builder ->
                        builder.uniform("time", 4.2f)
                        builder.uniform("resolution", width.toFloat(), height.toFloat())
                        builder.uniform("saturation", 3.75f)
                        builder.uniform("beatPulse", 0.35f)
                        builder.child("content", childShader)
                        builder.makeShader(null).use { shader ->
                            paint.shader = shader
                            surface.canvas.drawRect(Rect.makeWH(width.toFloat(), height.toFloat()), paint)
                        }
                    }
                }
                surface.readPixels(fullBmp, 0, 0)
            }
            val fullElapsedMs = (System.nanoTime() - fullStart) / 1_000_000.0

            val lowStart = System.nanoTime()
            Surface.makeRasterN32Premul(width, height).use { surface ->
                Paint().use { paint ->
                    drawKawarpBackground(
                        canvas = surface.canvas,
                        effect = effect,
                        childShader = childShader,
                        widthPx = width.toFloat(),
                        heightPx = height.toFloat(),
                        time = 4.2f,
                        saturation = 3.75f,
                        beatPulse = 0.35f,
                        paint = paint,
                    )
                }
                surface.readPixels(lowBmp, 0, 0)
            }
            val lowElapsedMs = (System.nanoTime() - lowStart) / 1_000_000.0

            // Also verify translated canvas (e.g. lyrics pane below top bar).
            Surface.makeRasterN32Premul(width, height + 100).use { surface ->
                Paint().use { paint ->
                    surface.canvas.save()
                    surface.canvas.translate(0f, 100f)
                    drawKawarpBackground(
                        canvas = surface.canvas,
                        effect = effect,
                        childShader = childShader,
                        widthPx = width.toFloat(),
                        heightPx = height.toFloat(),
                        time = 4.2f,
                        saturation = 3.75f,
                        beatPulse = 0.35f,
                        paint = paint,
                    )
                    surface.canvas.restore()
                }
                surface.readPixels(translatedBmp, 0, 0)
            }

            var totalDiff = 0L
            var sampleCount = 0
            for (y in 20 until height - 20 step 40) {
                for (x in 20 until width - 20 step 40) {
                    val a = fullBmp.getColor(x, y)
                    val b = lowBmp.getColor(x, y)
                    val t = translatedBmp.getColor(x, y + 100)
                    assertEquals(b, t, "Translated canvas pixel mismatch at ($x, $y)")
                    totalDiff += abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF))
                    totalDiff += abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF))
                    totalDiff += abs((a and 0xFF) - (b and 0xFF))
                    sampleCount += 3
                }
            }
            val meanChannelDiff = totalDiff.toDouble() / sampleCount
            println("Kawarp 1280x720 full=${"%.1f".format(fullElapsedMs)}ms, low=${"%.1f".format(lowElapsedMs)}ms, meanDiff=${"%.2f".format(meanChannelDiff)}")
            assertTrue(meanChannelDiff < 8.0, "Low-res Kawarp drifted too far from full-res: meanDiff=$meanChannelDiff")
            assertTrue(
                lowElapsedMs < fullElapsedMs * 0.4,
                "Expected low-res Kawarp (${lowElapsedMs}ms) to be significantly faster than full-res (${fullElapsedMs}ms)",
            )
        } finally {
            fullBmp.close()
            lowBmp.close()
            translatedBmp.close()
            childShader.close()
            colourField.close()
            effect.close()
        }
    }
}
