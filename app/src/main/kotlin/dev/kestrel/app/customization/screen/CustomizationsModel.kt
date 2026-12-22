package dev.kestrel.app.customization.screen

import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.agent.guidance.MemoryRefusal
import dev.kestrel.agent.guidance.MemorySpot
import dev.kestrel.agent.guidance.MemoryWrite
import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.app.conversation.ComposerHandoff
import dev.kestrel.app.customization.LearnedRoute
import dev.kestrel.app.customization.LearningSwitch
import dev.kestrel.app.customization.SkillDrafter
import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.app.customization.transfer.ShareCache
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.FolderStatus
import dev.kestrel.customization.folder.PickResult
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.learning.LearningView
import dev.kestrel.customization.learning.OutOfDate
import dev.kestrel.customization.learning.StoppedRoutine
import dev.kestrel.customization.learning.SuggestionDesk
import dev.kestrel.customization.learning.SuggestionEdit
import dev.kestrel.customization.learning.SuggestionEditing
import dev.kestrel.customization.memory.MemoryWriter
import dev.kestrel.customization.skills.SkillFolder
import dev.kestrel.customization.store.CandidateRef
import dev.kestrel.customization.store.CandidateReview
import dev.kestrel.customization.store.CandidateSummary
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemDetail
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.ItemSummary
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.RemovalSummary
import dev.kestrel.customization.store.StoreView
import dev.kestrel.customization.transfer.ExportPlan
import dev.kestrel.customization.transfer.ImportRead
import dev.kestrel.customization.transfer.ZipExport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException

/** The screen's tabs, in their order on the screen (spec 22.3.7). */
internal enum class CustomizationsTab {
    INSTRUCTIONS,
    MEMORY,
    SKILLS,
    REVIEW,
    ;

    companion object {
        /** The tab that lists an item of [kind] (plan 8F, Task 7). */
        fun of(kind: ItemKind): CustomizationsTab = when (kind) {
            ItemKind.INSTRUCTIONS -> INSTRUCTIONS
            ItemKind.MEMORY, ItemKind.FACTS -> MEMORY
            ItemKind.SKILL, ItemKind.ROUTINE, ItemKind.SKILL_FILE -> SKILLS
        }
    }
}

/** What the screen has open over its list: an item with its editor, a candidate's review, a skill folder, or a new file's editor. */
internal sealed interface OpenPart {
    class Item(val summary: ItemSummary, val detail: ItemDetail) : OpenPart {
        override fun toString(): String = "Item($summary)"
    }

    class Candidate(val review: CandidateReview) : OpenPart {
        override fun toString(): String = "Candidate($review)"
    }

    data object NewFile : OpenPart

    /** The skill folder [name] on the Skills tab (plan 8F), as the state's last read of the store shows it. */
    class Skill(val name: String) : OpenPart {
        override fun toString(): String = "Skill(${name.length} chars)"
    }
}

/**
 * The editor's text of a file that the owner has not saved yet: its [path] and [text], and the [privacy] that its save
 * commits by: [Privacy.PRIVATE] when the text came from the owner's route notes or memory through a suggestion's "Edit"
 * into a new file (Task 12's review I2 of plan 8E; plan 8H). toString prints only lengths and the privacy.
 */
internal data class Draft(val path: String, val text: String, val privacy: Privacy = Privacy.INHERIT) {
    override fun toString(): String = "Draft(text=${text.length} chars, privacy=$privacy)"
}

/**
 * Whose edit a [Draft] is: item [item]'s (null for a new file) against its approved revision [base] that the editor showed.
 * The new file's editor has one draft ([NEW]), which the list reaches through "New file"; a new memory file or a
 * suggestion's new app file never replaces its unsaved text (Task 12's review M1).
 */
internal data class DraftKey(val item: String?, val base: String?) {
    override fun toString(): String = "DraftKey(new=${item == null})"

    companion object {
        val NEW = DraftKey(null, null)
    }
}

/**
 * The target of an unsaved text on the Memory tab (plan 8E): the entry at [index] (its spot's index, `MemorySpot`) of item
 * [item] at its approved revision [base], a new entry of that item when [index] is null, or a new memory file's name when
 * [item] is null. Like
 * [DraftKey], it names no text, so that it may be kept anywhere; the text itself is only the model's.
 */
internal data class EntryKey(val item: String?, val base: String?, val index: Int?) {
    override fun toString(): String = "EntryKey(new=${index == null}, index=$index)"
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

/**
 * What a share offers (spec 22.3.8): its [plan], the [name] that its zip is named after, what the screen says when the
 * plan holds nothing ([nothing]), and its last words once its zip waits for the sheet ([done], null for none).
 */
internal class ShareOffer(val plan: ExportPlan, val name: String, val nothing: String, val done: String?) {
    override fun toString(): String = "ShareOffer($plan, done=${done != null})"
}

/**
 * One group of the review (spec 22.3.4): an import's pending candidates, or a drafted skill's (plan 8H, [drafted]), as the
 * list showed them.
 */
internal class ReviewGroup(val importId: String?, val title: String, val candidates: List<CandidateSummary>) {
    /** Whether the group is a drafted skill's (plan 8H, decision 15), which the owner drops with "Drop this draft". */
    val drafted: Boolean get() = candidates.firstOrNull()?.origin is Origin.Drafted

    override fun toString(): String = "ReviewGroup(candidates=${candidates.size}, drafted=$drafted)"
}

/**
 * One part of the Review tab (spec 22.3.7; plan 8H, Task 9), in the order that [CustomizationsState.review] gives: the
 * pending candidates' groups, the suggestions, the units that may be out of date, the stopped routines and the removals.
 */
internal sealed interface ReviewPart {
    class Candidates(val group: ReviewGroup) : ReviewPart {
        override fun toString(): String = "Candidates($group)"
    }

    /** The suggestions of every kind that wait, oldest first, which the tab lists as one list. */
    class Waiting(val suggestions: List<SuggestionRef>) : ReviewPart {
        override fun toString(): String = "Waiting(${suggestions.size})"
    }

    class Outdated(val unit: OutOfDate) : ReviewPart {
        override fun toString(): String = "Outdated($unit)"
    }

    class Stopped(val routine: StoppedRoutine) : ReviewPart {
        override fun toString(): String = "Stopped($routine)"
    }

    class Removed(val removal: RemovalSummary) : ReviewPart {
        override fun toString(): String = "Removed($removal)"
    }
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
    val shadowed: Set<Pair<String, Int>> = emptySet(),
    val suggestions: List<SuggestionRef> = emptyList(),
    val entryDrafts: Map<EntryKey, String> = emptyMap(),
    val skills: List<SkillFolder> = emptyList(),
    /** "Write to the folder…"'s dialog while it is open (plan 8F, Task 8). */
    val writing: WriteChoice? = null,
    /** The learning loop's "May be out of date", stopped routines and removals (plan 8H); null until the first read. */
    val learning: LearningView? = null,
    /** Whether "Suggest memories, instructions and skills" is on (plan 8H); null until the first read. */
    val suggesting: Boolean? = null,
    val autoRoutes: Boolean? = null,
    val learnedRoutes: List<LearnedRoute> = emptyList(),
    /** How the skill offers' drafts stand (plan 8H, review I2): "Drafting…" while one runs, and how it ended. */
    val offerDrafts: Map<String, OfferDraft> = emptyMap(),
) {
    /** What the Instructions tab lists: the instructions files alone, since memory and skills have tabs of their own (plans 8E and 8F). */
    val instructions: List<ItemSummary> get() = view?.items.orEmpty().filter { it.kind == ItemKind.INSTRUCTIONS }

    /**
     * What the Review tab lists below its switch, in its order (spec 22.3.7; plan 8H, Task 9): the pending candidates'
     * groups, the suggestions of every kind, oldest first, then "May be out of date", the stopped routines and the removals.
     */
    val review: List<ReviewPart>
        get() = groups.map(ReviewPart::Candidates) + listOfNotNull(suggestions.takeIf { it.isNotEmpty() }?.let(ReviewPart::Waiting)) +
            learning?.outOfDate.orEmpty().map(ReviewPart::Outdated) + learning?.stopped.orEmpty().map(ReviewPart::Stopped) +
            learning?.removals.orEmpty().map(ReviewPart::Removed)

    override fun toString(): String =
        "CustomizationsState(tab=$tab, items=${view?.items?.size}, groups=${groups.size}, open=${open?.javaClass?.simpleName}, " +
            "message=${message != null}, drafts=${drafts.size}, share=$share, folder=${folder.state}, " +
            "suggestions=${suggestions.size}, entryDrafts=${entryDrafts.size}, skills=${skills.size}, writing=$writing, " +
            "learning=$learning, suggesting=$suggesting)"
}

/**
 * The Customizations screen's logic (spec 22.3.4, 22.3.7 and 22.3.8; plan 8C), without Android; the folder's state,
 * holdings and unused files come from [folder] (plan 8D). Every change goes to
 * [store] with what the screen showed (a candidate's ref, an item's approved revision), so that the store's compare and
 * set decides; after each one the screen reads the store again. An approval that the store refused shows the candidate
 * again, against the item's approved revision now. The editor's unsaved text is kept per file and revision ([drafts]),
 * so that going back to the list loses no edit; a draft goes when it is saved, or once its revision is no longer the
 * approved one. The transfers' Android parts are the callers' ([export], [share]); the share's zips that wait are
 * [shares]', and the one share that waits for its sheet is the state's [CustomizationsState.share]. The Memory tab's
 * changes go through the memory's writer as the owner's own revisions, with no question, and the suggestions through
 * [desk] (plan 8E); the Skills tab's are [skills]', and "Write to the folder…" is [writeToFolder] (plan 8F); the Review tab's
 * learning, its switch ([switch]) and a skill offer's draft ([drafting]) are [learning]'s (plan 8H); each
 * approved change tells [folder]. Every action runs through [guarded], which logs a failure to [log] and says it.
 */
internal class CustomizationsModel(
    private val store: CustomizationStore,
    private val desk: SuggestionDesk,
    drafting: SkillDrafter,
    switch: LearningSwitch,
    private val shares: ShareCache,
    private val log: CustomizationsLog,
    private val folder: CustomizationsFolder,
    handoff: ComposerHandoff,
) {
    private val writer = MemoryWriter(store)
    private val suggestionEdits = Mutex()
    private val mutable = MutableStateFlow(CustomizationsState())
    val state: StateFlow<CustomizationsState> = mutable.asStateFlow()

    // What the Skills tab's part, "Write to the folder…" and the Review tab's learning may do on this screen: its state, a
    // read of the store, an item's editor, and a share by the screen's one way.
    private val host = object : SkillsHost, WriteHost, LearningHost {
        override val state: CustomizationsState get() = mutable.value

        override fun update(change: (CustomizationsState) -> CustomizationsState) = mutable.update(change)

        override suspend fun refresh() = this@CustomizationsModel.refresh()

        override suspend fun openItem(id: String) = this@CustomizationsModel.openItem(id)

        override suspend fun share(gone: String, address: suspend (File) -> String?, prepare: suspend () -> ShareOffer?) = offer(gone, address, prepare)

        override fun plainCopiesLeft(path: String, notice: (String) -> String) = plainCopyLeft(path, notice)
    }

    /** The Skills tab's actions (spec 22.3.7 and 22.3.8; plan 8F, Task 7), over this screen's state. */
    val skills = SkillsPart(store, folder, handoff, host)

    /** "Write to the folder…" (spec 22.5.6; plan 8F, Task 8), over this screen's state. */
    val writeToFolder = WriteToFolderPart(store, folder, host)

    /** The Review tab's learning and its switch (spec 22.3.7 and 22.8; plan 8H, Task 9), over this screen's state. */
    val learning = LearningPart(store, folder, switch, drafting, skills, host)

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
        val shadowed = MemoryKeys.shadowed(store.memory())
        val suggestions = desk.pending()
        val status = folder.status()
        val folders = store.skills.folders()
        val learned = learning.read()
        mutable.update { state ->
            state.copy(
                view = view,
                skills = folders,
                groups = groups(view),
                drafts = state.drafts.filterKeys { key -> key.item == null || view.items.any { it.id == key.item && it.approved == key.base } },
                entryDrafts = state.entryDrafts.filterKeys { key -> key.item == null || view.items.any { it.id == key.item && it.approved == key.base } },
                folder = status,
                shadowed = shadowed,
                suggestions = suggestions,
                learning = learned.view,
                suggesting = learned.suggesting,
                autoRoutes = learned.autoRoutes,
                learnedRoutes = learned.routes,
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
        // The file opens on its kind's tab, so that Back returns to the list that holds it: a skill's on the Skills tab.
        mutable.update { it.copy(tab = item?.let { found -> CustomizationsTab.of(found.kind) } ?: CustomizationsTab.INSTRUCTIONS, open = null) }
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

    /** The editor's save of [edit], by its draft's privacy (Task 12's review I2 of plan 8E). */
    suspend fun save(edit: OwnEdit) {
        val left = pathOf(edit.item)
        val privacy = mutable.value.drafts[DraftKey(edit.item, edit.base)]?.privacy ?: Privacy.INHERIT
        changed(store.save(edit, privacy)) { done ->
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

    /** A share of item [item] (spec 22.3.8): its zip, named after the file, by the screen's one way of a share ([offer]). */
    suspend fun share(item: String, address: suspend (File) -> String?) = offer(CustomizationTexts.CHANGED, address) {
        store.approvedFile(item)?.let { file ->
            val name = (Layout.check(file.path) as? PathCheck.Instructions)?.name ?: "instructions"
            ShareOffer(ZipExport.plan(listOf(file)), name, CustomizationTexts.NOTHING_TO_SHARE, done = null)
        }
    }

    /**
     * The screen's one way of a share (spec 22.3.8): [prepare]'s plan as a zip in [shares], and its [address] for the share
     * sheet, which waits as [PendingShare.Ready] until the screen opens the sheet ([openShare]); the screen then says the
     * offer's last words. While a share waits, another does nothing, so that one sheet's return never deletes a zip that
     * another sheet still offers. [prepare] gives null when what was to be shared is gone, and the screen says [gone];
     * [address] is null when the zip has none, which ends the share.
     */
    private suspend fun offer(gone: String, address: suspend (File) -> String?, prepare: suspend () -> ShareOffer?) {
        if (!changeShare(null, PendingShare.Preparing)) return
        try {
            val offer = prepare() ?: run {
                refresh()
                close()
                say(gone)
                return
            }
            if (offer.plan.included.isEmpty()) {
                say(offer.nothing)
                return
            }
            val zip = try {
                shares.write(offer.plan, offer.name)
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
            offer.done?.let(::say)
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

    /**
     * The Memory tab's unsaved [text] for [key], or none when [text] is null (review round 2): kept in the model, which
     * outlives the tab and a rotation, and never in the saved state's Bundle, which Android writes outside Kestrel's
     * encrypted store.
     */
    fun draftEntry(key: EntryKey, text: String?) = mutable.update {
        it.copy(entryDrafts = if (text == null) it.entryDrafts - key else it.entryDrafts + (key to text))
    }

    /**
     * The Memory tab's new entry [text] in the memory file at [path] (spec 22.3.7), whatever name the layout accepts there
     * (Task 12's review I1): the owner's own revision, by the writer's checks.
     */
    suspend fun addEntry(path: String, text: String, draft: EntryKey? = null) = memoryChanged(MemoryChange.Edited(text, path, null), draft)

    /** The Memory tab's edit of the entry at [spot] into [text], only while its item's revision is the spot's (Task 12's review M2). */
    suspend fun changeEntry(spot: MemorySpot, text: String, draft: EntryKey? = null) = memoryChanged(MemoryChange.Edited(text, spot.path, spot), draft)

    /** The Memory tab's deletion of the entry at [spot], only while its item's revision is the spot's (Task 12's review M2). */
    suspend fun removeEntry(spot: MemorySpot) = memoryChanged(MemoryChange.Deleted(spot), null)

    /**
     * A new memory file `memory/<name>.md` in Kestrel's editor; the name's draft goes. When the new file's editor holds
     * unsaved text, that text stays, the editor opens on it, and the screen says so (Task 12's review M1).
     */
    fun newMemoryFile(name: String) = mutable.update {
        if (it.drafts[DraftKey.NEW].unsaved()) return@update it.copy(open = OpenPart.NewFile, message = CustomizationTexts.UNSAVED_NEW_FILE)
        it.copy(
            open = OpenPart.NewFile,
            drafts = it.drafts + (DraftKey.NEW to Draft(Layout.memoryFile(name), "")),
            entryDrafts = it.entryDrafts - EntryKey(null, null, null),
        )
    }

    /** "Accept" on a suggestion (spec 22.8.1). */
    suspend fun accept(id: String) {
        val outcome = desk.answer(id, SuggestionAnswer.ACCEPT)
        if (outcome is SuggestionOutcome.Accepted) folder.changed()
        refresh()
        if (outcome !is SuggestionOutcome.Accepted) say(CustomizationTexts.SUGGESTION_GONE)
    }

    /**
     * How the skill offers' drafts stand now, as the app's one flight of each draft says (plan 8H, review I2): the Review tab
     * shows "Drafting…" while one runs, and a draft that ended since, also one that a screen left meanwhile asked for, makes
     * the screen read the store again, so that its group or its offer shows.
     */
    suspend fun offerDrafts(drafts: Map<String, OfferDraft>) {
        val before = mutable.value.offerDrafts
        mutable.update { it.copy(offerDrafts = drafts) }
        if (drafts.any { (offer, draft) -> draft != OfferDraft.DRAFTING && before[offer] != draft }) refresh()
    }

    /** "Reject" on a suggestion: never suggested again (spec 22.8.1). */
    suspend fun reject(id: String) {
        desk.answer(id, SuggestionAnswer.REJECT)
        refresh()
    }

    /**
     * "Edit" on a suggestion (spec 22.8.1): the suggestion goes, and Kestrel's editor opens its file with its line, unsaved,
     * by the privacy that its Accept would give (Task 12's review I2): a route's app file, or a memory entry's new entry of
     * `memory/owner.md` on the Memory tab, in the new file's editor while that file does not exist (plan 8H). Unsaved text
     * of that file stays, with the line added to it; while the new file's editor holds another file's unsaved text, or the
     * memory file's new entry holds another entry that the owner typed, the suggestion waits, the editor opens on that
     * text, and the screen says so (Task 12's review M1). One edit of a suggestion runs at a time ([suggestionEdits]), and
     * the editor's check and its draft's write are one step of the state inside the desk's transaction ([joined]), so that
     * two quick taps for two apps never put one app's line into the other's draft (plan 8E's final fix round).
     */
    suspend fun editSuggestion(id: String) = suggestionEdits.withLock {
        when (val editing = desk.edit(id, ::joined)) {
            is SuggestionEditing.Taken -> {
                refresh()
                val edit = editing.edit
                val item = edit.item
                when {
                    edit.entry() -> mutable.update { it.copy(tab = CustomizationsTab.MEMORY, open = null) }
                    item == null -> mutable.update { it.copy(tab = it.tabOf(edit), open = OpenPart.NewFile) }
                    else -> openItem(item)
                }
            }
            is SuggestionEditing.Waits -> {
                refresh()
                val open = if (editing.edit.entry()) null else OpenPart.NewFile
                mutable.update { it.copy(tab = it.tabOf(editing.edit), open = open, message = CustomizationTexts.SUGGESTION_WAITS) }
            }
            SuggestionEditing.Gone -> {
                refresh()
                say(CustomizationTexts.SUGGESTION_GONE)
            }
        }
    }

    // Adds [edit]'s line to the draft that its editor holds when that editor can take it, judged on the state that the same
    // atomic update writes; whether it did.
    private fun joined(edit: SuggestionEdit): Boolean {
        var took = false
        mutable.update { state ->
            val next = if (edit is SuggestionEdit.Memory && edit.entry()) withEntry(state, edit) else withFile(state, edit)
            took = next != null
            next ?: state
        }
        return took
    }

    // [edit]'s file with its line as the draft of that file, or null when the editor cannot take it ([takes]).
    private fun withFile(state: CustomizationsState, edit: SuggestionEdit): CustomizationsState? {
        val key = DraftKey(edit.item, edit.base)
        val current = state.drafts[key]
        if (!takes(current, edit)) return null
        val unsaved = current?.takeIf { it.unsaved() }
        val draft = unsaved?.copy(text = edit.onto(unsaved.text), privacy = stricter(unsaved.privacy, edit.privacy)) ?: Draft(edit.path, edit.text, edit.privacy)
        return state.copy(drafts = state.drafts + (key to draft))
    }

    // A memory entry's line as the Memory tab's new entry of its existing file, which the owner's save adds as his own
    // entry (plan 8H); null when he typed another entry there, which the line never replaces.
    private fun withEntry(state: CustomizationsState, edit: SuggestionEdit.Memory): CustomizationsState? {
        val key = EntryKey(edit.item, edit.base, null)
        val typed = state.entryDrafts[key]
        if (!typed.isNullOrBlank() && typed != edit.line) return null
        return state.copy(entryDrafts = state.entryDrafts + (key to edit.line))
    }

    // Whether the editor can take [edit] beside its [unsaved] draft at the same key: a draft of an item is that file's,
    // and so is a new file's draft at the same path; a new file's draft of another path is not.
    private fun takes(unsaved: Draft?, edit: SuggestionEdit): Boolean = !unsaved.unsaved() || edit.item != null || unsaved?.path == edit.path

    // Whether [this] goes to the Memory tab's new entry of an existing memory file, rather than to a file's editor.
    private fun SuggestionEdit.entry(): Boolean = this is SuggestionEdit.Memory && item != null

    // The tab under a suggestion's editor: a memory entry's is the Memory tab (plan 8H); a route's editor opens over the tab
    // that the owner is on.
    private fun CustomizationsState.tabOf(edit: SuggestionEdit): CustomizationsTab = when (edit) {
        is SuggestionEdit.Memory -> CustomizationsTab.MEMORY
        is SuggestionEdit.Route -> tab
    }
    private fun stricter(one: Privacy, other: Privacy): Privacy = if (one == Privacy.PRIVATE || other == Privacy.PRIVATE) Privacy.PRIVATE else Privacy.INHERIT

    // Whether a draft holds text that the owner has not saved: only a blank draft may be replaced.
    private fun Draft?.unsaved(): Boolean = this != null && text.isNotBlank()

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

    // The owner's change of the memory on the Memory tab: checked by the writer, written as his own revision, no question.
    // Its draft goes only when the change is written; a refusal keeps it, so that the owner can correct it.
    private suspend fun memoryChanged(change: MemoryChange, draft: EntryKey?) {
        val message = writer.ownChange(change)
        if (message == null) folder.changed()
        if (message == null && draft != null) draftEntry(draft, null)
        refresh()
        mutable.update { it.copy(tab = CustomizationsTab.MEMORY, message = message) }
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

/**
 * The owner's own [change] of the memory on the Customizations screen (spec 22.3.7; plans 8E and 8H): checked by the
 * writer and written as his revision, with no question; null when it was written, else what the screen says. A revision
 * that changed since the screen showed it says the screen's one sentence for that, [CustomizationTexts.CHANGED], on the
 * Memory tab and the Review tab alike.
 */
internal suspend fun MemoryWriter.ownChange(change: MemoryChange): String? = when (val check = check(change)) {
    is MemoryCheck.Refused -> if (check.reason == MemoryRefusal.CHANGED) CustomizationTexts.CHANGED else CustomizationTexts.memoryRefused(check.reason)
    is MemoryCheck.Ready -> when (apply(check, MemoryAuthor.OWNER)) {
        is MemoryWrite.Done -> null
        MemoryWrite.Changed -> CustomizationTexts.CHANGED
        is MemoryWrite.Refused -> CustomizationTexts.FAILED
    }
}
