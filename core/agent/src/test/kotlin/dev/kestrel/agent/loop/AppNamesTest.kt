package dev.kestrel.agent.loop

import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.commands.text.NamePick
import org.junit.Assert.assertEquals
import org.junit.Test

/** The one rule that names an installed app (spec 11.4, plan 9A, C1). */
class AppNamesTest {
    private val calendar = LauncherApp("Calendar", "com.samsung.android.calendar", "12.5")
    private val maps = LauncherApp("Maps", "com.google.android.apps.maps", "11.150")
    private val apps = listOf(calendar, maps, LauncherApp("Settings", "com.android.settings", "17"))

    @Test
    fun splitAndJoinedProductNamesStillRequireTheRightMakerAndRespectAmbiguity() {
        val editor = LauncherApp("PhotoBook", "org.acme.photobook.pro", "1")
        val other = LauncherApp("Photo Book", "org.other.photobook.pro", "1")
        assertEquals(AppPick.One(editor), AppNames.resolve("Acme Photo Book Pro", listOf(editor, other)))
        assertEquals(AppPick.One(other), AppNames.resolve("Other PhotoBook Pro", listOf(editor, other)))
        assertEquals(AppPick.Several(listOf(editor, other)), AppNames.resolve("Photo Book Pro", listOf(editor, other)))
        assertEquals(AppPick.None, AppNames.resolve("Acme Photo Book Pro", listOf(editor, other), setOf(other.packageName)))
    }

    @Test
    fun aPackageThatIsNotInstalledIsNoMatchAndANearLabelStillGoesThroughTheMatcher() {
        // Google Calendar is not installed: its package names no app, and never comes near Samsung's "Calendar".
        assertEquals(AppPick.None, AppNames.resolve("com.google.android.calendar", apps))
        // A name in the form of a package is no launcher name: the matcher would bring it near "Calendar".
        assertEquals(AppPick.None, AppNames.resolve("google.calendar", apps))
        assertEquals(AppPick.One(calendar), AppNames.resolve(" com.samsung.android.calendar ", apps))
        // No app has the name exactly, so the launcher's matcher finds the near label.
        assertEquals(AppPick.One(calendar), AppNames.resolve("Calender", apps))
        // Among the apps that open a link, the matcher looks only there, and an installed package outside them is no match.
        assertEquals(AppPick.None, AppNames.resolve("Calender", apps, among = setOf(maps.packageName)))
        assertEquals(AppPick.None, AppNames.resolve(calendar.packageName, apps, among = setOf(maps.packageName)))
        assertEquals(AppPick.One(calendar), AppNames.resolve("Calender", apps, among = setOf(calendar.packageName)))
    }

    // Plan 9B's fix round 1: an app's fuller name, its maker's words or its edition with its launcher name, finds it, and
    // tells it from another app of the same launcher name.
    @Test
    fun aFullerNameWithWordsOfThePackageFindsTheAppAndTellsItFromOneOfTheSameName() {
        val acme = LauncherApp("Calendar", "com.acmesoft.calendar.pro", "6.22")
        val sms = LauncherApp("SMS Messenger", "com.acmesoft.smsmessenger", "5.18")
        val installed = apps + acme + sms

        assertEquals(AppPick.One(acme), AppNames.resolve("Acme Calendar Pro", installed))
        assertEquals(AppPick.One(sms), AppNames.resolve("Acme SMS Messenger", installed))
        assertEquals(AppPick.One(calendar), AppNames.resolve("Samsung Calendar", installed))
        assertEquals(AppPick.Several(listOf(calendar, acme)), AppNames.resolve("Calendar", installed))
        // A word that neither the launcher name nor the package holds names no app this way.
        assertEquals(AppPick.None, AppNames.resolve("Outlook Calendar", installed, among = setOf(sms.packageName)))
    }

    @Test
    fun theFailureOfSeveralAppsNamesAtMostTheMatchersChoicesWithTheirPackages() {
        val calendars = (1..NamePick.MAX_CHOICES + 1).map { LauncherApp("Calendar", "com.example.calendar$it", "1.0") }

        val pick = AppNames.resolve("Calendar", calendars)

        assertEquals(AppPick.Several(calendars), pick)
        val shown = (1..NamePick.MAX_CHOICES).joinToString(", ") { "<Calendar> (com.example.calendar$it)" }
        assertEquals("several apps match: $shown; name one by its package", AppNames.several((pick as AppPick.Several).candidates) { "<$it>" })
    }
}
