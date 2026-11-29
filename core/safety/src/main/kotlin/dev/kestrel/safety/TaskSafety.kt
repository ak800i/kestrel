package dev.kestrel.safety

import dev.kestrel.commands.text.Normalizer

/**
 * A text that a task typed, with the field that it went into: [text] is what was typed, a vault's value included, so it
 * stays in memory only and its text form prints lengths (design D14 and D17 of sub-project 5).
 */
data class TypedText(val fieldKey: String, val fieldName: String?, val packageName: String?, val text: String) {
    override fun toString(): String = "TypedText(fieldNameLength=${fieldName?.length ?: 0}, textLength=${text.length})"
}

/**
 * A share flow (design D13 of sub-project 5): from `share_media`, `compose_sms`, an app's Share or Forward button or a
 * system share sheet, until the app shows a chat titled as one of the [selected] rows, the task opens something else or
 * goes home, or it leaves the flow's apps. [selected] holds the name of every row that the agent tapped in the list of
 * rows, so that it is never smaller than the real selection. [serial] numbers the task's flows from 1, so that a second
 * share of other items to the same chat is another flow, which a yes for the first one never covers (review 4 C2).
 */
data class ShareFlow(val receivingPackage: String, val selected: List<String>, val count: ShareCount?, val serial: Int = 0) {
    override fun toString(): String = "ShareFlow(serial=$serial, selected=${selected.size}, count=${count != null})"
}

/** A protected trail in Settings, from the page whose heading [startTitle] started it (design D13 of sub-project 5). */
data class ProtectedTrail(val startTitle: String) {
    override fun toString(): String = "ProtectedTrail(titleLength=${startTitle.length})"
}

/**
 * The task's own state that the safety check reads (design D13 of sub-project 5): its allowance, the [owner]'s own words,
 * the memory values that it used, what it typed, its share flow and its protected trail, how many share flows it started,
 * the vault's values that it revealed ([secrets], each with the words for its kind, such as "your one-time code"),
 * which a question names by those words, never by the value (design D14; review 2 I3), and the untrusted texts that went
 * to the model ([read]), which tell where a text that is not his request came from ([TypedSource]; spec 16.5).
 */
data class TaskSafety(
    val allowance: TaskAllowance,
    val owner: OwnerText = OwnerText.NONE,
    val memoryValues: List<String> = emptyList(),
    val typed: List<TypedText> = emptyList(),
    val shareFlow: ShareFlow? = null,
    val trail: ProtectedTrail? = null,
    val flows: Int = 0,
    val secrets: Map<String, String> = emptyMap(),
    val read: ReadText = ReadText.NONE,
) {
    /**
     * The words that the owner gave the task: his own, and those of the memory values that it used, which a typed text or
     * a search may hold without coming from the screen.
     */
    val knownWords: Set<String> get() = owner.words + memoryValues.flatMap { Normalizer.words(it) }

    /** Adds his [text], an answer or a steering message of his, so that typing its words is typing his request. */
    fun withOwnerWords(text: String): TaskSafety = copy(owner = owner + text)

    /**
     * Remembers a vault's [value] that the task typed after the owner's yes, with the [words] that name its kind
     * (`Placeholders.forConfirmation` of its placeholder), so that a later question shows and speaks the words instead.
     */
    fun withSecret(value: String, words: String): TaskSafety = copy(secrets = secrets + (value to words))

    /** Adds the untrusted [texts] that went to the model, as the run's quoting quoted them (spec 16.5). */
    fun withRead(texts: Collection<String>): TaskSafety = if (texts.isEmpty()) this else copy(read = read + texts)

    /**
     * [text] with every vault value of [secrets] replaced by the words for its kind, matched as the redactor matches a
     * known value, in [text]'s plain form ([Gaps.valuePattern]): with or without any run of spaces, dashes and line
     * breaks between its characters, and with hidden characters and marks among them, which the model never sees (design
     * D14; review 2 I3). A
     * question and the completion check compare texts in this form, so neither ever holds the value itself.
     */
    fun hide(text: String): String {
        var result = text
        for ((value, words) in secrets.entries.sortedByDescending { it.key.length }) {
            val pattern = Gaps.valuePattern(value) ?: continue
            result = Gaps.replace(result, pattern) { words }
        }
        return result
    }

    override fun toString(): String =
        "TaskSafety(allowance=$allowance, owner=$owner, memoryValues=${memoryValues.size}, typed=${typed.size}, " +
            "shareFlow=$shareFlow, trail=$trail, flows=$flows, secrets=${secrets.size}, read=$read)"

    companion object {
        /** The state at a task's start, from the owner's [request] and the [knownNames] of memory and the contacts. */
        fun start(request: String, knownNames: Set<String> = emptySet()): TaskSafety =
            TaskSafety(TaskAllowance.from(request, knownNames), owner = OwnerText.NONE + request)

        /** The ASCII digits of [text] in their order, every other character left out. */
        fun digitsOf(text: String): String = text.filter { it in '0'..'9' }
    }
}

/**
 * What the safety check takes from Android and the owner's settings besides the snapshot (design D13 and D16): whether a
 * package is agent-free, Android's emergency-number check, the phone apps (the default phone app added by `:app`), and
 * the debug-only aliases that map a fixture's package to a real app's self-chat rule (design D18).
 */
data class SafetyEnvironment(
    val isAgentFree: (String?) -> Boolean = { it == "dev.kestrel" },
    val emergency: EmergencyNumbers = EmergencyNumbers.UNKNOWN,
    val phonePackages: Set<String> = EmergencyGuard.PHONE_PACKAGES,
    val selfChatAliases: Map<String, String> = emptyMap(),
) {
    override fun toString(): String = "SafetyEnvironment(phonePackages=${phonePackages.size}, aliases=${selfChatAliases.size})"
}
