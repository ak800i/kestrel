package dev.kestrel.app.debug.spike

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.util.AtomicFile
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.customization.folder.ChooseFolder
import dev.kestrel.app.customization.folder.SafGrants
import dev.kestrel.app.debug.OwnerFolderPrecondition
import dev.kestrel.app.debug.SessionFolder
import dev.kestrel.app.debug.ShellFolders
import dev.kestrel.app.debug.ShellReservations
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.customization.folder.ExternalStorageIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom

/**
 * The hook `folder-spike` of spike S11 (main spec 19; plan 8D), in debug builds only. It answers facts by fixed words
 * ([FolderSpikeAnswers]), never a path or an address, and acts only in an evaluation session's folder ([SessionFolder.SESSION]) below
 * `Documents/`, which the script makes and deletes. A pick is the spike's only when its tree is the folder that the picker
 * was opened at, by the provider's identity and the tree document id ([identified]); any other pick is recorded as
 * `elsewhere` and never taken. Each request, each result and each grant is recorded by its label in its own file
 * (`files/spike-s11.json`) through [SpikePicks]: a request with a new generation before the picker opens, a result only
 * while that request is still asked, and a grant as `taking` before it is taken, so that it survives a restart, an update
 * and a process that died between the two, and `forget` releases exactly the recorded grants on the spike's folders and
 * drops every request still out (review round 5, 3):
 * - `do=seed --es text <Documents/KestrelEval/<session>/seed/README.md>`: adds the README through MediaStore.Files without any permission, into a folder that MediaStore makes;
 * - `do=pick --es text <Documents/KestrelEval/<session>> --es label a [--ez readOnly true]`: records the request and answers its
 *   generation, with which the script starts [FolderSpikeActivity] through adb (plan 8D's amendment of 2026-12-02); the
 *   activity opens the picker there, and the script taps it;
 * - `do=pick-state --es label a`: `state=waiting|taking|picked|cancelled|elsewhere`, and the result's flags;
 * - `do=check --es label a`: the four checks of spec 22.4.2 as raw facts;
 * - `do=state --es label a`: the grant, the root's query and its flags, for Revoked, Missing and Read-only;
 * - `do=release --es label a`, `do=collide --es label a`, `do=metadata --es label a`, `do=listed --es label a --es text <name>`;
 * - `do=relation --es parent a --es child b`: isChildDocument and findDocumentPath between two picked trees;
 * - `do=ids --es parent a --es child b`: the provider's answer beside the external storage provider's id rule;
 * - `do=forget`: releases every recorded grant on a spike's folder that is not the owner's folder at that moment,
 *   and forgets the records; it refuses while Kestrel holds any grant that the spike did not record;
 * - `do=grants`: `grants=<n> spike=<m>`, Kestrel's persisted grants and how many of them the spike recorded;
 * - `do=reserve --es text <Documents/KestrelEval/<session>>` and `do=unreserve --es text …`: the durable deletion reservation that
 *   the script takes before it deletes a spike's folder with the shell, and gives back after ([ShellReservations]).
 *
 * Every release (`release` and `forget`), every reservation, every request of the picker and every result of it runs
 * inside [exclusive], the process's one lock of folders' ownership, and checks at that moment the owner's current folder by
 * its record, not by Kestrel's grants (a
 * revoked owner's grant leaves the record): a grant is never released while it is the owner's folder's address
 * ([ownerUri]), and a folder is reserved only while it is apart from the owner's folder ([apartFromOwner], by the
 * provider's identity and ancestry, failing closed); and nothing is released or reserved while Kestrel holds a grant that
 * the spike did not record (review rounds 3 and 4, C1). The hook and the picker's activity build the spike by one rule,
 * [of], so that both take the same lock: `AppGraph.folderOwnership`, inside which [of] first checks the precondition that
 * the owner has no folder ([dev.kestrel.app.debug.OwnerFolderPrecondition], review round 5, 1) and then reads the owner's
 * folder by its record; and the owner's choice honours the reservations.
 */
internal class FolderSpike(
    private val context: Context,
    private val exclusive: suspend (suspend () -> String) -> String,
    private val ownerUri: suspend () -> String?,
    private val apartFromOwner: suspend (String) -> Boolean,
) {
    private val resolver = context.contentResolver
    private val picks = SpikePicks(exclusive, { records(context) }) { records(context, it) }

    suspend fun run(extras: Bundle): String = withContext(Dispatchers.IO) {
        when (extras.getString(EXTRA_DO)) {
            "seed" -> seed(spikePath(extras.getString(EXTRA_TEXT)))
            "pick" -> pick(spikePath(extras.getString(EXTRA_TEXT)), label(extras), extras.getBoolean(EXTRA_READ_ONLY, false))
            "pick-state" -> pickState(label(extras))
            "check" -> check(tree(label(extras)))
            "state" -> state(tree(label(extras)))
            "release" -> exclusive { release(label(extras)) }
            "collide" -> collide(tree(label(extras)))
            "metadata" -> metadata(tree(label(extras)))
            "listed" -> "listed=${FolderSpikeAnswers.yes(listed(tree(label(extras)), extras.getString(EXTRA_TEXT).orEmpty()))}"
            "relation" -> relation(tree(extras.getString(EXTRA_PARENT).orEmpty()), tree(extras.getString(EXTRA_CHILD).orEmpty()))
            "ids" -> ids(tree(extras.getString(EXTRA_PARENT).orEmpty()), tree(extras.getString(EXTRA_CHILD).orEmpty()))
            "forget" -> forget()
            "grants" -> grants()
            "reserve" -> exclusive { reserve(spikeFolder(extras.getString(EXTRA_TEXT))) }
            "unreserve" -> exclusive { ShellReservations.remove(context.filesDir, spikeFolder(extras.getString(EXTRA_TEXT))); "reserved=no" }
            else -> throw HookError("add --es do with seed, pick, pick-state, check, state, release, collide, metadata, listed, relation, ids, forget, grants, reserve or unreserve")
        }
    }

    // Question 1: a README through MediaStore.Files, without a permission; whether it got the name and folder asked for.
    private fun seed(path: String): String {
        val folder = path.substringBeforeLast('/') + "/"
        val name = path.substringAfterLast('/')
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/markdown")
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val item = try {
            resolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        } catch (e: RuntimeException) {
            return "inserted=no failure=${e.javaClass.simpleName}"
        } ?: return "inserted=no failure=null"
        resolver.openOutputStream(item, "w")!!.use { it.write("# Kestrel S11\n".encodeToByteArray()) }
        resolver.update(item, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        val (gotName, gotFolder) = resolver.query(item, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)!!
            .use { it.moveToFirst(); it.getString(0) to it.getString(1) }
        return "inserted=yes name=${if (gotName == name) "as-asked" else "renamed"} folder=${if (gotFolder == folder) "as-asked" else "moved"}"
    }

    // Review round 5, 3: the request is recorded with a new generation inside the ownership's lock before the picker opens;
    // a label that holds a record keeps it until forget, so that no recorded grant is ever forgotten unreleased. The script
    // opens the picker with the answered generation (plan 8D's amendment of 2026-12-02: Android blocks an activity that
    // Kestrel's process would start from the background, as a hook's call is).
    private suspend fun pick(initial: String, label: String, readOnly: Boolean): String {
        val generation = ByteArray(8).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        return picks.request(label, initial, generation, readOnly)
    }

    /** [label]'s request while it still asks for [generation], which [FolderSpikeActivity] opens the picker for, or null. */
    fun pending(label: String, generation: String): SpikeRecord? = picks.pending(label, generation)

    /**
     * The picker's result for [label]'s request [generation] (review round 5, 3), through [SpikePicks.deliver], inside the
     * ownership's lock: dropped unless the label's record still asks for that generation; a pick that is not the folder
     * that the request named, which the script made, is recorded as `elsewhere` and never taken; the spike's own pick is
     * recorded as `taking` before its grant is taken, with the result's own read and write flags or read alone, and as
     * `picked` after.
     */
    suspend fun picked(label: String, generation: String, data: Intent?, readOnly: Boolean): String {
        val granted = data?.flags ?: 0
        val flags = listOf(
            Intent.FLAG_GRANT_READ_URI_PERMISSION to "r",
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION to "w",
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION to "p",
        ).filter { (flag, _) -> granted and flag != 0 }.joinToString("") { it.second }
        // The production rule of taking a grant (SafGrants.take, B76): only the flags that the result returned, and for a
        // read-only pick read alone.
        val read = granted and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        val write = !readOnly && granted and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0
        return picks.deliver(label, generation, data?.data?.toString(), flags, { tree, initial -> identified(Uri.parse(tree), initial) }) { tree ->
            SafGrants(resolver).take(tree, read, write)
        }
    }

    private fun pickState(label: String): String {
        val record = records()[label]?.takeIf { it.outcome != SpikePicks.REQUESTED } ?: return "state=waiting"
        return "state=${record.outcome} flags=${record.flags.ifEmpty { "none" }}"
    }

    // Question 2: the four checks of spec 22.4.2, each as a raw fact.
    private fun check(tree: Uri): String {
        val record = records().values.first { it.tree == tree.toString() }
        val root = rootDocument(tree)
        val canCreate = rootFlags(root)?.let { it and Document.FLAG_DIR_SUPPORTS_CREATE != 0 }
        val children = try {
            resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.count }
        } catch (e: RuntimeException) {
            null
        }
        var probeDeleted = false
        val probe = try {
            val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
            val made = DocumentsContract.createDocument(resolver, root, "application/octet-stream", ".kestrel-probe-s11.tmp")!!
            resolver.openOutputStream(made, "w")!!.use { it.write(bytes) }
            val same = resolver.openInputStream(made)!!.use { it.readBytes() }.contentEquals(bytes)
            probeDeleted = DocumentsContract.deleteDocument(resolver, made)
            same
        } catch (e: Exception) {
            false
        }
        return FolderSpikeAnswers.checks(
            FolderSpikeAnswers.Checks(DocumentsContract.isTreeUri(tree), record.flags, persisted(tree), canCreate, children, probe, probeDeleted),
        )
    }

    // Revoked, Missing and Read-only (spec 22.4.2's table) as raw facts.
    private fun state(tree: Uri): String {
        val root = try {
            resolver.query(rootDocument(tree), arrayOf(Document.COLUMN_FLAGS), null, null, null).use { cursor ->
                if (cursor != null && cursor.moveToFirst()) FolderSpikeAnswers.Root.Found else FolderSpikeAnswers.Root.Failed("NoRow")
            }
        } catch (e: Exception) {
            FolderSpikeAnswers.Root.Failed(e.javaClass.simpleName)
        }
        val canCreate = if (root == FolderSpikeAnswers.Root.Found) rootFlags(rootDocument(tree))?.let { it and Document.FLAG_DIR_SUPPORTS_CREATE != 0 } else null
        return FolderSpikeAnswers.state(persisted(tree), root, canCreate)
    }

    // Runs inside the ownership's lock: the spike's own identified grant, never while it is the owner's folder's address.
    private suspend fun release(label: String): String {
        val tree = tree(label)
        if (tree.toString() == ownerUri()) throw HookError("the spike's folder $label is the owner's folder now; nothing was released")
        SafGrants(resolver).release(tree.toString())
        return "released=$label persisted=${persisted(tree).ifEmpty { "none" }}"
    }

    // Question 3: the name that createDocument gives when the name is taken; the names are the spike's own.
    private fun collide(tree: Uri): String {
        val root = rootDocument(tree)
        val names = List(2) { DocumentsContract.createDocument(resolver, root, "text/markdown", "s11-collide.md")!!.let(::displayName) }
        return "first=${names[0]} second=${names[1]}"
    }

    // Question 3: whether the external storage provider reports a size and a time for every child.
    private fun metadata(tree: Uri): String {
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        var count = 0
        var sizes = 0
        var times = 0
        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), columns, null, null, null)!!.use { cursor ->
            while (cursor.moveToNext()) {
                count++
                if (!cursor.isNull(1)) sizes++
                if (!cursor.isNull(2)) times++
            }
        }
        return "children=$count sizes=$sizes times=$times"
    }

    // Question 4: whether a file that another app added through MediaStore is in the granted folder's listing.
    private fun listed(tree: Uri, relative: String): Boolean {
        var parent = DocumentsContract.getTreeDocumentId(tree)
        for (segment in relative.split('/')) {
            val child = resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent), arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME), null, null, null)!!
                .use { cursor -> generateSequence { if (cursor.moveToNext()) cursor.getString(0) to cursor.getString(1) else null }.firstOrNull { it.second == segment }?.first }
                ?: return false
            parent = child
        }
        return true
    }

    // Question 5: isChildDocument and findDocumentPath between two picked trees, in both directions.
    private fun relation(parent: Uri, child: Uri): String {
        val childDocument = DocumentsContract.buildDocumentUri(child.authority, DocumentsContract.getTreeDocumentId(child))
        val isChild = try {
            FolderSpikeAnswers.yes(DocumentsContract.isChildDocument(resolver, rootDocument(parent), childDocument))
        } catch (e: Exception) {
            "failed:${e.javaClass.simpleName}"
        }
        val path = try {
            DocumentsContract.findDocumentPath(resolver, DocumentsContract.buildDocumentUriUsingTree(parent, DocumentsContract.getTreeDocumentId(child)))
                ?.path?.size?.let { "segments:$it" } ?: "none"
        } catch (e: Exception) {
            "failed:${e.javaClass.simpleName}"
        }
        return "isChild=$isChild path=$path"
    }

    // Question 5 (review round 4): whether the provider's own answer from the parent's tree agrees with the external storage
    // provider's id rule (`ExternalStorageIds`, Task 7: the child's id continues the parent's by whole segments), for a
    // child with its grant, without it, and gone; the answer names only words.
    private fun ids(parent: Uri, child: Uri): String {
        val childId = DocumentsContract.getTreeDocumentId(child)
        val parentTree = ChooseFolder.tree(parent)
        val childTree = ChooseFolder.tree(child)
        val byIds = parentTree != null && childTree != null && ExternalStorageIds.contains(parentTree, childTree) == true
        val queried = try {
            FolderSpikeAnswers.yes(DocumentsContract.isChildDocument(resolver, rootDocument(parent), DocumentsContract.buildDocumentUri(child.authority, childId)))
        } catch (e: Exception) {
            "failed:${e.javaClass.simpleName}"
        }
        return "queried=$queried ids=${FolderSpikeAnswers.yes(byIds)} grant=${if (persisted(child).isEmpty()) "none" else "held"}"
    }

    // Through SpikePicks.forget, inside the ownership's lock: nothing is released while Kestrel holds a grant that the spike
    // did not record, a recorded grant that is the owner's folder now is kept, and the records go after the releases, which
    // drops every request still out (review round 5, 3).
    private suspend fun forget(): String = picks.forget { trees ->
        refuseOthers()
        val owner = ownerUri()
        val taken = trees.map(Uri::parse).filter(::spikeTree).filter { it.toString() != owner }
        val held = resolver.persistedUriPermissions.map { it.uri }.toSet()
        val grants = SafGrants(resolver)
        taken.filter { it in held }.forEach { grants.release(it.toString()) }
        taken.count { it in held }
    }

    // Runs inside the ownership's lock: the folder is reserved only while it is apart from the owner's folder as its record
    // names it now, and while Kestrel holds no grant but the spike's; the reservation, durable before the shell deletes,
    // keeps the owner's choice away from it until it is given back.
    private suspend fun reserve(folder: String): String {
        refuseOthers()
        if (!apartFromOwner(folder)) return "reserved=no"
        ShellReservations.add(context.filesDir, folder)
        return "reserved=yes"
    }

    private fun refuseOthers() {
        val recorded = records().values.mapNotNull { it.tree }.map(Uri::parse).toSet()
        if (resolver.persistedUriPermissions.any { it.uri !in recorded }) throw HookError("Kestrel holds a grant that the spike did not take; nothing was released or reserved")
    }

    private fun spikeFolder(path: String?): String =
        path?.takeIf(::isSpikeFolder) ?: throw HookError("add --es text with ${SessionFolder.ROOT}/<session> or its -moved name")

    // The script's precondition: no persisted grant of Kestrel's that the spike did not record, so none of the owner's.
    private fun grants(): String {
        val recorded = records().values.mapNotNull { it.tree }.map(Uri::parse).filter(::spikeTree).toSet()
        val held = resolver.persistedUriPermissions.map { it.uri }
        return "grants=${held.size} spike=${held.count { it in recorded }}"
    }

    private fun rootDocument(tree: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun rootFlags(root: Uri): Int? = try {
        resolver.query(root, arrayOf(Document.COLUMN_FLAGS), null, null, null)?.use { if (it.moveToFirst()) it.getInt(0) else null }
    } catch (e: Exception) {
        null
    }

    private fun displayName(document: Uri): String =
        resolver.query(document, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)!!.use { it.moveToFirst(); it.getString(0) }

    private fun persisted(tree: Uri): String = resolver.persistedUriPermissions.firstOrNull { it.uri == tree }
        ?.let { (if (it.isReadPermission) "r" else "") + (if (it.isWritePermission) "w" else "") }.orEmpty()

    // Only a pick that the spike identified as its own folder, and took, is ever acted on.
    private fun tree(label: String): Uri = records()[label]?.takeIf { it.outcome == SpikePicks.PICKED }?.tree?.let(Uri::parse)
        ?: throw HookError("no folder of the spike's own was picked as $label")

    private fun label(extras: Bundle): String = extras.getString(EXTRA_LABEL)?.takeIf { LABEL.matches(it) } ?: throw HookError("add --es label with a, b or c")

    private fun spikePath(path: String?): String =
        path?.takeIf(::isSpikePath) ?: throw HookError("add --es text with ${SessionFolder.ROOT}/<session> or a path below it")

    private fun records(): Map<String, SpikeRecord> = records(context)

    companion object {
        val COMMANDS = setOf("FOLDER_SPIKE")
        private const val EXTRA_DO = "do"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_READ_ONLY = "readOnly"
        private const val EXTRA_PARENT = "parent"
        private const val EXTRA_CHILD = "child"
        private val LABEL = Regex("[abc]")
        private val SPIKE_PATH = Regex("${SessionFolder.SESSION.pattern}(/[A-Za-z0-9._-]+)*")
        private val SPIKE_FOLDER = Regex("${SessionFolder.SESSION.pattern}(-moved)?")
        private val serializer = MapSerializer(String.serializer(), SpikeRecord.serializer())

        /**
         * The spike as the process wires it, the one rule of the hook (`TestHooks`) and of the picker's activity, so that
         * both take the same lock (review round 5, 3): `AppGraph.folderOwnership`; inside it, first the precondition that
         * the owner has no folder ([OwnerFolderPrecondition], review round 5, 1), then the owner's current folder by its
         * record (review round 4, C1).
         */
        fun of(context: Context): FolderSpike {
            val graph = (context.applicationContext as KestrelApplication).graph
            // Strict reads, which repair nothing; an unreadable owner's setting refuses (review round 6).
            val exclusive: suspend (suspend () -> String) -> String = { block ->
                graph.folderOwnership.exclusive {
                    OwnerFolderPrecondition.refusal(OwnerFolderPrecondition.read(graph.settings))?.let { throw HookError(it) }
                    block()
                }
            }
            val owner = suspend { OwnerFolderPrecondition.ownerRecord(graph.settings)?.tree }
            return FolderSpike(context, exclusive, { owner()?.uri }) { path -> ShellFolders.apart(path, owner()) }
        }

        private fun file(context: Context) = File(context.filesDir, "spike-s11.json")

        fun records(context: Context): Map<String, SpikeRecord> =
            AtomicFile(file(context)).takeIf { it.baseFile.exists() }?.readFully()?.decodeToString()?.let { Json.decodeFromString(serializer, it) }.orEmpty()

        // Written whole and atomically (review round 4, C2), so that a process that dies never leaves half a record.
        fun records(context: Context, value: Map<String, SpikeRecord>) {
            val file = AtomicFile(file(context))
            val out = file.startWrite()
            try {
                out.write(Json.encodeToString(serializer, value).encodeToByteArray())
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }

        /** Whether [tree] is a tree of the external storage provider on the spike's folder or below it, by its tree document id. */
        fun spikeTree(tree: Uri): Boolean = primaryPath(tree)?.let(::isSpikePath) == true

        /** Whether [path] below the primary storage is the spike's folder or a path below it. */
        fun isSpikePath(path: String): Boolean = SPIKE_PATH.matches(path)

        /** Whether [path] is the spike's folder or its `-moved` name, which the shell may delete under a reservation. */
        fun isSpikeFolder(path: String): Boolean = SPIKE_FOLDER.matches(path)

        /** Whether [tree] is exactly the folder [initial] that the picker was opened at: the spike's own folder, nothing else. */
        fun identified(tree: Uri, initial: String): Boolean = spikeTree(tree) && primaryPath(tree) == initial

        // The path below the primary storage that [tree] names, by the provider's one id rule; null for any other tree.
        private fun primaryPath(tree: Uri): String? = ChooseFolder.tree(tree)?.let(ExternalStorageIds::primaryPath)
    }
}
