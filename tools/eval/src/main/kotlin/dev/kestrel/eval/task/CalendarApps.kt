package dev.kestrel.eval.task

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The calendar apps whose screens the evaluation knows (plan 9A, Task 11), defined in one place, the resource
 * `dev/kestrel/eval/calendar-apps.json`: each by its package, with the label of its editor's control that saves the event,
 * which a dry run's script taps as a model that reads the screen would, when its editor was recorded, and the words after
 * a reminder's minutes on its event screen (plan 9C, Task 16), as in "10 minutes before" or Samsung Calendar's "10 mins
 * before". The apps share no resource id or description for these (Google Calendar's "Save", Etar's "DONE"), so they are
 * data of their definitions, never a script's.
 */
internal object CalendarApps {
    @Serializable
    private data class App(@SerialName("package") val packageName: String, val saveLabel: String? = null, val reminderWords: String)

    @Serializable
    private data class Definitions(val apps: List<App>)

    private val apps: Map<String, App> by lazy {
        val text = CalendarApps::class.java.getResourceAsStream(FILE)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: throw IllegalStateException("No calendar app definitions in $FILE.")
        val apps = Json.decodeFromString<Definitions>(text).apps
        check(
            apps.isNotEmpty() && apps.map { it.packageName }.toSet().size == apps.size &&
                apps.all { it.saveLabel?.isNotBlank() != false && it.reminderWords.isNotBlank() },
        ) {
            "$FILE defines each calendar app once, with its reminder words and any save label."
        }
        apps.associateBy { it.packageName }
    }

    /** The label of the save control of [packageName]'s event editor, or null for an app whose editor is not defined. */
    fun saveLabel(packageName: String): String? = apps[packageName]?.saveLabel

    /** The words after a reminder's minutes on [packageName]'s event screen, or null for an app that is not defined. */
    fun reminderWords(packageName: String): String? = apps[packageName]?.reminderWords

    const val FILE = "/dev/kestrel/eval/calendar-apps.json"
}

/**
 * The label of the save control of the event editor that the device opens for a new event, as Kestrel's `create_event`
 * asks for one (an insert of `vnd.android.cursor.dir/event`), into the run's `{calendarSave}`, which the dry run's script
 * waits for and taps. The task is untestable on a device without such an editor, or with one that [CalendarApps] does not
 * define. It changes nothing.
 */
data object CalendarEditorSave : Setup {
    override fun apply(scope: RunScope): SetupResult {
        val resolved = scope.device.read("cmd package resolve-activity --brief -a android.intent.action.INSERT -t vnd.android.cursor.dir/event")
        val app = resolved.map { it.trim() }.lastOrNull { COMPONENT.matches(it) }?.substringBefore('/')
            ?: return SetupResult.Untestable("no app opens an editor for a new calendar event")
        val label = CalendarApps.saveLabel(app) ?: return SetupResult.Untestable("its event editor $app has no save label in ${CalendarApps.FILE.removePrefix("/")}")
        scope.values.calendarSave = label
        return SetupResult.Ready
    }

    private val COMPONENT = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)*/[.A-Za-z0-9_$]+""")
}
