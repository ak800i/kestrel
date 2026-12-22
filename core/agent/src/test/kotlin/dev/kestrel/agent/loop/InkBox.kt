package dev.kestrel.agent.loop

/**
 * A text box of [width] × [height] pixels for the tests of formatting, with letters drawn as stems and bars whose right
 * edges are anti-aliased, as Android draws text.
 */
internal class InkBox(background: Int, val width: Int = 240, val height: Int = 48) {
    val pixels = IntArray(width * height) { background }
    private val ground = background

    fun text(colour: Int, from: Int = 16, letters: Int = 12): InkBox = apply {
        repeat(letters) { index ->
            val x = from + index * 14
            when (index % 3) {
                0 -> {
                    stem(x, 12, colour)
                    stem(x + 8, 12, colour)
                    bar(x, x + 10, 12, colour)
                }
                1 -> {
                    stem(x, 12, colour)
                    stem(x + 8, 12, colour)
                    bar(x, x + 10, 12, colour)
                    bar(x, x + 10, 34, colour)
                }
                else -> stem(x + 4, 6, colour)
            }
        }
    }

    // A strike of two rows across the letters, the lower one half covered, as a line between two pixel rows is drawn.
    fun strike(colour: Int, from: Int = 16, letters: Int = 12): InkBox = apply {
        for (x in from until from + letters * 14 - 3) {
            put(x, 24, colour)
            put(x, 25, mix(colour, pixels[25 * width + x], 0.5))
        }
    }

    fun icon(colour: Int): InkBox = apply {
        for (y in 10..37) for (x in 2..29) put(x, y, colour)
    }

    fun outline(colour: Int): InkBox = apply {
        for (x in 8..231) for (y in listOf(6, 7, 41, 42)) put(x, y, colour)
        for (y in 6..42) for (x in listOf(8, 9, 230, 231)) put(x, y, colour)
    }

    fun fill(colour: Int, left: Int, right: Int): InkBox = apply {
        for (y in 0 until height) for (x in left until right) put(x, y, colour)
    }

    private fun stem(x: Int, top: Int, colour: Int) {
        for (y in top..36) {
            for (dx in 0..2) put(x + dx, y, colour)
            put(x + 3, y, mix(colour, ground, 0.4))
        }
    }

    private fun bar(left: Int, right: Int, top: Int, colour: Int) {
        for (y in top..top + 2) for (x in left..right) put(x, y, colour)
    }

    private fun put(x: Int, y: Int, colour: Int) {
        pixels[y * width + x] = colour
    }

    private fun mix(a: Int, b: Int, share: Double): Int {
        fun part(shift: Int) = (((a shr shift) and 255) * share + ((b shr shift) and 255) * (1 - share)).toInt()
        return (0xFF shl 24) or (part(16) shl 16) or (part(8) shl 8) or part(0)
    }

    companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val DARK = 0xFF121212.toInt()
        const val GREY = 0xFF666666.toInt()
        const val LIGHT = 0xFFE0E0E0.toInt()
        const val RED = 0xFFE53935.toInt()
    }
}
