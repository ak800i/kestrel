package dev.kestrel.app.conversation.screen

/**
 * An expanded block's chunks (spec 22.2.4; plan 8B): items of at most [LINES] lines and [CHARS] characters, so that a fully
 * expanded block of 256 KB is laid out a chunk at a time as it scrolls into view, never as one huge text. A line longer
 * than [CHARS] is cut into pieces of [CHARS], never inside a surrogate pair.
 */
internal object Chunks {
    const val LINES = 40
    const val CHARS = 4_000

    fun of(text: String): List<String> {
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        var lines = 0
        for (line in text.split('\n')) {
            for (piece in pieces(line)) {
                if (lines == LINES || (lines > 0 && current.length + 1 + piece.length > CHARS)) {
                    chunks += current.toString()
                    current.clear()
                    lines = 0
                }
                if (lines > 0) current.append('\n')
                current.append(piece)
                lines++
            }
        }
        if (lines > 0) chunks += current.toString()
        return chunks
    }

    private fun pieces(line: String): List<String> {
        if (line.length <= CHARS) return listOf(line)
        val pieces = mutableListOf<String>()
        var start = 0
        while (start < line.length) {
            var end = minOf(start + CHARS, line.length)
            if (end < line.length && Character.isHighSurrogate(line[end - 1])) end--
            pieces += line.substring(start, end)
            start = end
        }
        return pieces
    }
}
