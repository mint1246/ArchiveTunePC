package moe.rukamori.archivetune.shared

/** Fast 2-pass separable (horizontal + vertical) 1D box blur with clamped edge samples. */
internal fun androidBackdropBoxBlur(input: IntArray, width: Int, height: Int, radius: Int): IntArray {
    require(width > 0 && height > 0 && input.size == width * height)
    if (radius <= 0) return input.copyOf()
    val window = radius * 2 + 1
    val horizontal = IntArray(input.size)
    val output = IntArray(input.size)

    // Pass 1: horizontal 1D sliding window
    for (y in 0 until height) {
        val row = y * width
        val first = input[row]
        var a = (first ushr 24 and 255) * (radius + 1)
        var r = (first ushr 16 and 255) * (radius + 1)
        var g = (first ushr 8 and 255) * (radius + 1)
        var b = (first and 255) * (radius + 1)
        for (dx in 1..radius) {
            val sample = input[row + dx.coerceAtMost(width - 1)]
            a += sample ushr 24 and 255
            r += sample ushr 16 and 255
            g += sample ushr 8 and 255
            b += sample and 255
        }
        horizontal[row] = ((a / window) shl 24) or ((r / window) shl 16) or ((g / window) shl 8) or (b / window)
        for (x in 1 until width) {
            val leaving = input[row + (x - 1 - radius).coerceAtLeast(0)]
            val entering = input[row + (x + radius).coerceAtMost(width - 1)]
            a += (entering ushr 24 and 255) - (leaving ushr 24 and 255)
            r += (entering ushr 16 and 255) - (leaving ushr 16 and 255)
            g += (entering ushr 8 and 255) - (leaving ushr 8 and 255)
            b += (entering and 255) - (leaving and 255)
            horizontal[row + x] = ((a / window) shl 24) or ((r / window) shl 16) or ((g / window) shl 8) or (b / window)
        }
    }

    // Pass 2: vertical 1D sliding window
    for (x in 0 until width) {
        val first = horizontal[x]
        var a = (first ushr 24 and 255) * (radius + 1)
        var r = (first ushr 16 and 255) * (radius + 1)
        var g = (first ushr 8 and 255) * (radius + 1)
        var b = (first and 255) * (radius + 1)
        for (dy in 1..radius) {
            val sample = horizontal[dy.coerceAtMost(height - 1) * width + x]
            a += sample ushr 24 and 255
            r += sample ushr 16 and 255
            g += sample ushr 8 and 255
            b += sample and 255
        }
        output[x] = ((a / window) shl 24) or ((r / window) shl 16) or ((g / window) shl 8) or (b / window)
        for (y in 1 until height) {
            val leaving = horizontal[(y - 1 - radius).coerceAtLeast(0) * width + x]
            val entering = horizontal[(y + radius).coerceAtMost(height - 1) * width + x]
            a += (entering ushr 24 and 255) - (leaving ushr 24 and 255)
            r += (entering ushr 16 and 255) - (leaving ushr 16 and 255)
            g += (entering ushr 8 and 255) - (leaving ushr 8 and 255)
            b += (entering and 255) - (leaving and 255)
            output[y * width + x] = ((a / window) shl 24) or ((r / window) shl 16) or ((g / window) shl 8) or (b / window)
        }
    }

    return output
}
