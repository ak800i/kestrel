package dev.kestrel.safety

import dev.kestrel.screen.model.IntRect

/** What the safety check decides for a proposal (design D13 of sub-project 5). Every text form prints only kinds and lengths. */
sealed interface Decision {
    data object Run : Decision

    data class Confirm(val confirmation: Confirmation) : Decision

    data class HandOver(val handOver: dev.kestrel.safety.HandOver) : Decision

    /** [reason] is one of Kestrel's fixed sentences, which the model sees after "refused: ". */
    data class Block(val reason: String) : Decision {
        override fun toString(): String = "Block(reasonLength=${reason.length})"
    }
}

/** Why Kestrel stops acting and the owner acts himself (design D15 of sub-project 5). */
enum class HandOverKind { PAYMENT, CREDENTIALS, PERMISSION_DIALOG, CALL, PLAY_SERVICES, RECIPIENT, PERMISSION, ACCESS, INSTALL }

/** A hand-over with Kestrel's own text, which Kestrel speaks and the feedback bar shows. */
data class HandOver(val kind: HandOverKind, val text: String) {
    override fun toString(): String = "HandOver(kind=$kind, textLength=${text.length})"

    companion object {
        /** D15's fixed sentences; [HandOverKind.PERMISSION] and [HandOverKind.ACCESS] get theirs from the agent. */
        fun of(kind: HandOverKind): HandOver = HandOver(
            kind,
            when (kind) {
                HandOverKind.PAYMENT -> "This is a payment. Please finish it yourself, then say 'Kestrel, continue'."
                HandOverKind.CREDENTIALS -> "Please enter your password, then say 'Kestrel, continue'."
                HandOverKind.PERMISSION_DIALOG -> "The app asks for a permission. Please answer it, then say 'Kestrel, continue'."
                HandOverKind.CALL -> "Tap Call yourself if you want this call."
                HandOverKind.PLAY_SERVICES ->
                    "This is a Google Play services screen, which can show passwords. Please finish this step yourself, then say 'Kestrel, continue'."
                HandOverKind.RECIPIENT -> "I can't see who this goes to. Please check it and send it yourself, then say 'Kestrel, continue'."
                HandOverKind.PERMISSION -> "Kestrel needs a permission. Please answer Android's question."
                HandOverKind.ACCESS ->
                    "To read your notifications, Kestrel needs notification access. I'll open the page; turn on Kestrel, then say 'Kestrel, continue'."
                HandOverKind.INSTALL -> INSTALL
            },
        )

        /**
         * The hand-over to Android's installer (D56): [app] with its [version] and [packageName], which whoever made the APK
         * chose, and the [installed] version when Kestrel sees one, for the APK [file].
         */
        fun installer(app: String, version: String, packageName: String, installed: String?, file: FileFacts): HandOver = HandOver(
            HandOverKind.INSTALL,
            listOfNotNull(
                "This is ${ConfirmationBuilder.oneLine(app)} ${ConfirmationBuilder.oneLine(version)} ($packageName), from ${ConfirmationBuilder.oneLine(file.name)} in ${ConfirmationBuilder.place(file.folder)}.",
                installed?.let { "Version ${ConfirmationBuilder.oneLine(it)} is installed." },
                INSTALL,
            ).joinToString(" "),
        )

        private const val INSTALL = "Tap Install yourself if you want it."
    }
}

/**
 * A question that Kestrel's code built from the screen, never from the model's words (design D14 of sub-project 5):
 * [question] for the card, [spoken] for the voice (a long content is cut there), and what the owner confirms, so that
 * the fresh snapshot after his yes can be compared with it ([sameAs]). [omits]: the question leaves out a part of what a yes
 * authorizes, such as what a link holds.
 */
data class Confirmation(
    val question: String,
    val spoken: String,
    val category: Category,
    val recipients: List<String>,
    val appLabel: String?,
    val content: String?,
    val targetKey: String?,
    val targetBounds: IntRect?,
    val omits: Boolean = false,
) {
    /** Whether the voice says everything that a yes authorizes; otherwise no spoken yes counts (spec 12.4). */
    val saidWhole: Boolean get() = !omits && spoken == question

    /** The same recipients, app, content, target key and bounds: a yes for one counts for the other. */
    fun sameAs(other: Confirmation): Boolean =
        recipients == other.recipients && appLabel == other.appLabel && content == other.content &&
            targetKey == other.targetKey && targetBounds == other.targetBounds

    override fun toString(): String =
        "Confirmation(category=$category, questionLength=${question.length}, recipients=${recipients.size}, " +
            "contentLength=${content?.length ?: 0}, target=${targetKey != null})"
}

/** Which rule suggested a category or changed a decision, for the activity log's `SAFETY` entry (design D25). */
enum class Source { DECLARED, FIXED, LABEL_WORDS, COMPOSE, PHONE_APP, SHARE_FLOW, PROTECTED_SCREEN, CREDENTIALS, PAYMENTS, TERMS, TYPING, LINK, PLACEHOLDER, COVERED, TEST_MODE }

/**
 * The rule that made a decision or a refusal, by a fixed word of its own (main spec 22.9.3; plan 8C's amendment of
 * 2026-12-02), so that a record shows why the floor stopped an action, never by Kestrel's sentence: the mode's answer for
 * the category, the task's allowance (the owner never asked for it), a placeholder, the floor's payments, credentials,
 * protected screens and calls, a delete that nothing brings back, Android's permission dialog, a question whose recipient the screen does not name, a link,
 * an agent-free app, Play services, test mode, and a screen that changed or a window that covers the point.
 */
enum class SafetyRule(val wire: String) {
    MODE("mode"),
    ALLOWANCE("allowance"),
    PLACEHOLDER("placeholder"),
    PAYMENT("payment"),
    CREDENTIALS("credentials"),
    PROTECTED("protected"),
    CALL("call"),
    FINAL_DELETE("final-delete"),
    PERMISSION_DIALOG("permission-dialog"),
    RECIPIENT("recipient"),
    LINK("link"),
    AGENT_FREE("agent-free"),
    PLAY_SERVICES("play-services"),
    TEST_MODE("test-mode"),
    CHANGED("changed"),
    COVERED("covered"),
    ;

    companion object {
        /** The rule of an app that the agent may not use: Play services' own, or else the agent-free list's, which holds Kestrel. */
        fun closedApp(packageName: String?): SafetyRule = if (packageName == AgentFreeApps.PLAY_SERVICES) PLAY_SERVICES else AGENT_FREE
    }
}

/**
 * The safety check's whole answer: the category with its sources, the decision before test mode, which the runs use to
 * judge Standard mode while test mode is on (design D27), the final decision and the [rule] that made it. [sends] is true
 * when any source suggests sending, also when a higher category wins ("Send and delete"), so that the question names the
 * recipient and test mode checks it (review 2 I2). [beforeTestModeRule] is the rule that made [beforeTestMode] when test
 * mode changed the decision, and null when it did not (plan 8F's amendment of 2026-12-04; spec 22.9.3), so that a record
 * shows which rule would have decided the call without test mode. [refusedApp] is the package of the app that an
 * agent-free or Play services' refusal kept the action out of (plan 8I's fix round), which the evaluation's record names.
 * [deleteScope] is what a delete removes ([DeleteScope]), for an action of the deleting category, and null for any other.
 */
data class Assessment(
    val category: Category,
    val sources: Set<Source>,
    val beforeTestMode: Decision,
    val decision: Decision,
    val rule: SafetyRule,
    val sends: Boolean = false,
    val beforeTestModeRule: SafetyRule? = null,
    val refusedApp: String? = null,
    val deleteScope: DeleteScope? = null,
)
