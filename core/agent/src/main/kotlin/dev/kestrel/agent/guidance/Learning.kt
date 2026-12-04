package dev.kestrel.agent.guidance

/**
 * A route that a verified task admitted (spec 22.5.7; section 11.9's rules): the app's [packageName] and its launcher
 * [appLabel], the [path] of fixed verbs and quoted labels in its one written form (`RoutePath.format`), and the app's
 * [version] and the phone's [language]. toString prints only lengths, because its labels are screen text.
 */
class RouteDraft(val packageName: String, val appLabel: String, val path: String, val version: String?, val language: String?) {
    override fun toString(): String = "RouteDraft(path=${path.length}, version=${version != null}, language=${language != null})"
}

/** What a suggestion offers (spec 22.8.1), by a fixed word; plan 8H adds memory entries and skills. */
enum class SuggestionKind(val wire: String) {
    ROUTE("route"),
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
 * One suggestion that waits for the owner (spec 22.5.7 and 22.8.1): its random [id], its [kind], the app's [packageName]
 * and [appLabel], the route's [path], and the whole [line] that Accept writes into the app's file, which its question
 * shows and says (plan 8E's final fix round). toString prints only lengths.
 */
class SuggestionRef(val id: String, val kind: SuggestionKind, val packageName: String, val appLabel: String, val path: String, val line: String) {
    override fun toString(): String = "SuggestionRef(kind=$kind, path=${path.length}, line=${line.length})"
}

/** What an answer did: the route is a line of the file at [Accepted.path], the suggestion was [Rejected], or it was [Gone] already. */
sealed interface SuggestionOutcome {
    data class Accepted(val path: String) : SuggestionOutcome {
        override fun toString(): String = "Accepted(path=${path.length})"
    }

    data object Rejected : SuggestionOutcome

    /** Answered already, expired after its 7 days, or of another context. */
    data object Gone : SuggestionOutcome
}

/**
 * The learning loop's part of a context (spec 22.5.7 and 22.8; plan 8E has the route notes): a verified task's admitted
 * routes go to [proposeRoutes], which records a first proposal as a candidate and returns the suggestions that a second
 * one made; [answer] takes the owner's answer to one. The Evaluation context has [NoLearning] (spec 22.8.3), unless an
 * evaluation session's debug-only learning switch is on.
 */
interface Learning {
    suspend fun proposeRoutes(drafts: List<RouteDraft>): List<SuggestionRef>

    suspend fun answer(id: String, answer: SuggestionAnswer): SuggestionOutcome
}

/** The learning of a round that learns nothing: an evaluation session's, "save that as", the stand-in and tests. */
object NoLearning : Learning {
    override suspend fun proposeRoutes(drafts: List<RouteDraft>): List<SuggestionRef> = emptyList()

    override suspend fun answer(id: String, answer: SuggestionAnswer): SuggestionOutcome = SuggestionOutcome.Gone
}
