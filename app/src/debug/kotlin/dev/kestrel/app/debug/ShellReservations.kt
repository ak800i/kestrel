package dev.kestrel.app.debug

import android.util.AtomicFile
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The durable deletion reservations of folders that a script or a device test is about to delete with the shell on
 * kestrel-api37 (plan 8D, review round 3), by their paths below the primary storage, in Kestrel's own files. A caller
 * adds one inside the process's one lock of folders' ownership, after it checked there that the folder is apart from the
 * owner's, before the shell deletes; and removes it once the folder is gone. The owner's choice in a debug build keeps
 * every reserved folder apart (`AppGraph.ownerApart`, Tasks 8 and 10), so that it never picks a folder while the shell
 * deletes it, also when the deleting process died: a reservation stays until its deletion is finished. Each write is
 * atomic ([AtomicFile]).
 */
internal object ShellReservations {
    private const val FILE = "shell-reservations.json"
    private val serializer = ListSerializer(String.serializer())

    @Synchronized
    fun paths(dir: File): List<String> {
        val file = AtomicFile(File(dir, FILE))
        return if (file.baseFile.exists()) Json.decodeFromString(serializer, file.readFully().decodeToString()) else emptyList()
    }

    @Synchronized
    fun add(dir: File, path: String) = write(dir, (paths(dir) + path).distinct())

    @Synchronized
    fun remove(dir: File, path: String) = write(dir, paths(dir) - path)

    private fun write(dir: File, paths: List<String>) {
        val file = AtomicFile(File(dir, FILE))
        if (paths.isEmpty()) return file.delete()
        val out = file.startWrite()
        try {
            out.write(Json.encodeToString(serializer, paths).encodeToByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }
}
