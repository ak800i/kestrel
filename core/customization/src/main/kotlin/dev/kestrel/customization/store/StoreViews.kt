package dev.kestrel.customization.store

import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.review.DiffLine
import dev.kestrel.customization.review.Notice

/** What the Customizations screen lists (spec 22.3.7): the active items, the pending candidates, and how many rows it could not read. */
data class StoreView(val items: List<ItemSummary>, val pending: List<CandidateSummary>, val unreadable: Int)

/** An active item with its approved revision: its [kind], how Kestrel reads it ([read]), [private] that it never leaves the store. */
data class ItemSummary(
    val id: String,
    val kind: ItemKind,
    val path: String,
    val approved: String?,
    val private: Boolean,
    val read: ItemRead?,
    val canUndo: Boolean,
    val changedMillis: Long,
) {
    override fun toString(): String = "ItemSummary(private=$private, read=$read, canUndo=$canUndo)"
}

/**
 * A pending candidate, as the review lists it, grouped by its origin (spec 22.3.4), with the [fingerprint] and the
 * [base] that it was staged against. "Approve all" sends its [ref]: a candidate whose base is no longer the approved
 * revision then fails its compare and set, and needs a review of its own against the new base.
 */
data class CandidateSummary(
    val id: String,
    val item: String?,
    val path: String,
    val origin: Origin,
    val importId: String?,
    val gate: GateResult,
    val createdMillis: Long,
    val fingerprint: String,
    val base: String?,
    val kind: CandidateKind = CandidateKind.CHANGE,
    val source: String? = null,
) {
    val ref: CandidateRef get() = CandidateRef(id, path, fingerprint, base)

    override fun toString(): String = "CandidateSummary(origin=$origin, gate=$gate, kind=$kind, new=${item == null})"
}

/** An item's approved and previous revisions, and its approved text when it is text, for the screen and the editor. */
class ItemDetail(val item: Item, val approved: Revision?, val previous: Revision?, val text: String?) {
    override fun toString(): String = "ItemDetail($item, text=${text?.length})"
}

/**
 * What the review shows of one candidate (spec 22.3.4): the candidate's stored bytes as text (null when they are none),
 * its base as the item's approved revision now, whether that differs from the base that it was staged against
 * ([baseOutdated]), the line diff against it, what Kestrel noticed, how Kestrel would use it, whether an always-on file
 * would fit ([fits]), and the [ref] that "Approve" sends back. [path] is where an approval puts it: its item's path now,
 * which differs from the path that it was staged at ([CandidateSummary.path]) when the owner renamed the item meanwhile,
 * or that path for a new file; [read] and [fits] are at [path].
 */
class CandidateReview(
    val candidate: CandidateSummary,
    val path: String,
    val text: String?,
    val baseText: String?,
    val baseOutdated: Boolean,
    val diff: List<DiffLine>,
    val notices: List<Notice>,
    val read: ItemRead?,
    val fits: Boolean,
    val ref: CandidateRef,
) {
    override fun toString(): String = "CandidateReview($candidate, diff=${diff.size}, notices=${notices.size}, fits=$fits)"
}

/**
 * What the screen showed, which an approval and an "Ignore this version" compare with the store (spec 22.3.4): the
 * candidate's [id], the [path] that it was staged at, its [fingerprint], and the approved revision that it showed as its
 * [base].
 */
data class CandidateRef(val id: String, val path: String, val fingerprint: String, val base: String?) {
    override fun toString(): String = "CandidateRef(base=${base != null})"
}

/** The owner's edit in Kestrel's editor: an item's new text at [path], against the approved revision [base] that it showed. */
data class OwnEdit(val item: String?, val path: String, val text: String, val base: String?) {
    override fun toString(): String = "OwnEdit(new=${item == null}, text=${text.length} chars)"
}

/** A file to stage, as an import read it. toString prints only its size. */
class StagedFile(val path: String, val bytes: ByteArray) {
    override fun toString(): String = "StagedFile(${bytes.size} bytes)"
}

/** Why an import's file was not staged: its bytes are the approved revision's, a pending candidate's, or an ignored version's. */
enum class SkipReason { APPROVED, PENDING, IGNORED }

data class SkippedFile(val path: String, val reason: SkipReason) {
    override fun toString(): String = "SkippedFile($reason)"
}

/** An import's staging: its id and number, the paths that it staged, in order, and those that it skipped. */
data class StageResult(val importId: String, val number: Int, val staged: List<String>, val skipped: List<SkippedFile>) {
    override fun toString(): String = "StageResult(number=$number, staged=${staged.size}, skipped=${skipped.size})"
}

/**
 * An approved revision for an export or a share: its path, bytes, the write gate's result and whether the revision is
 * [private]. Only [checked] makes one, by running the gate on its bytes, so that nothing outside the gate can call a file
 * exportable (spec 22.3.3): it [passes] only when the gate passes it and the revision is not private; the last screen of
 * a share names, for each file that it left out, which of the two kept it back (plan 8F).
 */
class ApprovedFile private constructor(
    val item: String,
    val path: String,
    val bytes: ByteArray,
    val gate: GateResult,
    val private: Boolean,
) {
    val passes: Boolean get() = gate.passes && !private

    override fun toString(): String = "ApprovedFile(${bytes.size} bytes, passes=$passes)"

    companion object {
        fun checked(gate: WriteGate, item: String, path: String, bytes: ByteArray, private: Boolean): ApprovedFile =
            ApprovedFile(item, path, bytes, gate.check(path, bytes), private)
    }
}

/** The result of a change of what is approved (spec 22.3.4). */
sealed interface ChangeResult {
    /** Item [item]'s approved revision is now [revision]. */
    data class Done(val item: String, val revision: String) : ChangeResult

    /** A deletion in the folder was approved (plan 8D): item [item] is deleted in the store. */
    data class Deleted(val item: String) : ChangeResult

    /** What the screen showed no longer holds: "This file changed while you looked at it. Review it again." */
    data object Changed : ChangeResult

    /** An always-on file that would not fit (spec 22.5.1). */
    data object DoesNotFit : ChangeResult

    /** The path that the change would give its item belongs to another active item already. */
    data object PathTaken : ChangeResult

    /** The path that the change would give its item makes another kind of item (plan 8E): an item keeps its kind. */
    data object KindChanged : ChangeResult

    /** A path that is no instructions file's. */
    data object BadPath : ChangeResult

    /**
     * A drafted routine that an approved routine overlaps by now, by its name or a phrasing (plan 8H, "Changes to the design"
     * 15): "A routine with this name or these phrasings exists now."
     */
    data object Overlaps : ChangeResult
}

/** What a scan's staging did (plan 8D): how many findings became candidates, and how many needed nothing. */
data class FolderStaged(val staged: Int, val skipped: Int)
