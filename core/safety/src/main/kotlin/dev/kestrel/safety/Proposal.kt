package dev.kestrel.safety

/**
 * The twelve rows of spec 12.3's table, in their order (design D13 of sub-project 5): a later row is more restrictive, so
 * the action's category is the highest that any source suggests. [wire] is the name in the tools' `category` enum and in
 * a record's allowance. [REMEMBERING] is no row of the table: no action has it, only the owner's command (plan 8H,
 * "Changes to the design" 21), so the tools name only [ACTIONS]
 * at most, and the screen's tools only [DECLARED].
 */
enum class Category(val wire: String) {
    READING("reading"),
    TYPING_REQUEST("typing_request"),
    ORDINARY_SETTINGS("ordinary_settings"),
    TYPING_SCREEN_TEXT("typing_screen_text"),

    /** Moving or renaming the owner's files, which only `move_file` does (D56). */
    MOVING_FILES("moving_files"),

    /** Accepting an app's terms, licence agreement or privacy policy, which consents for the owner (spec 12.2 and 12.3). */
    ACCEPTING_TERMS("accepting_terms"),
    SENDING("sending"),
    CALLS("calls"),
    DELETING("deleting"),
    PAYMENTS("payments"),
    CREDENTIALS("credentials"),
    PROTECTED("protected"),

    /** The owner's command asks Kestrel to remember or forget something (spec 22.5.5 and 12.3; plan 8H, decision 21). */
    REMEMBERING("remembering"),
    ;

    companion object {
        /** The categories that an action has: spec 12.3's twelve rows, in their order. */
        val ACTIONS: List<Category> = entries - REMEMBERING

        /** The categories that the model may declare for an action on the screen: every row but the one that only a file tool has. */
        val DECLARED: List<Category> = ACTIONS - MOVING_FILES

        fun fromWire(name: String): Category? = entries.firstOrNull { it.wire == name }
    }
}

/** What kind of action a proposal is; each tool maps to one (design D10 and D13 of sub-project 5). */
enum class ActionKind {
    TAP,
    LONG_PRESS,
    TAP_AT,
    TYPE,
    SCROLL,
    SWIPE,

    /** `set_slider`, an action on an element whose category the model declares (design D19 of sub-project 6). */
    SET_SLIDER,
    BACK,
    HOME,
    WAIT,
    OPEN_APP,
    OPEN_URL,
    OPEN_DEEP_LINK,
    OPEN_SETTINGS,

    /** `web_fetch`, which reads a page without showing it: [LinkCheck.fetch] judges its address (spec 12.1, D55). */
    FETCH_URL,

    /** `web_search`, whose words [LinkCheck.search] judges (spec 12.1, D55). */
    SEARCH_WEB,
    LOOK_CLOSER,

    /** `find_*`, `list_*` and `get_location`. */
    READ_DATA,

    /** `set_alarm`, `set_timer`, `create_event`, `media_control` and `navigate`. */
    SETTINGS_DATA,
    SHARE_MEDIA,
    COMPOSE_SMS,

    /** `add_contact`: typing the request, or typing screen text (design D19 of sub-project 6). */
    ADD_CONTACT,

    /** `delete_contact`: deleting (design D19 of sub-project 6). */
    DELETE_CONTACT,

    /** The file tools that do more than list and read (D56). */
    MOVE_FILE,
    DELETE_FILE,
    OPEN_FILE,
    INSTALL_APK,

    /** `ask_user`, `say`, `finish` and `fail`. */
    DIALOGUE,

    /** `remember` and `forget`, which always ask the owner themselves (spec 11.4). */
    MEMORY,

    /**
     * `update_checklist` and `search_conversations`, which act on nothing on the phone and only write or read Kestrel's own
     * records of the goal and the conversations (design 7.2, 9.4 and 12.3 of sub-project 7). The loop runs them itself, and
     * the safety check rates them as reading.
     */
    KESTREL_RECORDS,
}

/** A point on the screen, in pixels. */
data class Point(val x: Int, val y: Int)

/**
 * Where `type_text` puts its text in a field: in place of the field's whole text, or before or after the text that the field
 * holds (plan 9B, fix round 2), so that adding a line to a note or a word to a message never retypes or loses the rest.
 */
enum class TextPlace(val wire: String) {
    WHOLE("whole"),
    START("start"),
    END("end"),
    ;

    /** The field's text after [typed] went into a field that held [held]. */
    fun result(held: String, typed: String): String = when (this) {
        WHOLE -> typed
        START -> typed + held
        END -> held + typed
    }
}

/** What `share_media` shares: how many photos and videos. */
data class ShareCount(val photos: Int, val videos: Int)

/**
 * The file or folder that a file tool acts on (D56), as the phone has it and never as the model named it: its [name], the
 * path of its [folder], empty for the top of the shared storage, and its [size] in bytes. `move_file` gives it [toFolder]
 * and [toName], where it will be, each the same as before when it stays.
 */
data class FileFacts(val name: String, val folder: String, val isFolder: Boolean, val size: Long, val toFolder: String = folder, val toName: String = name) {
    override fun toString(): String = "FileFacts(folder=$isFolder, moves=${toFolder != folder}, renames=${toName != name})"
}

/**
 * An action that the agent or a routine proposes (design D13 of sub-project 5). [targetKey] names an element of the
 * snapshot that is checked with it; [point] is a `TapAt` in screen pixels, with [pointText], its OCR line; [text] is
 * `type_text`'s text with placeholders, never a vault value; [link] is `open_url`'s or `open_deep_link`'s link, which
 * [LinkCheck] judges with the task's own words, or the address of `web_fetch`, with [fromWebResult] when it stands for the
 * number of a web result of this task; `web_search`'s words are its [text]; and [linkTargetPackage] is the package of the activity that `:app`
 * resolved for it; [receivingPackage] is the app that `share_media` or `compose_sms` opens. The launcher
 * labels come from `AppsPort`, because `:core:safety` cannot read them; null makes the question name the app by its
 * package's last part. Its text form prints only kinds and lengths.
 */
data class Proposal(
    val tool: String,
    val kind: ActionKind,
    val declared: Category? = null,
    val targetKey: String? = null,
    val point: Point? = null,
    val pointText: String? = null,
    val text: String? = null,
    val link: String? = null,
    val linkTargetPackage: String? = null,
    val receivingPackage: String? = null,
    val shareCount: ShareCount? = null,
    val frontAppLabel: String? = null,
    val receivingAppLabel: String? = null,
    /** `set_slider`'s percent, which its question names (design D19 of sub-project 6). */
    val percent: Int? = null,
    /** The contact that `add_contact` adds or `delete_contact` deletes, by its name and its (first) number. */
    val contactName: String? = null,
    val contactNumber: String? = null,
    /** Where `type_text`'s [text] goes in its field. */
    val place: TextPlace = TextPlace.WHOLE,
    /**
     * Whether [pointText] is content that a vision parse found, such as a text or a list item, rather than a control or an
     * OCR line: its call words name what the record is about and place no call, as a record's title in the tree does
     * (spec 12.2); its other words, such as Send, Delete or Pay, count as any press's words do.
     */
    val pointContent: Boolean = false,
    /** Whether [link] is an address that the web gave in this task, which `web_fetch` named by its number, never the model's. */
    val fromWebResult: Boolean = false,
    /** What a file tool acts on, which its question names. */
    val file: FileFacts? = null,
) {
    override fun toString(): String =
        "Proposal(tool=$tool, kind=$kind, declared=$declared, target=${targetKey != null}, point=${point != null}, " +
            "textLength=${text?.length ?: 0}, place=$place, linkLength=${link?.length ?: 0}, fromWebResult=$fromWebResult, percent=$percent, contact=${contactName != null}, file=$file)"
}
