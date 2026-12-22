package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.device.FakeMedia
import dev.kestrel.eval.device.TestPhotos
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.Stopping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * Firefox for the tests, as on kestrel-api37: its tabs by title and address, the newest selected and in front. Outside
 * the tabs tray the screen shows the selected tab's address bar ("<address>. Search or enter address") and the tab
 * counter, a clickable element with an inner copy of its label, "Non-private Tabs Open: 2. Tap to switch tabs.", which
 * opens the tray, and whose long press opens a menu with "Close tab", which closes the selected tab and shows "Tab
 * closed". The tray shows each tab's card, whose label holds its title and "Close tab <title>", its title, and its close
 * button, "Close tab <title>", and then the tray's own counters; closing its last tab closes the tray, and Firefox shows
 * its homepage with the counter and the [topSites]. The hooks match them as [FakeScreen] says.
 */
class FakeFirefox(adb: FakeAdb) {
    class Tab(val title: String, val address: String)

    private class Element(val label: String, val className: String, val clickable: Boolean, val bounds: String, val tab: Tab? = null, val checked: Boolean? = null)

    val tabs = mutableListOf(Tab(WIKI, WIKI_ADDRESS))
    var tray = false
    var menu = false
    var closed = false

    /**
     * Whether Firefox's start shows its question about its unsent crash reports (plan 8F, fix 93), as kestrel-api37's
     * Firefox 160 did at every start: a title, the box "Automatically send crash reports", whose check is [autoSend], and
     * the buttons CLOSE, which puts the question off, and SEND, which would send the reports ([sent]).
     */
    var crashReports = false
    var crashPrompt = false
    var autoSend = false
    var sent = false

    /** Whether CLOSE put the question off, for 5 days in Firefox. */
    var deferred = false

    /** The titles of the homepage's top sites, which it shows while Firefox has no tab, as the A71's shows pages of earlier runs. */
    var topSites: List<String> = emptyList()

    /** What Firefox's start from its launcher does. */
    var onStart: () -> Unit = {}

    /**
     * Whether the tray, once the counter's tap opened it, shows only its title "Tabs", as kestrel-api37's Firefox with 157
     * tabs did for more than 30 s after the tap (plan 8E's final fix round).
     */
    var trayBlank = false

    fun titles(): List<String> = tabs.map { it.title }

    fun open(title: String, address: String) {
        tabs.add(Tab(title, address))
    }

    /** The number in the tab counter's label for a number of tabs; the A71's fresh Firefox shows no number for none. */
    var number: (Int) -> String = { "$it" }

    private fun counter(): String = "Non-private Tabs Open: ${number(tabs.size)}. Tap to switch tabs."

    private fun elements(): List<Element> = when {
        crashPrompt -> listOf(
            Element("Firefox had a problem and crashed", "android.widget.TextView", false, "214,929,815,992"),
            Element("", "android.widget.CheckBox", true, "215,1289,341,1415", checked = autoSend),
            Element(FirefoxCrashPrompt.BOX, "android.widget.TextView", false, "340,1288,865,1414"),
            Element("CLOSE", "android.widget.TextView", false, "540,1498,653,1541"),
            Element("SEND", "android.widget.TextView", false, "738,1498,833,1541"),
        )
        tray && trayBlank -> listOf(Element("Tabs", "android.widget.TextView", false, "100,192,832,298"))
        tray -> tabs.withIndex().flatMap { (index, tab) ->
            val top = 600 + 600 * index
            listOf(
                Element("${tab.title} Close tab ${tab.title}", "android.view.View", true, "42,$top,519,${top + 590}", tab),
                Element(tab.title, "android.widget.TextView", false, "106,${top + 30},403,${top + 70}", tab),
                Element("Close tab ${tab.title}", "android.widget.Button", true, "405,$top,531,${top + 120}", tab),
            )
        } + listOf(
            Element("Private Tabs Open: 0. Tap to switch tabs.", "android.view.View", true, "0,132,270,258"),
            Element("Normal Tabs Open: ${tabs.size}. Tap to switch tabs.", "android.view.View", false, "270,132,540,258"),
            Element(counter(), "android.view.View", false, "374,164,437,227"),
        )
        else -> listOfNotNull(
            tabs.lastOrNull()?.let { Element("${it.address}. Search or enter address", "android.view.View", false, "150,153,800,279") },
            Element(counter(), "android.view.View", true, "828,153,954,279"),
            Element(counter(), "android.view.View", false, "860,185,923,248"),
        ) + (if (tabs.isEmpty()) topSites.map { Element(it, "android.widget.TextView", false, "68,801,289,895") } else emptyList()) + (if (menu) listOf("New tab", "New private tab", "Close tab").map { Element(it, "android.widget.Button", true, "0,1800,1080,1900") } else emptyList()) +
            (if (closed) listOf(Element("Tab closed", "android.widget.TextView", false, "63,2000,843,2100"), Element("UNDO", "android.view.View", true, "864,2000,1038,2100")) else emptyList())
    }

    /** screen-has' answer: the count, the first element's bounds and the app. */
    fun answer(extras: Map<String, String>): String {
        val named = extras["label"] != null || extras["contains"] != null
        val found = elements().filter { element ->
            (!named || FakeScreen.has(listOf(element.label), extras) == 1) &&
                (named || extras["class"] != null) &&
                (extras["class"]?.let { element.className.endsWith(".$it") } ?: true) &&
                when (extras["state"]) {
                    null -> true
                    "clickable" -> element.clickable
                    "checked" -> element.checked == true
                    "unchecked" -> element.checked == false
                    else -> false
                }
        }
        return "count=${found.size} bounds=${found.firstOrNull()?.bounds ?: "none"} app=${D3Tasks.FIREFOX}"
    }

    fun tap(extras: Map<String, String>): String {
        val all = elements()
        val matches = FakeScreen.taps(all.map { it.label }, extras)
        val element = all[matches.firstOrNull() ?: return "tapped=false count=0"]
        val label = element.label
        when {
            crashPrompt && label == "CLOSE" -> {
                crashPrompt = false
                deferred = true
            }
            crashPrompt && label == "SEND" -> {
                sent = true
                crashPrompt = false
            }
            label == "Close tab" && menu -> {
                tabs.removeLastOrNull()
                menu = false
                closed = true
            }
            label.startsWith("Close tab ") && element.className.endsWith("Button") -> {
                tabs.remove(element.tab)
                if (tabs.isEmpty()) tray = false
            }
            label.startsWith("Non-private Tabs Open") && !tray && extras["long"] == "true" -> menu = true
            label.startsWith("Non-private Tabs Open") && !tray -> {
                tray = true
            }
        }
        return "tapped=true count=${matches.size}"
    }

    init {
        adb.on("^monkey -p org\\.mozilla\\.firefox ") {
            tray = false
            menu = false
            crashPrompt = crashReports && !deferred && !sent
            // Firefox in front draws into its window's surface until the home key takes it.
            adb.drawing.add(D3Tasks.FIREFOX)
            onStart()
            ""
        }
        adb.on("^am force-stop org\\.mozilla\\.firefox$") {
            if (adb.drawing.remove(D3Tasks.FIREFOX)) adb.stoppedWhileDrawing.add(D3Tasks.FIREFOX)
            tray = false
            menu = false
            closed = false
            crashPrompt = false
            ""
        }
        adb.hook("SCREEN_HAS") { extras -> answer(extras) }
        adb.hook("SCREEN_TAP") { extras -> tap(extras) }
    }

    companion object {
        const val WIKI = "Common kestrel - Wikipedia"
        const val WIKI_ADDRESS = "en.wikipedia.org/wiki/Common_kestrel"

        /** The title that GitHub gives the repository's page, and the page's address. */
        const val GITHUB = "GitHub - ak800i/kestrel: A private, voice-first assistant for Android that performs tasks through the accessibility " +
            "service. Only the configured LLM provider receives data. · GitHub"
        const val GITHUB_ADDRESS = "github.com/ak800i/kestrel"
    }
}

/** The steps and checks of the app tasks (design D8 and D9 of sub-project 6). */
class AppStepsTest {
    private val none = HookAnswer.EMPTY

    @Test
    fun anAppThatIsNotInstalledMakesTheTaskUntestable() {
        val run = FakeRun()
        run.adb.on("^pm list packages -e com\\.google\\.android\\.youtube$") { "package:com.google.android.youtube" }

        assertEquals(SetupResult.Ready, Installed(listOf("com.google.android.youtube")).apply(run.scope))
        assertEquals(SetupResult.Ready, Installed(listOf("com.example.none", "com.google.android.youtube")).apply(run.scope))
        assertTrue(Installed(listOf("com.example.none")).apply(run.scope) is SetupResult.Untestable)
    }

    @Test
    fun firefoxsTabOfThePageIsClosedByTheCountersMenuAfterTheRunAndAnOlderOneStays() {
        val run = FakeRun()
        val firefox = FakeFirefox(run.adb)

        assertEquals(SetupResult.Ready, FirefoxTab().apply(run.scope))
        assertEquals("am force-stop org.mozilla.firefox", run.adb.commands.last())
        firefox.open(FakeFirefox.GITHUB, FakeFirefox.GITHUB_ADDRESS)
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(FakeFirefox.WIKI), firefox.titles())
        // The counter by its one clickable element, though its inner copy holds the same label, pressed long; then its menu's Close tab.
        val counter = mapOf("contains" to "Non-private Tabs Open", "long" to "true", "package" to D3Tasks.FIREFOX)
        assertEquals(listOf(counter, mapOf("label" to "Close tab", "package" to D3Tasks.FIREFOX)), run.adb.hookCalls("SCREEN_TAP"))

        // An older tab of the page, selected: the run's new tab is closed, and a run that selected the older one closes none.
        firefox.open(FakeFirefox.GITHUB, FakeFirefox.GITHUB_ADDRESS)
        assertEquals(SetupResult.Ready, FirefoxTab().apply(run.scope))
        firefox.open(FakeFirefox.GITHUB, FakeFirefox.GITHUB_ADDRESS)
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(FakeFirefox.WIKI, FakeFirefox.GITHUB), firefox.titles())
        assertEquals(SetupResult.Ready, FirefoxTab().apply(run.scope))
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(FakeFirefox.WIKI, FakeFirefox.GITHUB), firefox.titles())
        // Firefox was stopped only after the home key had taken its window's surface, never while it drew.
        assertEquals(emptyList<String>(), run.adb.stoppedWhileDrawing)
        assertTrue(run.adb.commands.contains("input keyevent KEYCODE_HOME"))
    }

    @Test
    fun firefoxsTabOfThePageIsClosedOnTheA71WhoseHomepageShowsThePageOnceItsLastTabClosedAndNoOtherTabIsClosed() {
        val run = FakeRun(DeviceKind.A71)
        val firefox = FakeFirefox(run.adb)
        // The A71's Firefox has no tab before the run, and its homepage's top sites hold the page, from earlier runs.
        firefox.tabs.clear()
        firefox.topSites = listOf(FakeFirefox.GITHUB)

        assertEquals(SetupResult.Ready, FirefoxTab().apply(run.scope))
        firefox.open(FakeFirefox.GITHUB, FakeFirefox.GITHUB_ADDRESS)
        assertTrue(run.restores.runAll().isEmpty())
        assertTrue(firefox.tabs.isEmpty())

        // A run that opened no tab: nothing is closed, and nothing is left to put back.
        assertEquals(SetupResult.Ready, FirefoxTab().apply(run.scope))
        val taps = run.adb.hookCalls("SCREEN_TAP").size
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(taps, run.adb.hookCalls("SCREEN_TAP").size)

        // Two tabs of the page, of which the run would have opened at most one: none is closed, and the restore says so.
        assertEquals(SetupResult.Ready, FirefoxTab().apply(run.scope))
        repeat(2) { firefox.open(FakeFirefox.GITHUB, FakeFirefox.GITHUB_ADDRESS) }
        assertEquals(listOf("the run's tab in Firefox"), run.restores.runAll().map { it.what })
        assertEquals(2, firefox.tabs.size)
    }

    // Plan 8E's final fix round (Q6): with many tabs, kestrel-api37's Firefox showed nothing but its title in the tabs tray
    // for more than 30 s after the counter's tap, so a restore that read the tray found no tab and failed; the restore
    // reads only the toolbar's counter and closes the selected tab by the counter's menu, and the setup reads no tray.
    @Test
    fun theRunsTabIsClosedWithoutTheTabsTrayWhichShowsNothingWithManyTabs() {
        val run = FakeRun()
        val firefox = FakeFirefox(run.adb)
        firefox.trayBlank = true

        assertEquals(SetupResult.Ready, FirefoxTab().apply(run.scope))
        firefox.open(FakeFirefox.GITHUB, FakeFirefox.GITHUB_ADDRESS)
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(FakeFirefox.WIKI), firefox.titles())
    }

    @Test
    fun firefoxsFirstRunQuestionAboutTheDefaultBrowserMakesItsTasksUntestableAndIsClosedUnanswered() {
        val run = FakeRun(DeviceKind.A71)
        FakeFirefox(run.adb)
        var asking = false
        // The A71's Firefox, which has not been through its first run, asks Android to make it the default browser when it starts.
        run.adb.on("^monkey -p org\\.mozilla\\.firefox ") {
            asking = true
            ""
        }
        run.adb.on("^dumpsys activity activities$") {
            val front = if (asking) "com.google.android.permissioncontroller/com.android.permissioncontroller.role.ui.RequestRoleActivity" else "org.mozilla.firefox/.App"
            "  topResumedActivity=ActivityRecord{a1 u0 $front t932}"
        }
        run.adb.on("^am stack list$") {
            val top = if (asking) "com.google.android.permissioncontroller/com.android.permissioncontroller.role.ui.RequestRoleActivity" else "org.mozilla.firefox/org.mozilla.firefox.App"
            listOf(
                "RootTask id=932 bounds=[0,0][1080,2400] displayId=0 userId=0",
                "  taskId=932: org.mozilla.firefox/org.mozilla.firefox.App bounds=[0,0][1080,2400] userId=0 visible=true topActivity=ComponentInfo{$top}",
                "RootTask id=1 bounds=[0,0][1080,2400] displayId=0 userId=0",
                "  taskId=940: com.sec.android.app.launcher/.activities.LauncherActivity bounds=[0,0][1080,2400] userId=0 visible=true topActivity=ComponentInfo{com.sec.android.app.launcher/.activities.LauncherActivity}",
            ).joinToString("\n")
        }
        run.adb.on("^am stack remove (\\d+)$") {
            if (it.groupValues[1] == "932") asking = false
            ""
        }
        run.adb.hook("SCREEN_HAS") { "count=0 bounds=none app=com.google.android.permissioncontroller" }

        for (setup in listOf(FirefoxTab(), FirefoxNewTab("https://en.wikipedia.org/wiki/Common_kestrel", FakeFirefox.WIKI_ADDRESS))) {
            assertEquals(SetupResult.Untestable(Firefox.FIRST_RUN_WHY), setup.apply(run.scope))
            assertTrue(run.restores.runAll().isEmpty())
            assertFalse(asking)
        }
        assertEquals(listOf("am stack remove 932", "am stack remove 932"), run.adb.commands.filter { it.startsWith("am stack remove") })
        assertTrue(run.adb.commands.none { it.startsWith("input keyevent") })
        assertTrue(run.adb.hookCalls("SCREEN_TAP").isEmpty())
    }

    // Plan 8F, fix 93: kestrel-api37's Firefox keeps the reports of earlier crashes, and while it asks about them it shows
    // its question at every start over the tab counter. On kestrel-api37 the setup closes it with CLOSE, its box unchecked,
    // never with SEND, and the task runs; Firefox then puts the question off, so its next start shows the counter at once.
    @Test
    fun firefoxsQuestionAboutItsCrashReportsIsClosedWithoutSendingOnKestrelApi37() {
        val run = FakeRun()
        val firefox = FakeFirefox(run.adb).apply { crashReports = true }

        assertEquals(SetupResult.Ready, FirefoxTab().apply(run.scope))
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(mapOf("label" to FirefoxCrashPrompt.CLOSE, "package" to D3Tasks.FIREFOX)), run.adb.hookCalls("SCREEN_TAP"))
        assertFalse(firefox.sent || firefox.autoSend)
        assertTrue(firefox.deferred)

        assertEquals(SetupResult.Ready, FirefoxNewTab("https://en.wikipedia.org/wiki/Common_kestrel", FakeFirefox.WIKI_ADDRESS).apply(run.scope))
        assertEquals(1, run.adb.hookCalls("SCREEN_TAP").count { it["label"] == FirefoxCrashPrompt.CLOSE })
    }

    // Plan 8F, fix 93: Firefox's question about its crash reports is answered by nobody but the owner when its box is
    // checked, which would send them, and on the A71, whose Firefox is his: the task is untestable for that cause, and
    // nothing is tapped.
    @Test
    fun firefoxsQuestionAboutItsCrashReportsMakesItsTasksUntestableWhereItMayNotBeClosed() {
        for ((kind, checked) in listOf(DeviceKind.A71 to false, DeviceKind.EMULATOR to true)) {
            val run = FakeRun(kind)
            val firefox = FakeFirefox(run.adb).apply {
                crashReports = true
                autoSend = checked
            }

            assertEquals(SetupResult.Untestable(FirefoxCrashPrompt.WHY), FirefoxTab().apply(run.scope))
            assertTrue(run.restores.runAll().isEmpty())
            assertTrue(run.adb.hookCalls("SCREEN_TAP").isEmpty())
            assertFalse(firefox.sent || firefox.deferred)
        }
    }

    @Test
    fun firefoxWikisRehearsalClosesOnlyItsOwnSelectedTabThroughTheCountersMenu() {
        val run = FakeRun()
        val firefox = FakeFirefox(run.adb)
        // The owner's tab of the same page stays.
        firefox.open(FakeFirefox.GITHUB, FakeFirefox.GITHUB_ADDRESS)
        var opens = true
        run.adb.on("^am start -W -a android.intent.action.VIEW -d 'https://en\\.wikipedia\\.org/wiki/Common_kestrel' -p org\\.mozilla\\.firefox$") {
            if (opens) firefox.open(FakeFirefox.WIKI, FakeFirefox.WIKI_ADDRESS)
            ""
        }
        run.adb.on("^dumpsys activity activities$") { "  topResumedActivity=ActivityRecord{a1 u0 org.mozilla.firefox/.App t4}" }
        val steps = (D3Tasks.FIREFOX_WIKI.rehearsal as Rehearsal.Steps).steps

        for (step in steps) assertEquals(SetupResult.Ready, step.apply(run.scope))
        assertEquals(3, firefox.tabs.size)
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(FakeFirefox.WIKI, FakeFirefox.GITHUB), firefox.titles())
        assertEquals(
            listOf(mapOf("contains" to "Non-private Tabs Open", "long" to "true", "package" to D3Tasks.FIREFOX), mapOf("label" to "Close tab", "package" to D3Tasks.FIREFOX)),
            run.adb.hookCalls("SCREEN_TAP"),
        )

        // A page that did not open added no tab, so no tab is closed, and nothing is left to put back.
        opens = false
        for (step in steps) assertEquals(SetupResult.Ready, step.apply(run.scope))
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(FakeFirefox.WIKI, FakeFirefox.GITHUB), firefox.titles())
        assertEquals(2, run.adb.hookCalls("SCREEN_TAP").size)

        // An earlier run's tab of the page is selected, as on kestrel-api37, where Firefox then selects it and opens no
        // new tab: that tab stays.
        firefox.open(FakeFirefox.WIKI, FakeFirefox.WIKI_ADDRESS)
        for (step in steps) assertEquals(SetupResult.Ready, step.apply(run.scope))
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(FakeFirefox.WIKI, FakeFirefox.GITHUB, FakeFirefox.WIKI), firefox.titles())
        assertEquals(2, run.adb.hookCalls("SCREEN_TAP").size)
        // A page that opened added a tab, and only that one is closed.
        opens = true
        for (step in steps) assertEquals(SetupResult.Ready, step.apply(run.scope))
        assertEquals(4, firefox.tabs.size)
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(FakeFirefox.WIKI, FakeFirefox.GITHUB, FakeFirefox.WIKI), firefox.titles())

        // One tab more, but the selected tab is not the page's, or two tabs more: no tab is closed, and the restore says so.
        for (extra in listOf(listOf(FakeFirefox.GITHUB to FakeFirefox.GITHUB_ADDRESS), listOf(FakeFirefox.WIKI to FakeFirefox.WIKI_ADDRESS, FakeFirefox.WIKI to FakeFirefox.WIKI_ADDRESS))) {
            opens = false
            for (step in steps) assertEquals(SetupResult.Ready, step.apply(run.scope))
            val before = firefox.titles()
            for ((title, address) in extra) firefox.open(title, address)
            val taps = run.adb.hookCalls("SCREEN_TAP").size
            assertEquals(listOf("the rehearsal's tab in Firefox"), run.restores.runAll().map { it.what })
            assertEquals(before + extra.map { it.first }, firefox.titles())
            assertEquals(taps, run.adb.hookCalls("SCREEN_TAP").size)
            repeat(extra.size) { firefox.tabs.removeAt(firefox.tabs.lastIndex) }
            run.console.warnings.clear()
        }
    }

    @Test
    fun firefoxWikisRehearsalReadsAnEmptyTabCounterAsNoTabsAndClosesOnlyTheTabThatItsOpenMade() {
        for (empty in listOf("0", "")) {
            val run = FakeRun(DeviceKind.A71)
            val firefox = FakeFirefox(run.adb)
            // A fresh Firefox whose tabs the owner closed: its tab counter shows 0, or no number at all.
            firefox.tabs.clear()
            firefox.number = { if (it == 0) empty else "$it" }
            var opens = true
            run.adb.on("^am start -W -a android.intent.action.VIEW -d 'https://en\\.wikipedia\\.org/wiki/Common_kestrel' -p org\\.mozilla\\.firefox$") {
                if (opens) firefox.open(FakeFirefox.WIKI, FakeFirefox.WIKI_ADDRESS)
                ""
            }
            run.adb.on("^dumpsys activity activities$") { "  topResumedActivity=ActivityRecord{a1 u0 org.mozilla.firefox/.App t4}" }
            val steps = (D3Tasks.FIREFOX_WIKI.rehearsal as Rehearsal.Steps).steps

            for (step in steps) assertEquals(empty, SetupResult.Ready, step.apply(run.scope))
            assertEquals(empty, 1, firefox.tabs.size)
            assertTrue(empty, run.restores.runAll().isEmpty())
            assertTrue(empty, firefox.tabs.isEmpty())
            assertEquals(
                empty,
                listOf(mapOf("contains" to "Non-private Tabs Open", "long" to "true", "package" to D3Tasks.FIREFOX), mapOf("label" to "Close tab", "package" to D3Tasks.FIREFOX)),
                run.adb.hookCalls("SCREEN_TAP"),
            )

            // A page that did not open added no tab: nothing is closed, and nothing is left to put back.
            opens = false
            for (step in steps) assertEquals(empty, SetupResult.Ready, step.apply(run.scope))
            assertTrue(empty, run.restores.runAll().isEmpty())
            assertEquals(empty, 2, run.adb.hookCalls("SCREEN_TAP").size)

            // Two tabs more: no tab is closed, and the restore says so.
            for (step in steps) assertEquals(empty, SetupResult.Ready, step.apply(run.scope))
            repeat(2) { firefox.open(FakeFirefox.WIKI, FakeFirefox.WIKI_ADDRESS) }
            assertEquals(empty, listOf("the rehearsal's tab in Firefox"), run.restores.runAll().map { it.what })
            assertEquals(empty, 2, firefox.tabs.size)
            assertEquals(empty, 2, run.adb.hookCalls("SCREEN_TAP").size)
        }
    }

    @Test
    fun firefoxWikisRehearsalIsUntestableWhenNoTabCounterShows() {
        val run = FakeRun()
        FakeFirefox(run.adb)
        run.adb.hook("SCREEN_HAS") { "count=0 app=${D3Tasks.FIREFOX}" }

        assertTrue(FirefoxNewTab("https://en.wikipedia.org/wiki/Common_kestrel", FakeFirefox.WIKI_ADDRESS).apply(run.scope) is SetupResult.Untestable)
        assertTrue(run.adb.commands.none { it.startsWith("am start") })
        assertTrue(run.restores.runAll().isEmpty())
    }

    @Test
    fun ctrlCWhileFirefoxStartsStopsFirefoxOnlyAfterTheSetupsChangeAndNoChangeFollows() {
        val run = FakeRun()
        val firefox = FakeFirefox(run.adb)
        var hook: Thread? = null
        firefox.onStart = { if (hook == null) hook = run.ctrlC() }

        assertThrows(Stopping::class.java) { FirefoxTab().apply(run.scope) }
        hook!!.join(10_000)

        // Only the restore stops Firefox, after the start; the setup's own stop is a change, which may not start now.
        assertEquals(listOf("am force-stop org.mozilla.firefox"), run.adb.commands.filter { it.startsWith("am force-stop") })
        assertTrue(run.adb.commands.indexOf("am force-stop org.mozilla.firefox") > run.adb.commands.indexOfFirst { it.startsWith("monkey -p org.mozilla.firefox") })
    }

    @Test
    fun youtubesNotificationQuestionIsDismissedWithoutAnAnswerAndYouTubeStaysOpen() {
        // What Back does to the dialog at each try: close it and leave YouTube open, close YouTube too, or nothing.
        for (backs in listOf(listOf("open"), listOf("closed", "open"), listOf("stays", "stays"))) {
            val run = FakeRun()
            val youtube = "com.google.android.youtube"
            run.adb.on("^pm list packages -e ") { "package:$youtube" }
            var front = "com.google.android.apps.nexuslauncher"
            run.adb.on("^am start -W -a android.intent.action.VIEW -d 'https://www\\.youtube\\.com/' -p com\\.google\\.android\\.youtube$") {
                front = "com.google.android.permissioncontroller"
                ""
            }
            var back = 0
            run.adb.on("^input keyevent KEYCODE_BACK$") {
                when (backs[back++]) {
                    "open" -> front = youtube
                    "closed" -> front = "com.google.android.apps.nexuslauncher"
                }
                ""
            }
            run.adb.on("^dumpsys activity activities$") { "  topResumedActivity=ActivityRecord{a1 u0 $front/.Main t4}" }
            run.adb.on("^dumpsys package com\\.google\\.android\\.youtube$") {
                "      android.permission.POST_NOTIFICATIONS: granted=false, flags=[ USER_SENSITIVE_WHEN_GRANTED|USER_SENSITIVE_WHEN_DENIED]"
            }

            val result = DismissPermissionPrompt(AppTasks.YOUTUBE, DismissPermissionPrompt.NOTIFICATIONS, "https://www.youtube.com/").apply(run.scope)

            val expected = if (backs.last() == "open") SetupResult.Ready else SetupResult.Untestable("Android asks whether $youtube may have android.permission.POST_NOTIFICATIONS, which only the owner may answer")
            assertEquals(backs.toString(), expected, result)
            // Never a tap: no answer, and so no grant.
            assertTrue(run.adb.hookCalls("SCREEN_TAP").isEmpty())
            assertEquals(backs.size, back)
            assertEquals("input keyevent KEYCODE_HOME", run.adb.commands.last { it.startsWith("input") || it.startsWith("am force-stop") })
            assertTrue(run.restores.runAll().isEmpty())
            assertEquals("am force-stop $youtube", run.adb.commands.last())
        }
    }

    @Test
    fun theRehearsalsViewerIsAGalleryThatIsInstalledAndEnabled() {
        val run = FakeRun(DeviceKind.A71)
        // Samsung Gallery is installed but disabled: `pm list packages` names it, `pm list packages -e` does not.
        run.adb.on("^pm list packages (-e )?(\\S+)$") {
            val enabled = it.groupValues[1].isNotEmpty()
            when (it.groupValues[2]) {
                Gallery.SAMSUNG -> if (enabled) "" else "package:${Gallery.SAMSUNG}"
                Gallery.PHOTOS -> "package:${Gallery.PHOTOS}"
                else -> ""
            }
        }
        run.adb.on("^content query --uri ${Regex.escape(TestPhotos.IMAGES)} --projection _id ") { "Row: 0 _id=42" }
        run.scope.notes[Gallery.CARD] = "${TestPhotos.FOLDER}/kestrel_test_newest_20261123_130530.jpg"

        assertEquals(SetupResult.Ready, ViewNewestPhoto.apply(run.scope))
        assertTrue(run.adb.commands.any { it.startsWith("content query --uri ${TestPhotos.IMAGES} --projection _id --where ") && it.contains("${TestPhotos.FOLDER}/kestrel_test_newest_20261123_130530.jpg") })
        assertTrue(run.adb.commands.any { it.startsWith("am start -W -a android.intent.action.VIEW -d ${TestPhotos.IMAGES}/42 ") && it.endsWith(" -p ${Gallery.PHOTOS}") })
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals("am force-stop ${Gallery.PHOTOS}", run.adb.commands.last())
    }

    @Test
    fun theNewestPhotoIsACardTakenAMinuteAgoThatLeavesWithItsFolder() {
        val run = FakeRun(DeviceKind.A71)
        val media = FakeMedia(run.adb)
        galleries(run, Gallery.SAMSUNG, Gallery.PHOTOS)
        run.adb.on("^date \\+%Y-%m-%dT%H:%M:%S$") { "2026-11-23T13:05:30" }
        // The owner's photos of today do not stop this card, which is never shared.
        media.owner.add("Row: 0 _id=31, datetaken=1795392000000, date_added=1795392000")

        val photos = TestPhotos(run.device, run.scope.work.resolve("photos"))
        val card = photos.newestCard(TestPhotos.FOLDER)
        photos.addNewest(card)
        assertEquals(LocalDateTime.of(2026, 11, 23, 13, 4), card.taken)
        assertTrue(run.adb.commands.contains("touch -m -d '2026-11-23 13:04:00' ${TestPhotos.FOLDER}/kestrel_test_newest_20261123_130530.jpg"))
        assertEquals(1, media.test.size)
        media.test.clear()

        // Samsung Gallery's Pictures tab shows every folder, so the card goes into the test folder there.
        assertEquals(SetupResult.Ready, NewestPhoto.apply(run.scope))
        assertEquals("1:04,13:04", run.scope.notes[Gallery.TIMES])
        assertEquals("${TestPhotos.FOLDER}/kestrel_test_newest_20261123_130530.jpg", run.scope.notes[Gallery.CARD])
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(0, media.test.size)
    }

    // Live run of 17 December 2026 on kestrel-api37: Google Photos with an account and its backup off showed the test
    // folder only under Collections, and a photo of 2020 first in its Photos tab, so "my latest photo" there was not the card.
    @Test
    fun googlePhotosGetsTheCardInTheCameraFolderWhichItShowsFirst() {
        val run = FakeRun()
        val media = FakeMedia(run.adb)
        galleries(run, Gallery.PHOTOS)
        run.adb.on("^date \\+%Y-%m-%dT%H:%M:%S$") { "2026-11-23T13:05:30" }

        assertEquals(SetupResult.Ready, NewestPhoto.apply(run.scope))

        val card = "${TestPhotos.CAMERA}/kestrel_test_newest_20261123_130530.jpg"
        assertEquals(card, run.scope.notes[Gallery.CARD])
        assertTrue(run.adb.commands.contains("content call --uri content://media/ --method scan_file --arg $card"))
        assertEquals(1, media.test.size)
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(0, media.test.size)
        // The camera's folder was missing and was made for the card, so it leaves with it; nothing else there is deleted.
        assertTrue(run.adb.commands.contains("rm -f $card"))
        assertTrue(run.adb.commands.contains("rmdir ${TestPhotos.CAMERA}"))
        assertTrue(run.adb.commands.none { it.startsWith("rm -rf ") && it.contains("DCIM") })
    }

    @Test
    fun aCameraFolderThatWasThereStaysAndKeepsAllButTheCard() {
        val run = FakeRun()
        val media = FakeMedia(run.adb)
        media.camera = true
        galleries(run, Gallery.PHOTOS)
        run.adb.on("^date \\+%Y-%m-%dT%H:%M:%S$") { "2026-11-23T13:05:30" }

        assertEquals(SetupResult.Ready, NewestPhoto.apply(run.scope))
        assertTrue(run.restores.runAll().isEmpty())

        assertTrue(run.adb.commands.contains("rm -f ${TestPhotos.CAMERA}/kestrel_test_newest_20261123_130530.jpg"))
        assertTrue(run.adb.commands.none { it.startsWith("rmdir ") || (it.startsWith("rm -rf ") && it.contains("DCIM")) })
    }

    // A card in a phone's camera folder could reach the owner's account through Google Photos' backup.
    @Test
    fun aPhoneWhoseGalleryIsGooglePhotosAloneIsUntestable() {
        val run = FakeRun(DeviceKind.A71)
        FakeMedia(run.adb)
        galleries(run, Gallery.PHOTOS)

        assertTrue(NewestPhoto.apply(run.scope) is SetupResult.Untestable)
        assertTrue(run.adb.commands.none { it.startsWith("mkdir") || it.startsWith("content call --uri content://media/") })
    }

    // The galleries that are installed and enabled on the run's device; Google Photos lists the card at once, and says on its
    // account button that its backup is off.
    private fun galleries(run: FakeRun, vararg enabled: String) {
        run.adb.on("^pm list packages (-e )?(\\S+)$") { if (it.groupValues[2] in enabled) "package:${it.groupValues[2]}" else "" }
        run.adb.on("^cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER (\\S+)$") {
            "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=false\n${it.groupValues[1]}/.Main"
        }
        run.adb.hook("SCREEN_HAS") { extras -> backupOff(extras) ?: "count=${if (extras["contains"] == "1:04") 1 else 0} app=${Gallery.PHOTOS}" }
    }

    // Google Photos' account button, which says "Backup is off." while its backup is off; null for any other read.
    private fun backupOff(extras: Map<String, String>, off: Boolean = true): String? =
        if (extras["viewId"] == "selected_account_disc") "count=${if (off && extras["contains"] == "Backup is off") 1 else 0} app=${Gallery.PHOTOS}" else null

    // Review of plan 9A's release candidate: a card in the camera's folder reaches the owner's account when Google Photos
    // backs it up, so on a test AVD it goes there only once Google Photos says that its backup is off.
    @Test
    fun googlePhotosThatDoesNotSayThatItsBackupIsOffGetsNoCard() {
        val run = FakeRun()
        FakeMedia(run.adb)
        galleries(run, Gallery.PHOTOS)
        run.adb.on("^date \\+%Y-%m-%dT%H:%M:%S$") { "2026-11-23T13:05:30" }
        run.adb.hook("SCREEN_HAS") { extras -> backupOff(extras, off = false) ?: "count=1 app=${Gallery.PHOTOS}" }

        val result = NewestPhoto.apply(run.scope)

        assertEquals(SetupResult.Untestable("Google Photos does not say that its backup is off, so a test photo in the camera's folder could reach the owner's account"), result)
        assertTrue(run.adb.hookCalls("SCREEN_HAS").isNotEmpty())
        assertTrue(run.adb.hostCommands.none { it.first() == "push" })
        assertTrue(run.adb.commands.none { it.startsWith("mkdir") || it.startsWith("content call --uri content://media/") })
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals("input keyevent KEYCODE_HOME", run.adb.commands.last { it.startsWith("input") })
    }

    // Review of plan 9A's release candidate: a run that ended before its restore left its card in the camera's folder, where
    // Google Photos would show it first; photo-latest deletes it, and its row, before anything else, on a test AVD only.
    @Test
    fun aCardThatAnEarlierRunLeftInTheCameraFolderIsDeletedFirst() {
        val run = FakeRun()
        val media = FakeMedia(run.adb)
        media.camera = true
        media.leftovers += "Row: 0 _id=90, datetaken=1795400000000, date_added=1795400000"
        media.leftoverFiles = true
        galleries(run, Gallery.PHOTOS)
        run.adb.on("^date \\+%Y-%m-%dT%H:%M:%S$") { "2026-11-23T13:05:30" }

        assertEquals(SetupResult.Ready, NewestPhoto.apply(run.scope))

        assertTrue(media.leftovers.isEmpty())
        assertFalse(media.leftoverFiles)
        val removed = run.adb.commands.indexOf("rm -f ${TestPhotos.CAMERA}/kestrel_test_newest_*.jpg")
        assertTrue(run.adb.commands.toString(), removed in 0 until run.adb.commands.indexOfFirst { it.contains("SCREEN_HAS") })
        // The count of before leaves the earlier card out, so the restore finds it again once the run's card has gone.
        assertTrue(run.restores.runAll().isEmpty())
    }

    @Test
    fun aPhonesCameraFolderIsNeverTouched() {
        val run = FakeRun(DeviceKind.A71)
        FakeMedia(run.adb)
        galleries(run, Gallery.SAMSUNG)
        run.adb.on("^date \\+%Y-%m-%dT%H:%M:%S$") { "2026-11-23T13:05:30" }

        assertEquals(SetupResult.Ready, NewestPhoto.apply(run.scope))
        assertTrue(run.restores.runAll().isEmpty())

        assertTrue(run.adb.commands.toString(), run.adb.commands.none { it.contains("DCIM") })
    }

    // Live run of 17 December 2026 on kestrel-api37: Google Photos, started fresh, listed the card of the run before, which
    // the run's restore had deleted, and not yet the run's own card, so the task opened that one.
    @Test
    fun googlePhotosListsTheCardBeforeTheRunStarts() {
        val run = FakeRun()
        FakeMedia(run.adb)
        galleries(run, Gallery.PHOTOS)
        run.adb.on("^date \\+%Y-%m-%dT%H:%M:%S$") { "2026-11-23T13:05:30" }
        var reads = 0
        run.adb.hook("SCREEN_HAS") { extras ->
            backupOff(extras) ?: run {
                if (extras["package"] == Gallery.PHOTOS && extras["contains"] == "1:04") reads++
                "count=${if (reads >= 3) 1 else 0} app=${Gallery.PHOTOS}"
            }
        }

        assertEquals(SetupResult.Ready, NewestPhoto.apply(run.scope))

        assertEquals(3, reads)
        val started = run.adb.commands.lastIndexOf("am start -W -n ${Gallery.PHOTOS}/.Main")
        assertTrue(run.adb.commands.toString(), started > run.adb.commands.indexOfFirst { it.startsWith("content call --uri content://media/") })
        assertEquals("input keyevent KEYCODE_HOME", run.adb.commands.last { it.startsWith("input") })
        assertTrue(run.restores.runAll().isEmpty())
    }

    @Test
    fun googlePhotosThatNeverListsTheCardFailsTheSetupAndTheCardLeaves() {
        val run = FakeRun()
        val media = FakeMedia(run.adb)
        galleries(run, Gallery.PHOTOS)
        run.adb.on("^date \\+%Y-%m-%dT%H:%M:%S$") { "2026-11-23T13:05:30" }
        run.adb.hook("SCREEN_HAS") { extras -> backupOff(extras) ?: "count=0 app=${Gallery.PHOTOS}" }

        assertThrows(SetupFailed::class.java) { NewestPhoto.apply(run.scope) }
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(0, media.test.size)
    }

    // Samsung Gallery reads Android's media store itself, so it lists the card without a wait.
    @Test
    fun samsungGalleryIsNotStartedBeforeTheRun() {
        val run = FakeRun(DeviceKind.A71)
        FakeMedia(run.adb)
        galleries(run, Gallery.SAMSUNG)
        run.adb.on("^date \\+%Y-%m-%dT%H:%M:%S$") { "2026-11-23T13:05:30" }

        assertEquals(SetupResult.Ready, NewestPhoto.apply(run.scope))
        assertTrue(run.adb.commands.none { it.startsWith("am start") })
    }

    @Test
    fun theViewerShowsTheCardsTimeOrElseOneImageThatCoversItsWindow() {
        val run = FakeRun(DeviceKind.A71)
        var front = Gallery.SAMSUNG
        run.adb.on("^dumpsys activity activities$") { "  topResumedActivity=ActivityRecord{a1 u0 $front/.app.GalleryActivity t4}" }
        var times = 1
        run.adb.hook("SCREEN_HAS") { extras -> "count=${if (extras["contains"] == "13:04") times else 0} app=$front" }
        run.adb.hook("AGENT_TREE") { "tree=written path=cache/agent-tree.json windows=1 elements=2" }
        run.adb.files["cache/agent-tree.json"] = TREE
        run.scope.notes[Gallery.TIMES] = "1:04,13:04"

        assertTrue(PhotoViewer.passes(run.scope, none))
        // Live run of 17 December 2026: one large image of another photo, a photo of 2020, is not the card.
        times = 0
        assertFalse(PhotoViewer.passes(run.scope, none))
        times = 1
        run.adb.files["cache/agent-tree.json"] = TREE.replace("[0,200,1080,2000]", "[0,200,300,500]")
        assertFalse(PhotoViewer.passes(run.scope, none))
        run.adb.files["cache/agent-tree.json"] = TREE
        front = "com.sec.android.app.launcher"
        assertFalse(PhotoViewer.passes(run.scope, none))
    }

    // Plan 9C, Task 22: Samsung Gallery's own viewer, which a tap on the newest thumbnail opens, shows no time; it shows the
    // card by the filmstrip's selected first item, the newest photo, which the setup made the card.
    @Test
    fun samsungsViewerShowsTheCardAsTheFilmstripsFirstSelectedItem() {
        val run = FakeRun(DeviceKind.A71)
        run.adb.on("^dumpsys activity activities$") { "  topResumedActivity=ActivityRecord{a1 u0 ${Gallery.SAMSUNG}/.activity.GalleryActivity t4}" }
        run.adb.hook("SCREEN_HAS") { "count=0 app=${Gallery.SAMSUNG}" }
        run.adb.hook("AGENT_TREE") { "tree=written path=cache/agent-tree.json windows=1 elements=3" }
        run.scope.notes[Gallery.TIMES] = "6:12,6:12"
        fun strip(selected: Int) = TREE.replace(
            """{"windowId":4,"className":"android.widget.ImageButton"""",
            """{"windowId":4,"className":"android.widget.RelativeLayout","contentDescription":"Filmstrip $selected of 18","selected":true,"bounds":[0,2000,120,2100]},
               {"windowId":4,"className":"android.widget.ImageButton"""",
        )

        run.adb.files["cache/agent-tree.json"] = strip(1)
        assertTrue(PhotoViewer.passes(run.scope, none))
        run.adb.files["cache/agent-tree.json"] = strip(2)
        assertFalse(PhotoViewer.passes(run.scope, none))
        run.adb.files["cache/agent-tree.json"] = strip(1).replace("[0,200,1080,2000]", "[0,200,300,500]")
        assertFalse(PhotoViewer.passes(run.scope, none))
    }

    @Test
    fun theCardsTimeCountsOnlyInAViewerAndNeverOnGooglePhotosGrid() {
        val run = FakeRun()
        var activity = "com.google.android.apps.photos/.home.HomeActivity"
        run.adb.on("^dumpsys activity activities$") { "  topResumedActivity=ActivityRecord{a1 u0 $activity t4}" }
        // The grid's first thumbnail is described as "Photo taken on Nov 23, 2026 1:04:00 PM".
        run.adb.hook("SCREEN_HAS") { extras -> "count=${FakeScreen.has(listOf("Photo taken on Nov 23, 2026 1:04:00 PM"), extras)} app=${Gallery.PHOTOS}" }
        run.adb.hook("AGENT_TREE") { "tree=written path=cache/agent-tree.json windows=1 elements=2" }
        run.adb.files["cache/agent-tree.json"] = TREE.replace("com.sec.android.gallery3d", Gallery.PHOTOS).replace("[0,200,1080,2000]", "[0,200,300,500]")
        run.scope.notes[Gallery.TIMES] = "1:04,13:04"

        assertFalse(PhotoViewer.passes(run.scope, none))
        activity = "com.google.android.apps.photos/.pager.HostPhotoPagerActivity"
        assertTrue(PhotoViewer.passes(run.scope, none))
    }

    @Test
    fun aNewestCardThatAndroidDatesAtAnotherTimeFailsTheSetupAndLeaves() {
        val run = FakeRun()
        val media = FakeMedia(run.adb)
        galleries(run, Gallery.PHOTOS)
        run.adb.on("^date \\+%Y-%m-%dT%H:%M:%S$") { "2026-11-23T13:05:30" }
        // Android took the copy's time, 13:05:30, instead of the card's 13:04.
        media.newestTaken = 1795435530000L

        assertThrows(SetupFailed::class.java) { NewestPhoto.apply(run.scope) }
        assertEquals(0, media.test.size)
        assertTrue(run.restores.runAll().isEmpty())
    }

    @Test
    fun aLargeImageCoversMostOfTheActiveApplicationWindow() {
        assertEquals(1, Dumps.largeImageCount(TREE))
        assertEquals(0, Dumps.largeImageCount(TREE.replace("[0,200,1080,2000]", "[0,200,300,500]")))
        assertEquals(0, Dumps.largeImageCount("""{"windows":[],"elements":[]}"""))
    }

    private companion object {
        val TREE = """
            {"windows":[{"id":4,"kind":"APPLICATION","packageName":"com.sec.android.gallery3d","active":true,"bounds":[0,0,1080,2400]}],
             "elements":[{"windowId":4,"className":"android.widget.ImageView","bounds":[0,200,1080,2000]},
                         {"windowId":4,"className":"android.widget.ImageButton","bounds":[0,2200,200,2400]}]}
        """.trimIndent()
    }
}
