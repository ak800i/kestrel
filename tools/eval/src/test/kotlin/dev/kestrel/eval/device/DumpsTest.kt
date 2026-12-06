package dev.kestrel.eval.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The readers of Android's dumps, with the dumps of the Pester tests that tested them in PowerShell (design D5 of sub-project 6). */
class DumpsTest {
    // kestrel-api37's `dumpsys window windows` (Android 17): an app's windows by the package of their owner, also a popup
    // whose title does not name it, and whether each still has a surface.
    @Test
    fun theWindowsOfAnAppThatStillHaveASurface() {
        val dump = listOf(
            "WINDOW MANAGER WINDOWS (dumpsys window windows)",
            "  Window #0 Window{cd87ef9 u0 ScreenDecorOverlayBottom}:",
            "    mDisplayId=0 mSession=Session{5cdf8e 1123:u0a10196} mClient=android.os.BinderProxy@d04717f",
            "    mOwnerUid=10196 showForAllUsers=true package=com.android.systemui appop=NONE",
            "    mHasSurface=true isReadyForDisplay()=true mWindowRemovalAllowed=false",
            "  Window #1 Window{4f2a1b0 u0 PopupWindow:6a1d3c2}:",
            "    mDisplayId=0 mSession=Session{1a2b3c 4242:u0a289} mClient=android.os.BinderProxy@1",
            "    mOwnerUid=10289 showForAllUsers=false package=org.mozilla.firefox appop=NONE",
            "    mHasSurface=true isReadyForDisplay()=true mWindowRemovalAllowed=false",
            "  Window #2 Window{7e1c1f2 u0 org.mozilla.firefox/org.mozilla.firefox.App}:",
            "    mDisplayId=0 mSession=Session{1a2b3c 4242:u0a289} mClient=android.os.BinderProxy@2",
            "    mOwnerUid=10289 showForAllUsers=false package=org.mozilla.firefox appop=NONE",
            "    mHasSurface=true isReadyForDisplay()=true mWindowRemovalAllowed=false",
            "  Window #3 Window{9b8c7d6 u0 com.android.settings/com.android.settings.Settings}:",
            "    mOwnerUid=1000 showForAllUsers=false package=com.android.settings appop=NONE",
            "    mHasSurface=false isReadyForDisplay()=false mWindowRemovalAllowed=false",
        )

        assertEquals(2, Dumps.surfacedWindows(dump, "org.mozilla.firefox"))
        assertEquals(0, Dumps.surfacedWindows(dump, "com.android.settings"))
        assertEquals(0, Dumps.surfacedWindows(dump, "org.mozilla"))
        assertEquals(0, Dumps.surfacedWindows(listOf("  mGlobalConfiguration={1.0 ?mcc?mnc [en_US]}"), "org.mozilla.firefox"))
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

    @Test
    fun thePressesAndTheImagesOfTheTree() {
        assertEquals(listOf("send", "share"), Dumps.pressKinds(listOf("send 1795086000000", "", "share 1795086001000", "nonsense")))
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
