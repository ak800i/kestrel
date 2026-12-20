package dev.kestrel.agent.guidance

import dev.kestrel.agent.memory.MemoryDraft
import dev.kestrel.agent.memory.Recording
import dev.kestrel.agent.memory.SkillDraft

interface RouteMemory {
    suspend fun paths(app: String, signer: String): List<String>
    suspend fun learn(signer: String, routes: List<RouteDraft>)
    suspend fun miss(app: String, signer: String, paths: List<String>)
}

/**
 * A route that a verified task admitted (spec 22.5.7; section 11.9's rules): the app's [packageName] and its launcher
 * [appLabel], the [path] of fixed verbs and quoted labels in its one written form (`RoutePath.format`), and the app's
 * [version] and the phone's [language]. toString prints only lengths, because its labels are screen text.
 */
class RouteDraft(val packageName: String, val appLabel: String, val path: String, val version: String?, val language: String?) {
    override fun toString(): String = "RouteDraft(path=${path.length}, version=${version != null}, language=${language != null})"
}

/**
 * What a suggestion offers (spec 22.8.1), by a fixed word: a route line (plan 8E), a memory entry or the offer to draft a
 * skill (plan 8H).
 */
enum class SuggestionKind(val wire: String) {
    ROUTE("route"),
    MEMORY("memory"),
    SKILL_OFFER("skill-offer"),
    ;

    companion object {
        fun of(wire: String): SuggestionKind? = entries.firstOrNull { it.wire == wire }
    }
}

/** The owner's answer to a suggestion (spec 22.8.1), by a fixed word; Edit is the Customizations screen's own. */
enum class SuggestionAnswer(val wire: String) {
    ACCEPT("accept"),
    REJECT("reject"),
}

/**
 * One suggestion that waits for the owner (spec 22.5.7 and 22.8.1): its random [id], its [kind], and the whole [line] that
 * Accept writes, which its question shows and says (plan 8E's final fix round; plan 8H, "Changes to the design" 13). Each
 * kind's toString prints only lengths.
 */
sealed interface SuggestionRef {
    val id: String
    val kind: SuggestionKind
    val line: String

    /** A route line (plan 8E): the app's [packageName] and [appLabel], and the route's [path], whose [line] goes under "Routes". */
    data class Route(override val id: String, val packageName: String, val appLabel: String, val path: String, override val line: String) : SuggestionRef {
        override val kind: SuggestionKind get() = SuggestionKind.ROUTE

        override fun toString(): String = "Route(path=${path.length}, line=${line.length})"
    }

    /** A memory entry (plan 8H): its written [line], which Accept adds to the memory file [file] (`owner`, spec 22.5.5). */
    data class Memory(override val id: String, val file: String, override val line: String) : SuggestionRef {
        override val kind: SuggestionKind get() = SuggestionKind.MEMORY

        override fun toString(): String = "Memory(file=${file.length}, line=${line.length})"
    }

    /**
     * The offer to draft a skill from a verified task (plan 8H, "Changes to the design" 15): fixed words with no model
     * text, because nothing is drafted before the owner's yes; its [line] is the question [QUESTION], and it has no Edit.
     */
    data class SkillOffer(override val id: String) : SuggestionRef {
        override val kind: SuggestionKind get() = SuggestionKind.SKILL_OFFER
        override val line: String get() = QUESTION

        override fun toString(): String = "SkillOffer"

        companion object {
            const val QUESTION = "Should I save this as a skill?"
        }
    }
}

/**
 * What an answer did: the route is a line of the file at [Accepted.path], the suggestion was [Rejected], it was [Gone]
 * already, or the owner's yes to a skill offer asks for its draft ([DraftWanted]).
 */
sealed interface SuggestionOutcome {
    data class Accepted(val path: String) : SuggestionOutcome {
        override fun toString(): String = "Accepted(path=${path.length})"
    }

    data object Rejected : SuggestionOutcome

    /** Answered already, expired after its 7 days, or of another context. */
    data object Gone : SuggestionOutcome

    /**
     * The owner's yes to skill offer [offer] (spec 22.8.1; plan 8H, decision 15): the caller drafts the skill from
     * [recording] with one call of the versatile model of the model choice of [conversation], the offer's conversation (the
     * owner's default profile's without one), and stages it through [Learning.stageDraft]; the offer waits until that staging
     * takes it, so that a draft that fails leaves it to be answered again. toString prints only counts.
     */
    class DraftWanted(val offer: String, val recording: Recording, val conversation: String?) : SuggestionOutcome {
        override fun toString(): String = "DraftWanted($recording, conversation=${conversation != null})"
    }
}

/**
 * What [Learning.stageDraft] did (plan 8H): the draft's files wait for review in [Staged.group], with the skill's [Staged.name]
 * that the draft gave it, or the offer was [Gone].
 */
sealed interface DraftStaging {
    data class Staged(val group: String, val files: Int, val name: String) : DraftStaging {
        override fun toString(): String = "Staged(files=$files, name=${name.length} chars)"
    }

    /** The offer was answered already, rejected, expired or of another context, so nothing was staged. */
    data object Gone : DraftStaging
}

/**
 * The learning loop's part of a context (spec 22.5.7 and 22.8; plan 8E has the route notes): a verified task's admitted
 * routes go to [proposeRoutes], which records a first proposal as a candidate and returns the suggestions that a second
 * one made; its admitted memory entries go to [proposeMemory], which makes each a suggestion at once unless the memory or
 * the owner's earlier answers refuse it (plan 8H); a task kind's repeated verified run goes to [offerSkill], which offers
 * to draft a skill in fixed words, and the owner's yes to it brings a draft to [stageDraft] (plan 8H, "Changes to the
 * design" 15); [answer] takes the owner's answer to one. The Evaluation context has [NoLearning] (spec 22.8.3), unless an
 * evaluation session's debug-only learning switch is on.
 */
interface Learning {
    suspend fun proposeRoutes(drafts: List<RouteDraft>): List<SuggestionRef>

    suspend fun proposeMemory(drafts: List<MemoryDraft>): List<SuggestionRef>

    /**
     * The offer to save the task of [signature] as a skill, kept with its [recording] and [conversation], the id of the
     * conversation of the offer's command (null without one), whose model choice its draft uses; null when no offer is made
     * for it: one waits already, its draft is pending, the owner rejected it, or it became a skill.
     */
    suspend fun offerSkill(signature: String, recording: Recording, conversation: String?): SuggestionRef?

    /** Stages [draft], drafted after the owner's yes to offer [offer], as pending candidates of one group, and lets the offer go. */
    suspend fun stageDraft(offer: String, draft: SkillDraft): DraftStaging

    suspend fun answer(id: String, answer: SuggestionAnswer): SuggestionOutcome
}

/** The learning of a round that learns nothing: an evaluation session's, "save that as", the stand-in and tests. */
object NoLearning : Learning {
    override suspend fun proposeRoutes(drafts: List<RouteDraft>): List<SuggestionRef> = emptyList()

    override suspend fun proposeMemory(drafts: List<MemoryDraft>): List<SuggestionRef> = emptyList()

    override suspend fun offerSkill(signature: String, recording: Recording, conversation: String?): SuggestionRef? = null

    override suspend fun stageDraft(offer: String, draft: SkillDraft): DraftStaging = DraftStaging.Gone

    override suspend fun answer(id: String, answer: SuggestionAnswer): SuggestionOutcome = SuggestionOutcome.Gone
}
