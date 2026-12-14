package dev.kestrel.app.debug

import java.io.File
import java.nio.file.Files

/** An empty, debug-only marker. Select silence before listening restores in a new process, even if the host is gone. */
internal class EvaluationClipLease(private val marker: File, private val select: (Boolean) -> Unit) {
    fun recover() {
        if (!Files.notExists(marker.toPath())) select(true)
    }

    fun quiet() {
        marker.createNewFile()
        select(true)
    }

    fun clear() {
        select(false)
        Files.deleteIfExists(marker.toPath())
    }
}
