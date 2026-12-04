package dev.kestrel.customization.format

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.commands.text.Normalizer

/** Why a file is "Not used" (spec 22.3.5 and 22.5.3), which the Customizations screen says in Kestrel's words. */
sealed interface NotUsedReason {
    data class Text(val refusal: TextRefusal) : NotUsedReason

    data class FrontMatter(val line: Int?, val problem: FrontMatterProblem) : NotUsedReason

    /** The front matter's field [name] is no text, or too long. */
    data class Field(val name: String) : NotUsedReason

    /**
     * The front matter's field [name], which the model reads on one line (a file's name in the index, a search and the
     * line of the files left out), holds a line break of the one line rule ([Normalizer.isLineBreak]).
     */
    data class MultiLine(val name: String) : NotUsedReason

    /** A scope of `applyTo` that Kestrel cannot read. toString prints only its length. */
    data class Scope(val scope: String) : NotUsedReason {
        override fun toString(): String = "Scope(${scope.length} chars)"
    }

    /** Neither `applyTo` nor a description. */
    data object NoScope : NotUsedReason

    data class Path(val refusal: PathRefusal) : NotUsedReason

    /** A `SKILL.md` whose `name` is not its folder's (spec 22.3.5; B72; plan 8F). */
    data object SkillName : NotUsedReason

    /** A skill that neither the owner nor the model can start: `user-invocable: false` and `disable-model-invocation: true` (plan 8F). */
    data object Unreachable : NotUsedReason

    /** A `routine.json` that Kestrel does not replay, for [problem] (spec 22.6.4; plan 8F). */
    data class Routine(val problem: RoutineProblem) : NotUsedReason
}

/** An instructions file as read. toString prints only kinds and lengths. */
sealed interface InstructionsRead {
    /**
     * A file that Kestrel uses: its [name] (the front matter's, or the file's), [description], where it [applies], its
     * [body] without front matter, and the front matter's keys that have no effect ([unknownKeys]), which the screen shows.
     */
    data class Used(val name: String, val description: String?, val applies: Applies, val body: String, val unknownKeys: List<String>) : InstructionsRead {
        override fun toString(): String = "Used(name=${name.length}, description=${description?.length}, applies=$applies, body=${body.length})"
    }

    data class NotUsed(val reason: NotUsedReason) : InstructionsRead
}

/**
 * Instructions files (spec 22.3.5 and 22.5.3): `kestrel-instructions.md` is always on and needs no front matter; every
 * other file has `name`, `description` and `applyTo` in its optional front matter, as in VS Code (B70). `applyTo` with
 * `**` is always on; with scopes, the file applies where they do; without it, a file with a description is loaded on
 * demand, and a file with neither is not used.
 */
object InstructionsFormat {
    const val DESCRIPTION_LIMIT = 1_024
    const val NAME_LIMIT = 64
    private val KNOWN = setOf("name", "description", "applyTo")

    fun read(path: String, bytes: ByteArray): InstructionsRead {
        val fileName = when (val check = Layout.check(path)) {
            is PathCheck.Instructions -> check.name
            is PathCheck.Memory, is PathCheck.Skill, is PathCheck.Routine, is PathCheck.SkillFile ->
                return InstructionsRead.NotUsed(NotUsedReason.Path(PathRefusal.NOT_INSTRUCTIONS))
            is PathCheck.Refused -> return InstructionsRead.NotUsed(NotUsedReason.Path(check.reason))
        }
        val text = when (val read = TextFile.read(bytes)) {
            is TextRead.Text -> read.text
            is TextRead.Refused -> return InstructionsRead.NotUsed(NotUsedReason.Text(read.reason))
        }
        val fields = when (val front = FrontMatter.read(text)) {
            is FrontMatterRead.None -> return used(fileName, null, null, path, front.body, emptyMap())
            is FrontMatterRead.Refused -> return InstructionsRead.NotUsed(NotUsedReason.FrontMatter(front.line, front.problem))
            is FrontMatterRead.Fields -> front
        }
        val name = FrontMatterField.text(fields.fields, "name", NAME_LIMIT) ?: return InstructionsRead.NotUsed(NotUsedReason.Field("name"))
        if (name.value?.any { Normalizer.isLineBreak(it.code) } == true) return InstructionsRead.NotUsed(NotUsedReason.MultiLine("name"))
        val description = FrontMatterField.text(fields.fields, "description", DESCRIPTION_LIMIT) ?: return InstructionsRead.NotUsed(NotUsedReason.Field("description"))
        val applyTo = FrontMatterField.text(fields.fields, "applyTo", null) ?: return InstructionsRead.NotUsed(NotUsedReason.Field("applyTo"))
        return used(fileName, name.value, description.value?.trim(), path, fields.body, fields.fields, applyTo.value)
    }

    private fun used(fileName: String, name: String?, description: String?, path: String, body: String, fields: Map<String, Any?>, applyTo: String? = null): InstructionsRead {
        val applies = when {
            path == Layout.ALWAYS_ON -> Applies.Always
            applyTo != null -> when (val scopes = Scopes.read(applyTo)) {
                ScopeRead.Always -> Applies.Always
                is ScopeRead.Scoped -> Applies.Scoped(scopes.scopes)
                is ScopeRead.Unreadable -> return InstructionsRead.NotUsed(NotUsedReason.Scope(scopes.scope))
            }
            !description.isNullOrBlank() -> Applies.OnDemand
            else -> return InstructionsRead.NotUsed(NotUsedReason.NoScope)
        }
        return InstructionsRead.Used(name?.trim()?.takeIf { it.isNotEmpty() } ?: fileName, description?.takeIf { it.isNotBlank() }, applies, body, fields.keys.filter { it !in KNOWN })
    }
}
