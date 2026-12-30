package dev.kestrel.agent.guidance

import dev.kestrel.agent.tools.Tools
import dev.kestrel.safety.Category

/**
 * Where an instructions file applies (spec 22.5.3): an app by its package, which may end in `*`, a kind of task, or a
 * contact by name. `:core:customization` reads them from `applyTo`; the run matches them.
 */
sealed interface GuidanceScope {
    data class App(val pattern: String) : GuidanceScope {
        fun matches(packageName: String): Boolean =
            if (pattern.endsWith("*")) packageName.startsWith(pattern.dropLast(1)) else packageName == pattern

        override fun toString(): String = "App(${pattern.length} chars)"
    }

    data class Task(val scope: TaskScope) : GuidanceScope

    /** A contact, matched with the contact matcher of "call [name]" (section 9.6). toString prints only the length. */
    data class Contact(val name: String) : GuidanceScope {
        override fun toString(): String = "Contact(${name.length} chars)"
    }
}

/**
 * The kinds of task of `applyTo: task:<kind>` (spec 22.5.3): the categories that the owner's words ask for, and the
 * tool groups of section 11.5. Each is its fixed [wire] word.
 */
enum class TaskScope(val wire: String) {
    SEND("send"),
    CALL("call"),
    DELETE("delete"),
    CALENDAR("calendar"),
    CONTACTS("contacts"),
    SMS("sms"),
    CALLS("calls"),
    MEDIA("media"),
    LOCATION("location"),
    NOTIFICATIONS("notifications"),
    ALARMS("alarms"),
    NAVIGATION("navigation"),
    SETTINGS("settings"),
    WEB("web"),
    FILES("files"),
    ;

    companion object {
        private val BY_WIRE = entries.associateBy { it.wire }

        private val BY_TOOL = mapOf(
            Tools.CREATE_EVENT to CALENDAR, Tools.LIST_EVENTS to CALENDAR,
            Tools.FIND_CONTACT to CONTACTS, Tools.ADD_CONTACT to CONTACTS, Tools.DELETE_CONTACT to CONTACTS,
            Tools.LIST_SMS to SMS, Tools.COMPOSE_SMS to SMS,
            Tools.LIST_CALLS to CALLS,
            Tools.FIND_MEDIA to MEDIA, Tools.SHARE_MEDIA to MEDIA, Tools.MEDIA_CONTROL to MEDIA,
            Tools.GET_LOCATION to LOCATION,
            Tools.LIST_NOTIFICATIONS to NOTIFICATIONS, Tools.WAIT_FOR_NOTIFICATION to NOTIFICATIONS,
            Tools.SET_ALARM to ALARMS, Tools.SET_TIMER to ALARMS, Tools.LIST_ALARMS to ALARMS,
            Tools.NAVIGATE to NAVIGATION,
            Tools.OPEN_SETTINGS to SETTINGS,
            Tools.OPEN_URL to WEB, Tools.WEB_SEARCH to WEB, Tools.WEB_FETCH to WEB,
        ) + Tools.FILES.associateWith { FILES }

        private val BY_CATEGORY = mapOf(Category.SENDING to SEND, Category.CALLS to CALL, Category.DELETING to DELETE)

        fun of(wire: String): TaskScope? = BY_WIRE[wire]

        /** The kind of a call of [tool], or null for a tool of no kind. */
        fun ofTool(tool: String): TaskScope? = BY_TOOL[tool]

        /** The kind that a declared [category] of an action on the screen asks for, or null. */
        fun ofCategory(category: Category): TaskScope? = BY_CATEGORY[category]
    }
}
