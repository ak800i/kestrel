package dev.kestrel.app.customization.screen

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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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
) {
    override fun toString(): String =
        "CustomizationsState(tab=$tab, items=${view?.items?.size}, groups=${groups.size}, open=${open?.javaClass?.simpleName}, message=${message != null})"
}

/**
 * The Customizations screen's logic (spec 22.3.4, 22.3.7 and 22.3.8; plan 8C), without Android. Every change goes to
 * [store] with what the screen showed (a candidate's ref, an item's approved revision), so that the store's compare and
 * set decides; after each one the screen reads the store again. An approval that the store refused shows the candidate
 * again, against the item's approved revision now. The transfers' Android parts are the callers' ([export], [share]).
 */
internal class CustomizationsModel(private val store: CustomizationStore) {
    private val mutable = MutableStateFlow(CustomizationsState())
    val state: StateFlow<CustomizationsState> = mutable.asStateFlow()

    suspend fun refresh() {
        val view = store.view()
        mutable.update { it.copy(view = view, groups = groups(view)) }
    }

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

    suspend fun openCandidate(id: String) {
        val review = store.review(id)
        if (review == null) {
            refresh()
            mutable.update { it.copy(open = null, message = CustomizationTexts.CHANGED) }
        } else {
            mutable.update { it.copy(open = OpenPart.Candidate(review)) }
        }
    }

    suspend fun save(edit: OwnEdit) = changed(store.save(edit)) { done -> openItem(done.item) }

    suspend fun undo(item: String, approved: String) = changed(store.undo(item, approved), again = { openItem(item) }) { done -> openItem(done.item) }

    suspend fun delete(item: String, approved: String?) {
        if (store.delete(item, approved)) {
            refresh()
            close()
        } else {
            openItem(item)
            say(CustomizationTexts.CHANGED)
        }
    }

    suspend fun approve(ref: CandidateRef) = changed(store.approve(ref), again = { openCandidate(ref.id) }) { close() }

    suspend fun ignore(ref: CandidateRef) {
        val ignored = store.ignore(ref)
        refresh()
        close()
        if (!ignored) say(CustomizationTexts.CHANGED)
    }

    suspend fun approveAll(group: ReviewGroup) {
        val importId = group.importId ?: return
        val results = store.approveAll(importId, group.candidates.map { it.ref })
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

    /** A share of item [item] (spec 22.3.8): [send] writes the plan's zip, named after the file, and opens the share sheet. */
    suspend fun share(item: String, send: suspend (ExportPlan, String) -> Boolean) {
        val file = store.approvedFile(item) ?: run {
            refresh()
            close()
            say(CustomizationTexts.CHANGED)
            return
        }
        val plan = ZipExport.plan(listOf(file))
        val name = (Layout.check(file.path) as? PathCheck.Instructions)?.name ?: "instructions"
        when {
            plan.included.isEmpty() -> say(CustomizationTexts.NOTHING_TO_SHARE)
            !send(plan, name) -> say(CustomizationTexts.SHARE_FAILED)
        }
    }

    /** "Delete all customizations" (spec 22.3.8), which the screen asked about once. */
    suspend fun deleteAll() {
        store.deleteAll()
        close()
        refresh()
        say(CustomizationTexts.DELETED_ALL)
    }

    private suspend fun changed(result: ChangeResult, again: suspend () -> Unit = {}, done: suspend (ChangeResult.Done) -> Unit) {
        refresh()
        when (result) {
            is ChangeResult.Done -> done(result)
            else -> {
                again()
                say(CustomizationTexts.change(result))
            }
        }
    }

    private fun say(text: String?) = mutable.update { it.copy(message = text) }

    private fun groups(view: StoreView): List<ReviewGroup> = view.pending.groupBy { it.importId }.map { (importId, candidates) ->
        ReviewGroup(importId, CustomizationTexts.group(candidates.first().origin, candidates.size), candidates)
    }

    override fun toString(): String = "CustomizationsModel(${mutable.value})"
}
