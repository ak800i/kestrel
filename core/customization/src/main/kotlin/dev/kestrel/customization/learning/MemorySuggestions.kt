package dev.kestrel.customization.learning

import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemorySource
import dev.kestrel.agent.guidance.MemoryWrite
import dev.kestrel.agent.guidance.SuggestionKind
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.memory.MemoryDraft
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.customization.memory.EntryParse
import dev.kestrel.customization.memory.EntryText
import dev.kestrel.customization.memory.MemoryFiles
import dev.kestrel.customization.memory.MemoryWriter
import dev.kestrel.customization.routes.SuggestionEdit
import dev.kestrel.customization.store.Decoded
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.StoreWrite
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageRow

/**
 * The memory entries' rules in the ledger of waiting suggestions (spec 22.8.1 and 22.5.5; plan 8H, "Changes to the design"
 * 13, 14 and 22). A verified task's admitted entry is a suggestion at once, with its written line, in the usage row
 * `memory-suggestions`, unless the writer refuses it as an `add` to `memory/owner.md` (a placeholder, a secret, too long,
 * a full file), the memory defines its key or holds the same entry already, the same line waits, or the owner rejected
 * it. Accept makes the writer's `add` as Kestrel's own revision, learned (a new `owner.md` private), in the ledger's
 * transaction; a change of the memory meanwhile that refuses it makes it gone. Edit gives Kestrel's editor a new entry of
 * the file with the line, by the privacy that Accept would give. A line's fingerprint is `memory` and the line.
 */
internal class MemorySuggestions(private val writer: MemoryWriter) : SuggestionKindRules<MemoryDraft, RowCodec.MemorySuggestion> {
    override fun stored(read: Decoded): List<RowCodec.MemorySuggestion> =
        read.tables.usage(UsageIds.MEMORY_SUGGESTIONS)?.payload?.let(RowCodec::memorySuggestions)?.memory.orEmpty()

    override fun store(write: StoreWrite, waiting: List<RowCodec.MemorySuggestion>) {
        if (waiting.isEmpty()) {
            write.tables.deleteUsage(UsageIds.MEMORY_SUGGESTIONS)
        } else {
            write.tables.putUsage(UsageRow(UsageIds.MEMORY_SUGGESTIONS, RowCodec.memorySuggestionsPayload(RowCodec.MemorySuggestions(waiting))))
        }
    }

    override fun ref(waiting: RowCodec.MemorySuggestion): SuggestionRef = SuggestionRef.Memory(waiting.id, waiting.file, waiting.line)

    override fun propose(write: StoreWrite, drafts: List<MemoryDraft>, waiting: List<RowCodec.MemorySuggestion>, rejected: Set<String>): List<RowCodec.MemorySuggestion> {
        val made = mutableListOf<RowCodec.MemorySuggestion>()
        for (draft in drafts) {
            val line = added(write.read, draft.line)?.shown ?: continue
            if (fingerprint(line) in rejected || (waiting + made).any { it.line == line }) continue
            made += RowCodec.MemorySuggestion(write.newId(), MemoryChange.OWNER_FILE, line, write.read.now)
        }
        return made
    }

    override fun accept(write: StoreWrite, waiting: RowCodec.MemorySuggestion): SuggestionOutcome {
        val ready = added(write.read, waiting.line) ?: return SuggestionOutcome.Gone
        return when (writer.applied(write, ready, MemoryAuthor.KESTREL)) {
            is MemoryWrite.Done -> SuggestionOutcome.Accepted(ready.path)
            MemoryWrite.Changed, is MemoryWrite.Refused -> SuggestionOutcome.Gone
        }
    }

    override fun edit(write: StoreWrite, waiting: RowCodec.MemorySuggestion): SuggestionEdit {
        val path = Layout.memoryFile(waiting.file)
        val item = write.read.activeAt(path)
        val approved = item?.approved?.let(write.read::revision)?.let { (TextFile.read(it.content) as? TextRead.Text)?.text }
        // A new memory file that a suggestion makes is private, as Accept makes it; an existing one keeps its own (plan 8E's rule).
        val privacy = if (item == null) Privacy.PRIVATE else Privacy.INHERIT
        return SuggestionEdit.Memory(item?.id, path, item?.approved, privacy, waiting.line, approved)
    }

    override fun fingerprint(waiting: RowCodec.MemorySuggestion): String = fingerprint(waiting.line)

    private fun fingerprint(line: String) = WaitingSuggestions.fingerprint("$KIND\n$line")

    /**
     * The writer's check of [line] as the model's `add` to `memory/owner.md` in [read]'s transaction, unless the memory
     * defines the entry's key (by `Normalizer`, as the writer finds a key) or holds the same entry already: null when
     * either refuses it.
     */
    private fun added(read: Decoded, line: String): MemoryCheck.Ready? {
        val ready = writer.checked(read, MemoryChange.Add(line, MemoryChange.OWNER_FILE, MemorySource.MODEL_PROPOSED)) as? MemoryCheck.Ready ?: return null
        val entry = (EntryText.parse(ready.shown) as? EntryParse.Entry)?.entry ?: return null
        val key = entry.key?.let(Normalizer::normalize)
        val known = MemoryFiles.active(read).flatMap { active -> active.memory.entries.map { it.entry } }
        return ready.takeIf { known.none { EntryText.written(it) == ready.shown || (key != null && it.key?.let(Normalizer::normalize) == key) } }
    }

    override fun toString(): String = "MemorySuggestions"

    private companion object {
        // The kind's word that starts a line's fingerprint (plan 8H, decision 22).
        val KIND = SuggestionKind.MEMORY.wire
    }
}
