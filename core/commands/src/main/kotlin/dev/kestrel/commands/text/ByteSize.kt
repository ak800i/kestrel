package dev.kestrel.commands.text

import java.util.Locale

/** A file's size as Kestrel shows it to the owner and the model, in decimal units: "640 KB", "1.2 MB". */
object ByteSize {
    fun text(bytes: Long): String = when {
        bytes >= 1_000_000_000 -> String.format(Locale.ROOT, "%.1f GB", bytes / 1_000_000_000.0)
        bytes >= 1_000_000 -> String.format(Locale.ROOT, "%.1f MB", bytes / 1_000_000.0)
        bytes >= 1_000 -> "${bytes / 1_000} KB"
        else -> "$bytes B"
    }
}
