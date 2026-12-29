package dev.kestrel.build.audit

import org.junit.Assert.assertEquals
import org.junit.Test

class ManifestScannerTest {
    @Test
    fun findsOnlyTheAppsOwnComponentsThatRequireDump() {
        val manifest = """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.kestrel">
                <application>
                    <activity android:name="dev.kestrel.app.MainActivity" android:exported="true" />
                    <service
                        android:name="dev.kestrel.app.KestrelAccessibilityService"
                        android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE" />
                    <provider
                        android:name="dev.kestrel.app.debug.TestHookProvider"
                        android:authorities="dev.kestrel.hooks"
                        android:exported="true"
                        android:permission="android.permission.DUMP" />
                    <receiver
                        android:name="androidx.profileinstaller.ProfileInstallReceiver"
                        android:exported="true"
                        android:permission="android.permission.DUMP" />
                </application>
            </manifest>
        """.trimIndent()

        assertEquals(listOf("dev.kestrel.app.debug.TestHookProvider"), findTestHooks(manifest, "dev.kestrel"))
    }

    // D56: with this permission an app may install others without the owner's tap.
    @Test
    fun findsThePermissionThatInstallsWithoutTheOwner() {
        fun manifest(permission: String) = """<manifest xmlns:android="http://schemas.android.com/apk/res/android"><uses-permission android:name="android.permission.$permission" /></manifest>"""

        assertEquals(emptyList<String>(), findSilentInstallPermissions(manifest("REQUEST_INSTALL_PACKAGES")))
        assertEquals(listOf("android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION"), findSilentInstallPermissions(manifest("UPDATE_PACKAGES_WITHOUT_USER_ACTION")))
    }

    private val denial = """<deny-permission android:name="android.permission.INTERNET" />"""
    private val process = """android:process=":reader""""

    private fun reader(attributes: String = process, processes: String = "<processes><process $process>$denial</process></processes>") =
        findPageReaderProblems(
            """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.kestrel">
                <application>
                    <service android:name="dev.kestrel.privacy.web.ReaderService" $attributes />
                    $processes
                </application>
            </manifest>
            """.trimIndent(),
            "dev.kestrel",
        )

    @Test
    fun aPageReaderInAProcessWithoutInternetPasses() {
        assertEquals(emptyList<String>(), reader())
        assertEquals(emptyList<String>(), reader(processes = """<processes><process android:process="dev.kestrel:reader">$denial</process></processes>"""))
        assertEquals(emptyList<String>(), reader(processes = "<processes>$denial<process $process /></processes>"))
    }

    @Test
    fun aPageReaderWhoseProcessMayUseTheInternetFails() {
        val open = listOf("The process dev.kestrel:reader of the page reader is not denied android.permission.INTERNET")

        assertEquals(open, reader(processes = ""))
        assertEquals(open, reader(processes = "<processes><process $process /></processes>"))
        assertEquals(open, reader(processes = """<processes><process android:process=":other">$denial</process></processes>"""))
        val other = """<deny-permission android:name="android.permission.CAMERA" />"""
        assertEquals(open, reader(processes = "<processes><process $process>$other</process></processes>"))
        val allowed = """<allow-permission android:name="android.permission.INTERNET" />"""
        assertEquals(open, reader(processes = "<processes>$denial<process $process>$allowed</process></processes>"))
        assertEquals(open, reader(processes = "<processes><process $process>$denial$allowed</process></processes>"))
    }

    @Test
    fun aPageReaderThatIsMissingExportedOrInTheAppsOwnProcessFails() {
        assertEquals(listOf("The page reader must have a process of its own"), reader(attributes = ""))
        assertEquals(listOf("The page reader must have a process of its own"), reader(attributes = """android:process="dev.kestrel""""))
        assertEquals(listOf("The page reader is exported"), reader(attributes = """$process android:exported="true""""))
        val empty = """<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application /></manifest>"""
        assertEquals(listOf("The manifest has no dev.kestrel.privacy.web.ReaderService"), findPageReaderProblems(empty, "dev.kestrel"))
    }
}
