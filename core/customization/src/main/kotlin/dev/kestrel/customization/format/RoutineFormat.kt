package dev.kestrel.customization.format

import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineMaker
import dev.kestrel.agent.memory.RoutineMatcher
import dev.kestrel.agent.tools.Tools
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.safety.Placeholders
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Why a `routine.json` is not used (spec 22.6.4; plan 8F): each is its fixed word. */
enum class RoutineProblem(val wire: String) {
    /** Its bytes are no UTF-8 text, or hold a NUL. */
    NOT_TEXT("not-text"),

    /** Its text is no JSON. */
    NOT_JSON("not-json"),

    /** Its `format` is missing or no format that this version reads. */
    FORMAT("format"),

    /** It is no routine's object: a key that a routine or a step does not have, a field missing, or a value of another type. */
    SHAPE("shape"),

    /** Its name is blank or has more than one line. */
    NAME("name"),

    /** It has no phrasing, or a phrasing whose `{slot}` markers are not exactly its slots. */
    PHRASINGS("phrasings"),

    /** A slot twice, a slot name that Kestrel cannot use, or a step's `labelSlot` or `titleSlot` that names no slot. */
    SLOTS("slots"),

    /** It has no step, or a step with a tool that Kestrel does not have or that no routine may use ([Tools.NOT_IN_ROUTINES]). */
    STEPS("steps"),

    /** A string of it holds a vault's placeholder, such as `[OTP_1]`. */
    PLACEHOLDER("placeholder"),

    /** A phrasing that would match one of Kestrel's own phrases. */
    OWN_PHRASE("own-phrase"),
}

/** A `routine.json` as read. toString prints only kinds and counts. */
sealed interface RoutineRead {
    data class Used(val routine: Routine) : RoutineRead

    data class NotUsed(val problem: RoutineProblem) : RoutineRead
}

/**
 * A routine's file `skills/<slug>/routine.json` (spec 22.6.4 and 22.3.5; plan 8F, "Changes to the design" 10): one JSON
 * object, [FORMAT] first under `format`, then [Routine]'s fields by its serializer, each step by `RoutineStep`'s, with
 * the names that 1.1.0 stored. It is read strictly, because a replay acts on the screen and a field of a newer format
 * may change what it does: an unknown key, in the routine or in a step, makes it not used, and so do the checks of a
 * routine that Kestrel replays ([RoutineProblem]). The format has no size limit: the 256 KB are the folder's and an
 * import's reads ([Limits.ROUTINE]), and the store keeps a larger routine whole.
 */
object RoutineFormat {
    const val FORMAT = 1
    private const val FORMAT_KEY = "format"
    private const val STEPS_KEY = "steps"
    private const val INDENT = "  "
    private val SLOT_NAME = Regex("""^[a-z][a-z0-9_]{0,30}$""")
    private val MARKER = Regex("""\{([a-z][a-z0-9_]*)\}""")

    // Strict: no unknown key; a null field is left out when written and read as absent.
    private val json = Json {
        encodeDefaults = true
        explicitNulls = false
    }

    fun read(bytes: ByteArray): RoutineRead {
        val text = when (val read = TextFile.read(bytes)) {
            is TextRead.Text -> read.text
            is TextRead.Refused -> return RoutineRead.NotUsed(RoutineProblem.NOT_TEXT)
        }
        val element = try {
            Json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            return RoutineRead.NotUsed(RoutineProblem.NOT_JSON)
        }
        val members = element as? JsonObject ?: return RoutineRead.NotUsed(RoutineProblem.SHAPE)
        val format = members[FORMAT_KEY] as? JsonPrimitive
        if (format == null || format.isString || format.content != FORMAT.toString()) return RoutineRead.NotUsed(RoutineProblem.FORMAT)
        val routine = try {
            json.decodeFromJsonElement(Routine.serializer(), JsonObject(members - FORMAT_KEY))
        } catch (e: IllegalArgumentException) {
            // kotlinx.serialization's SerializationException is one, and so is a value that its decoder refuses.
            return RoutineRead.NotUsed(RoutineProblem.SHAPE)
        }
        return problem(routine)?.let(RoutineRead::NotUsed) ?: RoutineRead.Used(routine)
    }

    /**
     * [routine] in its stored form: one JSON object with two spaces of indentation, `format` first, then each field on a
     * line of its own, each step on a line of its own inside `steps`; UTF-8 with LF and one final LF.
     */
    fun write(routine: Routine): ByteArray {
        val fields = json.encodeToJsonElement(Routine.serializer(), routine).jsonObject
        val members = listOf("${quoted(FORMAT_KEY)}: $FORMAT") + fields.map { (key, value) -> "${quoted(key)}: ${member(key, value)}" }
        return members.joinToString(",\n", prefix = "{\n", postfix = "\n}\n") { INDENT + it }.encodeToByteArray()
    }

    // The steps one on a line; every other field inline.
    private fun member(key: String, value: JsonElement): String =
        if (key == STEPS_KEY && value is JsonArray && value.isNotEmpty()) {
            value.joinToString(",\n", prefix = "[\n", postfix = "\n$INDENT]") { INDENT + INDENT + inline(it) }
        } else {
            inline(value)
        }

    private fun inline(value: JsonElement): String = when (value) {
        is JsonObject -> value.entries.joinToString(", ", prefix = "{", postfix = "}") { (key, item) -> "${quoted(key)}: ${inline(item)}" }
        is JsonArray -> value.joinToString(", ", prefix = "[", postfix = "]") { inline(it) }
        else -> value.toString()
    }

    private fun quoted(text: String): String = JsonPrimitive(text).toString()

    // The first check of a replayed routine that [routine] fails, or null.
    private fun problem(routine: Routine): RoutineProblem? {
        val slots = routine.slots.map { it.name }
        val named = slots.toSet()
        return when {
            routine.name.isBlank() || routine.name.any { Normalizer.isLineBreak(it.code) } -> RoutineProblem.NAME
            named.size != slots.size || slots.any { !SLOT_NAME.matches(it) } -> RoutineProblem.SLOTS
            routine.steps.any { step -> listOfNotNull(step.labelSlot, step.titleSlot).any { it !in named } } -> RoutineProblem.SLOTS
            routine.phrasings.isEmpty() || routine.phrasings.any { markers(it) != named } -> RoutineProblem.PHRASINGS
            routine.steps.isEmpty() || routine.steps.any { Tools.spec(it.tool) == null || it.tool in Tools.NOT_IN_ROUTINES } -> RoutineProblem.STEPS
            strings(json.encodeToJsonElement(Routine.serializer(), routine)).any { Placeholders.holdsOne(Normalizer.visible(it)) } -> RoutineProblem.PLACEHOLDER
            routine.phrasings.any { phrasing -> RoutineMaker.OWN_PHRASES.any { RoutineMatcher.overlaps(it, phrasing) } } -> RoutineProblem.OWN_PHRASE
            else -> null
        }
    }

    private fun markers(phrasing: String): Set<String> = MARKER.findAll(phrasing).map { it.groupValues[1] }.toSet()

    // Every string of [root], keys and values, without recursion, so that no nesting of an argument overflows a stack.
    private fun strings(root: JsonElement): List<String> {
        val strings = mutableListOf<String>()
        val stack = ArrayDeque(listOf(root))
        while (stack.isNotEmpty()) {
            when (val element = stack.removeLast()) {
                is JsonObject -> element.forEach { (key, value) ->
                    strings += key
                    stack.addLast(value)
                }
                is JsonArray -> element.forEach(stack::addLast)
                is JsonPrimitive -> if (element.isString) strings += element.content
            }
        }
        return strings
    }
}
