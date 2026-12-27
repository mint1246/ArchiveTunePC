package moe.rukamori.archivetune.shared

import kotlin.test.Test
import kotlin.test.assertContentEquals

class AndroidBackdropBlurTest {
    @Test fun clampsEdgeSamplesAndTruncatesChannelsLikeAndroid() {
        val input = intArrayOf(0xff000000.toInt(), 0xff5a2d12.toInt(), 0xffb45a24.toInt())
        assertContentEquals(intArrayOf(0xff1e0f06.toInt(), 0xff5a2d12.toInt(), 0xff964b1e.toInt()),
            androidBackdropBoxBlur(input, 3, 1, 1))
    }

    @Test fun androidThreePassRadiusFourPreservesAUniformFieldIncludingAlpha() {
        var pixels = IntArray(128 * 128) { 0x7f274361 }
        repeat(3) { pixels = androidBackdropBoxBlur(pixels, 128, 128, 4) }
        assertContentEquals(IntArray(pixels.size) { 0x7f274361 }, pixels)
    }

    @Test fun separableTwoDimensionalBlurBlursVerticallyAndHorizontally() {
        // 3x3 grid with bright center pixel (0xffffffff) surrounded by black (0xff000000).
        // Pass 1 (horizontal, r=1): middle row becomes [85, 85, 85], top/bottom stay [0, 0, 0].
        // Pass 2 (vertical, r=1): middle row averages [0, 85, 0] -> 28 for every pixel in row 1,
        // and top/bottom average [0, 0, 85] -> 28 for every pixel in rows 0 and 2.
        val input = intArrayOf(
            0xff000000.toInt(), 0xff000000.toInt(), 0xff000000.toInt(),
            0xff000000.toInt(), 0xffffffff.toInt(), 0xff000000.toInt(),
            0xff000000.toInt(), 0xff000000.toInt(), 0xff000000.toInt(),
        )
        val expected = IntArray(9) { 0xff1c1c1c.toInt() }
        assertContentEquals(expected, androidBackdropBoxBlur(input, 3, 3, 1))
    }
}
