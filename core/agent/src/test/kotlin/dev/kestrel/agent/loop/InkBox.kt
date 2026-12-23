package dev.kestrel.agent.loop

/**
 * A text box of [width] × [height] pixels for the tests of formatting, with letters drawn as stems and bars whose right
 * edges are anti-aliased, as Android draws text.
 */
internal class InkBox(background: Int, val width: Int = 240, val height: Int = 48) {
    val pixels = IntArray(width * height) { background }
    private val ground = background

    // Letters whose rows are [down] + 6 to [down] + 36; rows outside the box are cut off, as a box at a list's edge cuts them.
    fun text(colour: Int, from: Int = 16, letters: Int = 12, down: Int = 0): InkBox = apply {
        repeat(letters) { index ->
            val x = from + index * 14
            when (index % 3) {
                0 -> {
                    stem(x, down + 12, down + 36, colour)
                    stem(x + 8, down + 12, down + 36, colour)
                    bar(x, x + 10, down + 12, colour)
                }
                1 -> {
                    stem(x, down + 12, down + 36, colour)
                    stem(x + 8, down + 12, down + 36, colour)
                    bar(x, x + 10, down + 12, colour)
                    bar(x, x + 10, down + 34, colour)
                }
                else -> stem(x + 4, down + 6, down + 36, colour)
            }
        }
    }

    // A strike of two rows across the letters, the lower one half covered, as a line between two pixel rows is drawn.
    fun strike(colour: Int, from: Int = 16, letters: Int = 12, down: Int = 0): InkBox = apply {
        for (x in from until from + letters * 14 - 3) {
            put(x, down + 24, colour)
            put(x, down + 25, mix(colour, pixels.getOrElse((down + 25) * width + x) { ground }, 0.5))
        }
    }

    // A line one pixel wide from row [top] to row [bottom] at column [x], such as the trail that Android's pointer location
    // draws over every app along the last gesture.
    fun trail(colour: Int, x: Int, top: Int, bottom: Int): InkBox = apply {
        for (y in top..bottom) put(x, y, colour)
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

    // A line across the whole box along row [y] or column [x], such as an app bar's edge drawn over the list's first row.
    fun row(colour: Int, y: Int): InkBox = apply {
        for (x in 0 until width) put(x, y, colour)
    }

    fun column(colour: Int, x: Int): InkBox = apply {
        for (y in 0 until height) put(x, y, colour)
    }

    private fun stem(x: Int, top: Int, bottom: Int, colour: Int) {
        for (y in top..bottom) {
            for (dx in 0..2) put(x + dx, y, colour)
            put(x + 3, y, mix(colour, ground, 0.4))
        }
    }

    private fun bar(left: Int, right: Int, top: Int, colour: Int) {
        for (y in top..top + 2) for (x in left..right) put(x, y, colour)
    }

    private fun put(x: Int, y: Int, colour: Int) {
        if (x in 0 until width && y in 0 until height) pixels[y * width + x] = colour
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
        const val BLUE = 0xFF2196F3.toInt()
    }
}
