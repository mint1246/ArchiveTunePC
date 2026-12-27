/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.ui.theme

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas as AndroidCanvas
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

/** Same colour-field size used by the desktop Kawarp/SpicyLyrics pipeline. */
private const val FIELD_SIZE = 128

/** Android CPU blur approximation for desktop's sigma-10 Gaussian. */
private const val BLUR_RADIUS = 4
private const val BLUR_PASSES = 3

/** Cap warp shader animation at 30 fps for low GPU/battery overhead on 120/144 Hz screens. */
private const val BACKGROUND_FRAME_INTERVAL_NANOS = 1_000_000_000L / 30L

/**
 * Shell-wide dynamic-theme colour field.
 *
 * Android 13+ uses the desktop 128x128 artwork colour-field pipeline, but with a brighter mobile
 * grade so the field stays vivid behind translucent UI:
 *
 *  1. destroy the cover into a heavily blurred 128x128 colour texture;
 *  2. domain-warp that texture with layered simplex noise at the *screen's native resolution*;
 *  3. push saturation to 4.25x, brightness to 0.88x and use a softer vignette;
 *  4. apply only a light 6% readability veil.
 *
 * No recognisable cover detail survives step 1. Older Android versions keep the palette-only
 * fallback because android.graphics.RuntimeShader/AGSL is API 33+.
 */
@Composable
fun DynamicAppBackdrop(
    artwork: Bitmap?,
    palette: ThemeSeedPalette?,
    enabled: Boolean,
    isPlaying: Boolean,
    animationsDisabled: Boolean,
    beatPulse: Float = 0f,
    modifier: Modifier = Modifier,
    beatPulseState: State<Float>? = null,
    isVisible: Boolean = true,
) {
    if (!enabled || palette == null) return

    val lifecycleOwner = LocalLifecycleOwner.current
    var isStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> isStarted = true
                Lifecycle.Event.ON_STOP -> isStarted = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val activeVisible = isVisible && isStarted

    var colourField by remember { mutableStateOf<Bitmap?>(null) }
    val currentField by rememberUpdatedState(colourField)

    LaunchedEffect(artwork) {
        if (artwork == null || artwork.isRecycled) return@LaunchedEffect
        val next = withContext(Dispatchers.Default) { makeColourField(artwork) }
        val previous = colourField
        colourField = next

        // Desktop cross-fades for 650 ms. Keep the previous tiny 128x128 bitmap alive long enough
        // for the visual hand-off, then release its native pixels.
        if (previous != null && previous !== next && previous !== artwork && !previous.isRecycled) {
            delay(800)
            previous.recycle()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            currentField?.let { field ->
                if (field !== artwork && !field.isRecycled) field.recycle()
            }
        }
    }

    Box(modifier.fillMaxSize().background(Color(0xFF0A0712))) {
        val field = colourField
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && field != null && !field.isRecycled) {
            RuntimeWarpBackdrop(
                colourField = field,
                isPlaying = isPlaying,
                animationsDisabled = animationsDisabled,
                isVisible = activeVisible,
                beatPulse = beatPulse,
                beatPulseState = beatPulseState,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            PaletteFallbackBackdrop(
                palette = palette,
                isPlaying = isPlaying,
                animationsDisabled = animationsDisabled,
                isVisible = activeVisible,
                beatPulse = beatPulse,
                beatPulseState = beatPulseState,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // The mobile shell already darkens/frosts its own surfaces. Keep the global veil minimal so
        // the real artwork-derived colour field remains bright rather than being crushed twice.
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.06f)))
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun RuntimeWarpBackdrop(
    colourField: Bitmap,
    isPlaying: Boolean,
    animationsDisabled: Boolean,
    isVisible: Boolean,
    beatPulse: Float,
    beatPulseState: State<Float>?,
    modifier: Modifier = Modifier,
) {
    val runtimeShader = remember { RuntimeShader(DESKTOP_KAWARP_AGSL) }
    val bitmapShader =
        remember(colourField) {
            BitmapShader(colourField, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG) }
    var time by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isPlaying, animationsDisabled, isVisible) {
        if (!isPlaying || animationsDisabled || !isVisible) return@LaunchedEffect
        var lastRendered = 0L
        while (isActive) {
            withFrameNanos { now ->
                if (lastRendered == 0L) {
                    lastRendered = now
                    return@withFrameNanos
                }

                if (now - lastRendered >= BACKGROUND_FRAME_INTERVAL_NANOS) {
                    time += (now - lastRendered) / 1_000_000_000f
                    lastRendered = now
                }
            }
        }
    }

    Canvas(modifier) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas

        val effectivePulse = if (isVisible) (beatPulseState?.value ?: beatPulse).coerceIn(0f, 1f) else 0f
        runtimeShader.setFloatUniform("time", time)
        runtimeShader.setFloatUniform("resolution", size.width, size.height)
        runtimeShader.setFloatUniform("saturation", 4.25f)
        runtimeShader.setFloatUniform("beatPulse", effectivePulse)
        runtimeShader.setInputShader("content", bitmapShader)
        paint.shader = runtimeShader

        // DrawScope's size is in physical pixels. AGSL therefore evaluates once per native output
        // pixel while sampling only the intentionally low-detail 128x128 colour texture.
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint)
        }
    }
}

private class PaletteBackdropBrushCache {
    var width: Float = -1f
    var height: Float = -1f
    var primary: Color = Color.Unspecified
    var secondary: Color = Color.Unspecified
    var tertiary: Color = Color.Unspecified
    var dx: Float = Float.NaN
    var dy: Float = Float.NaN
    var breathing: Float = Float.NaN
    var pulse: Float = Float.NaN
    var brushes: Array<Brush>? = null
}

/**
 * API < 33 fallback. This is deliberately retained rather than trying to emulate a full runtime
 * shader on CPU every frame.
 */
@Composable
private fun PaletteFallbackBackdrop(
    palette: ThemeSeedPalette,
    isPlaying: Boolean,
    animationsDisabled: Boolean,
    isVisible: Boolean,
    beatPulse: Float,
    beatPulseState: State<Float>?,
    modifier: Modifier = Modifier,
) {
    val driftX = remember { Animatable(-1f) }
    val driftY = remember { Animatable(1f) }
    val breathe = remember { Animatable(0f) }

    LaunchedEffect(isPlaying, animationsDisabled, isVisible) {
        if (!isPlaying || animationsDisabled || !isVisible) return@LaunchedEffect
        coroutineScope {
            launch {
                while (isActive) {
                    driftX.animateTo(1f, tween(13_000, easing = FastOutSlowInEasing))
                    driftX.animateTo(-1f, tween(13_000, easing = FastOutSlowInEasing))
                }
            }
            launch {
                while (isActive) {
                    driftY.animateTo(-1f, tween(17_000, easing = FastOutSlowInEasing))
                    driftY.animateTo(1f, tween(17_000, easing = FastOutSlowInEasing))
                }
            }
            launch {
                while (isActive) {
                    breathe.animateTo(1f, tween(9_000, easing = FastOutSlowInEasing))
                    breathe.animateTo(0f, tween(9_000, easing = FastOutSlowInEasing))
                }
            }
        }
    }

    // Use stronger values than the old mobile implementation so the fallback still resembles the
    // desktop high-chroma field rather than collapsing into a muddy purple wash.
    val primary by animateColorAsState(
        palette.primary.backdropTone(saturation = 1f, brightness = 0.90f),
        tween(650, easing = FastOutSlowInEasing),
        label = "dynamic-field-primary",
    )
    val secondary by animateColorAsState(
        palette.secondary.backdropTone(saturation = 0.96f, brightness = 0.84f),
        tween(650, easing = FastOutSlowInEasing),
        label = "dynamic-field-secondary",
    )
    val tertiary by animateColorAsState(
        palette.tertiary.backdropTone(saturation = 0.98f, brightness = 0.86f),
        tween(650, easing = FastOutSlowInEasing),
        label = "dynamic-field-tertiary",
    )
    val neutral by animateColorAsState(
        palette.neutral.backdropTone(saturation = 0.38f, brightness = 0.24f),
        tween(650, easing = FastOutSlowInEasing),
        label = "dynamic-field-neutral",
    )

    val brushCache = remember { PaletteBackdropBrushCache() }

    Canvas(modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        drawRect(neutral)

        val pulse = if (isVisible) (beatPulseState?.value ?: beatPulse).coerceIn(0f, 1f) else 0f
        val dx = driftX.value
        val dy = driftY.value
        val breathing = breathe.value

        val cached = brushCache.brushes
        val brushes =
            if (
                cached != null &&
                brushCache.width == w &&
                brushCache.height == h &&
                brushCache.primary == primary &&
                brushCache.secondary == secondary &&
                brushCache.tertiary == tertiary &&
                brushCache.dx == dx &&
                brushCache.dy == dy &&
                brushCache.breathing == breathing &&
                brushCache.pulse == pulse
            ) {
                cached
            } else {
                val longest = max(w, h)
                val pulseScale = 1f + pulse * 0.10f

                fun blobBrush(
                    color: Color,
                    centerX: Float,
                    centerY: Float,
                    radiusScale: Float,
                    alpha: Float,
                ): Brush =
                    Brush.radialGradient(
                        colors =
                            listOf(
                                color.copy(alpha = (alpha + pulse * 0.05f).coerceAtMost(1f)),
                                color.copy(alpha = alpha * 0.50f),
                                Color.Transparent,
                            ),
                        center = Offset(centerX, centerY),
                        radius = longest * radiusScale * pulseScale,
                    )

                arrayOf(
                    blobBrush(primary, w * (0.17f + dx * 0.10f), h * (0.24f + dy * 0.08f), 0.78f + breathing * 0.06f, 0.98f),
                    blobBrush(secondary, w * (0.86f - dx * 0.08f), h * (0.32f - dy * 0.11f), 0.72f - breathing * 0.04f, 0.92f),
                    blobBrush(tertiary, w * (0.38f - dx * 0.12f), h * (0.91f + dy * 0.05f), 0.82f + breathing * 0.03f, 0.90f),
                    blobBrush(primary, w * (1.03f + dx * 0.04f), h * (0.94f - dy * 0.07f), 0.62f, 0.62f),
                ).also { built ->
                    brushCache.width = w
                    brushCache.height = h
                    brushCache.primary = primary
                    brushCache.secondary = secondary
                    brushCache.tertiary = tertiary
                    brushCache.dx = dx
                    brushCache.dy = dy
                    brushCache.breathing = breathing
                    brushCache.pulse = pulse
                    brushCache.brushes = built
                }
            }

        for (brush in brushes) {
            drawRect(brush = brush)
        }
    }
}

/**
 * Renders a single 32-bit ARGB_8888 snapshot of ArchiveTune's exact Kawarp AGSL backdrop
 * (`makeColourField` + `DESKTOP_KAWARP_AGSL` at 4.25x saturation, 0.88x brightness) on the GPU
 * via [HardwareRenderer] (API 33+), so external surfaces like HyperIsland match the app's exact
 * fluid colour field 1:1 with zero SystemUI lag.
 */
fun renderDynamicAppBackdropSnapshot(
    artwork: Bitmap,
    width: Int,
    height: Int,
    timeSec: Float = 2.4f,
): Bitmap {
    val safeSource =
        if (artwork.config == Bitmap.Config.HARDWARE) {
            artwork.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            artwork
        }
    val colourField = makeColourField(safeSource)
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val gpuBitmap = renderKawarpWithHardwareRenderer(colourField, width, height, timeSec)
            if (gpuBitmap != null) return gpuBitmap
        }
        val scaled = Bitmap.createScaledBitmap(colourField, width.coerceAtLeast(1), height.coerceAtLeast(1), true)
        val out = scaled.copy(Bitmap.Config.ARGB_8888, true)
        if (scaled !== out) scaled.recycle()
        val c = AndroidCanvas(out)
        c.drawColor(android.graphics.Color.argb(64, 10, 7, 18))
        return out
    } finally {
        if (colourField !== safeSource && !colourField.isRecycled) {
            colourField.recycle()
        }
        if (safeSource !== artwork && !safeSource.isRecycled) {
            safeSource.recycle()
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun renderKawarpWithHardwareRenderer(
    colourField: Bitmap,
    width: Int,
    height: Int,
    timeSec: Float,
): Bitmap? {
    val safeWidth = width.coerceAtLeast(1)
    val safeHeight = height.coerceAtLeast(1)
    var imageReader: ImageReader? = null
    var renderer: HardwareRenderer? = null
    return try {
        imageReader =
            ImageReader.newInstance(
                safeWidth,
                safeHeight,
                PixelFormat.RGBA_8888,
                1,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
            )
        val renderNode = RenderNode("ArchiveTuneKawarpSnapshot")
        renderNode.setPosition(0, 0, safeWidth, safeHeight)
        val canvas = renderNode.beginRecording()
        try {
            val runtimeShader = RuntimeShader(DESKTOP_KAWARP_AGSL)
            val bitmapShader = BitmapShader(colourField, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            runtimeShader.setFloatUniform("time", timeSec)
            runtimeShader.setFloatUniform("resolution", safeWidth.toFloat(), safeHeight.toFloat())
            runtimeShader.setFloatUniform("saturation", 4.25f)
            runtimeShader.setFloatUniform("beatPulse", 0.08f)
            runtimeShader.setInputShader("content", bitmapShader)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                shader = runtimeShader
            }
            canvas.drawColor(0xFF0A0712.toInt())
            canvas.drawRect(0f, 0f, safeWidth.toFloat(), safeHeight.toFloat(), paint)
            val veil = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader =
                    android.graphics.LinearGradient(
                        0f,
                        0f,
                        0f,
                        safeHeight.toFloat(),
                        intArrayOf(
                            android.graphics.Color.argb(16, 6, 8, 14),
                            android.graphics.Color.argb(26, 6, 8, 14),
                            android.graphics.Color.argb(96, 6, 8, 14),
                        ),
                        floatArrayOf(0f, 0.58f, 1f),
                        Shader.TileMode.CLAMP,
                    )
            }
            canvas.drawRect(0f, 0f, safeWidth.toFloat(), safeHeight.toFloat(), veil)
        } finally {
            renderNode.endRecording()
        }

        renderer = HardwareRenderer().apply {
            setSurface(imageReader.surface)
            setOpaque(true)
            setContentRoot(renderNode)
        }
        renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()

        val image = imageReader.acquireNextImage() ?: return null
        try {
            val hardwareBuffer = image.hardwareBuffer ?: return null
            try {
                val wrapped = Bitmap.wrapHardwareBuffer(hardwareBuffer, ColorSpace.get(ColorSpace.Named.SRGB))
                wrapped?.copy(Bitmap.Config.ARGB_8888, false)
            } finally {
                hardwareBuffer.close()
            }
        } finally {
            image.close()
        }
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { renderer?.destroy() }
        runCatching { imageReader?.close() }
    }
}

/**
 * Turn album art into the same kind of unrecognisable low-frequency texture desktop feeds into
 * Kawarp. Work happens once per track off the main thread; the animated full-screen shader then
 * samples this tiny texture.
 */
private fun makeColourField(source: Bitmap): Bitmap {
    var current = source

    while (current.width > FIELD_SIZE * 2 || current.height > FIELD_SIZE * 2) {
        val next =
            Bitmap.createScaledBitmap(
                current,
                maxOf(1, current.width / 2),
                maxOf(1, current.height / 2),
                true,
            )
        if (current !== source && current !== next && !current.isRecycled) current.recycle()
        current = next
    }

    val square = Bitmap.createScaledBitmap(current, FIELD_SIZE, FIELD_SIZE, true)
    if (current !== source && current !== square && !current.isRecycled) current.recycle()
    current = square

    repeat(BLUR_PASSES) {
        val next = boxBlur(current, BLUR_RADIUS)
        if (current !== source && current !== next && !current.isRecycled) current.recycle()
        current = next
    }

    return current
}

private fun boxBlur(source: Bitmap, radius: Int): Bitmap {
    if (radius <= 0) return source.copy(Bitmap.Config.ARGB_8888, false)

    val width = source.width
    val height = source.height
    val input = IntArray(width * height)
    val temp = IntArray(input.size)
    val output = IntArray(input.size)
    source.getPixels(input, 0, width, 0, 0, width, height)

    val kernelSize = radius * 2 + 1

    // Horizontal 1D box blur pass (input -> temp)
    for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) {
            var alpha = 0
            var red = 0
            var green = 0
            var blue = 0
            for (dx in -radius..radius) {
                val sampleX = (x + dx).coerceIn(0, width - 1)
                val argb = input[row + sampleX]
                alpha += argb ushr 24 and 0xFF
                red += argb ushr 16 and 0xFF
                green += argb ushr 8 and 0xFF
                blue += argb and 0xFF
            }
            temp[row + x] =
                ((alpha / kernelSize) shl 24) or
                    ((red / kernelSize) shl 16) or
                    ((green / kernelSize) shl 8) or
                    (blue / kernelSize)
        }
    }

    // Vertical 1D box blur pass (temp -> output)
    for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) {
            var alpha = 0
            var red = 0
            var green = 0
            var blue = 0
            for (dy in -radius..radius) {
                val sampleY = (y + dy).coerceIn(0, height - 1)
                val argb = temp[sampleY * width + x]
                alpha += argb ushr 24 and 0xFF
                red += argb ushr 16 and 0xFF
                green += argb ushr 8 and 0xFF
                blue += argb and 0xFF
            }
            output[row + x] =
                ((alpha / kernelSize) shl 24) or
                    ((red / kernelSize) shl 16) or
                    ((green / kernelSize) shl 8) or
                    (blue / kernelSize)
        }
    }

    return Bitmap.createBitmap(output, width, height, Bitmap.Config.ARGB_8888)
}

private fun Color.backdropTone(
    saturation: Float,
    brightness: Float,
): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(toArgb(), hsv)
    hsv[1] = saturation.coerceIn(0f, 1f)
    hsv[2] = brightness.coerceIn(0f, 1f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/** Faithful AGSL translation of desktop's SkSL Kawarp shader. */
private val DESKTOP_KAWARP_AGSL =
    """
    uniform shader content;
    uniform float time;
    uniform float2 resolution;
    uniform float saturation;
    uniform float beatPulse;

    float mod289(float x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }
    float2 mod289(float2 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }
    float3 mod289(float3 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }
    float3 permute(float3 x) { return mod289(((x * 34.0) + 1.0) * x); }

    float snoise(float2 v) {
        const float4 C = float4(0.211324865405187, 0.366025403784439, -0.577350269189626, 0.024390243902439);
        float2 i = floor(v + float2(dot(v, C.yy)));
        float2 x0 = v - i + float2(dot(i, C.xx));
        float2 i1 = (x0.x > x0.y) ? float2(1.0, 0.0) : float2(0.0, 1.0);
        float4 x12 = x0.xyxy + C.xxzz;
        x12.xy -= i1;
        i = mod289(i);
        float3 p = permute(permute(float3(i.y) + float3(0.0, i1.y, 1.0)) + float3(i.x) + float3(0.0, i1.x, 1.0));
        float3 m = max(float3(0.5) - float3(dot(x0, x0), dot(x12.xy, x12.xy), dot(x12.zw, x12.zw)), float3(0.0));
        m = m * m;
        m = m * m;
        float3 x = 2.0 * fract(p * C.www) - float3(1.0);
        float3 h = abs(x) - float3(0.5);
        float3 ox = floor(x + float3(0.5));
        float3 a0 = x - ox;
        m *= 1.79284291400159 - 0.85373472095314 * (a0 * a0 + h * h);
        float3 g;
        g.x = a0.x * x0.x + h.x * x0.y;
        g.yz = a0.yz * x12.xz + h.yz * x12.yw;
        return 130.0 * dot(m, g);
    }

    half4 main(float2 coord) {
        float2 uv = coord / resolution;
        float t = time * 0.05;

        float2 center = uv - float2(0.5);
        float centerWeight = 1.0 - smoothstep(0.0, 0.7, length(center));

        float n1 = snoise(uv * 0.35 + float2(t, t * 0.7));
        float n2 = snoise(uv * 0.35 + float2(-t * 0.8, t * 0.5) + float2(50.0, 50.0));
        float n3 = snoise(uv * 0.9 + float2(t * 1.2, -t) + float2(100.0, 0.0));
        float n4 = snoise(uv * 0.9 + float2(-t, t * 1.1) + float2(0.0, 100.0));

        float2 warp = float2(n1 * 0.65 + n3 * 0.35, n2 * 0.65 + n4 * 0.35) * centerWeight;
        float2 warpedUV = clamp(uv + warp, float2(0.0), float2(1.0));

        half4 sampled = content.eval(warpedUV * float2(128.0));
        float3 rgb = float3(sampled.rgb);

        float vignette = 1.0 - dot(center, center) * 0.16;
        rgb *= vignette;

        float gray = dot(rgb, float3(0.299, 0.587, 0.114));
        rgb = mix(float3(gray), rgb, saturation);
        rgb *= 0.88 * (1.0 + beatPulse * 0.16 * centerWeight);

        return half4(half3(rgb), sampled.a);
    }
    """.trimIndent()
