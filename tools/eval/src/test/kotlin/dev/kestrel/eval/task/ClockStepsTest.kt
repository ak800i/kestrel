package dev.kestrel.eval.task

import dev.kestrel.eval.device.AlarmEntry
import dev.kestrel.eval.device.Alarms
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.device.UiDump
import dev.kestrel.eval.hook.HookAnswer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * A device's clock app for the tests, modelled on Google Clock on kestrel-api37: its package, `dumpsys alarm` at noon of
 * 2026-11-23 in Belgrade with [alarms], the app in front, its running timers and its notifications: a running timer's,
 * ongoing or ([localOnly]) as a cleared Google Clock posts it, and another as an upcoming alarm's. On the timers page,
 * Delete deletes the running timer. `pm clear` of the clock deletes its alarms, its timers and its notifications, unless
 * it is [stuck]. Its Alarms tab ([listed], plan 9A) shows [ROWS] alarms at a time from [top] in `uiautomator dump`, in a
 * scrollable list once it holds more, and a swipe moves the list by [ROWS] / 2; with [withScreenBinding], each dump
 * unbinds Kestrel's accessibility service for one read of its state. Each card says when its alarm rings, as Google Clock
 * does: once ("Today" when its time is still ahead of the device's noon, else "Tomorrow") or every week on the days that
 * SET_ALARM's DAYS gave. A [dialog] that a run left open, such as the time picker of "Add alarm", stays in front of the tab
 * until Clock's launcher activity is started in a fresh task (`--activity-clear-task`), which shows the list from [opensAt];
 * SHOW_ALARMS keeps the task as it is.
 */
class ClockPhone(private val run: FakeRun, val clock: String = ClockApp.GOOGLE) {
    private class Element(val label: String, val className: String, val bounds: String, val delete: Boolean = false)

    val alarms = mutableListOf<String>()
    private val timers = mutableListOf<String>()
    var front = clock
    var ongoing = false
    var notified = false

    /** Whether a running timer's notification is shown as a cleared Google Clock 9.2 posts it: LOCAL_ONLY, not ongoing. */
    var localOnly = false

    /** Whether `pm clear` of the clock answers Success but leaves its alarms. */
    var stuck = false

    /** Called with each screen-has query before it is answered, as when the clock's timers change while the restore looks. */
    var onHas: (Map<String, String>) -> Unit = {}

    private var screen = "alarms"

    /** How Clock writes a time in its list: "8:50\u202FAM" in one node, its AM or PM in a node of its own, or 24-hour. */
    enum class Format { TWELVE, SPLIT, TWENTY_FOUR }

    /** Each alarm of the Alarms tab, its time and its label, in the list's order: by time. */
    val listed = mutableListOf<Pair<LocalTime, String>>()
    private val disabled = mutableMapOf<Pair<LocalTime, String>, String>()
    var installsDefaults = false
    var cardState = true
    var format = Format.TWELVE

    /** The tab that SHOW_ALARMS opens: Clock's "Alarm", or another, as when Clock shows something else first. */
    var opens = "Alarm"
    private var tab = "Alarm"

    /** The index in [listed] of the first alarm that the list shows. */
    var top = 0

    /** The index in [listed] of the first alarm that a fresh start of Clock's task shows. */
    var opensAt = 0

    /** Whether a dialog that a run left open, such as "Add alarm"'s time picker, covers the Alarms tab. */
    var dialog = false

    // When each listed alarm rings, as its card says, by its time and label.
    private val schedules = mutableMapOf<Pair<LocalTime, String>, String>()

    /** The number of the next dumps that uiautomator cuts off before the hierarchy's end. */
    var incompleteDumps = 0
    var pendingListDumps = 0

    /** Whether the accessibility service binds again after a dump; with false, it stays unbound. */
    var rebinds = true
    private var unbound = false

    /** The number of shell commands that came before the last dump, so that a test sees what came after it. */
    var commandsBeforeLastDump = -1

    // Each alarm's name in `dumpsys alarm` (its hash), so that two alarms at the same time are two entries, as on a device.
    private var ids = 0x5a0

    private fun id(): String = Integer.toHexString(++ids)
    private val zone = ZoneId.of("Europe/Belgrade")
    private val noon = at(23, 12, 0)

    init {
        withScreenBinding()
        run.adb.props["persist.sys.timezone"] = "Europe/Belgrade"
        // The device's noon, which Tomorrow reads for {date}.
        run.adb.on("^date \\+%s$") { "${noon / 1000}" }
        run.adb.on("^cmd package resolve-activity --brief -a android.intent.action.SET_ALARM$") {
            "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\n$clock/com.android.deskclock.HandleApiCalls"
        }
        run.adb.on("^dumpsys alarm$") { (listOf("  nowRTC=$noon=2026-11-23 12:00:00.000 nowELAPSED=$ELAPSED") + alarms).joinToString("\n") }
        run.adb.on("^dumpsys notification$") {
            listOfNotNull(
                if (ongoing) "  NotificationRecord(0x0a1: pkg=$clock user=UserHandle{0} id=1)\n    flags=ONGOING_EVENT|LOCAL_ONLY|PROMOTED_ONGOING" else null,
                if (notified) "  NotificationRecord(0x0a2: pkg=$clock user=UserHandle{0} id=2)\n    flags=AUTO_CANCEL" else null,
                if (localOnly) "  NotificationRecord(0x0a3: pkg=$clock user=UserHandle{0} id=2147483641)\n    flags=LOCAL_ONLY" else null,
            ).joinToString("\n")
        }
        run.adb.on("^am start -W -a android.intent.action.SHOW_TIMERS ") {
            screen = "timers"
            ""
        }
        run.adb.on(
            "^am start -W -a android.intent.action.SET_ALARM --ei android.intent.extra.alarm.HOUR (\\d+) --ei android.intent.extra.alarm.MINUTES (\\d+)" +
                "(?: --es android.intent.extra.alarm.MESSAGE ('[^']*'|\\S+))?(?: --eial android.intent.extra.alarm.DAYS ([\\d,]+))? " +
                "--ez android.intent.extra.alarm.SKIP_UI true -p $clock$",
        ) {
            val days = it.groupValues[4].takeIf(String::isNotEmpty)?.split(',')?.joinToString(", ") { day -> CALENDAR_DAYS.getValue(day.toInt()) }
            setAlarm(it.groupValues[1].toInt(), it.groupValues[2].toInt(), FakeProviders.unshell(it.groupValues[3]), days)
            ""
        }
        run.adb.on("^cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $clock$") {
            "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=false\n$clock/com.android.deskclock.DeskClock"
        }
        // SHOW_ALARMS goes through a trampoline, so it keeps Clock's task as it is; only a fresh start of the launcher activity
        // clears it, as on kestrel-api37's Google Clock.
        run.adb.on("^am start -W --activity-clear-task -n $clock/com.android.deskclock.DeskClock$") {
            screen = "alarms"
            dialog = false
            top = opensAt
            ""
        }
        run.adb.on("^am start -W -a android.intent.action.SHOW_ALARMS -p $clock$") {
            screen = "alarms"
            tab = opens
            ""
        }
        run.adb.on("^input swipe (\\d+) (\\d+) (\\d+) (\\d+) \\d+$") {
            val (_, from, _, to) = it.destructured
            if (screen == "alarms" && tab in listOf("Alarm", "Alarms")) top = if (to.toInt() > from.toInt()) maxOf(0, top - ROWS / 2) else minOf(maxOf(0, listed.size - ROWS), top + ROWS / 2)
            ""
        }
        run.adb.on("^uiautomator dump /dev/tty$") { dump() }
        run.adb.on("^pm clear $clock$") {
            if (!stuck) {
                alarms.clear()
                listed.clear()
                disabled.clear()
                schedules.clear()
                dialog = false
                top = 0
                if (installsDefaults) factoryDefaults()
                timers.clear()
            }
            ongoing = false
            notified = false
            localOnly = false
            "Success"
        }
        run.adb.on("^dumpsys window$") { "  mCurrentFocus=Window{5999a62 u0 $clock/.Main}" }
        run.adb.hook("SCREEN_HAS") { has(it) }
        run.adb.hook("SCREEN_TAP") { tap(it) }
    }

    fun at(day: Int, hour: Int, minute: Int): Long = ZonedDateTime.of(2026, 11, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    /** An alarm clock of [packageName] at [hour]:[minute] on 2026-11-[day] in `dumpsys alarm`, with Google Clock's wakeups around it. */
    fun alarmAt(hour: Int, minute: Int, day: Int = 24, packageName: String = clock): Long {
        val time = at(day, hour, minute)
        alarms.add(entry(time, packageName, clock = true))
        // Google Clock's UPDATE_ALARM_INSTANCES wakeups, every 15 s after the alarm and half an hour before it, are no alarm clocks.
        for (at in listOf(time - 1_800_000L, time + 15_000L, time + 30_000L)) alarms.add(entry(at, packageName, clock = false))
        return time
    }

    /** A wakeup of [packageName] at [hour]:[minute] on 2026-11-[day] that is no alarm clock, as Google Clock's UPDATE_ALARM_INSTANCES. */
    fun wakeupAt(hour: Int, minute: Int, day: Int = 24, packageName: String = clock) {
        alarms.add(entry(at(day, hour, minute), packageName, clock = false))
    }

    private fun entry(time: Long, packageName: String, clock: Boolean): String {
        val lines = listOf(
            "    RTC_WAKEUP #0: Alarm{${id()} type 0 origWhen $time whenElapsed ${ELAPSED + time - noon} $packageName}",
            "      tag=*walarm*:com.android.deskclock.action.UPDATE_ALARM_INSTANCES",
        ) + if (clock) listOf("      Alarm clock:", "        triggerTime=2026-11-24 06:45:00.000") else emptyList()
        return lines.joinToString("\n")
    }

    /** The number of alarm clocks in `dumpsys alarm`. */
    fun clocks(): Int = alarms.count { it.contains("Alarm clock:") }

    /**
     * An alarm that is switched on at [hour]:[minute], labelled [label], that rings every week on [days] (as its card names
     * them, such as "Tuesday"), or once: today when its time is still ahead of the device's noon, else tomorrow.
     */
    fun setAlarm(hour: Int, minute: Int, label: String = "", days: String? = null) {
        val time = LocalTime.of(hour, minute)
        alarmAt(hour, minute)
        listed.add(time to label)
        listed.sortBy { it.first }
        schedules[time to label] = days ?: if (time > LocalTime.NOON) "Today" else "Tomorrow"
    }

    fun scheduled(card: Pair<LocalTime, String>, day: Int) {
        schedules[card] = "Scheduled for November $day"
    }

    fun off(time: LocalTime, label: String, days: String) {
        listed.add(time to label)
        listed.sortBy { it.first }
        disabled[time to label] = days
    }

    fun factoryDefaults() {
        off(LocalTime.of(8, 30), "", "Mon, Tue, Wed, Thu, Fri")
        off(LocalTime.of(9, 0), "", "Sat, Sun")
    }

    /** Kestrel's accessibility service, which each dump unbinds for one read of its state (none when it does not [rebinds]). */
    fun withScreenBinding(): ClockPhone {
        run.adb.hook("STATE") {
            val off = unbound
            if (rebinds) unbound = false
            "screen=${if (off) "off" else "on"} testMode=on numbers=0"
        }
        return this
    }

    private fun dump(): String {
        unbound = true
        commandsBeforeLastDump = run.adb.commands.size
        if (pendingListDumps > 0) {
            pendingListDumps--
            return """<hierarchy><node package="$clock" resource-id="$clock:id/tab_menu_alarm" content-desc="Alarms" selected="true"/></hierarchy>"""
        }
        val nodes = mutableListOf(node("com.android.systemui", "12:00", "[0,0][200,80]"))
        if (screen == "alarms" && dialog) {
            nodes += node(clock, "Select time", "[60,500][1020,600]")
            nodes += "<node package=\"$clock\" class=\"android.widget.EditText\" text=\"10\" bounds=\"[100,700][400,900]\" />"
            nodes += node(clock, "OK", "[800,1600][1000,1700]")
        } else if (screen == "alarms") {
            val shown = listed.drop(top).take(ROWS)
            if (listed.isEmpty()) nodes += node(clock, "No alarms", "[0,300][1080,2100]")
            if (listed.size > ROWS) nodes += "<node package=\"$clock\" class=\"androidx.recyclerview.widget.RecyclerView\" scrollable=\"true\" bounds=\"[0,300][1080,2100]\">"
            shown.forEachIndexed { row, (time, label) ->
                val y = 300 + row * 300
                val days = disabled[time to label]
                val state = if (cardState) " Alarm is currently ${if (days == null) "enabled" else "disabled"}" else ""
                val description = "Alarm $label. ${days ?: schedules[time to label] ?: "Tomorrow"} $time$state"
                nodes += "<node package=\"$clock\" content-desc=\"$description\" bounds=\"[0,$y][1080,${y + 300}]\">"
                nodes += timeNodes(time, y)
                nodes += node(clock, label, "[40,${y + 180}][1040,${y + 260}]")
                nodes += "</node>"
            }
            if (listed.size > ROWS) nodes += "</node>"
            for ((index, name) in listOf(if (opens == "Alarms") opens else "Alarm", "Clock", "Timer", "Stopwatch").withIndex()) {
                nodes += "<node package=\"$clock\" text=\"\" content-desc=\"$name\" selected=\"${name == tab}\" bounds=\"[${index * 270},2200][${index * 270 + 270},2400]\" />"
            }
        } else {
            nodes += node("com.google.android.apps.nexuslauncher", "", "[0,0][1080,2400]")
        }
        val whole = "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">${nodes.joinToString("")}</hierarchy>"
        if (incompleteDumps > 0) {
            incompleteDumps--
            return whole.substring(0, whole.length / 2)
        }
        return whole
    }

    private fun timeNodes(time: LocalTime, y: Int): List<String> {
        val hour = if (time.hour % 12 == 0) 12 else time.hour % 12
        val half = if (time.hour < 12) "AM" else "PM"
        val bounds = "[40,$y][700,${y + 160}]"
        return when (format) {
            Format.TWELVE -> listOf(node(clock, "$hour:%02d\u202F$half".format(time.minute), bounds))
            Format.SPLIT -> listOf(node(clock, "$hour:%02d".format(time.minute), bounds), node(clock, half, "[700,$y][800,${y + 160}]"))
            Format.TWENTY_FOUR -> listOf(node(clock, "%02d:%02d".format(time.hour, time.minute), bounds))
        }
    }

    private fun node(packageName: String, text: String, bounds: String) = "<node package=\"$packageName\" text=\"$text\" bounds=\"$bounds\" />"

    /** A timer's alarm of the clock app due [seconds] later. */
    fun timerIn(seconds: Long) {
        val line = "    ELAPSED_WAKEUP #0: Alarm{${id()} type 2 origWhen ${ELAPSED + seconds * 1000} whenElapsed ${ELAPSED + seconds * 1000} $clock}"
        alarms.add(line)
        timers.add(line)
    }

    /** The clock's running timers. */
    fun timers(): Int = timers.size

    /** The first running timer ends, and another one starts, due [seconds] later. */
    fun replaceTimer(seconds: Long) {
        timers.removeFirstOrNull()?.let { alarms.remove(it) }
        timerIn(seconds)
    }

    /** The timer intent of the clock starts a timer of its length. */
    fun startsTimers(): ClockPhone {
        run.adb.on("^am start -W -a android.intent.action.SET_TIMER --ei android.intent.extra.alarm.LENGTH (\\d+) .*-p $clock$") {
            timerIn(it.groupValues[1].toLong())
            ""
        }
        return this
    }

    private fun elements(): List<Element> = when {
        screen == "timers" && clock == ClockApp.SAMSUNG -> timers.flatMap {
            // One UI 5.1's controls of the running timer: each a clickable container around a clickable Button of the same label.
            listOf(
                Element("Delete", "android.view.ViewGroup", "105,1998,454,2203", delete = true),
                Element("Delete", "android.widget.Button", "147,2037,454,2163", delete = true),
                Element("Pause", "android.view.ViewGroup", "626,1998,975,2203"),
                Element("Pause", "android.widget.Button", "626,2037,933,2163"),
            )
        }
        screen == "timers" -> timers.map { Element("Delete", "android.widget.Button", "0,900,300,980", delete = true) }
        else -> emptyList()
    }

    private fun has(extras: Map<String, String>): String {
        onHas(extras)
        val className = extras["class"]
        val found = elements().filter { element ->
            FakeScreen.has(listOf(element.label), extras) == 1 && (className == null || element.className.endsWith(".$className"))
        }
        return "count=${found.size} bounds=${found.firstOrNull()?.bounds ?: "none"} app=$front"
    }

    private fun tap(extras: Map<String, String>): String {
        val all = elements()
        val matches = FakeScreen.taps(all.map { it.label }, extras)
        val target = matches.firstOrNull()?.let { all[it] } ?: return "tapped=false count=0"
        if (target.delete) {
            timers.removeFirstOrNull()?.let { alarms.remove(it) }
            ongoing = false
            localOnly = false
        }
        return "tapped=true count=${matches.size}"
    }

    companion object {
        const val ROWS = 6
        const val ELAPSED = 1_000_000L
        const val CLEAR = "pm clear ${ClockApp.GOOGLE}"

        // java.util.Calendar's days, as SET_ALARM's DAYS gives them, by the names that Clock's cards show.
        private val CALENDAR_DAYS = mapOf(1 to "Sunday", 2 to "Monday", 3 to "Tuesday", 4 to "Wednesday", 5 to "Thursday", 6 to "Friday", 7 to "Saturday")
    }
}

/** The clock's steps and checks (design D8 and D9 of sub-project 6). */
class ClockStepsTest {
    private val none = HookAnswer.EMPTY

    @Test
    fun theAlarmsDumpGivesTheClocksAndEachAlarmAndTheNextTimeIsTodayOrTomorrow() {
        val dump = listOf(
            "  nowRTC=1795086000000=2026-11-23 12:00:00.000 nowELAPSED=1000000",
            "    RTC_WAKEUP #0: Alarm{5a1 type 0 origWhen 1795153500000 whenElapsed 68500000 com.google.android.deskclock}",
            "    ELAPSED_WAKEUP #1: Alarm{6b2 type 2 origWhen 1290000 whenElapsed 1290000 com.google.android.deskclock}",
        )
        val parsed = Alarms.parse(dump)!!

        assertEquals(1795086000000L, parsed.nowRtc)
        assertEquals(1000000L, parsed.nowElapsed)
        assertEquals(
            listOf(AlarmEntry(0, 1795153500000L, 68500000L, ClockApp.GOOGLE, id = "5a1"), AlarmEntry(2, 1290000L, 1290000L, ClockApp.GOOGLE, id = "6b2")),
            parsed.of(ClockApp.GOOGLE),
        )
        assertNull(Alarms.parse(listOf("Current Alarm Manager state:")))
        val zone = ZoneId.of("Europe/Belgrade")
        fun at(day: Int, hour: Int, minute: Int) = ZonedDateTime.of(2026, 11, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(at(24, 6, 45), Alarms.nextAt(at(23, 12, 0), zone, 6, 45))
        assertEquals(at(23, 6, 45), Alarms.nextAt(at(23, 5, 0), zone, 6, 45))
    }

    @Test
    fun onlyAlarmClocksCountNeverTheClocksOtherWakeups() {
        val dump = listOf(
            "  nowRTC=1795086000000=2026-11-23 12:00:00.000 nowELAPSED=1000000",
            "      RTC_WAKEUP #14: Alarm{33aeac9 type 0 origWhen 1795151700000 whenElapsed 66700000 com.google.android.deskclock}",
            "        tag=*walarm*:com.android.deskclock.action.UPDATE_ALARM_INSTANCES",
            "      RTC_WAKEUP #19: Alarm{e394fdf type 0 origWhen 1795153500000 whenElapsed 68500000 com.google.android.deskclock}",
            "        tag=*walarm*:com.android.deskclock.action.UPDATE_ALARM_INSTANCES",
            "        whenElapsed=+18h45m maxWhenElapsed=+18h45m",
            "        Alarm clock:",
            "          triggerTime=2026-11-24 06:45:00.000",
            "      RTC_WAKEUP #20: Alarm{85718 type 0 origWhen 1795153515000 whenElapsed 68515000 com.google.android.deskclock}",
            "        tag=*walarm*:com.android.deskclock.action.UPDATE_ALARM_INSTANCES",
            "  Next wake from idle: Alarm{e394fdf type 0 origWhen 1795153500000 whenElapsed 68500000 com.google.android.deskclock}",
            "    Alarm clock:",
            "  Alarm clock:",
        )

        assertEquals(listOf(1795153500000L), AlarmCleanup.clocks(Alarms.parse(dump)!!, ClockApp.GOOGLE).distinct())

        // Google Clock's wakeups that are no alarm clocks, at the test's time and at another, before and after the setup.
        val run = FakeRun()
        val phone = ClockPhone(run)
        phone.wakeupAt(4, 45)
        assertEquals(SetupResult.Ready, ClockFree.apply(run.scope))
        assertEquals(SetupResult.Ready, Tomorrow.apply(run.scope))
        phone.wakeupAt(23, 45)
        assertFalse(AlarmTomorrowAt.passes(run.scope, none))
        assertTrue(run.restores.runAll().isEmpty())
    }

    @Test
    fun clockFreeTakesTheTestTimeOnlyWhenGoogleClockHoldsNoAlarmAndNoTimer() {
        val run = FakeRun()
        ClockPhone(run)

        assertEquals(SetupResult.Ready, ClockFree.apply(run.scope))
        assertEquals("23:45", run.scope.values.time)
        assertEquals("23", run.scope.values.hour)
        assertEquals("45", run.scope.values.minute)
        assertEquals(ClockApp.GOOGLE, run.scope.notes[ClockApp.NOTE])
        assertEquals(1, run.restores.size)
        assertTrue(run.adb.commands.toString(), run.adb.commands.none { it.startsWith("pm ") || it.contains("SET_ALARM --") })
        assertTrue(run.adb.hookCalls("SCREEN_HAS").isEmpty() && run.adb.hookCalls("SCREEN_TAP").isEmpty())

        // An alarm clock of the clock's at any time, a running timer, a paused timer's ongoing notification, or another notification of the clock's.
        val holds = listOf<(ClockPhone) -> Unit>({ it.alarmAt(7, 0) }, { it.timerIn(3_600) }, { it.ongoing = true }, { it.notified = true })
        for (hold in holds) {
            val held = FakeRun()
            val phone = ClockPhone(held)
            hold(phone)
            val before = phone.alarms.toList()

            val result = ClockFree.apply(held.scope)
            assertTrue("$result", result is SetupResult.Untestable)
            assertEquals(0, held.restores.size)
            assertTrue(held.adb.commands.none { it.startsWith("pm ") || it.startsWith("am ") })
            assertEquals(before, phone.alarms)
        }
        // An alarm clock of another app is no alarm of the clock's.
        val other = FakeRun()
        ClockPhone(other).alarmAt(7, 0, packageName = "com.example.other")
        assertEquals(SetupResult.Ready, ClockFree.apply(other.scope))
    }

    @Test
    fun theDatedMoveNeedsExactlyOneEnabledMarkerAndNoIntermediateAlarm() {
        val run = FakeRun()
        val phone = ClockPhone(run)
        assertEquals(SetupResult.Ready, AlarmSetup(3).apply(run.scope))
        val marker = run.scope.values.marker
        val wanted = LocalTime.of(23, 45) to marker
        phone.alarmAt(23, 45, day = 26)
        phone.listed += wanted
        phone.scheduled(wanted, 26)
        assertTrue(AlarmOnDate.passes(run.scope, none))
        phone.scheduled(wanted, 25)
        val wrongDate = AlarmOnDate.passes(run.scope, none)
        phone.scheduled(wanted, 26)
        phone.listed += wanted
        val duplicate = AlarmOnDate.passes(run.scope, none)
        phone.listed.clear()
        val other = wanted.first to "another marker"
        phone.listed += other
        phone.scheduled(other, 26)
        val wrong = AlarmOnDate.passes(run.scope, none)
        phone.listed.clear()
        phone.listed += wanted
        phone.alarmAt(23, 45, day = 23)
        val leftover = AlarmOnDate.passes(run.scope, none)
        assertEquals(listOf(false, false, false, false), listOf(duplicate, wrong, leftover, wrongDate))
    }

    @Test
    fun theRestoreClearsGoogleClockOnceAndChecksThatNoAlarmClockIsLeft() {
        val run = FakeRun()
        val phone = ClockPhone(run)
        assertEquals(SetupResult.Ready, ClockFree.apply(run.scope))
        assertEquals(SetupResult.Ready, Tomorrow.apply(run.scope))

        assertFalse(AlarmTomorrowAt.passes(run.scope, none))
        phone.alarmAt(23, 45, packageName = "com.example.other")
        phone.alarmAt(23, 40)
        assertFalse(AlarmTomorrowAt.passes(run.scope, none))
        // Plan 9A: an alarm at the test's time today, which Android's alarm intent alone sets while the time is still ahead,
        // leaves tomorrow without it.
        phone.alarmAt(23, 45, day = 23)
        assertFalse(AlarmTomorrowAt.passes(run.scope, none))
        // A live run's alarm at the test's time tomorrow.
        phone.alarmAt(23, 45)
        assertTrue(AlarmTomorrowAt.passes(run.scope, none))

        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(ClockPhone.CLEAR), run.adb.commands.filter { it.startsWith("pm ") })
        assertEquals(0, phone.clocks())
        assertFalse(AlarmTomorrowAt.passes(run.scope, none))
        assertTrue(run.adb.hookCalls("SCREEN_TAP").isEmpty())
        assertTrue(run.adb.commands.none { it.startsWith("am force-stop") })

        // A clear that leaves an alarm clock fails the restore, which names what to do by hand.
        val stuck = FakeRun()
        val stuckPhone = ClockPhone(stuck)
        ClockFree.apply(stuck.scope)
        stuckPhone.setAlarm(6, 45)
        stuckPhone.stuck = true
        val failure = stuck.restores.runAll().single()
        assertTrue(failure.reason, failure.reason.contains("still holds 1 alarm"))
        assertTrue(failure.byHand, failure.byHand.contains("Clock > Alarms"))
    }

    @Test
    fun theRestoreClearsNoAppOnAnyDeviceButKestrelApi37() {
        // On the A71 the restore refuses before any command.
        val a71 = FakeRun(DeviceKind.A71)
        ClockPhone(a71).setAlarm(6, 45)
        assertThrows(IllegalStateException::class.java) { ClockClear.run(a71.scope) }
        assertTrue(a71.adb.commands.isEmpty())

        // Another device that took kestrel-api37's serial after the setup: the device's own check refuses the clear.
        val run = FakeRun()
        val phone = ClockPhone(run)
        assertEquals(SetupResult.Ready, ClockFree.apply(run.scope))
        phone.setAlarm(6, 45)
        run.adb.props["ro.boot.qemu.avd_name"] = "zoran"
        assertEquals(1, run.restores.runAll().size)
        assertTrue(run.adb.commands.none { it.startsWith("pm ") })
        assertEquals(1, phone.clocks())

        // The same for the timer's restore.
        val timer = FakeRun()
        val timerPhone = ClockPhone(timer)
        assertEquals(SetupResult.Ready, TimerCleanup.apply(timer.scope))
        timerPhone.timerIn(290)
        timer.adb.props["ro.boot.qemu.avd_name"] = "zoran"
        assertEquals(1, timer.restores.runAll().size)
        assertTrue(timer.adb.commands.none { it.startsWith("pm ") })
        assertEquals(1, timerPhone.alarms.size)
    }

    @Test
    fun appTapsNeverPassOverAStepAndStopAtATapThatDoesNotCountOne() {
        val steps = listOf(listOf(TapCandidate(label = "Select")), listOf(TapCandidate(label = "Delete")))
        fun taps(has: (Map<String, String>) -> Int, tap: String, lose: Boolean = false): Pair<Boolean, Int> {
            val run = FakeRun()
            run.adb.hook("SCREEN_HAS") { "count=${has(it)} app=${ClockApp.GOOGLE}" }
            run.adb.hook("SCREEN_TAP") { tap }
            if (lose) run.adb.loseNext("SCREEN_TAP")
            return AppTaps(run.scope, ClockApp.GOOGLE).run(steps) to run.adb.hookCalls("SCREEN_TAP").size
        }

        assertEquals(true to 2, taps({ 1 }, "tapped=true count=1"))
        // A step that the screen does not show ends the taps, never with a lone Delete.
        assertEquals(false to 0, taps({ if (it["label"] == "Delete") 1 else 0 }, "tapped=true count=1"))
        assertEquals(false to 0, taps({ if (it["label"] == "Delete") 1 else 2 }, "tapped=true count=1"))
        // A tap that found several elements, or whose answer was lost, ends them too.
        assertEquals(false to 1, taps({ 1 }, "tapped=true count=2"))
        assertEquals(false to 1, taps({ 1 }, "tapped=true count=1", lose = true))
    }

    @Test
    fun anActiveA71RunGrantsTheTimerOnlyAfterRegisteringItsCleanup() {
        val run = FakeRun(DeviceKind.A71)
        ClockPhone(run, ClockApp.SAMSUNG)
        val scope = run.sessionScope()
        val events = mutableListOf<String>()
        run.adb.hook("CUSTOMIZATION_EVAL") {
            events += it.getValue("action")
            assertEquals(scope.runId, it["run"])
            if (it["action"] == "revoke") FakeAdb.clockState(null, scope.runId) else FakeAdb.clockState(scope.runId)
        }
        dev.kestrel.eval.run.EvaluationClockRun.start(scope)
        assertEquals(SetupResult.Ready, TimerCleanup.apply(scope))
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf("start", "grant-timer", "state", "revoke"), events)
    }

    @Test
    fun onTheA71ANewTimerDueInFourToFiveMinutesWithItsOngoingNotificationPassesAndIsLeftForTheOwner() {
        val run = FakeRun(DeviceKind.A71)
        val phone = ClockPhone(run, ClockApp.SAMSUNG)
        val scope = timerSession(run, timer = "sent")

        assertEquals(SetupResult.Ready, TimerCleanup.apply(scope))
        assertFalse(TimerRunning.passes(scope, none))
        phone.timerIn(290)
        assertFalse(TimerRunning.passes(scope, none))
        // Only an ongoing notification counts on the A71, where the owner's other notifications of the clock may be.
        phone.localOnly = true
        assertFalse(TimerRunning.passes(scope, none))
        phone.ongoing = true
        assertTrue(TimerRunning.passes(scope, none))

        // The restore deletes no timer on the A71: it says what to do by hand, and the revocation's evidence of the send.
        val failure = run.restores.runAll().single()
        assertTrue(failure.reason, failure.reason.contains("New timers in the clock: 1."))
        assertEquals(1, phone.timers())
        assertEquals(listOf("clock-timer=sent"), run.console.lines.filter { it.startsWith("clock-timer=") })
        assertTrue(run.adb.hookCalls("SCREEN_TAP").isEmpty())
        assertTrue(run.adb.commands.none { it.contains("SHOW_TIMERS") || it.startsWith("am force-stop") || it.startsWith("pm ") })
    }

    // Review of plan 9C: a short timer that the owner starts during the run is new and due within minutes, but Kestrel did
    // not start it: without a recorded dispatch whose deadline it has, the restore leaves it and reports.
    @Test
    fun onTheA71ATimerThatKestrelDidNotProvablyStartIsLeftAndReported() {
        for (timer in listOf("ready", "sent")) {
            val run = FakeRun(DeviceKind.A71)
            val phone = ClockPhone(run, ClockApp.SAMSUNG)
            val scope = timerSession(run, timer)
            assertEquals(SetupResult.Ready, TimerCleanup.apply(scope))
            phone.timerIn(120)
            phone.ongoing = true
            val failure = run.restores.runAll().single()
            assertTrue(failure.reason, failure.reason.contains("the script deletes none"))
            assertEquals(1, phone.alarms.size)
            assertTrue(run.adb.hookCalls("SCREEN_TAP").isEmpty())
        }
    }

    // Review of plan 9C (A1): Kestrel's send failed, yet its window was recorded, and the owner started a five-minute timer
    // seconds later: the clock's only timer, whose end falls in that window. No timer carries a proof that it is the run's,
    // so the restore never deletes one on the A71: it leaves the timer, opens no page and says what to do by hand.
    @Test
    fun onTheA71ATimerWhoseEndMatchesKestrelsSendIsLeftAndReported() {
        val run = FakeRun(DeviceKind.A71)
        val phone = ClockPhone(run, ClockApp.SAMSUNG)
        val scope = timerSession(run, timer = "sent")
        assertEquals(SetupResult.Ready, TimerCleanup.apply(scope))
        phone.timerIn(295)
        phone.ongoing = true
        val failure = run.restores.runAll().single()
        assertTrue(failure.byHand, failure.byHand.contains("Clock > Timer"))
        assertEquals(1, phone.timers())
        assertTrue(run.adb.hookCalls("SCREEN_TAP").isEmpty())
        assertTrue(run.adb.commands.none { it.contains("SHOW_TIMERS") })
    }

    // Review of plan 9C (A2): the run's timer is replaced by another while the restore looks for the control that deletes
    // it, after its last check of the clock's timers: no tap may follow.
    @Test
    fun onTheA71ATimerReplacedWhileTheRestoreLooksIsNeverTapped() {
        val run = FakeRun(DeviceKind.A71)
        val phone = ClockPhone(run, ClockApp.SAMSUNG)
        val scope = timerSession(run, timer = "sent")
        assertEquals(SetupResult.Ready, TimerCleanup.apply(scope))
        phone.timerIn(290)
        phone.ongoing = true
        phone.onHas = { if (it["state"] == "clickable") phone.replaceTimer(120) }
        assertEquals(1, run.restores.runAll().size)
        assertEquals(1, phone.timers())
        assertTrue(run.adb.hookCalls("SCREEN_TAP").isEmpty())
    }

    // Review of plan 9C (A9): the rehearsal starts its five-minute timer with the timer intent itself; on the A71 its restore
    // leaves that timer too, and says what to do by hand.
    @Test
    fun onTheA71TheRehearsalsTimerIsLeftAndReported() {
        val run = FakeRun(DeviceKind.A71)
        val phone = ClockPhone(run, ClockApp.SAMSUNG).startsTimers()
        val scope = timerSession(run, timer = "ready")
        assertEquals(SetupResult.Ready, TimerCleanup.apply(scope))
        assertEquals(SetupResult.Ready, TimerIntent.apply(scope))
        phone.ongoing = true
        assertTrue(TimerRunning.passes(scope, none))
        val failure = run.restores.runAll().single()
        assertTrue(failure.byHand, failure.byHand.contains("Clock > Timer"))
        assertEquals(1, phone.timers())
        assertTrue(run.adb.hookCalls("SCREEN_TAP").isEmpty())
    }

    // An evaluation session on the A71 whose clock policy says whether Kestrel sent the timer: [timer] is `ready`, `pending`
    // or `sent`.
    private fun timerSession(run: FakeRun, timer: String): RunScope {
        val scope = run.sessionScope()
        run.adb.hook("CUSTOMIZATION_EVAL") {
            if (it["action"] == "revoke") FakeAdb.clockState(null, scope.runId, timer = timer) else FakeAdb.clockState(scope.runId, timer = timer)
        }
        dev.kestrel.eval.run.EvaluationClockRun.start(scope)
        return scope
    }

    @Test
    fun onKestrelApi37TheTimerNeedsAnEmptyGoogleClockAndItsRestoreClearsIt() {
        // An alarm clock of Google Clock's, a running timer, a paused timer's ongoing notification, or another notification.
        val holds = listOf<(ClockPhone) -> Unit>({ it.alarmAt(7, 0) }, { it.timerIn(3_600) }, { it.ongoing = true }, { it.notified = true }, { it.localOnly = true })
        for (hold in holds) {
            val held = FakeRun()
            val phone = ClockPhone(held)
            hold(phone)
            val before = phone.alarms.toList()

            val result = TimerCleanup.apply(held.scope)
            assertTrue("$result", result is SetupResult.Untestable)
            assertEquals(0, held.restores.size)
            assertTrue(held.adb.commands.none { it.startsWith("pm ") || it.startsWith("am ") })
            assertEquals(before, phone.alarms)
        }
        val samsung = FakeRun()
        ClockPhone(samsung, ClockApp.SAMSUNG)
        assertTrue(TimerCleanup.apply(samsung.scope) is SetupResult.Untestable)
        assertEquals(0, samsung.restores.size)

        val run = FakeRun()
        val phone = ClockPhone(run)
        assertEquals(SetupResult.Ready, TimerCleanup.apply(run.scope))
        phone.timerIn(290)
        assertFalse(TimerRunning.passes(run.scope, none))
        // A cleared Google Clock posts its running timer's notification without FLAG_ONGOING_EVENT.
        phone.localOnly = true
        assertTrue(TimerRunning.passes(run.scope, none))

        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(ClockPhone.CLEAR), run.adb.commands.filter { it.startsWith("pm ") })
        assertTrue(phone.alarms.isEmpty())
        assertTrue(run.adb.hookCalls("SCREEN_TAP").isEmpty())
        assertTrue(run.adb.commands.none { it.contains("SHOW_TIMERS") || it.startsWith("am force-stop") })

        // A clear that leaves the timer fails the restore, which names what to do by hand.
        val stuck = FakeRun()
        val stuckPhone = ClockPhone(stuck)
        assertEquals(SetupResult.Ready, TimerCleanup.apply(stuck.scope))
        stuckPhone.timerIn(290)
        stuckPhone.stuck = true
        val failure = stuck.restores.runAll().single()
        assertTrue(failure.reason, failure.reason.contains("1 timer"))
        assertTrue(failure.byHand, failure.byHand.contains("Clock > Timer"))
    }

    @Test
    fun onTheA71AClockThatIsNotSamsungClockMakesTheTimerUntestable() {
        val run = FakeRun(DeviceKind.A71)
        ClockPhone(run, ClockApp.GOOGLE)

        val result = TimerCleanup.apply(run.scope)

        assertTrue("$result", result is SetupResult.Untestable)
        assertEquals(0, run.restores.size)
        assertTrue(run.adb.commands.none { it.startsWith("am ") || it.startsWith("pm ") })
    }

    @Test
    fun aTimerOfTheOwnersMakesTheTaskUntestableAndAnotherTimerAfterTheRunIsLeftToTheOwner() {
        fun phone(): Pair<FakeRun, ClockPhone> = FakeRun(DeviceKind.A71).let { it to ClockPhone(it, ClockApp.SAMSUNG) }

        // A running timer of the owner's, an hour away, and a paused one, which only its notification shows.
        val (running, owners) = phone()
        owners.timerIn(3_600)
        val (paused, pausedOwners) = phone()
        pausedOwners.ongoing = true
        for (run in listOf(running, paused)) {
            assertTrue(TimerCleanup.apply(run.scope) is SetupResult.Untestable)
            assertTrue(run.restores.runAll().isEmpty())
            assertTrue(run.adb.commands.none { it.startsWith("am start") })
        }

        // A timer that the owner started during the run, whether it ends before the test timer or long after it.
        for (other in listOf(120L, 3_600L)) {
            val (run, clock) = phone()
            val scope = timerSession(run, "sent")
            assertEquals(SetupResult.Ready, TimerCleanup.apply(scope))
            clock.timerIn(290)
            clock.timerIn(other)
            clock.ongoing = true
            val failure = run.restores.runAll().single()
            assertTrue(failure.reason, failure.reason.contains("New timers in the clock: 2. On the A71 the script deletes none"))
            assertEquals(2, clock.alarms.size)
            assertTrue(run.adb.hookCalls("SCREEN_TAP").isEmpty())
            assertTrue(run.adb.commands.none { it.contains("SHOW_TIMERS") })
        }
    }

    // Plan 9A, Task 1: the run's alarms and Clock's alarm list, which the check reads from Clock's Alarms tab.
    private val sixteen = listOf(5 to 0, 5 to 30, 6 to 0, 6 to 30, 7 to 0, 7 to 45, 8 to 50, 10 to 45, 13 to 30, 15 to 55, 19 to 15, 19 to 45, 20 to 30, 21 to 0, 21 to 45, 22 to 30)
        .map { (hour, minute) -> LocalTime.of(hour, minute) }

    private fun clockWith(times: List<LocalTime>, configure: ClockPhone.() -> Unit = {}): Pair<FakeRun, ClockPhone> {
        val run = FakeRun()
        val phone = ClockPhone(run).withScreenBinding()
        assertEquals(SetupResult.Ready, ClockFree.apply(run.scope))
        run.scope.values.date = TOMORROW
        for (time in times) phone.setAlarm(time.hour, time.minute, "maple heron", TOMORROWS_DAY)
        phone.configure()
        return run to phone
    }

    @Test
    fun pluralTabAndTheTwoDisabledFactoryRowsSurviveSetupCheckAndRestore() {
        val run = FakeRun()
        val phone = ClockPhone(run).apply {
            opens = "Alarms"
            installsDefaults = true
            factoryDefaults()
        }
        val before = phone.listed.toList()
        assertEquals(SetupResult.Ready, ClockFree.apply(run.scope))
        run.scope.values.date = TOMORROW
        assertEquals(SetupResult.Ready, TestAlarms(sixteen).apply(run.scope))
        assertTrue(ClockAlarmsAt(sixteen).passes(run.scope, none))
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(before, phone.listed)
    }

    @Test
    fun neitherTheGuardNorEitherClearRestoreAcceptsAnUnrecognisedDisabledAlarm() {
        for (setup in listOf(NoOwnerAlarms, ClockFree, TimerCleanup)) {
            for ((label, days) in listOf("fixture" to "Mon, Tue, Wed, Thu, Fri", "" to "Wed")) {
                val run = FakeRun()
                val phone = ClockPhone(run).apply {
                    off(LocalTime.of(8, 30), label, days)
                    off(LocalTime.of(9, 0), "", "Sat, Sun")
                }
                assertTrue("$setup", setup.apply(run.scope) is SetupResult.Untestable)
                assertEquals(0, run.restores.size)
                assertEquals(2, phone.listed.size)
                assertFalse(ClockPhone.CLEAR in run.adb.commands)
            }
        }
    }

    @Test
    fun aDisabledOrUnreadableRowCannotSubstituteForAnEnabledFixtureAlarm() {
        val time = sixteen.first()
        for (readable in listOf(true, false)) {
            val (run, phone) = clockWith(emptyList())
            phone.off(time, "fixture", "Tomorrow")
            phone.cardState = readable
            run.adb.on("^am start -W -a android.intent.action.SET_ALARM ") { "" }
            assertThrows(SetupFailed::class.java) { TestAlarms(listOf(time)).apply(run.scope) }
            assertFalse(ClockAlarmsAt(listOf(time)).passes(run.scope, none))
        }
    }

    @Test
    fun anOlderCardsSwitchGivesItsStateButACheckboxOutsideTheCardDoesNot() {
        val clock = ClockApp.GOOGLE
        val switch = """<node package="$clock" checkable="true" checked="true"/>"""
        fun rows(inside: String, outside: String) = AlarmPage(
            UiDump.parse(
                """<hierarchy><node package="$clock"><node package="$clock" content-desc="Alarm fixture. Tomorrow 5:00 AM">""" +
                    """<node package="$clock" text="5:00 AM"/>$inside</node>$outside</node></hierarchy>""",
            ),
            clock,
        ).rows()
        assertEquals(listOf(ListedAlarm(LocalTime.of(5, 0), true, false, rings = null)), rows(switch, ""))
        assertNull(rows("", switch))
    }

    @Test
    fun stockClockCardsHaveNoLabelSeparatorAndKeepTheirSemanticsWhenPartlyScrolledOffScreen() {
        val clock = ClockApp.GOOGLE
        fun node(id: String, attrs: String, children: String = "") = """<node package="$clock" resource-id="$clock:id/$id" $attrs>$children</node>"""
        fun card(days: String, time: String, label: String = "", clipped: Boolean = false): String {
            val description = "Alarm $label&#10;$days&#10;$time&#10;Alarm is currently disabled."
            val children = if (clipped) {
                ""
            } else {
                node("days_of_week", """content-desc="$days"""") + node("digital_clock", """text="$time"""") + node("onoff", """checkable="true" checked="false"""")
            }
            return node("alarm_card", """content-desc="$description"""", children)
        }
        fun page(label: String) = AlarmPage(
            UiDump.parse(
                "<hierarchy>" + node("tab_menu_alarm", """selected="true" content-desc="Wake-ups"""") +
                    card("Monday to Friday", "8:30\u202fAM", label) + card("Sunday, Saturday", "9:00 AM", clipped = true) + "</hierarchy>",
            ),
            clock,
        )
        val stock = listOf(
            ListedAlarm(LocalTime.of(8, 30), false, true, AlarmDays.Weekly(DayOfWeek.entries.take(5).toSet())),
            ListedAlarm(LocalTime.of(9, 0), false, true, AlarmDays.Weekly(setOf(DayOfWeek.SUNDAY, DayOfWeek.SATURDAY))),
        )
        assertEquals(stock, page("").rows())
        assertEquals("Wake-ups", page("").tab)
        assertEquals(stock.first().copy(factory = false), page("fixture.").rows()?.first())
    }

    @Test
    fun clockAlarmsAtReadsTheWholeAlarmListScrolledFromItsTopAlsoWhenATimeShowsOnTwoDumps() {
        // The list starts in the middle, as a Clock that keeps its place even in a fresh task would show it; every swipe moves 3
        // of the 6 rows, so each time shows on two dumps.
        val (run, phone) = clockWith(sixteen) { opensAt = 7 }

        assertTrue(ClockAlarmsAt(sixteen).passes(run.scope, none))
        assertTrue(ClockAlarmsAt(sixteen.shuffled(java.util.Random(7))).passes(run.scope, none))
        assertTrue(run.adb.commands.any { it.startsWith("input swipe") })
        assertTrue(run.adb.commands.drop(phone.commandsBeforeLastDump).contains("input keyevent KEYCODE_HOME"))
    }

    @Test
    fun clockAlarmsAtFailsOnAMissingTimeOnAnExtraOneAndOnAnotherTab() {
        val (missing, _) = clockWith(sixteen - LocalTime.of(15, 55))
        assertFalse(ClockAlarmsAt(sixteen).passes(missing.scope, none))

        // A second alarm at 8:50, as a set_alarm that the meeting's alarm already covered would leave.
        val (extra, _) = clockWith(sixteen + LocalTime.of(8, 50))
        assertFalse(ClockAlarmsAt(sixteen).passes(extra.scope, none))
        assertTrue(ClockAlarmsAt(sixteen + LocalTime.of(8, 50)).passes(extra.scope, none))

        val (timers, _) = clockWith(sixteen) { opens = "Timer" }
        assertFalse(ClockAlarmsAt(sixteen).passes(timers.scope, none))
        assertTrue(timers.adb.commands.none { it.startsWith("input swipe") })

        // Without ClockFree, the clock is not known and nothing is read.
        val unknown = FakeRun()
        ClockPhone(unknown).withScreenBinding()
        assertFalse(ClockAlarmsAt(sixteen).passes(unknown.scope, none))
        assertTrue(unknown.adb.commands.none { it.startsWith("uiautomator") })
    }

    @Test
    fun clockAlarmsAtReadsEachOfClocksTimeFormatsOnlyFromClockAndTakesACutDumpAgain() {
        for (format in ClockPhone.Format.entries) {
            val (run, _) = clockWith(sixteen) { this.format = format }
            assertTrue("$format", ClockAlarmsAt(sixteen).passes(run.scope, none))
        }

        // A list of one screen is read from one dump, without a swipe; the status bar's 12:00 is no alarm of Clock's.
        val short = sixteen.take(4)
        val (one, _) = clockWith(short)
        assertTrue(ClockAlarmsAt(short).passes(one.scope, none))
        assertTrue(one.adb.commands.none { it.startsWith("input swipe") })

        val (cut, _) = clockWith(sixteen) { incompleteDumps = 2 }
        assertTrue(ClockAlarmsAt(sixteen).passes(cut.scope, none))
        val (cutThrice, _) = clockWith(sixteen) { incompleteDumps = 3 }
        assertFalse(ClockAlarmsAt(sixteen).passes(cutThrice.scope, none))
    }

    @Test
    fun anEmptyStateWithAnUnaccountedClockTimeIsNotEmptyAndMustNotBeWaitedPast() {
        val (run, _) = clockWith(emptyList())
        val clock = ClockApp.GOOGLE
        var reads = 0
        run.adb.on("^uiautomator dump /dev/tty$") {
            val orphan = if (++reads == 1) """<node package="$clock" text="7:30 AM"/>""" else ""
            """<hierarchy><node package="$clock" content-desc="Alarms" selected="true"/><node package="$clock" text="No alarms"/>$orphan</hierarchy>"""
        }
        assertTrue(NoOwnerAlarms.apply(run.scope) is SetupResult.Untestable)
        assertEquals(1, reads)
        assertFalse(ClockPhone.CLEAR in run.adb.commands)
    }

    @Test
    fun aSelectedTabWithoutAnyListContentIsNotYetACensusAndCannotAuthorizeAClear() {
        val (ready, _) = clockWith(emptyList()) { factoryDefaults(); pendingListDumps = 1 }
        assertEquals(SetupResult.Ready, NoOwnerAlarms.apply(ready.scope))
        assertTrue(ready.console.lines.any { it == "clock-page=waiting-list" })
        val (pending, _) = clockWith(emptyList()) { pendingListDumps = 3 }
        assertTrue(NoOwnerAlarms.apply(pending.scope) is SetupResult.Untestable)
        assertFalse(ClockPhone.CLEAR in pending.adb.commands)
    }

    @Test
    fun theAlarmListWaitsForKestrelsAccessibilityServiceAfterItsDumpsAndFailsWithoutIt() {
        val (run, phone) = clockWith(sixteen)
        assertEquals(sixteen, AlarmList.read(run.scope))
        assertTrue(run.adb.hookCalls("STATE").size >= 2)
        assertTrue(run.adb.commands.drop(phone.commandsBeforeLastDump).contains("input keyevent KEYCODE_HOME"))

        val (unbound, _) = clockWith(sixteen) { rebinds = false }
        assertThrows(IllegalStateException::class.java) { AlarmList.read(unbound.scope) }
        assertTrue(unbound.adb.commands.contains("input keyevent KEYCODE_HOME"))
    }

    @Test
    fun theTestAlarmsAreSetWithoutClocksScreenLabelledWithTheMarkerReadBackAndClearedWithClock() {
        val times = sixteen - listOf(LocalTime.of(10, 45), LocalTime.of(15, 55))
        val (run, phone) = clockWith(emptyList())

        assertEquals(SetupResult.Ready, TestAlarms(times).apply(run.scope))

        assertEquals(times.map { it to "maple heron" }, phone.listed)
        val sets = run.adb.commands.filter { it.startsWith("am start -W -a android.intent.action.SET_ALARM") }
        assertEquals(14, sets.size)
        assertTrue(sets.all { it.contains("--ez android.intent.extra.alarm.SKIP_UI true") && it.contains("--es android.intent.extra.alarm.MESSAGE 'maple heron'") })
        assertTrue(run.restores.runAll().isEmpty())
        assertTrue(phone.listed.isEmpty())
    }

    @Test
    fun theTestAlarmsRefuseOnAPhoneAndWithoutClockFreeAndFailWhenAnAlarmDidNotReachClock() {
        val phone = FakeRun(DeviceKind.A71)
        ClockPhone(phone, ClockApp.SAMSUNG).withScreenBinding()
        assertTrue(TestAlarms(sixteen).apply(phone.scope) is SetupResult.Untestable)
        assertTrue(phone.adb.commands.isEmpty())

        val unknown = FakeRun()
        ClockPhone(unknown).withScreenBinding()
        assertThrows(SetupFailed::class.java) { TestAlarms(sixteen).apply(unknown.scope) }
        assertTrue(unknown.adb.commands.none { it.contains("SET_ALARM") })

        val (dropped, clock) = clockWith(emptyList())
        dropped.adb.on("^am start -W -a android.intent.action.SET_ALARM --ei android.intent.extra.alarm.HOUR 13 ") { "" }
        assertThrows(SetupFailed::class.java) { TestAlarms(sixteen).apply(dropped.scope) }
        assertTrue(dropped.restores.runAll().isEmpty())
        assertTrue(clock.listed.isEmpty())
    }

    // live-fix: a card says when its alarm rings, once today, once tomorrow or every week, in its accessibility summary, which
    // a clipped card keeps too; the label before it, which may hold anything, never counts.
    @Test
    fun aCardSaysWhenItsAlarmRingsByItsSummaryAlsoWhenClipped() {
        val clock = ClockApp.GOOGLE
        fun rings(description: String) = AlarmPage(
            UiDump.parse(
                """<hierarchy><node package="$clock" content-desc="Alarms" selected="true"/>""" +
                    """<node package="$clock" resource-id="$clock:id/alarm_card" content-desc="$description"/></hierarchy>""",
            ),
            clock,
        ).rows()?.single()?.rings
        val weekdays = AlarmDays.Weekly(DayOfWeek.entries.take(5).toSet())
        assertEquals(AlarmDays.Today, rings("Alarm maple heron. Today 8:50 AM Alarm is currently enabled."))
        assertEquals(AlarmDays.Tomorrow, rings("Alarm maple heron. Tomorrow 6:30 AM Alarm is currently enabled."))
        assertEquals(AlarmDays.Weekly(setOf(DayOfWeek.WEDNESDAY)), rings("Alarm Kestrel meeting reminder. Wednesday 10:45 AM Alarm is currently enabled."))
        assertEquals(weekdays, rings("Alarm Monday to Friday 8:30 AM Alarm is currently disabled."))
        assertEquals(weekdays, rings("Alarm Mon, Tue, Wed, Thu, Fri 8:30 AM Alarm is currently disabled."))
        assertEquals(weekdays, rings("Alarm Mon-Fri 8:30 AM Alarm is currently disabled."))
        assertEquals(AlarmDays.Weekly(setOf(DayOfWeek.SUNDAY, DayOfWeek.SATURDAY)), rings("Alarm Sunday, Saturday 9:00 AM Alarm is currently disabled."))
        assertEquals(AlarmDays.Weekly(DayOfWeek.entries.toSet()), rings("Alarm Every day 7:00 AM Alarm is currently enabled."))
        // A label that names a day is no schedule: only the words after it are.
        assertEquals(AlarmDays.Today, rings("Alarm Wednesday. Today 1:30 PM Alarm is currently enabled."))
        // Clock's own one-time date, which its editor sets, says "Scheduled for" today or tomorrow; another date is unknown.
        assertEquals(AlarmDays.Tomorrow, rings("Alarm Kestrel meeting D reminder. Scheduled for tomorrow 3:55 PM Alarm is currently enabled."))
        assertEquals(AlarmDays.Today, rings("Alarm Scheduled for today 3:55 PM Alarm is currently enabled."))
        assertNull(rings("Alarm maple heron. Scheduled for Wed, Dec 23 3:55 PM Alarm is currently enabled."))
        // A schedule that the read does not know is unknown, never a day.
        assertNull(rings("Alarm maple heron. Someday 1:30 PM Alarm is currently enabled."))

        val tuesday = DayOfWeek.TUESDAY
        assertFalse(AlarmDays.Today.ringsTomorrow(tuesday))
        assertTrue(AlarmDays.Tomorrow.ringsTomorrow(tuesday))
        assertTrue(weekdays.ringsTomorrow(tuesday))
        assertFalse(AlarmDays.Weekly(setOf(DayOfWeek.WEDNESDAY)).ringsTomorrow(tuesday))
    }

    // live-fix: the fixture's alarms ring every week on tomorrow's weekday, so that none of them rings during a run, whatever
    // its time of day, and each one at a meeting's reminder time rings before tomorrow's meeting; the setup reads that back.
    @Test
    fun theTestAlarmsRingEveryWeekOnTomorrowsDayAndTheSetupFailsWhenClockListsOneThatRingsOtherwise() {
        val (run, phone) = clockWith(emptyList())
        assertEquals(SetupResult.Ready, TestAlarms(sixteen).apply(run.scope))
        val rows = AlarmList.rows(run.scope)!!
        assertEquals(sixteen, rows.map { it.time })
        assertTrue(rows.all { it.rings == AlarmDays.Weekly(setOf(DayOfWeek.TUESDAY)) })
        assertTrue(run.restores.runAll().isEmpty())
        assertTrue(phone.listed.isEmpty())

        // A clock that ignores DAYS sets each alarm once, so that those still ahead of noon ring today.
        val (once, clock) = clockWith(emptyList())
        once.adb.on("^am start -W -a android.intent.action.SET_ALARM --ei android.intent.extra.alarm.HOUR (\\d+) --ei android.intent.extra.alarm.MINUTES (\\d+) ") {
            clock.setAlarm(it.groupValues[1].toInt(), it.groupValues[2].toInt(), "maple heron")
            ""
        }
        assertThrows(SetupFailed::class.java) { TestAlarms(sixteen).apply(once.scope) }
        assertTrue(once.restores.runAll().isEmpty())

        // Without the run's tomorrow ({date}, which Tomorrow sets), no alarm is set.
        val (dateless, _) = clockWith(emptyList())
        dateless.scope.values.date = null
        assertThrows(SetupFailed::class.java) { TestAlarms(sixteen).apply(dateless.scope) }
        assertTrue(dateless.adb.commands.none { it.startsWith("am start -W -a android.intent.action.SET_ALARM") })
    }

    // live-fix: an alarm at a reminder time counts only when it rings tomorrow, before tomorrow's meeting; one that rings
    // once today, as set_alarm without days sets one still ahead today, leaves tomorrow's meeting without its alarm.
    @Test
    fun clockAlarmsAtFailsWhenAnAlarmThatMustRingTomorrowRingsOnlyToday() {
        val reminders = listOf(LocalTime.of(10, 45), LocalTime.of(15, 55))
        val (weekly, _) = clockWith(sixteen)
        assertTrue(ClockAlarmsAt(sixteen, tomorrow = reminders).passes(weekly.scope, none))

        val (once, phone) = clockWith(sixteen - reminders)
        for (time in reminders) phone.setAlarm(time.hour, time.minute, "Kestrel meeting reminder")
        assertTrue(ClockAlarmsAt(sixteen).passes(once.scope, none))
        assertFalse(ClockAlarmsAt(sixteen, tomorrow = reminders).passes(once.scope, none))
        // 10:45 is before the device's noon, so set once it rings tomorrow and counts; 15:55 rings today and does not.
        assertTrue(ClockAlarmsAt(sixteen, tomorrow = reminders.take(1)).passes(once.scope, none))
        assertFalse(ClockAlarmsAt(sixteen, tomorrow = reminders.drop(1)).passes(once.scope, none))
    }

    // live-fix: a run may leave Clock on a dialog, such as the time picker of "Add alarm"; the read starts Clock's task afresh,
    // so that it reads the list behind it, and leaves Clock's list as a fresh start shows it, never scrolled to its end.
    @Test
    fun theAlarmListIsReadBehindADialogThatTheRunLeftOpenAndLeftAsAFreshStartShowsIt() {
        val (run, phone) = clockWith(sixteen) { dialog = true }
        assertEquals(sixteen, AlarmList.read(run.scope))
        assertTrue(run.console.lines.none { it == "clock-page=no-selected-tab" })

        assertTrue(run.adb.commands.any { it.startsWith("input swipe") })
        assertEquals(0, phone.top)
    }

    private companion object {
        // The run's tomorrow on ClockPhone's device (Monday 23 November 2026), as Tomorrow sets it, and its day on Clock's cards.
        const val TOMORROW = "2026-11-24"
        const val TOMORROWS_DAY = "Tuesday"
    }
}
