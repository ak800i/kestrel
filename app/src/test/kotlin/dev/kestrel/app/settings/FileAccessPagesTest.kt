package dev.kestrel.app.settings

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Kestrel never asks for the file tools' accesses by itself (D56): only the settings app opens Android's pages for them, at
 * a tap of the page "All files access", or of the owner's own update on the page About Kestrel (D57). The JVM tests run in the module's folder, `app`.
 */
class FileAccessPagesTest {
    @Test
    fun onlyTheSettingsAppOpensAndroidsPagesForTheFileTools() {
        val sources = File("..").listFiles { it.name in setOf("app", "core") }.orEmpty()
            .flatMap { root -> root.walkTopDown().onEnter { it.name != "build" }.filter { it.extension == "kt" && "/src/main/" in it.invariantSeparatorsPath } }
        fun naming(word: Regex) = sources.filter { word.containsMatchIn(it.readText()) }.map { it.name }.toSet()

        assertEquals(setOf("FileAccess.kt"), naming(Regex("ACTION_MANAGE_(APP_)?ALL_FILES_ACCESS_PERMISSION|ACTION_MANAGE_UNKNOWN_APP_SOURCES")))
        assertEquals(setOf("FileAccess.kt", "MainActivity.kt"), naming(Regex("allFilesPage|installerPage")))
        assertEquals(setOf("SettingsApp.kt", "MainActivity.kt", "FilesPage.kt", "AboutPage.kt"), naming(Regex("ALL_FILES_ACCESS\\b|INSTALLER_ACCESS\\b")))
    }
}
