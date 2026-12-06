package dev.kestrel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The device tests' one way to the instrumentation's UiAutomation (plan 8H, "Changes to the design" 20; plan 8F's gate
 * 94): no source of a device-test source set, `:app`'s or `:core:privacy`'s, or of `:devicetest`, asks the instrumentation
 * for it outside comments, except `DeviceAutomation`, which always asks with the flag that keeps the accessibility services
 * on. The JVM tests run in the module's folder, `app`.
 */
class DeviceTestSourcesTest {
    @Test
    fun onlyDeviceAutomationAsksTheInstrumentationForItsUiAutomation() {
        val sources = ROOTS.flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList() }
        assertTrue("The device tests' sources were not found", sources.size > 100 && sources.any { it.name == DEVICE_AUTOMATION.name })

        val callers = sources.filter { it.canonicalFile != DEVICE_AUTOMATION.canonicalFile && CALL.containsMatchIn(withoutComments(it.readText())) }

        assertEquals(emptyList<String>(), callers.map { it.invariantSeparatorsPath })
        assertTrue(CALL.containsMatchIn(withoutComments(DEVICE_AUTOMATION.readText())))
    }

    // Block comments first, KDoc among them, then line comments, so that a comment's mention of the call is no call.
    private fun withoutComments(source: String): String = source.replace(BLOCK_COMMENT, "").replace(LINE_COMMENT, "")

    private companion object {
        val ROOTS = listOf(File("src/androidTest"), File("../core/privacy/src/androidTest"), File("../devicetest/src"))
        val DEVICE_AUTOMATION = File("../devicetest/src/main/kotlin/dev/kestrel/devicetest/DeviceAutomation.kt")

        // Instrumentation.getUiAutomation, as Java calls it and as Kotlin reads it as the property uiAutomation.
        val CALL = Regex("""\bgetUiAutomation\b|\.uiAutomation\b""")
        val BLOCK_COMMENT = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
        val LINE_COMMENT = Regex("""//[^\n]*""")
    }
}
