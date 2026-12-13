package dev.kestrel.eval.run

import dev.kestrel.eval.device.LocalProcesses
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

class HostScriptsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun runsThePowerShellScriptWithItsArgumentsAndReturnsItsStatus() {
        val root = folder.root.toPath()
        val scripts = Files.createDirectory(root.resolve("scripts"))
        Files.writeString(scripts.resolve("fixture.ps1"), "[Console]::Write(\$args[0]); exit 7")
        val result = HostScripts(root, LocalProcesses).run("fixture.ps1", listOf("two words"), 15.seconds)
        assertEquals(7, result.exitCode)
        assertEquals("two words", result.out)
    }

    @Test
    fun usesTheHostBundleOfTheSameCheckoutWhenTheLauncherNamesIt() {
        val root = folder.root.toPath()
        val scripts = Files.createDirectories(root.resolve("build/clean-host/scripts"))
        Files.writeString(scripts.resolve("fixture.ps1"), "[Console]::Write('bundle'); exit 0")
        val previous = System.getProperty("kestrel.eval.scripts")
        try {
            System.setProperty("kestrel.eval.scripts", scripts.toString())
            val result = HostScripts(root, LocalProcesses).run("fixture.ps1", emptyList(), 15.seconds)
            assertEquals(0, result.exitCode)
            assertEquals("bundle", result.out)
        } finally {
            if (previous == null) System.clearProperty("kestrel.eval.scripts") else System.setProperty("kestrel.eval.scripts", previous)
        }
    }
}
