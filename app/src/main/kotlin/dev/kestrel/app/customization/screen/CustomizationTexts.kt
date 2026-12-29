package dev.kestrel.app.customization.screen

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.MemoryRefusal
import dev.kestrel.app.customization.transfer.PickReader
import dev.kestrel.customization.folder.Choice
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.FolderStatus
import dev.kestrel.customization.folder.GrantCheck
import dev.kestrel.customization.folder.Holding
import dev.kestrel.customization.folder.NotUsedKind
import dev.kestrel.customization.format.FrontMatterProblem
import dev.kestrel.customization.format.InstructionsRead
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.NotUsedReason
import dev.kestrel.customization.format.PathRefusal
import dev.kestrel.customization.format.RoutineProblem
import dev.kestrel.customization.format.RoutineRead
import dev.kestrel.customization.format.SkillHead
import dev.kestrel.customization.format.SkillRead
import dev.kestrel.customization.format.TextRefusal
import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.memory.FactsRead
import dev.kestrel.customization.memory.MemoryRead
import dev.kestrel.customization.memory.StayReason
import dev.kestrel.customization.memory.StayingEntry
import dev.kestrel.customization.review.Notice
import dev.kestrel.customization.skills.FileState
import dev.kestrel.customization.skills.SkillFolder
import dev.kestrel.customization.skills.SkillFolderFile
import dev.kestrel.customization.store.ApprovedFile
import dev.kestrel.customization.store.CandidateKind
import dev.kestrel.customization.store.CandidateSummary
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.ItemRead
import dev.kestrel.customization.store.ItemSummary
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.Publishable
import dev.kestrel.customization.store.StageResult
import dev.kestrel.customization.store.Stays
import dev.kestrel.customization.transfer.ExportPlan
import dev.kestrel.customization.transfer.ImportProblem
import dev.kestrel.customization.transfer.ImportRead
import dev.kestrel.customization.transfer.LeftOutReason

/**
 * Every sentence that the Customizations screen composes (spec 22.3.3, 22.3.4, 22.3.7, 22.3.8 and 22.4; plans 8C and 8D). The
 * fixed labels of its buttons and tabs are string resources.
 */
internal object CustomizationTexts {
    const val CHANGED = "This file changed while you looked at it. Review it again."
    const val REFERENCE_CHANGED = "This file changed after that command used it. This is its text now."
    const val REFERENCE_GONE = "That file is no longer in your customizations."
    const val DOES_NOT_FIT = "The instructions for every task would get too long. Make them shorter first."
    const val PATH_TAKEN = "Another file has this name already."

    /** A drafted routine that an approved routine overlaps by now (plan 8H, "Changes to the design" 15). */
    const val OVERLAPS = "A routine with this name or these phrasings exists now."
    const val KIND_CHANGED = "A file keeps its kind: instructions, for example, can't become memory or a part of a skill. Make a new file instead."
    const val BAD_PATH = "An instructions file is instructions/<name>.instructions.md, or instructions/kestrel-instructions.md."
    const val EXPORT_FAILED = "The export failed, so Kestrel emptied the file."
    const val SHARE_FAILED = "Kestrel could not prepare the share."
    const val NOTHING_TO_SHARE = "Kestrel keeps this file only in its encrypted store, so it cannot be shared."
    const val DELETE_ALL_QUESTION = "Delete every instructions file, every memory file, every skill and routine, the facts saved before 1.2.0, " +
        "the routes that Kestrel learned and its suggestions, the counts of finished tasks, every file that waits for your review " +
        "and every ignored version? This cannot be undone. The files in your folder stay."
    const val NOTICED = "Kestrel noticed:"
    const val BASE_OUTDATED = "The file that this one was compared with at the import has changed since. The changes below are against the file in use now."
    const val RENAMED = "You renamed this file after the import."
    const val PRIVATE = "Kept only in Kestrel's encrypted store."
    const val NOT_TEXT = "This file is no text that Kestrel can show."
    const val NEW_FILE = "A new file."
    const val FAILED = "Kestrel could not finish this. Try again."
    const val DELETED_IN_FOLDER = "Deleted in the folder"
    const val INCOMPLETE_COPY = "An incomplete copy that Kestrel was writing; delete it in your file manager"
    const val FILES_STAY = "The files in your folder stay. Delete them in your file manager if you want them gone."
    const val DELETED_ALL = "Kestrel deleted all customizations. $FILES_STAY"
    const val DELETE_ALL_FAILED = "Kestrel could not delete all customizations. Try again."
    const val NO_FOLDER = "Kestrel has no folder yet."
    const val NO_FOLDER_WHY = "Kestrel keeps your customizations only in its encrypted store. Choose a folder to see and edit them as files."
    const val CHOOSE_HOW = "Open Documents, make a folder called Kestrel with 'New folder' if it isn't there, open it, and tap 'Use this folder' and 'Allow'."
    const val READABLE = "Other apps that can read your files, such as a sync app, and a computer over USB can read this folder. Kestrel never writes a secret there."
    const val SYNC_APP = "If you choose a folder that a sync app keeps, that app copies the files off the phone by its own rules, not Kestrel's."

    /** "How to choose a folder" (spec 22.4.1 and 22.4.2): what the folder is for, how to choose one, and what it is for others. */
    val CHOOSING = listOf(NO_FOLDER_WHY, CHOOSE_HOW, READABLE, SYNC_APP)
    const val READY = "Kestrel's folder is ready."
    const val NOT_YET = "Kestrel writes this file into the folder at its next scan."
    const val IN_FILE = "Your folder's file holds this version."

    /** Kestrel's README whose write went wrong, which Kestrel keeps as it is (plan 8D, Task 6's re-check). */
    const val README_INCOMPLETE = "README.md is incomplete. Delete it and Kestrel writes a new one."
    private const val STORE_ONLY = "Kestrel will keep it only in its encrypted store."
    private const val STORE_ONLY_PATH = "a kind of file that only Kestrel's encrypted store holds"
    private const val MEMORY_FILE = "a memory file is memory/<name>.md, directly in memory/"
    private const val OTHER_DOMAIN = "Kestrel reads only instructions, memory files and skills"
    private const val NOT_SKILL = "a skill's files are in its own folder, skills/<name>/"
    private const val SKILL_NAME = "a skill's folder name has only a-z, 0-9 and single hyphens, at most 64, and no hyphen at its start or end"
    private const val TOO_LARGE = "larger than Kestrel reads: 64 KB, 128 KB for a skill's other files and 256 KB for routine.json"
    private const val IGNORED_TOOLS = "Kestrel ignores that: a file can't allow Kestrel anything."
    const val SCRIPTS = "Scripts are kept but never run."
    const val KEPT = "Kept with the skill, but Kestrel does not read it"
    const val ROUTINE_USE = "Runs when you say one of its phrasings"

    /** The Skills tab's words (spec 22.3.7, 22.3.8 and 22.6.1; plan 8F, Task 7). */
    const val NO_SKILLS = "No skills yet."
    const val SKILL_CHANGED = "This skill changed while you looked at it."
    const val LOADED_WHEN_LINKED = "Kestrel reads it when the skill's main file, SKILL.md, points to it"
    const val NOT_LINKED = "Kestrel does not read it: the skill's main file, SKILL.md, does not point to it"
    const val KEPT_NOT_SHOWN = "Kestrel keeps this file but cannot show it."
    const val ROUTINE_STEPS = "Its steps:"

    /** "Write to the folder…"'s words (spec 22.5.6 and 22.6.4; plan 8F, Task 8). */
    const val WRITE_INTRO = "Kestrel keeps these only in its encrypted store. Switch on what may go into your folder as plain files, which other apps can read."
    const val NOTHING_PRIVATE = "Kestrel keeps nothing only in its encrypted store."
    const val TOO_LARGE_FOR_FOLDER = "This file is larger than Kestrel reads from a folder, so it stays only in its encrypted store."

    /** An item of "Write to the folder…": the facts saved before 1.2.0 by their title, any other by its path. */
    fun publishable(item: Publishable): String = if (item.kind == ItemKind.FACTS) SAVED_BEFORE else item.path

    /** What keeps an item of "Write to the folder…", or a part of it, in the store (spec 22.5.6). */
    fun stays(stays: Stays): String = when (stays) {
        is Stays.Gate -> gate(stays.result)
        Stays.TooLarge -> TOO_LARGE_FOR_FOLDER
        is Stays.Facts -> {
            val plan = stays.plan
            val going = if (plan.files.isEmpty()) {
                "None of these entries can go into a file."
            } else {
                "Writes " + count(plan.files.sumOf { it.entries }, "entry", "entries") + " into " + plan.files.joinToString(", ") { it.path } + "."
            }
            listOfNotNull(going, staying(plan.staying)).joinToString(" ")
        }
    }

    /**
     * What "Write" did (spec 22.5.6): the files that go into the folder, and for each switched item what stays and why, or
     * that it changed while the owner looked.
     */
    fun wroteToFolder(outcomes: List<WriteOutcome>): String {
        val written = outcomes.filterIsInstance<WriteOutcome.Written>()
        val paths = written.flatMap { it.paths }
        val changed = outcomes.filterIsInstance<WriteOutcome.Changed>()
        return listOfNotNull(
            if (paths.isEmpty()) "Kestrel wrote nothing into your folder." else "Kestrel writes " + paths.joinToString(", ") + " into your folder.",
            *written.mapNotNull { outcome -> staying(outcome.staying)?.let { "${publishable(outcome.item)}: $it" } }.toTypedArray(),
            *outcomes.filterIsInstance<WriteOutcome.Stayed>().map { "${publishable(it.item)}: ${stays(it.stays)}" }.toTypedArray(),
            changed.takeIf { it.isNotEmpty() }?.let { items ->
                "Changed while you looked, so nothing of it was written: " + items.joinToString(", ") { publishable(it.item) } + ". Open Write to the folder… again."
            },
        ).joinToString(" ")
    }

    // The entries of a facts item that stay, by their reasons; null when none stays.
    private fun staying(staying: List<StayingEntry>): String? {
        if (staying.isEmpty()) return null
        val reasons = StayReason.entries.mapNotNull { reason -> staying.count { it.reason == reason }.takeIf { it > 0 }?.let { "$it ${stayReason(reason)}" } }
        return count(staying.size, "entry stays", "entries stay") + " in Kestrel's encrypted store: " + reasons.joinToString(", ") + "."
    }

    private fun stayReason(reason: StayReason): String = when (reason) {
        StayReason.TOO_LONG -> "longer than 1,000 characters"
        StayReason.GATE -> "with what looks like a secret"
        StayReason.WINNER -> "kept so that each key still names the entry that it names now"
    }

    fun change(result: ChangeResult): String? = when (result) {
        is ChangeResult.Done -> null
        is ChangeResult.Deleted -> null
        ChangeResult.Changed -> CHANGED
        ChangeResult.DoesNotFit -> DOES_NOT_FIT
        ChangeResult.PathTaken -> PATH_TAKEN
        ChangeResult.KindChanged -> KIND_CHANGED
        ChangeResult.BadPath -> BAD_PATH
        ChangeResult.Overlaps -> OVERLAPS
    }

    fun gate(result: GateResult): String = when (result) {
        GateResult.Passes -> "Kestrel found no secret in it, so an export or a share may hold it."
        GateResult.NotText -> "This file is no text. $STORE_ONLY"
        GateResult.Placeholder -> "This file holds a stand-in for a private value, such as [OTP_1]. $STORE_ONLY"
        GateResult.Undecodable -> "Kestrel cannot read a part of this file, so it cannot tell what another app would read in it. $STORE_ONLY"
        is GateResult.Secret -> "This file holds what looks like ${result.secret?.spoken ?: "a secret"}. $STORE_ONLY"
    }

    fun notice(notice: Notice): String = when (notice) {
        is Notice.Gate -> gate(notice.result)
        is Notice.Links -> count(notice.count, "web address", "web addresses")
        is Notice.Phones -> count(notice.count, "phone number", "phone numbers")
        is Notice.Mail -> count(notice.count, "e-mail address", "e-mail addresses")
        is Notice.ActionWords -> "Words that ask for an action: ${notice.words.joinToString(", ")}"
        is Notice.OwnerLines -> count(notice.count, "line", "lines") + " that start like Kestrel's own lines, such as \"The owner said:\""
        is Notice.Escapes -> count(notice.count, "escaped character", "escaped characters") + " in the settings at the top of the file, which can hide what they say"
        is Notice.Datamarks -> count(notice.count, "mark ˆ", "marks ˆ") + ", which Kestrel puts into text that is not your own words"
        is Notice.SkillFiles -> "The skill's other " + files(notice.files.size) + ": " + notice.files.joinToString(", ")
        is Notice.AllowedTools -> "It asks for tools (allowed-tools): " + notice.tools.joinToString(" ") + ". $IGNORED_TOOLS"
        is Notice.Version -> "Version ${notice.from ?: "none"} → ${notice.to ?: "none"}"
        Notice.Scripts -> SCRIPTS
        is Notice.RoutineSteps -> "Its steps: " + notice.steps.mapIndexed { index, step -> "${index + 1}. $step" }.joinToString(" ")
    }

    /** A file's title on the list: its name when Kestrel reads it, else its file name; the conversion's facts item by its own words. */
    fun title(item: ItemSummary): String = when (val read = item.read) {
        is ItemRead.Instructions -> (read.read as? InstructionsRead.Used)?.name
        is ItemRead.Memory -> (read.read as? MemoryRead.Used)?.name
        is ItemRead.Facts -> SAVED_BEFORE
        is ItemRead.Skill -> (read.read as? SkillRead.Used)?.head?.name
        is ItemRead.Routine -> (read.read as? RoutineRead.Used)?.routine?.name
        is ItemRead.SkillFile -> null
        null -> null
    } ?: fileTitle(item.path)

    /**
     * What a file is, in words, from its path in the layout (spec 22.4.4), for a list whose items have no name of their own,
     * such as the review: "viber (instructions)", "Ana (memory)", "late (skill)", "steps.md, a file of the skill late".
     */
    fun fileTitle(path: String): String {
        val file = path.substringAfterLast('/')
        val skill = if (path.startsWith(Layout.SKILLS)) path.removePrefix(Layout.SKILLS).substringBefore('/', "") else ""
        return when {
            skill.isNotEmpty() && path == "${Layout.SKILLS}$skill/SKILL.md" -> "$skill (skill)"
            skill.isNotEmpty() && path == "${Layout.SKILLS}$skill/routine.json" -> "$skill (routine)"
            skill.isNotEmpty() -> "$file, a file of the skill $skill"
            path.startsWith(Layout.INSTRUCTIONS) -> "${file.removeSuffix(".md").removeSuffix(".instructions")} (instructions)"
            path.startsWith(Layout.MEMORY) -> "${file.removeSuffix(".md")} (memory)"
            else -> file
        }
    }

    /** How Kestrel uses a file (spec 22.5.3 and 22.5.5), or why it does not. */
    fun use(read: ItemRead?): String = when (read) {
        is ItemRead.Instructions -> when (val instructions = read.read) {
            is InstructionsRead.Used -> applies(instructions.applies)
            is InstructionsRead.NotUsed -> "Not used: " + notUsed(instructions.reason)
        }
        is ItemRead.Memory -> when (val memory = read.read) {
            is MemoryRead.Used -> memoryUse(memory)
            is MemoryRead.NotUsed -> "Not used: " + notUsed(memory.reason)
        }
        is ItemRead.Facts -> when (val facts = read.read) {
            is FactsRead.Used -> count(facts.facts.size, "entry", "entries") + " saved before 1.2.0, kept only in Kestrel's encrypted store"
            FactsRead.Unreadable -> "Kestrel cannot read these entries in this version."
        }
        is ItemRead.Skill -> when (val skill = read.read) {
            is SkillRead.Used -> skillUse(skill.head)
            is SkillRead.NotUsed -> "Not used: " + notUsed(skill.reason)
        }
        is ItemRead.Routine -> when (val routine = read.read) {
            is RoutineRead.Used -> ROUTINE_USE
            is RoutineRead.NotUsed -> "Not used: " + routineProblem(routine.problem)
        }
        is ItemRead.SkillFile -> if (read.loadable) LOADED_WHEN_LINKED else KEPT
        null -> "Kestrel cannot read this file."
    }

    // Who may start a skill (spec 22.6.3): the model by its description, the owner with its `/`, or both.
    private fun skillUse(head: SkillHead): String = when {
        head.modelInvocable && head.userInvocable -> "When a task fits its description, or when you start it with /${head.name}"
        head.userInvocable -> "Only when you start it with /${head.name}"
        else -> "When a task fits its description; you can't start it with /"
    }

    /** A skill's version on the Skills tab (spec 22.6.5): its `metadata.version`. */
    fun version(version: String): String = "Version $version"

    /** What the owner says to run a skill folder's routine (spec 22.6.4): its phrasings. */
    fun say(phrasings: List<String>): String = "Say: " + phrasings.joinToString(", ")

    /** How Kestrel uses a file of the skill folder [skill] (spec 22.6.1): its state, and why when it is not used. */
    fun fileState(file: SkillFolderFile, skill: SkillFolder): String = when (file.state) {
        FileState.LOADABLE -> when (file.kind) {
            ItemKind.SKILL -> skill.head?.let(::skillUse) ?: LOADED_WHEN_LINKED
            ItemKind.ROUTINE -> ROUTINE_USE
            else -> LOADED_WHEN_LINKED
        }
        FileState.KEPT -> KEPT
        FileState.SCRIPT -> SCRIPTS
        FileState.NOT_LINKED -> NOT_LINKED
        FileState.NOT_USED -> "Not used: " + when (file.kind) {
            ItemKind.SKILL -> skill.notUsed?.let(::notUsed)
            ItemKind.ROUTINE -> skill.routine?.notUsed?.let(::routineProblem)
            else -> null
        }.orEmpty().ifEmpty { "Kestrel cannot read it" }
    }

    /** The question before a skill's deletion (spec 22.3.8), asked once. */
    fun deleteSkillQuestion(name: String): String = "Delete the skill $name and its files?"

    /** A skill deleted in Kestrel (spec 22.4.5): its folder's plain copies stay until the owner deletes them. */
    fun deletePlainCopies(name: String): String = "Delete skills/$name/ in your file manager to remove the plain copies."

    /** A skill's share's last words (spec 22.3.8): each file that it left out and why; null when it left none out. */
    fun leftOutOfShare(plan: ExportPlan): String? =
        if (plan.leftOut.isEmpty()) null else "Not in the share: " + plan.leftOut.joinToString("; ") { "${it.path} (${keptBack(it)})" } + "."

    /** A skill's share that holds nothing (spec 22.3.8): why each of its files stays. */
    fun nothingToShare(plan: ExportPlan): String = "Kestrel keeps every file of this skill only in its encrypted store, so it cannot be shared." +
        leftOutOfShare(plan)?.let { " $it" }.orEmpty()

    // What kept an approved file out of a share (spec 22.3.3): the write gate's result, or the item's privacy.
    private fun keptBack(file: ApprovedFile): String = when (val gate = file.gate) {
        GateResult.Passes -> "kept only in Kestrel's encrypted store"
        GateResult.NotText -> "no text"
        GateResult.Placeholder -> "it holds a stand-in for a private value, such as [OTP_1]"
        GateResult.Undecodable -> "Kestrel cannot read a part of it"
        is GateResult.Secret -> "it holds what looks like ${gate.secret?.spoken ?: "a secret"}"
    }

    /** The conversion's facts item's title (spec 22.5.6). */
    const val SAVED_BEFORE = "Saved before 1.2.0"

    /** The Memory tab's and a suggestion's words (plan 8E). */
    fun memoryRefused(reason: MemoryRefusal): String = "Kestrel did not change it: ${reason.reason}."

    const val SUGGESTION_GONE = "That suggestion is no longer there."

    /** Task 12's review M1 of plan 8E: a new file's editor holds unsaved text, which a new memory file never replaces. */
    const val UNSAVED_NEW_FILE = "You have unsaved text in this file. Save it before you start another new file."

    /** Task 12's review M1: a suggestion for an app without a file waits while the new file's editor holds another file's text. */
    const val SUGGESTION_WAITS = "You have unsaved text in this file. Save it, then edit the suggestion again: it still waits on the Review tab."
    const val SHADOWED = "Not used: an earlier file already says what this name means"
    const val SUGGESTIONS = "Suggestions"
    const val SUGGESTIONS_DONE = "All suggestions answered."
    const val FROM_SCREEN = "The quoted labels came from the app's screen."
    const val ACCEPT = "Accept"
    const val EDIT = "Edit"
    const val REJECT = "Reject"

    /** A skill offer's yes on its card (plan 8H, "Changes to the design" 15), which drafts the skill; an offer has no Edit. */
    const val DRAFT_IT = "Draft it"

    /** The transcript's card after "Draft it" (plan 8H, Task 9): a tap opens the Review tab. */
    const val DRAFT_WAITS = "The draft waits on the Review tab."
    const val DRAFTING = "Drafting the skill…"

    /** The Review tab's learning (spec 22.3.7, 22.8 and 22.8.2; plan 8H, Task 9). */
    const val SWITCH = "Suggest memories, instructions and skills"
    const val KEEP = "Keep"
    const val TURN_ON = "Turn on again"
    const val PUT_BACK = "Put back"
    const val DROP_DRAFT = "Drop this draft"
    const val REMOVED = "Kestrel removed this after 60 days and 20 tasks without a successful use."
    const val NAME_TAKEN = "A skill of that name exists now."

    /** "Put back" of a line whose file Kestrel can't add it to as the file is now (spec 22.8.2): the removal stays listed. */
    const val CANNOT_PUT_BACK = "Kestrel can't add this line to its file as the file is now. It stays here, so you can put it back later."

    /** A unit that "May be out of date" (spec 22.8.2), with the failed tasks in which it was used since it last helped. */
    fun outOfDate(failed: Int): String = "May be out of date: since it last helped, $failed tasks that used it failed"

    /** A routine that its own replays turned off (spec 22.8.2), at the step at which its replay failed last. */
    fun stopped(name: String, step: Int): String = "Routine '$name' stopped: it failed twice at step $step"

    /** A removed skill's plain copies in a chosen folder (spec 22.3.8), which the learning loop's removal leaves there as a deletion does. */
    fun removedPlainCopies(name: String): String = deletePlainCopies(name)

    /** A drafted skill's group on the Review tab (spec 22.3.4; plan 8H). */
    fun draftGroup(name: String, files: Int): String = "Drafted skill $name, ${count(files, "file", "files")}"
    const val NO_MEMORY = "No memory yet."
    const val NEW_MEMORY_FILE = "New memory file (its name)"
    const val ADD_ENTRY = "New entry: a note, or \"gate code = blue\", or \"Mum → Mila\""
    const val ADD = "Add"
    const val SAVE = "Save"
    const val CANCEL = "Cancel"
    const val DELETE = "Delete"

    /** The transcript's Suggestions card's description (spec 22.2.4's rule for every row). */
    fun suggestionsWaiting(count: Int): String = "Suggestions, $count waiting"

    // A memory file's use: its notes always or in its scopes, its aliases and facts when a command names them, and what it could not read.
    private fun memoryUse(read: MemoryRead.Used): String {
        val where = if (read.applies == Applies.Always) "Its notes in every task, its names and facts when you mention them" else applies(read.applies)
        val problems = listOfNotNull(
            read.unreadable.takeIf { it > 0 }?.let { count(it, "entry", "entries") + " Kestrel cannot read" },
            read.tooLong.takeIf { it > 0 }?.let { count(it, "entry", "entries") + " longer than 1,000 characters" },
        )
        return (listOf(where) + problems).joinToString("; ")
    }

    fun applies(applies: Applies): String = when (applies) {
        Applies.Always -> "In every task"
        Applies.OnDemand -> "When a task fits its description"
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
            TextRefusal.NOT_UTF8 -> "it is no plain text (UTF-8)"
            TextRefusal.NUL -> "it is no plain text"
        }
        is NotUsedReason.FrontMatter -> "the settings at its top, between the --- lines" + (reason.line?.let { ", at line $it" } ?: "") + ": " + frontMatter(reason.problem)
        is NotUsedReason.Field -> "its setting ${reason.name} is no text, or too long"
        is NotUsedReason.MultiLine -> "its setting ${reason.name} has more than one line"
        is NotUsedReason.Scope -> "Kestrel does not understand \"${reason.scope}\" in its setting applyTo"
        NotUsedReason.NoScope -> "it does not say when it counts: give it the setting applyTo or a description"
        is NotUsedReason.Path -> when (reason.refusal) {
            PathRefusal.UNSAFE -> "its path is not safe"
            PathRefusal.HIDDEN -> "its path holds a hidden name"
            PathRefusal.TOO_DEEP -> "it is more than four folders deep"
            PathRefusal.NOT_INSTRUCTIONS -> "its name does not end in .instructions.md"
            PathRefusal.NOT_MEMORY -> MEMORY_FILE
            PathRefusal.STORE_ONLY -> STORE_ONLY_PATH
            PathRefusal.OTHER_DOMAIN -> OTHER_DOMAIN
            PathRefusal.PUBLISHED_COPY -> "it is a copy that Kestrel published beside a file"
            PathRefusal.NOT_SKILL -> NOT_SKILL
            PathRefusal.SKILL_NAME -> SKILL_NAME
        }
        NotUsedReason.SkillName -> "its name is not its folder's name"
        NotUsedReason.Unreachable -> "neither you nor Kestrel can start it"
        is NotUsedReason.Routine -> routineProblem(reason.problem)
    }

    /** Why Kestrel does not replay a routine (spec 22.6.4). */
    fun routineProblem(problem: RoutineProblem): String = when (problem) {
        RoutineProblem.NOT_TEXT -> "it is no plain text (UTF-8)"
        RoutineProblem.NOT_JSON -> "it is no valid JSON"
        RoutineProblem.FORMAT -> "its format is not one that this version of Kestrel reads"
        RoutineProblem.SHAPE -> "a part of it is missing, or is one that Kestrel does not know"
        RoutineProblem.NAME -> "its name is empty or has more than one line"
        RoutineProblem.PHRASINGS -> "it has no phrasing, or a phrasing whose {slots} are not exactly its slots"
        RoutineProblem.SLOTS -> "a slot is named twice or has a name that Kestrel cannot use, or a step names a slot that it does not have"
        RoutineProblem.STEPS -> "it has no step, or a step with a tool that a routine cannot use"
        RoutineProblem.PLACEHOLDER -> "it holds a stand-in for a private value, such as [OTP_1]"
        RoutineProblem.OWN_PHRASE -> "a phrasing could be taken for one of Kestrel's own commands"
    }

    private fun frontMatter(problem: FrontMatterProblem): String = when (problem) {
        FrontMatterProblem.NOT_CLOSED -> "the closing line --- is missing"
        FrontMatterProblem.TOO_LARGE -> "they are larger than 16 KB"
        FrontMatterProblem.SYNTAX -> "Kestrel cannot read how they are written (YAML)"
        FrontMatterProblem.DUPLICATE_KEY -> "one of them appears twice"
        FrontMatterProblem.ANCHOR -> "they use a YAML anchor or alias, which Kestrel does not read"
        FrontMatterProblem.TAG -> "they use a YAML tag, which Kestrel does not read"
        FrontMatterProblem.TOO_DEEP -> "they go more than two levels deep"
        FrontMatterProblem.NOT_A_MAP -> "they are not lines of name: value"
        FrontMatterProblem.KEY -> "the name of one of them is no text"
    }

    /** What the screen says of the folder's state (spec 22.4.2's table); null when it has nothing to say yet. */
    fun state(status: FolderStatus): String? = when (status.state) {
        FolderState.NONE -> NO_FOLDER
        FolderState.READY -> READY
        FolderState.READ_ONLY -> "Kestrel can't write to this folder. Choose it again or choose another."
        FolderState.REVOKED -> "Choose the folder again."
        FolderState.MISSING -> "Kestrel's folder is missing. Your approved files still work."
        FolderState.UNAVAILABLE -> if (status.unreachable) "Kestrel can't reach its folder right now." else null
    }

    /** Which file holds item [path]'s approved revision (spec 22.4.5). */
    fun holding(holding: Holding, path: String): String = when (holding) {
        Holding.InFile -> IN_FILE
        is Holding.InCopy -> "A newer version of $path is in ${holding.copy}. Replace the old file with it in your file manager."
        is Holding.OlderCopy -> "${holding.copy} holds an older version. Delete it, and Kestrel will put the newest one there."
        Holding.NotYet -> NOT_YET
        Holding.StoreOnly -> PRIVATE
    }

    /** Why Kestrel does not use a file of its folder (spec 22.4.4); a conflict copy is named so that the owner can merge it. */
    fun notUsed(kind: NotUsedKind): String = when (kind) {
        NotUsedKind.UNSAFE -> "Not used: its name is not safe"
        NotUsedKind.HIDDEN -> "Not used: a hidden file"
        NotUsedKind.TOO_DEEP -> "Not used: more than four folders deep"
        NotUsedKind.NOT_INSTRUCTIONS -> "Not used: its name does not end in .instructions.md"
        NotUsedKind.OTHER_DOMAIN -> "Not used: $OTHER_DOMAIN"
        NotUsedKind.NOT_MEMORY -> "Not used: $MEMORY_FILE"
        NotUsedKind.NOT_SKILL -> "Not used: $NOT_SKILL"
        NotUsedKind.SKILL_NAME -> "Not used: $SKILL_NAME"
        NotUsedKind.STORE_ONLY -> "Not used: $STORE_ONLY_PATH"
        NotUsedKind.CONFLICT_COPY -> "Not used: a sync app's conflict copy. Merge it into its file in your file manager."
        NotUsedKind.TOO_LARGE -> "Not used: $TOO_LARGE"
        NotUsedKind.UNREADABLE -> "Not used: Kestrel could not read it; it tries again at the next scan"
    }

    /**
     * What a candidate of the folder is (spec 22.4.3 and 22.4.5), and, for a file that holds a secret, what to do (spec
     * 22.3.3); null for any other candidate.
     */
    fun candidate(summary: CandidateSummary): String? {
        val gate = summary.gate
        return when {
            summary.origin != Origin.Folder -> null
            summary.kind == CandidateKind.DELETION -> DELETED_IN_FOLDER
            summary.kind == CandidateKind.INCOMPLETE_COPY -> INCOMPLETE_COPY
            gate is GateResult.Secret -> "This file holds what looks like ${gate.secret?.spoken ?: "a secret"}. Delete it in your file manager."
            summary.source != null -> "Changed in ${summary.source}"
            else -> null
        }
    }

    /** A deletion in Kestrel (spec 22.4.5): the plain copy in the folder stays until the owner deletes it. */
    fun deletePlainCopy(path: String): String = "Delete $path in your file manager to remove the plain copy."

    /** A rename in Kestrel, or an undo across one (spec 22.4.5): the file at the old path stays until the owner renames or deletes it. */
    fun renamePlainCopy(path: String): String = "Rename or delete $path in your file manager: Kestrel's file has a new name."

    /** A chosen folder (spec 22.4.2), or the check that refused it. */
    fun chosen(choice: Choice): String = when (choice) {
        is Choice.Chosen -> if (choice.probeLeft) "$READY Kestrel could not delete its test file; it is hidden, and Kestrel does not use it." else READY
        is Choice.Refused -> when (choice.check) {
            GrantCheck.TREE -> "Android gave Kestrel a file, not a folder. Choose a folder."
            GrantCheck.DISJOINT -> "This folder overlaps a folder that Kestrel keeps apart. Choose another."
            GrantCheck.FLAGS, GrantCheck.PERSISTED -> "Android lets Kestrel read this folder but not write it."
            GrantCheck.CREATE -> "Kestrel can't create files in this folder. Choose another."
            GrantCheck.CHILDREN -> "Kestrel can't list this folder's files. Choose another."
            GrantCheck.PROBE -> "Kestrel could not write a test file into this folder and read it back. Choose another."
        }
    }

    /** A group of the review (spec 22.3.4): one per import, by the name of the pick, and one per drafted skill (plan 8H). */
    fun group(origin: Origin, count: Int): String = when (origin) {
        is Origin.Import -> "Imported from ${origin.name}, ${files(count)}"
        is Origin.Drafted -> draftGroup(origin.name, count)
        Origin.Folder -> "Changed in the folder, ${files(count)}"
        Origin.Kestrel, Origin.OwnerEditor, is Origin.Conversion -> "Other, ${files(count)}"
    }

    fun leftOut(reason: LeftOutReason): String = when (reason) {
        LeftOutReason.UNSAFE -> "a path that could leave the import"
        LeftOutReason.LINK -> "a symbolic link"
        LeftOutReason.HIDDEN -> "a hidden file"
        LeftOutReason.TOO_DEEP -> "more than four folders deep"
        LeftOutReason.NOT_INSTRUCTIONS -> "no instructions file"
        LeftOutReason.NOT_MEMORY -> MEMORY_FILE
        LeftOutReason.STORE_ONLY -> STORE_ONLY_PATH
        LeftOutReason.NOT_SKILL -> NOT_SKILL
        LeftOutReason.SKILL_NAME -> SKILL_NAME
        LeftOutReason.OTHER_DOMAIN -> OTHER_DOMAIN
        LeftOutReason.PUBLISHED_COPY -> "a copy that Kestrel published beside a file"
        LeftOutReason.UNSUPPORTED -> "packed in a way that Kestrel does not unpack"
        LeftOutReason.TOO_LARGE -> TOO_LARGE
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

    /**
     * "Approve all"'s last words (spec 22.3.4): what it approved, what changed or no longer fits, and a drafted routine that
     * an approved routine overlaps by now (plan 8H), which stays for the owner to drop.
     */
    fun approvedAll(results: List<ChangeResult>): String {
        val done = results.count { it is ChangeResult.Done }
        val overlaps = results.count { it == ChangeResult.Overlaps }
        val rest = results.size - done - overlaps
        return "Approved ${files(done)}." + when (rest) {
            0 -> ""
            1 -> " 1 file changed or no longer fits; review it on its own."
            else -> " $rest files changed or no longer fit; review them one by one."
        } + if (overlaps > 0) " $OVERLAPS" else ""
    }

    fun unreadable(count: Int): String = "Kestrel could not read ${count(count, "saved item", "saved items")}, so this list leaves ${if (count == 1) "it" else "them"} out."

    fun deleteQuestion(title: String): String = "Delete $title? Kestrel stops using it at once."

    private fun files(count: Int) = count(count, "file", "files")

    private fun count(count: Int, one: String, many: String) = if (count == 1) "1 $one" else "$count $many"
}
