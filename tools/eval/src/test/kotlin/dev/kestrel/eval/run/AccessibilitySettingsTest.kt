package dev.kestrel.eval.run

import dev.kestrel.eval.device.ShellResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * The accessibility settings through scripts\accessibility-settings.ps1 (review I1 of plan 8C's Task 14 re-check): the
 * tool runs the script, whose rule is scripts\lib\Kestrel.ps1's, and exchanges the settings with it through its file.
 */
class AccessibilitySettingsTest {
    private val work: Path = Files.createTempDirectory("eval-accessibility")
    private val console = FakeConsole()
    private val commands = mutableListOf<List<String>>()
    private var restored: Map<String, String>? = null
    private var restoreExit = 0
    private val settings = ScriptAccessibilitySettings(
        HostScripts(Paths.get("repo")) { command, _ ->
            commands += command
            val file = Paths.get(command.last())
            when (command[command.size - 2]) {
                "-Save" -> Files.writeString(file, """{"enabled_accessibility_services":"a/b:c/d","accessibility_enabled":"1","long_press_timeout":"null"}""")
                "-Restore" -> restored = ScriptAccessibilitySettings.decode(Files.readString(file))
            }
            ShellResult(restoreExit, if (restoreExit == 0) "" else "WARNING: Could not put back the setting accessibility_enabled of emulator-5554.\n", "")
        },
        "emulator-5554", work, console,
    )

    @Test
    fun theScriptSavesTheSettingsInTheirOrderAndPutsThemBackFromItsFile() {
        val saved = settings.save()

        assertEquals(listOf("enabled_accessibility_services", "accessibility_enabled", "long_press_timeout"), saved.keys.toList())
        assertEquals("null", saved["long_press_timeout"])
        assertTrue(settings.restore(saved))
        assertEquals(saved, restored)
        val script = Paths.get("repo").resolve("scripts").resolve("accessibility-settings.ps1").toString()
        assertEquals(listOf("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script, "-Serial", "emulator-5554", "-Save"), commands.first().dropLast(1))
        assertEquals("-Restore", commands.last()[commands.last().size - 2])
        assertEquals(emptyList<String>(), console.warnings)
    }

    // A restore that did not bring everything back says so, with the script's warning, which names settings only.
    @Test
    fun aRestoreThatFailsIsFalseAndItsWarningReachesTheConsole() {
        restoreExit = 1

        assertFalse(settings.restore(mapOf("accessibility_enabled" to "1")))

        assertEquals(listOf("WARNING: Could not put back the setting accessibility_enabled of emulator-5554."), console.warnings)
    }
}
