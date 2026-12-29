package dev.kestrel.voice.models

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** How far a download of the models is: [doneBytes] of the [totalBytes] that it fetches (release plan). */
data class DownloadProgress(val doneBytes: Long, val totalBytes: Long)

/**
 * Downloads the model files that are missing or damaged under [files]' folder, from the addresses in [files]' manifest,
 * which comes with the app, with a [FileDownloader] over `calls`, the network gateway's (design spec, section 8.10; release
 * plan). Each file, and each archive whose members Kestrel needs, first goes into a part file below the folder
 * `.download`, and reaches its place only after its size and SHA-256 hash match the manifest's.
 */
class ModelDownloader(
    private val files: ModelFiles,
    calls: Call.Factory,
    refused: (IOException) -> Boolean = { false },
    decorate: (Request.Builder) -> Request.Builder = { it },
) {
    private val downloader = FileDownloader(calls, refused, decorate)

    /** The models that a download brings: every model that is not optional, and the Kokoro voice when [kokoro]. */
    fun wanted(kokoro: Boolean): List<Model> = files.manifest.models.filter { !it.optional || (kokoro && it.id == KOKORO_ID) }

    /**
     * Downloads every file of the [wanted] models that is missing or damaged. [gate] says whether the
     * network may be used now, as in [FileDownloader.fetch], and [progress] hears the bytes fetched so far, also those of part files from earlier
     * downloads. Throws [DownloadException]; a cancellation cancels the request that runs, also while it waits for
     * the server, and keeps the part files.
     */
    suspend fun download(
        kokoro: Boolean,
        gate: () -> DownloadFailure? = { null },
        progress: (DownloadProgress) -> Unit = {},
    ): Unit = withContext(Dispatchers.IO) {
        val wantedIds = wanted(kokoro).map { it.id }.toSet()
        val needed = files.check().filter { it.model.id in wantedIds }.flatMap { it.missing + it.damaged }.toSet()
        val entries = files.manifest.models.flatMap { it.files }.filter { it.path in needed }
        val root = files.root
        val parts = File(root, DOWNLOADS)
        val direct = entries.filter { it.url != null }
            .map { FileDownload(it.path, it.url!!, it.size, it.sha256, File(parts, it.path + PART)) }
        val members = entries.filter { it.url == null }.groupBy { it.archive!! }
        val archives = files.manifest.archives.associateBy { it.id }
        val packed = members.keys.map { id ->
            val archive = archives.getValue(id)
            FileDownload(id, archive.url, archive.size, archive.sha256, File(parts, id + PART))
        }
        val total = (direct + packed).sumOf { it.size }
        var done = (direct + packed).sumOf { it.part.length().coerceAtMost(it.size) }
        val needs = total - done + members.values.sumOf { list -> list.sumOf { it.size } }
        val free = root.apply { mkdirs() }.usableSpace
        if (free < needs) throw DownloadException(DownloadFailure.NotEnoughSpace(needs, free))
        progress(DownloadProgress(done, total))
        val count: (Long) -> Unit = { bytes ->
            done += bytes
            progress(DownloadProgress(done, total))
        }
        for (download in direct) {
            downloader.fetch(download, gate, count)
            place(download.part, files.file(download.name), download.name)
        }
        for (download in packed) {
            downloader.fetch(download, gate, count)
            unpack(download, members.getValue(download.name), parts)
        }
    }

    /**
     * Unpacks [members] from [download]'s checked archive, each into a part file of its own, and moves each into place
     * after its hash matched. The archive's part file goes once every member is in place.
     */
    private suspend fun unpack(download: FileDownload, members: List<ModelFile>, parts: File) {
        val byMember = members.associateBy { it.member!! }
        val placed = mutableSetOf<String>()
        try {
            TarArchiveInputStream(BZip2CompressorInputStream(download.part.inputStream().buffered(), true)).use { tar ->
                while (placed.size < byMember.size) {
                    currentCoroutineContext().ensureActive()
                    val entry = tar.nextEntry ?: break
                    val member = entry.name.removePrefix("./")
                    val file = byMember[member] ?: continue
                    val temporary = File(parts, file.path + PART)
                    temporary.parentFile?.mkdirs()
                    FileOutputStream(temporary).use { output -> tar.copyTo(output, BUFFER_BYTES) }
                    if (temporary.length() != file.size || sha256(temporary) != file.sha256) {
                        temporary.delete()
                        throw DownloadException(DownloadFailure.Damaged(file.path))
                    }
                    place(temporary, files.file(file.path), file.path)
                    placed += member
                }
            }
        } catch (e: DownloadException) {
            throw e
        } catch (e: IOException) {
            throw DownloadException(DownloadFailure.Storage(download.name), e)
        }
        if (placed.size < byMember.size) throw DownloadException(DownloadFailure.Damaged(download.name))
        download.part.delete()
    }

    private fun place(source: File, target: File, name: String) {
        try {
            target.parentFile?.mkdirs()
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            throw DownloadException(DownloadFailure.Storage(name), e)
        }
    }

    companion object {
        /** The id of the Kokoro voice's model in models/manifest.json, which a download brings only when chosen. */
        const val KOKORO_ID = "tts-kokoro"

        private const val DOWNLOADS = ".download"
        private const val PART = ".part"
        private const val BUFFER_BYTES = 64 * 1024
    }
}
