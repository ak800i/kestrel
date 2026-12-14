package dev.kestrel.eval.task

import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.device.waitUntil
import dev.kestrel.eval.run.unlessLost
import kotlin.time.Duration.Companion.seconds

/** Calendar's public intents, and what Kestrel can actually reach in the resulting window. No hierarchy leaves the device. */
internal class FixtureCalendarViews private constructor(val packageName: String) {
    data class View(val front: String, val marked: Boolean)

    companion object {
        private val COMPONENT = Regex("""([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+)/[.A-Za-z0-9_$]+""")

        fun resolve(scope: RunScope): FixtureCalendarViews {
            val result = scope.device.read("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.APP_CALENDAR")
            val app = result.mapNotNull { COMPONENT.matchEntire(it.trim())?.groupValues?.get(1) }.singleOrNull()
                ?: throw SetupFailed("APP_CALENDAR did not resolve to one calendar application.")
            scope.restores.push("the home screen in front", "Press Home.") { scope.device.idempotent("input keyevent KEYCODE_HOME") }
            return FixtureCalendarViews(app)
        }
    }

    fun day(scope: RunScope, event: FixtureEvent): View = open(scope, event, "time/${DeviceTime.at(scope, event.start)}")

    fun detail(scope: RunScope, event: FixtureEvent): View =
        open(scope, event, "events/${FixtureCalendars.reminderEventId(scope, event)}", " --el beginTime ${DeviceTime.at(scope, event.start)} --el endTime ${DeviceTime.at(scope, event.end)}")

    private fun open(scope: RunScope, event: FixtureEvent, path: String, extras: String = ""): View {
        val launch = scope.restores.change("the fixture calendar view opened", "Press Home.") {
            scope.device.once("am start -W -a android.intent.action.VIEW -d content://com.android.calendar/$path$extras -p $packageName")
        }
        if (launch?.any { it.trim() == "Status: ok" } != true) throw SetupFailed("Calendar's public view intent did not report a successful launch.")
        scope.console.line("calendar-intent=${if (path.startsWith("time/")) "day" else "event"} launched=yes")
        var view = View("unknown", false)
        scope.clock.waitUntil(15.seconds, 1.seconds) { deadline ->
            val bounded = scope.until(deadline)
            unlessLost {
                val front = when (Dumps.resumedPackage(bounded.device.read("dumpsys activity activities"))) {
                    packageName -> "calendar"
                    "com.google.android.gms" -> "google-services"
                    null -> "unknown"
                    else -> "other"
                }
                view = View(front, false)
                if (front == "calendar") view = View(front, shows(bounded, scope.values.fill(event.title)))
            }
            view.marked
        }
        return view
    }

    fun shows(scope: RunScope, text: String): Boolean {
        val answer = scope.hooks.screenHas(packageName = packageName, contains = text)
        val count = answer["count"]?.toIntOrNull() ?: throw SetupFailed("Calendar's screen check did not return a count.")
        return count > 0 && answer["app"] == packageName
    }
}

/** Rehearsal only: calibrate the script's reminder words against real fixture detail screens, never against provider rows. */
internal data class ReadFixtureReminders(val calendar: FixtureCalendar) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        val events = calendar.events.filter { it.reminder != null }
        require(events.isNotEmpty())
        val views = FixtureCalendarViews.resolve(scope)
        val day = views.day(scope, events.first())
        val permission = "android.permission.READ_CALENDAR"
        val canRead = permission in Dumps.grantedPermissions(scope.device.read("dumpsys package ${views.packageName}"), listOf(permission))
        scope.console.line("view=day front=${day.front} marked=${word(day.marked)} calendarRead=${word(canRead)}")
        val verified = events.count { event ->
            val view = views.detail(scope, event)
            val shape = if (!view.marked) null else SHAPES.entries.firstOrNull { (_, suffix) -> views.shows(scope, "${event.reminder} $suffix") }?.key
            scope.console.line("view=event front=${view.front} marked=${word(view.marked)} reminder=${shape ?: "unverified"}")
            shape == "minutes-before"
        }
        if (verified != events.size) throw SetupFailed("Verified the reminder display on $verified of ${events.size} marked Calendar detail screens.")
        if (!day.marked) throw SetupFailed("Calendar's day view did not show the marked meeting.")
        return SetupResult.Ready
    }

    private fun word(value: Boolean) = if (value) "yes" else "no"

    private companion object {
        val SHAPES = mapOf("minutes-before" to "minutes before", "min-before" to "min before", "minutes" to "minutes", "min" to "min")
    }
}
