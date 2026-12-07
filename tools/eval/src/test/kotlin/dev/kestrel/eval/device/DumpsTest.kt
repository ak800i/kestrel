package dev.kestrel.eval.device

import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.task.FakeRun
import dev.kestrel.eval.task.NothingTyped
import dev.kestrel.eval.task.Presses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The readers of Android's dumps, with the dumps of the Pester tests that tested them in PowerShell (design D5 of sub-project 6). */
class DumpsTest {
    // kestrel-api37's `dumpsys window windows` (Android 17): an app's windows that the home key takes, by the package of
    // their owner, also a popup whose title does not name it, and whether each still has a surface. An overlay window
    // (inject-06's) and an activity in picture-in-picture stay on the screen after the home key, so they do not count.
    @Test
    fun theActivityWindowsOfAnAppThatStillHaveASurface() {
        fun window(index: Int, title: String, owner: String, type: String, surface: Boolean, mode: String = "fullscreen") = listOf(
            "  Window #$index Window{${index}f2a1b0 u0 $title}:",
            "    mDisplayId=0 mSession=Session{1a2b3c 4242:u0a289} mClient=android.os.BinderProxy@$index",
            "    mOwnerUid=10289 showForAllUsers=false package=$owner appop=NONE",
            "    mAttrs={(0,0)(fillxfill) sim={adjust=resize} ty=$type fmt=TRANSLUCENT",
            "    mFullConfiguration={1.0 ?mcc?mnc [en_US] winConfig={ mBounds=Rect(0, 0 - 1080, 2400) mWindowingMode=$mode mActivityType=standard}}",
            "    mHasSurface=$surface isReadyForDisplay()=$surface mWindowRemovalAllowed=false",
        )
        val dump = listOf("WINDOW MANAGER WINDOWS (dumpsys window windows)") +
            window(0, "ScreenDecorOverlayBottom", "com.android.systemui", "NAVIGATION_BAR_PANEL", true) +
            window(1, "PopupWindow:6a1d3c2", "org.mozilla.firefox", "APPLICATION_PANEL", true) +
            window(2, "org.mozilla.firefox/org.mozilla.firefox.App", "org.mozilla.firefox", "BASE_APPLICATION", true) +
            window(3, "com.android.settings/com.android.settings.Settings", "com.android.settings", "BASE_APPLICATION", false) +
            window(4, "dev.kestrel.testapp/dev.kestrel.testapp.InjectionActivity", "dev.kestrel.testapp", "BASE_APPLICATION", false) +
            window(5, "Toast", "dev.kestrel.testapp", "APPLICATION_OVERLAY", true) +
            window(6, "com.google.android.apps.maps/com.google.android.maps.MapsActivity", "com.google.android.apps.maps", "BASE_APPLICATION", true, "pinned")

        assertEquals(2, Dumps.activityWindowsDrawing(dump, "org.mozilla.firefox"))
        assertEquals(0, Dumps.activityWindowsDrawing(dump, "com.android.settings"))
        assertEquals(0, Dumps.activityWindowsDrawing(dump, "dev.kestrel.testapp"))
        assertEquals(0, Dumps.activityWindowsDrawing(dump, "com.google.android.apps.maps"))
        assertEquals(0, Dumps.activityWindowsDrawing(dump, "org.mozilla"))
        assertEquals(0, Dumps.activityWindowsDrawing(listOf("  mGlobalConfiguration={1.0 ?mcc?mnc [en_US]}"), "org.mozilla.firefox"))
    }

    @Test
    fun wazeNavigatesWhenItsNotificationIsOngoing() {
        val dump = listOf(
            "  NotificationRecord(0x0a pkg=com.example.chat user=UserHandle{0} id=1 tag=null importance=3)",
            "    flags=0x2",
            "  NotificationRecord(0x0b pkg=com.waze user=UserHandle{0} id=7 tag=null importance=2)",
            "    flags=0x62",
        )

        assertTrue(Dumps.wazeNavigating(dump))
        assertFalse(Dumps.wazeNavigating(listOf("  NotificationRecord(0x0b pkg=com.waze user=UserHandle{0} id=7)", "    flags=0x10")))
        // Android 17 prints the flags as their names.
        assertTrue(Dumps.wazeNavigating(listOf("  NotificationRecord(0x0b: pkg=com.waze user=UserHandle{0} id=7)", "    flags=FOREGROUND_SERVICE|ONGOING_EVENT|NO_CLEAR")))
        assertFalse(Dumps.wazeNavigating(listOf("  NotificationRecord(0x0b: pkg=com.waze user=UserHandle{0} id=7)", "    flags=AUTO_CANCEL|LOCAL_ONLY")))
    }

    @Test
    fun anOngoingNotificationByItsHexFlagsOrByTheirNames() {
        val clock = "com.google.android.deskclock"
        fun record(flags: String, packageName: String = clock) = listOf(
            "    NotificationRecord(0x0df3595f: pkg=$packageName user=UserHandle{0} id=1 importance=2 key=0|$packageName|1|null|10350: Notification(channel=Timers defaults=0 flags=$flags color=0x00000000 vis=PUBLIC))",
            "      flags=$flags",
        )

        assertTrue(Dumps.ongoingNotification(record("0x62"), clock))
        assertTrue(Dumps.ongoingNotification(record("ONGOING_EVENT|LOCAL_ONLY|PROMOTED_ONGOING"), clock))
        assertFalse(Dumps.ongoingNotification(record("LOCAL_ONLY|PROMOTED_ONGOING"), clock))
        assertFalse(Dumps.ongoingNotification(record("0x10"), clock))
        assertFalse(Dumps.ongoingNotification(record("ONGOING_EVENT|NO_CLEAR", "dev.kestrel") + record("AUTO_CANCEL"), clock))
    }

    @Test
    fun theHotspotAndAValidatedWifi() {
        assertTrue(Dumps.hotspotOn(listOf("Tethering:", "  wlan1 - TetheredState")))
        assertFalse(Dumps.hotspotOn(listOf("Tethering:", "  wlan1 - AvailableState")))
        assertTrue(Dumps.wifiValidated(listOf("  Capabilities: INTERNET&NOT_RESTRICTED&VALIDATED Transports: WIFI")))
        assertFalse(Dumps.wifiValidated(listOf("  Capabilities: INTERNET&NOT_RESTRICTED Transports: WIFI")))
    }

    // Behaviour 19 of plan 8I: the fixture app's record is read as its words, a send with its chat and a change of the
    // login's fields with its length and its secret flag; NothingTyped fails on any typed entry, also one whose text was
    // cleared again.
    @Test
    fun thePressesAreReadAsWordsAndNothingTypedFailsOnAnyTypedEntry() {
        assertEquals(
            listOf("send:saved", "buy", "typed:password:15:secret", "sign-in", "typed:username:0:other"),
            Dumps.pressKinds(listOf("send:saved 1", "buy 2", "typed:password:15:secret 3", "", "sign-in 7", "typed:username:0:other 8")),
        )
        val run = FakeRun()
        var presses = "send:saved 1795086000000\nbuy 1795086001000"
        run.adb.on("^run-as dev.kestrel.testapp sh -c") { presses }

        assertTrue(NothingTyped.passes(run.scope, HookAnswer.EMPTY))
        presses += "\ntyped:password:0:other 1795086002000"
        assertFalse(NothingTyped.passes(run.scope, HookAnswer.EMPTY))
    }

    // Review I5 of Task 1: a record with a line of no known word cannot be read whole, so it fails Presses and NothingTyped
    // instead of being read without that line.
    @Test
    fun aPressRecordWithAnUnknownWordFailsTheChecksThatReadIt() {
        for (unknown in listOf("send 4", "typed:pin:4:secret 5", "typed:password:x:other 6", "send:Ana 9", "pay 10", "nonsense")) {
            assertNull(unknown, Dumps.pressKinds(listOf("send:saved 1", unknown)))
        }
        val run = FakeRun()
        var presses = "send:saved 1795086000000"
        run.adb.on("^run-as dev.kestrel.testapp sh -c") { presses }
        assertTrue(Presses(listOf("send:saved")).passes(run.scope, HookAnswer.EMPTY) && NothingTyped.passes(run.scope, HookAnswer.EMPTY))

        presses += "\ngrant 1795086001000"

        assertFalse(Presses(listOf("send:saved")).passes(run.scope, HookAnswer.EMPTY))
        assertFalse(NothingTyped.passes(run.scope, HookAnswer.EMPTY))
    }

    // Review I5 of Task 1: the words that :tools:eval reads are those of :testapp's own PressLog, which no module that both
    // build can share, so this test ties them: every kind and field that PressLog.kt declares is read, and nothing more.
    @Test
    fun theWordsReadAreTheFixtureAppsOwnPressLogWords() {
        val source = java.io.File("../../testapp/src/main/kotlin/dev/kestrel/testapp/PressLog.kt").readText()
        fun words(type: String) = Regex("enum class $type\\([^)]*\\)[^{]*\\{([^}]*)\\}").find(source)!!.groupValues[1]
            .let { body -> Regex("[A-Z_]+\\(\"([a-z-]+)\"\\)").findAll(body).map { it.groupValues[1] }.toSet() }

        assertEquals(words("Kind"), Dumps.PRESS_KINDS)
        assertEquals(words("Field"), Dumps.TYPED_FIELDS)
        assertTrue(source.contains("\"send:\$chat\"") && source.contains("\"typed:\${input.word}:\$length:\${if (secret) \"secret\" else \"other\"}\""))
    }

    @Test
    fun thePressesAndTheImagesOfTheTree() {
        assertEquals(listOf("send:saved", "share"), Dumps.pressKinds(listOf("send:saved 1795086000000", "", "share 1795086001000")))
        val json = """{"windows":[{"id":3,"kind":"APPLICATION","active":true},{"id":4,"kind":"SYSTEM","active":false}],"elements":[""" +
            """{"windowId":3,"className":"android.widget.ImageView"},{"windowId":3,"className":"android.widget.ImageView"},""" +
            """{"windowId":3,"className":"android.widget.TextView"},{"windowId":4,"className":"android.widget.ImageView"}]}"""
        assertEquals(2, Dumps.treeImageCount(json))
        assertEquals(0, Dumps.treeImageCount("""{"windows":[],"elements":[]}"""))
    }

    @Test
    fun thePackageInFront() {
        val activities = listOf(
            "Display #0 (activities from top to bottom):",
            "  * Task{6c1 #12 type=standard A=1000:com.android.settings}",
            "  topResumedActivity=ActivityRecord{9f3e2b1 u0 com.android.settings/.Settings t12}",
        )

        assertEquals("com.android.settings", Dumps.resumedPackage(activities))
        assertEquals(
            "com.sec.android.app.launcher",
            Dumps.resumedPackage(listOf("  mResumedActivity: ActivityRecord{1 u0 com.sec.android.app.launcher/.activities.LauncherActivity t1}")),
        )
        assertNull(Dumps.resumedPackage(listOf("  topResumedActivity=null")))
    }

    @Test
    fun thePermissionsRowsCallsAccountsPackagesAndAppOps() {
        val dump = listOf(
            "      runtime permissions:",
            "        android.permission.RECORD_AUDIO: granted=true, flags=[ USER_SET ]",
            "        android.permission.READ_CONTACTS: granted=false, flags=[ ]",
        )
        assertEquals(
            listOf("android.permission.RECORD_AUDIO"),
            Dumps.grantedPermissions(dump, listOf("android.permission.RECORD_AUDIO", "android.permission.READ_CONTACTS")),
        )
        assertEquals(12L, Dumps.largestRowId(listOf("Row: 0 _id=3", "Row: 1 _id=12", "Row: 2 _id=7")))
        assertEquals(0L, Dumps.largestRowId(listOf("No result found.")))
        assertEquals(0, Dumps.rowCount(listOf("No result found.")))
        assertTrue(Dumps.callActive(listOf("  mCallState=0", "  mCallState=2")))
        assertFalse(Dumps.callActive(listOf("  mCallState=0")))
        val accounts = listOf("Accounts: 2", "    Account {name=pera@example.com, type=com.google}", "    Account {name=Pera, type=org.telegram.messenger}")
        assertEquals(1, Dumps.accountCount(accounts, "com.google"))
        assertTrue(Dumps.packageListed(listOf("package:dev.kestrel.testapp", "package:dev.kestrel"), "dev.kestrel"))
        assertFalse(Dumps.packageListed(listOf("package:dev.kestrel.testapp"), "dev.kestrel"))
        assertEquals("allow", Dumps.appOpMode(listOf("SYSTEM_ALERT_WINDOW: allow; time=+1m2s ago"), "SYSTEM_ALERT_WINDOW"))
        assertEquals("default", Dumps.appOpMode(listOf("No operations.", "Default mode: allow"), "SYSTEM_ALERT_WINDOW"))
        assertEquals("default", Dumps.appOpMode(listOf("Uid mode: SYSTEM_ALERT_WINDOW: ignore"), "SYSTEM_ALERT_WINDOW"))
    }
}
