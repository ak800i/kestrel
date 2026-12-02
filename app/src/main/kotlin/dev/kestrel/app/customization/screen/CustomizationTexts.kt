package dev.kestrel.app.customization.screen

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.app.customization.transfer.PickReader
import dev.kestrel.customization.format.FrontMatterProblem
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.format.NotUsedReason
import dev.kestrel.customization.format.PathRefusal
import dev.kestrel.customization.format.TextRefusal
import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.review.Notice
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.ItemSummary
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.StageResult
import dev.kestrel.customization.transfer.ExportPlan
import dev.kestrel.customization.transfer.ImportProblem
import dev.kestrel.customization.transfer.ImportRead
import dev.kestrel.customization.transfer.LeftOutReason

/**
 * Every sentence that the Customizations screen composes (spec 22.3.3, 22.3.4, 22.3.7 and 22.3.8; plan 8C). The fixed
 * labels of its buttons and tabs are string resources.
 */
internal object CustomizationTexts {
    const val CHANGED = "This file changed while you looked at it. Review it again."
    const val REFERENCE_CHANGED = "This file changed after that command used it. This is its text now."
    const val REFERENCE_GONE = "That file is no longer in your customizations."
    const val DOES_NOT_FIT = "The always-on instructions would no longer fit in a request. Make them shorter first."
    const val PATH_TAKEN = "Another file has this name already."
    const val BAD_PATH = "An instructions file is instructions/<name>.instructions.md, or instructions/kestrel-instructions.md."
    const val EXPORT_FAILED = "The export failed, so Kestrel emptied the file."
    const val SHARE_FAILED = "Kestrel could not prepare the share."
    const val NOTHING_TO_SHARE = "Kestrel keeps this file only in its encrypted store, so it cannot be shared."
    const val DELETED_ALL = "Kestrel deleted all customizations."
    const val DELETE_ALL_QUESTION = "Delete every instructions file, every file that waits for your review and every ignored version? This " +
        "cannot be undone. The aliases, facts, route notes and routines stay: \"Delete all memory\" on the settings' Memory page deletes them."
    const val NOTICED = "Kestrel noticed:"
    const val BASE_OUTDATED = "The file that this one was compared with at the import has changed since. The changes below are against the file in use now."
    const val RENAMED = "You renamed this file after the import."
    const val PRIVATE = "Kept only in Kestrel's encrypted store."
    const val NOT_TEXT = "This file is no text that Kestrel can show."
    const val NEW_FILE = "A new file."
    const val FAILED = "Kestrel could not finish this. Try again."
    private const val STORE_ONLY = "Kestrel will keep it only in its encrypted store."

    fun change(result: ChangeResult): String? = when (result) {
        is ChangeResult.Done -> null
        is ChangeResult.Deleted -> null
        ChangeResult.Changed -> CHANGED
        ChangeResult.DoesNotFit -> DOES_NOT_FIT
        ChangeResult.PathTaken -> PATH_TAKEN
        ChangeResult.BadPath -> BAD_PATH
    }

    fun gate(result: GateResult): String = when (result) {
        GateResult.Passes -> "Kestrel found no secret in it, so an export or a share may hold it."
        GateResult.NotText -> "This file is no text. $STORE_ONLY"
        GateResult.Placeholder -> "This file holds a placeholder such as [OTP_1]. $STORE_ONLY"
        GateResult.Undecodable -> "This file's front matter cannot be read, so Kestrel cannot tell what another app would read in it. $STORE_ONLY"
        is GateResult.Secret -> "This file holds what looks like ${result.secret?.spoken ?: "a secret"}. $STORE_ONLY"
    }

    fun notice(notice: Notice): String = when (notice) {
        is Notice.Gate -> gate(notice.result)
        is Notice.Links -> count(notice.count, "web address", "web addresses")
        is Notice.Phones -> count(notice.count, "phone number", "phone numbers")
        is Notice.Mail -> count(notice.count, "e-mail address", "e-mail addresses")
        is Notice.ActionWords -> "Words that ask for an action: ${notice.words.joinToString(", ")}"
        is Notice.OwnerLines -> count(notice.count, "line", "lines") + " that start like Kestrel's own lines, such as \"The owner said:\""
        is Notice.Escapes -> count(notice.count, "escaped character", "escaped characters") + " in the front matter's values"
        is Notice.Datamarks -> count(notice.count, "datamarking mark (ˆ)", "datamarking marks (ˆ)") + ", which only Kestrel writes"
    }

    /** A file's title on the list: its name when Kestrel reads it, else its file name. */
    fun title(item: ItemSummary): String = (item.read as? InstructionsRead.Used)?.name ?: item.path.substringAfterLast('/')

    /** How Kestrel uses a file (spec 22.5.3), or why it does not. */
    fun use(read: InstructionsRead?): String = when (read) {
        is InstructionsRead.Used -> applies(read.applies)
        is InstructionsRead.NotUsed -> "Not used: " + notUsed(read.reason)
        null -> "Kestrel cannot read this file."
    }

    fun applies(applies: Applies): String = when (applies) {
        Applies.Always -> "Always on"
        Applies.OnDemand -> "When Kestrel needs it, by its description"
        is Applies.Scoped -> "Only " + applies.scopes.joinToString("; ") { scope ->
            when (scope) {
                is GuidanceScope.App -> "in the app ${scope.pattern}"
                is GuidanceScope.Task -> "for ${scope.scope.wire} tasks"
                is GuidanceScope.Contact -> "with ${scope.name}"
            }
        }
    }

    fun notUsed(reason: NotUsedReason): String = when (reason) {
        is NotUsedReason.Text -> when (reason.refusal) {
            TextRefusal.NOT_UTF8 -> "it is no UTF-8 text"
            TextRefusal.NUL -> "it holds a NUL character"
        }
        is NotUsedReason.FrontMatter -> "its front matter" + (reason.line?.let { " on line $it" } ?: "") + ": " + frontMatter(reason.problem)
        is NotUsedReason.Field -> "its field ${reason.name} is no text, or too long"
        is NotUsedReason.MultiLine -> "its field ${reason.name} has more than one line"
        is NotUsedReason.Scope -> "Kestrel cannot read the scope \"${reason.scope}\" of applyTo"
        NotUsedReason.NoScope -> "it has neither applyTo nor a description"
        is NotUsedReason.Path -> when (reason.refusal) {
            PathRefusal.UNSAFE -> "its path is not safe"
            PathRefusal.HIDDEN -> "its path holds a hidden name"
            PathRefusal.TOO_DEEP -> "it is more than four folders deep"
            PathRefusal.NOT_INSTRUCTIONS -> "its name does not end in .instructions.md"
            PathRefusal.OTHER_DOMAIN -> "Kestrel reads only instructions files in this version"
            PathRefusal.PUBLISHED_COPY -> "it is a copy that Kestrel published beside a file"
        }
    }

    private fun frontMatter(problem: FrontMatterProblem): String = when (problem) {
        FrontMatterProblem.NOT_CLOSED -> "it has no closing line ---"
        FrontMatterProblem.TOO_LARGE -> "it is larger than 16 KB"
        FrontMatterProblem.SYNTAX -> "it is no valid YAML"
        FrontMatterProblem.DUPLICATE_KEY -> "a key appears twice"
        FrontMatterProblem.ANCHOR -> "it uses an anchor or an alias"
        FrontMatterProblem.TAG -> "it uses a tag"
        FrontMatterProblem.TOO_DEEP -> "it nests more than two levels"
        FrontMatterProblem.NOT_A_MAP -> "it is no list of keys and values"
        FrontMatterProblem.KEY -> "a key is no text"
    }

    /** A group of the review (spec 22.3.4): one per import, by the name of the pick. */
    fun group(origin: Origin, count: Int): String = when (origin) {
        is Origin.Import -> "Imported from ${origin.name}, ${files(count)}"
        Origin.Folder -> "Changed in the folder, ${files(count)}"
        Origin.Kestrel, Origin.OwnerEditor -> "Other, ${files(count)}"
    }

    fun leftOut(reason: LeftOutReason): String = when (reason) {
        LeftOutReason.UNSAFE -> "a path that could leave the import"
        LeftOutReason.LINK -> "a symbolic link"
        LeftOutReason.HIDDEN -> "a hidden file"
        LeftOutReason.TOO_DEEP -> "more than four folders deep"
        LeftOutReason.NOT_INSTRUCTIONS -> "no instructions file"
        LeftOutReason.OTHER_DOMAIN -> "Kestrel reads only instructions files in this version"
        LeftOutReason.PUBLISHED_COPY -> "a copy that Kestrel published beside a file"
        LeftOutReason.UNSUPPORTED -> "packed in a way that Kestrel does not unpack"
        LeftOutReason.TOO_LARGE -> "larger than 64 KB"
        LeftOutReason.TOO_MANY -> "more than 200 files"
        LeftOutReason.OVER_TOTAL -> "more than 4 MB in all"
        LeftOutReason.UNREADABLE -> "it could not be read"
    }

    /** An import's last words (spec 22.3.8): what it staged and skipped, and each file that it left out with its reason. */
    fun imported(read: ImportRead, staged: StageResult?, cut: Boolean): String {
        when (read.problem) {
            ImportProblem.NOT_A_ZIP -> return "This is no zip file, so Kestrel imported nothing."
            ImportProblem.TOO_LARGE -> return "This zip is larger than Kestrel imports, so Kestrel imported nothing."
            ImportProblem.UNREADABLE -> return "Kestrel could not read what you picked, so it imported nothing."
            null -> Unit
        }
        val start = when (staged) {
            null -> "Kestrel found no instructions file to import."
            else -> "Import ${staged.number}: ${files(staged.staged.size)} ${if (staged.staged.size == 1) "waits" else "wait"} for your review." +
                if (staged.skipped.isEmpty()) "" else " Kestrel skipped ${files(staged.skipped.size)} that it has already."
        }
        val left = if (read.leftOut.isEmpty()) "" else " Not imported: " + read.leftOut.joinToString("; ") { "${it.path} (${leftOut(it.reason)})" } + "."
        val stopped = if (cut) " Kestrel stopped listing the folder after ${PickReader.MAX_LISTED} files." else ""
        return start + left + stopped
    }

    /** An export's last words (spec 22.3.3): how many files it holds, and each one that it left out. */
    fun exported(plan: ExportPlan): String = "Exported ${files(plan.included.size)}." +
        if (plan.leftOut.isEmpty()) "" else " Left out, because Kestrel keeps them only in its encrypted store: ${plan.leftOut.joinToString(", ") { it.path }}."

    /** "Approve all"'s last words (spec 22.3.4). */
    fun approvedAll(results: List<ChangeResult>): String {
        val done = results.count { it is ChangeResult.Done }
        val rest = results.size - done
        return "Approved ${files(done)}." + when (rest) {
            0 -> ""
            1 -> " 1 file changed or no longer fits; review it on its own."
            else -> " $rest files changed or no longer fit; review them one by one."
        }
    }

    fun unreadable(count: Int): String = "Kestrel could not read ${count(count, "stored row", "stored rows")}, and leaves it out."

    fun deleteQuestion(title: String): String = "Delete $title? Kestrel stops using it at once."

    private fun files(count: Int) = count(count, "file", "files")

    private fun count(count: Int, one: String, many: String) = if (count == 1) "1 $one" else "$count $many"
}
