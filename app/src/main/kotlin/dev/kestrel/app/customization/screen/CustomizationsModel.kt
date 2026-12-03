package dev.kestrel.app.customization.screen

import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.FolderStatus
import dev.kestrel.customization.folder.PickResult
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.store.CandidateRef
import dev.kestrel.customization.store.CandidateReview
import dev.kestrel.customization.store.CandidateSummary
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemDetail
import dev.kestrel.customization.store.ItemSummary
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.StoreView
import dev.kestrel.customization.transfer.ExportPlan
import dev.kestrel.customization.transfer.ImportRead
import dev.kestrel.customization.transfer.ZipExport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException

internal enum class CustomizationsTab { INSTRUCTIONS, REVIEW }

/** What the screen has open over its list: an item with its editor, a candidate's review, or a new file's editor. */
internal sealed interface OpenPart {
    class Item(val summary: ItemSummary, val detail: ItemDetail) : OpenPart {
        override fun toString(): String = "Item($summary)"
    }

    class Candidate(val review: CandidateReview) : OpenPart {
        override fun toString(): String = "Candidate($review)"
    }

    data object NewFile : OpenPart
}

/** The editor's text of a file that the owner has not saved yet: its [path] and [text]. toString prints only lengths. */
internal data class Draft(val path: String, val text: String) {
    override fun toString(): String = "Draft(text=${text.length} chars)"
}

/** Whose edit a [Draft] is: item [item]'s (null for a new file) against its approved revision [base] that the editor showed. */
internal data class DraftKey(val item: String?, val base: String?) {
    override fun toString(): String = "DraftKey(new=${item == null})"
}

/** What the screen notes in Kestrel's activity log. */
internal enum class CustomizationNote {
    /** "Delete all customizations" deleted every row but could not erase the store's key, which the next write erases. */
    KEY_NOT_ERASED,
}

/** Where the screen records what it cannot show: a failure that it handled, by its classes only, and its notes. */
internal interface CustomizationsLog {
    fun failure(error: Throwable)

    fun note(note: CustomizationNote)
}

/**
 * The share that waits (spec 22.3.8; plan 8C), at most one at a time: its zip is being written ([Preparing]), waits for
 * the screen to open the share sheet ([Ready]), or is offered in the open sheet ([Open]), each with its [file] in the
 * share's cache and the [address] that the sheet's receiver gets a read grant on. toString prints only the kind.
 */
internal sealed interface PendingShare {
    data object Preparing : PendingShare

    class Ready(val file: File, val address: String) : PendingShare {
        override fun toString(): String = "Ready"
    }

    class Open(val file: File, val address: String) : PendingShare {
        override fun toString(): String = "Open"
    }
}

/** One group of the review (spec 22.3.4): an import's pending candidates, as the list showed them. */
internal class ReviewGroup(val importId: String?, val title: String, val candidates: List<CandidateSummary>) {
    override fun toString(): String = "ReviewGroup(candidates=${candidates.size})"
}

internal data class CustomizationsState(
    val tab: CustomizationsTab = CustomizationsTab.INSTRUCTIONS,
    val view: StoreView? = null,
    val groups: List<ReviewGroup> = emptyList(),
    val open: OpenPart? = null,
    val message: String? = null,
    val drafts: Map<DraftKey, Draft> = emptyMap(),
    val folder: FolderStatus = FolderStatus.NONE,
    val share: PendingShare? = null,
) {
    override fun toString(): String =
        "CustomizationsState(tab=$tab, items=${view?.items?.size}, groups=${groups.size}, open=${open?.javaClass?.simpleName}, " +
            "message=${message != null}, drafts=${drafts.size}, share=$share, folder=${folder.state})"
}

/**
 * The Customizations screen's logic (spec 22.3.4, 22.3.7 and 22.3.8; plan 8C), without Android; the folder's state,
 * holdings and unused files come from [folder] (plan 8D). Every change goes to
 * [store] with what the screen showed (a candidate's ref, an item's approved revision), so that the store's compare and
 * set decides; after each one the screen reads the store again. An approval that the store refused shows the candidate
 * again, against the item's approved revision now. The editor's unsaved text is kept per file and revision ([drafts]),
 * so that going back to the list loses no edit; a draft goes when it is saved, or once its revision is no longer the
 * approved one. The transfers' Android parts are the callers' ([export], [share]); the share's zips that wait are
 * [shares]', and the one share that waits for its sheet is the state's [CustomizationsState.share]. Every action runs
 * through [guarded], which logs a failure to [log] and says it.
 */
internal class CustomizationsModel(
    private val store: CustomizationStore,
    private val shares: ShareCache,
    private val log: CustomizationsLog,
    private val folder: CustomizationsFolder,
) {
    private val mutable = MutableStateFlow(CustomizationsState())
    val state: StateFlow<CustomizationsState> = mutable.asStateFlow()

    /** Runs [action]; a failure of it is logged by its classes and the screen says that it could not finish. */
    suspend fun guarded(action: suspend CustomizationsModel.() -> Unit) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.failure(e)
            say(CustomizationTexts.FAILED)
        }
    }

    /**
     * Where the folder picker opens (spec 22.4.1), as [resolve] answers it: a failure of it is handled as every action's
     * ([guarded]), and the picker then opens at [PICKER_FALLBACK] (plan 8D, the fix round after Task 9, F).
     */
    suspend fun pickerStart(resolve: suspend () -> String): String {
        var start = PICKER_FALLBACK
        guarded { start = resolve() }
        return start
    }

    suspend fun refresh() {
        val view = store.view()
        val status = folder.status()
        mutable.update { state ->
            state.copy(
                view = view,
                groups = groups(view),
                drafts = state.drafts.filterKeys { key -> key.item == null || view.items.any { it.id == key.item && it.approved == key.base } },
                folder = status,
            )
        }
    }

    /** The editor's text for [key] as the owner typed it. */
    fun edit(key: DraftKey, draft: Draft) = mutable.update { it.copy(drafts = it.drafts + (key to draft)) }

    fun select(tab: CustomizationsTab) = mutable.update { it.copy(tab = tab, open = null) }

    fun close() = mutable.update { it.copy(open = null) }

    fun dismiss() = mutable.update { it.copy(message = null) }

    fun newFile() = mutable.update { it.copy(open = OpenPart.NewFile) }

    suspend fun openItem(id: String) {
        refresh()
        val summary = mutable.value.view?.items?.firstOrNull { it.id == id }
        val detail = store.itemDetail(id)
        if (summary == null || detail == null) {
            mutable.update { it.copy(open = null, message = CustomizationTexts.CHANGED) }
        } else {
            mutable.update { it.copy(open = OpenPart.Item(summary, detail)) }
        }
    }

    /**
     * A reference that the transcript opened (spec 22.2.1 item 2; plan 8C): the file that the command used, found by
     * [revision]'s item, also after a rename, or by [path] once the store let that revision go; with a sentence when its
     * approved revision is no longer [revision], or when it is gone.
     */
    suspend fun openReference(path: String, revision: String) {
        refresh()
        val items = mutable.value.view?.items.orEmpty()
        val item = store.itemOfRevision(revision)?.let { id -> items.firstOrNull { it.id == id } } ?: items.firstOrNull { it.path == path }
        mutable.update { it.copy(tab = CustomizationsTab.INSTRUCTIONS, open = null) }
        if (item == null) {
            say(CustomizationTexts.REFERENCE_GONE)
            return
        }
        openItem(item.id)
        if (item.approved != revision && mutable.value.open is OpenPart.Item) say(CustomizationTexts.REFERENCE_CHANGED)
    }

    suspend fun openCandidate(id: String) {
        val review = store.review(id)
        if (review == null) {
            refresh()
            mutable.update { it.copy(open = null, message = CustomizationTexts.CHANGED) }
        } else {
            mutable.update { it.copy(open = OpenPart.Candidate(review)) }
        }
    }

    suspend fun save(edit: OwnEdit) {
        val left = pathOf(edit.item)
        changed(store.save(edit)) { done ->
            folder.changed()
            mutable.update { it.copy(drafts = it.drafts - DraftKey(edit.item, edit.base)) }
            openItem(done.item)
            if (left != edit.path) plainCopyLeft(left, CustomizationTexts::renamePlainCopy)
        }
    }

    suspend fun undo(item: String, approved: String) {
        val left = pathOf(item)
        changed(store.undo(item, approved), again = { openItem(item) }) { done ->
            folder.changed()
            openItem(done.item)
            if (left != pathOf(done.item)) plainCopyLeft(left, CustomizationTexts::renamePlainCopy)
        }
    }

    /**
     * Deletes item [item] in the store only (spec 22.4.5, "Deletion"): the folder's bytes for its path become ignored
     * versions, so that the next scan does not offer them back, and the screen says to delete the plain copy.
     */
    suspend fun delete(item: String, approved: String?) {
        val path = pathOf(item)
        val deleted = folder.deleting(item) { ignore -> store.delete(item, approved, ignore) }
        refresh()
        if (deleted) {
            close()
            plainCopyLeft(path, CustomizationTexts::deletePlainCopy)
        } else {
            openItem(item)
            say(CustomizationTexts.CHANGED)
        }
    }

    suspend fun approve(ref: CandidateRef) = changed(store.approve(ref), again = { openCandidate(ref.id) }) {
        folder.changed()
        close()
    }

    suspend fun ignore(ref: CandidateRef) {
        val ignored = store.ignore(ref)
        refresh()
        close()
        if (!ignored) say(CustomizationTexts.CHANGED)
    }

    suspend fun approveAll(group: ReviewGroup) {
        val importId = group.importId ?: return
        val results = store.approveAll(importId, group.candidates.map { it.ref })
        if (results.any { it is ChangeResult.Done || it is ChangeResult.Deleted }) folder.changed()
        refresh()
        close()
        say(CustomizationTexts.approvedAll(results))
    }

    suspend fun dropImport(group: ReviewGroup) {
        val importId = group.importId ?: return
        store.dropImport(importId)
        refresh()
        close()
    }

    /** An import's pick as read (spec 22.3.8): its files become candidates of one import named [name]; [cut] says that a folder's listing stopped. */
    suspend fun imported(read: ImportRead, name: String, cut: Boolean = false) {
        val staged = if (read.problem == null && read.files.isNotEmpty()) store.stage(name, read.files) else null
        refresh()
        if (staged != null) mutable.update { it.copy(tab = CustomizationsTab.REVIEW, open = null) }
        say(CustomizationTexts.imported(read, staged, cut))
    }

    /** An export (spec 22.3.8): [write] writes the plan's zip into the owner's document and says whether that worked. */
    suspend fun export(write: suspend (ExportPlan) -> Boolean) {
        val plan = ZipExport.plan(store.approvedFiles())
        say(if (write(plan)) CustomizationTexts.exported(plan) else CustomizationTexts.EXPORT_FAILED)
    }

    /**
     * A share of item [item] (spec 22.3.8): the plan's zip, named after the file, in [shares], and its [address] for the
     * share sheet, which waits as [PendingShare.Ready] until the screen opens the sheet ([openShare]). While a share waits,
     * another does nothing, so that one sheet's return never deletes a zip that another sheet still offers. [address] is
     * null when the zip has none, which ends the share.
     */
    suspend fun share(item: String, address: suspend (File) -> String?) {
        if (!changeShare(null, PendingShare.Preparing)) return
        try {
            val file = store.approvedFile(item) ?: run {
                refresh()
                close()
                say(CustomizationTexts.CHANGED)
                return
            }
            val plan = ZipExport.plan(listOf(file))
            if (plan.included.isEmpty()) {
                say(CustomizationTexts.NOTHING_TO_SHARE)
                return
            }
            val name = (Layout.check(file.path) as? PathCheck.Instructions)?.name ?: "instructions"
            val zip = try {
                shares.write(plan, name)
            } catch (e: IOException) {
                log.failure(e)
                say(CustomizationTexts.SHARE_FAILED)
                return
            }
            val at = address(zip) ?: run {
                shares.delete(zip)
                say(CustomizationTexts.SHARE_FAILED)
                return
            }
            changeShare(PendingShare.Preparing, PendingShare.Ready(zip, at))
        } finally {
            changeShare(PendingShare.Preparing, null)
        }
    }

    /**
     * The address of the share that waits for its sheet, which is open from now on; null when none waits. A share whose
     * zip went meanwhile, as after its hour while the screen was away, ends, and the screen says that it failed.
     */
    suspend fun openShare(): String? {
        val ready = mutable.value.share as? PendingShare.Ready ?: return null
        if (!shares.holds(ready.file)) {
            if (changeShare(ready, null)) say(CustomizationTexts.SHARE_FAILED)
            return null
        }
        return ready.address.takeIf { changeShare(ready, PendingShare.Open(ready.file, ready.address)) }
    }

    /** The share sheet returned: every zip that waits goes, whichever screen offered it, and so does the share (spec 22.3.8). */
    suspend fun shareReturned() {
        shares.clear()
        mutable.update { it.copy(share = null) }
    }

    /**
     * "Delete all customizations" (spec 22.3.8), which the screen asked about once: the store, the share's zips that wait,
     * which are plain copies, and the unsaved edits. A key that the store could not erase is noted, as "Delete history"
     * notes it (design 9.7 of sub-project 7); the next write erases it. The erasure runs through the folder, which keeps
     * the folder's files as ignored versions (plan 8D); when it fails, the shares' zips and the drafts still go, and the
     * screen says that it failed (review I3).
     */
    suspend fun deleteAll() {
        val erased = try {
            folder.deletingAll { store.deleteAll() }
        } catch (e: IOException) {
            null
        } finally {
            shares.clear()
            mutable.update { it.copy(open = null, drafts = emptyMap(), share = null) }
        }
        if (erased == null) {
            refresh()
            return say(CustomizationTexts.DELETE_ALL_FAILED)
        }
        if (!erased) log.note(CustomizationNote.KEY_NOT_ERASED)
        refresh()
        say(CustomizationTexts.DELETED_ALL)
    }

    /** The folder that the owner picked (spec 22.4.2): its checks run in [folder]; a cancelled pick ([pick] null) says nothing. */
    suspend fun chooseFolder(pick: PickResult?) {
        pick ?: return
        val choice = folder.choose(pick)
        refresh()
        say(CustomizationTexts.chosen(choice))
    }

    private suspend fun changed(result: ChangeResult, again: suspend () -> Unit = {}, done: suspend (ChangeResult.Done) -> Unit) {
        refresh()
        when (result) {
            is ChangeResult.Done -> done(result)
            // An approved deletion in the folder (plan 8D): the item is gone, so the screen returns to its list.
            is ChangeResult.Deleted -> {
                folder.changed()
                close()
            }
            else -> {
                again()
                say(CustomizationTexts.change(result))
            }
        }
    }

    private fun say(text: String?) = mutable.update { it.copy(message = text) }

    // Item [item]'s path as the list shows it; null for a new file or an item that the list does not show.
    private fun pathOf(item: String?): String? = item?.let { id -> mutable.value.view?.items?.firstOrNull { it.id == id }?.path }

    // Spec 22.4.5: Kestrel never deletes or renames a file in the folder, so when an item left [path] (a deletion, a rename
    // or an undo across one) while the context has a folder, the screen says what the owner does with the file there.
    private fun plainCopyLeft(path: String?, notice: (String) -> String) {
        if (path != null && mutable.value.folder.state != FolderState.NONE) say(notice(path))
    }

    // Moves the share from [from], compared by identity, to [to]; false when it is no longer [from].
    private fun changeShare(from: PendingShare?, to: PendingShare?): Boolean {
        while (true) {
            val state = mutable.value
            if (state.share !== from) return false
            if (mutable.compareAndSet(state, state.copy(share = to))) return true
        }
    }

    private fun groups(view: StoreView): List<ReviewGroup> = view.pending.groupBy { it.importId }.map { (importId, candidates) ->
        ReviewGroup(importId, CustomizationTexts.group(candidates.first().origin, candidates.size), candidates)
    }

    override fun toString(): String = "CustomizationsModel(${mutable.value})"

    companion object {
        /** Where the folder picker opens when nothing better is known (spec 22.4.1). */
        const val PICKER_FALLBACK = "Documents"
    }
}
