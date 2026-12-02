package dev.kestrel.app.debug

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.AtomicFile
import dev.kestrel.app.AppGraph
import dev.kestrel.customization.folder.FolderTree
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The folders that the device tests on kestrel-api37 made (plan 8D, Global Constraints), each by its path below the
 * primary storage, recorded in Kestrel's own files before the shell makes it. The tests never choose, change or restore
 * the owner's folder, his grants or his store (review round 3), so the lease names only these folders and the grants on
 * them. It is put back on every way that a test ends: by the test's own end, by the next test's start, and, when the
 * test's process died, by Kestrel's next start ([recover]), which releases the grants; the folders only a test deletes,
 * with the shell, under a deletion reservation ([ShellReservations]).
 */
@Serializable
internal data class TestLease(val folders: List<String> = emptyList(), val prepared: List<String> = emptyList()) {
    override fun toString(): String = "TestLease(folders=${folders.size}, prepared=${prepared.size})"

    companion object {
        private const val FILE = "test-lease.json"

        /** What [recover] names when it reports a failure. */
        const val RECOVERY = "The test lease's recovery"

        fun read(dir: File): TestLease? {
            val file = AtomicFile(File(dir, FILE))
            return if (file.baseFile.exists()) Json.decodeFromString(serializer(), file.readFully().decodeToString()) else null
        }

        /** Writes [lease] whole, atomically, or deletes the record when [lease] is null. */
        fun write(dir: File, lease: TestLease?) {
            val file = AtomicFile(File(dir, FILE))
            if (lease == null) return file.delete()
            val out = file.startWrite()
            try {
                out.write(Json.encodeToString(serializer(), lease).encodeToByteArray())
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }

        /**
         * Releases every persisted grant whose tree document id is one of [lease]'s folders, and no other, inside the
         * process's one lock of folders' ownership, each only while it is not the owner's folder's address at that moment
         * (review round 3, C1).
         */
        suspend fun releaseGrants(graph: AppGraph, resolver: ContentResolver, lease: TestLease) = graph.folderOwnership.exclusive {
            releaseOwnedGrants(graph, resolver, lease)
        }

        /**
         * Kestrel's start in a debug build: the grants of a lease that a test whose process died left go now, in the
         * graph's scope and inside the lock of folders' ownership, so that the start never waits for it (plan 8D, the fix
         * round after Task 9, B). A lease that cannot be read, or an owner's setting that cannot be read, is reported by
         * its class only through [report] and changes nothing: the lease stays as it is, so that the next test's start
         * fails closed on it.
         */
        fun recover(graph: AppGraph, dir: File, resolver: ContentResolver, report: (String, Throwable) -> Unit = graph::report): Job = graph.scope.launch {
            try {
                graph.folderOwnership.exclusive {
                    val lease = read(dir) ?: return@exclusive
                    releaseOwnedGrants(graph, resolver, lease)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report(RECOVERY, e)
            }
        }

        // The release itself; the caller holds the lock of folders' ownership.
        private suspend fun releaseOwnedGrants(graph: AppGraph, resolver: ContentResolver, lease: TestLease) {
            val owner = OwnerFolderPrecondition.ownerRecord(graph.settings)?.tree?.uri
            withContext(Dispatchers.IO) {
                resolver.persistedUriPermissions
                    .filter { grant -> grant.uri.toString() != owner && tree(grant.uri)?.let { ShellFolders.owns(lease.folders, it) } == true }
                    .forEach { grant ->
                        val flags = (if (grant.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                            (if (grant.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                        resolver.releasePersistableUriPermission(grant.uri, flags)
                    }
            }
        }

        private fun tree(uri: Uri): FolderTree? =
            if (DocumentsContract.isTreeUri(uri)) FolderTree(uri.toString(), uri.authority.orEmpty(), DocumentsContract.getTreeDocumentId(uri)) else null
    }
}
