package dev.kestrel.customization.format

import dev.kestrel.agent.guidance.SkillName

/**
 * A skill's `SKILL.md` front matter as Kestrel uses it (spec 22.3.5; B72, B73; plan 8F): its [name] (its folder's), its
 * [description], its [version] (`metadata.version`), [license], [compatibility] and [metadata], the [allowedTools] that it
 * names, which Kestrel shows and ignores (D40), whether the model may load it ([modelInvocable], not
 * `disable-model-invocation: true`) and whether the owner may start it with `/` ([userInvocable], not
 * `user-invocable: false`). toString prints only lengths and flags.
 */
data class SkillHead(
    val name: String,
    val description: String,
    val version: String?,
    val license: String?,
    val compatibility: String?,
    val metadata: Map<String, String>,
    val allowedTools: List<String>,
    val modelInvocable: Boolean,
    val userInvocable: Boolean,
) {
    override fun toString(): String =
        "SkillHead(name=${name.length}, description=${description.length}, version=${version?.length}, metadata=${metadata.size}, " +
            "allowedTools=${allowedTools.size}, modelInvocable=$modelInvocable, userInvocable=$userInvocable)"
}

/** A `SKILL.md` as read (spec 22.3.5). toString prints only kinds, lengths and counts. */
sealed interface SkillRead {
    /** A skill that Kestrel uses: its [head], its [body] after the front matter as it is, the [links] that it makes, and the front matter's keys that have no effect. */
    data class Used(val head: SkillHead, val body: String, val links: List<String>, val unknownKeys: List<String>) : SkillRead {
        override fun toString(): String = "Used(head=$head, body=${body.length}, links=${links.size}, unknownKeys=${unknownKeys.size})"
    }

    data class NotUsed(val reason: NotUsedReason) : SkillRead
}

/**
 * The agentskills.io `SKILL.md` (spec 22.3.5 and 22.6.1; B72, B73; plan 8F), read strictly: its front matter is required,
 * with `name` (one line, equal to its folder's name) and `description` (1 to [DESCRIPTION_LIMIT] characters), and the
 * optional `license` (a text), `compatibility` (a text of at most [COMPATIBILITY_LIMIT]), `metadata` (a mapping of texts,
 * whose `version` is the skill's version), `allowed-tools` (a text of names apart by spaces, or a list of texts), and
 * VS Code's `disable-model-invocation` and `user-invocable` (YAML booleans). A skill that neither the owner nor the model
 * could start is not used. The body is the text after the front matter as it is: only the scalars are decoded (22.3.3).
 */
object SkillFormat {
    const val DESCRIPTION_LIMIT = 1_024
    const val COMPATIBILITY_LIMIT = 500
    private const val NAME = "name"
    private const val DESCRIPTION = "description"
    private const val LICENSE = "license"
    private const val COMPATIBILITY = "compatibility"
    private const val METADATA = "metadata"
    private const val ALLOWED_TOOLS = "allowed-tools"
    private const val DISABLE_MODEL = "disable-model-invocation"
    private const val USER_INVOCABLE = "user-invocable"
    private const val VERSION = "version"
    private val KNOWN = setOf(NAME, DESCRIPTION, LICENSE, COMPATIBILITY, METADATA, ALLOWED_TOOLS, DISABLE_MODEL, USER_INVOCABLE)
    private val SPACES = Regex("""\s+""")

    fun read(path: String, bytes: ByteArray): SkillRead {
        val folder = when (val check = Layout.check(path)) {
            is PathCheck.Skill -> check.skill
            is PathCheck.Refused -> return notUsed(NotUsedReason.Path(check.reason))
            is PathCheck.Instructions, is PathCheck.Memory, is PathCheck.Routine, is PathCheck.SkillFile -> return notUsed(NotUsedReason.Path(PathRefusal.NOT_SKILL))
        }
        val text = when (val read = TextFile.read(bytes)) {
            is TextRead.Text -> read.text
            is TextRead.Refused -> return notUsed(NotUsedReason.Text(read.reason))
        }
        val front = when (val read = FrontMatter.read(text)) {
            is FrontMatterRead.Fields -> read
            // A skill without a front matter has no name.
            is FrontMatterRead.None -> return notUsed(NotUsedReason.Field(NAME))
            is FrontMatterRead.Refused -> return notUsed(NotUsedReason.FrontMatter(read.line, read.problem))
        }
        val fields = front.fields
        val name = fields[NAME] as? String ?: return notUsed(NotUsedReason.Field(NAME))
        if (name != folder) return notUsed(NotUsedReason.SkillName)
        val description = (fields[DESCRIPTION] as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= DESCRIPTION_LIMIT } ?: return notUsed(NotUsedReason.Field(DESCRIPTION))
        val license = FrontMatterField.text(fields, LICENSE, null) ?: return notUsed(NotUsedReason.Field(LICENSE))
        val compatibility = FrontMatterField.text(fields, COMPATIBILITY, COMPATIBILITY_LIMIT) ?: return notUsed(NotUsedReason.Field(COMPATIBILITY))
        val metadata = metadata(fields[METADATA]) ?: return notUsed(NotUsedReason.Field(METADATA))
        val tools = allowedTools(fields[ALLOWED_TOOLS]) ?: return notUsed(NotUsedReason.Field(ALLOWED_TOOLS))
        val disabled = flag(fields, DISABLE_MODEL, false) ?: return notUsed(NotUsedReason.Field(DISABLE_MODEL))
        val userInvocable = flag(fields, USER_INVOCABLE, true) ?: return notUsed(NotUsedReason.Field(USER_INVOCABLE))
        if (disabled && !userInvocable) return notUsed(NotUsedReason.Unreachable)
        val head = SkillHead(name, description, metadata[VERSION], license.value, compatibility.value, metadata, tools, !disabled, userInvocable)
        return SkillRead.Used(head, front.body, SkillLinks.of(front.body), fields.keys.filter { it !in KNOWN })
    }

    /**
     * The `name` that a `SKILL.md`'s front matter gives, when it is a skill's name ([SkillName.valid]); null for anything
     * else. An import files a skill folder by it (plan 8F, "Changes to the design" 17), before the folder has its name.
     */
    fun name(bytes: ByteArray): String? {
        val text = (TextFile.read(bytes) as? TextRead.Text)?.text ?: return null
        val fields = (FrontMatter.read(text) as? FrontMatterRead.Fields)?.fields ?: return null
        return (fields[NAME] as? String)?.takeIf(SkillName::valid)
    }

    private fun notUsed(reason: NotUsedReason) = SkillRead.NotUsed(reason)

    // `metadata`: absent, or a mapping whose keys and values are texts; null for anything else.
    private fun metadata(value: Any?): Map<String, String>? = when (value) {
        null -> emptyMap()
        is Map<*, *> -> value.entries.associate { (key, item) -> (key as? String ?: return null) to (item as? String ?: return null) }
        else -> null
    }

    // `allowed-tools`: absent, a text of names apart by white space, or a list of texts; null for anything else.
    private fun allowedTools(value: Any?): List<String>? = when (value) {
        null -> emptyList()
        is String -> value.trim().split(SPACES).filter { it.isNotEmpty() }
        is List<*> -> value.map { it as? String ?: return null }
        else -> null
    }

    // A YAML boolean, [absent] when the key is missing; null for anything else, such as the text "yes".
    private fun flag(fields: Map<String, Any?>, key: String, absent: Boolean): Boolean? = if (key !in fields) absent else fields[key] as? Boolean
}
