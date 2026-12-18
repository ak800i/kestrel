package dev.kestrel.agent.loop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ClockArchitectureTest {
    @Test
    fun onlyTheClockPackageNamesSpecificClockApps() {
        val root = File("src/main/kotlin/dev/kestrel/agent")
        assertTrue(root.resolve("loop/AlarmSchedule.kt").isFile)
        val forbidden = Regex("""\b(GoogleClock|SamsungClock|com\.google\.android\.deskclock|com\.sec\.android\.app\.clockpackage)\b""")
        val leaks = root.walkTopDown().filter { it.extension == "kt" && !it.startsWith(root.resolve("loop/clock")) }
            .filter { forbidden.containsMatchIn(it.readText()) }.map { it.relativeTo(root).path }.toList()
        assertEquals(emptyList<String>(), leaks)
    }
}
