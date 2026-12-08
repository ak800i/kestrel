package dev.kestrel.customization

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The packages of `:core:customization` depend in one direction (plan 8H's whole-plan review): the learning loop builds on
 * the store and on the routes' rules, and neither of them names the learning loop, by an import or a qualified name, so
 * that no package cycle comes back.
 */
class PackageDependenciesTest {
    private val sources = File(requireNotNull(System.getProperty("kestrel.customizationSources")) { "the build passes the module's sources" })

    @Test
    fun theStoreAndTheRoutesNameNoLearning() {
        val naming = LOWER.flatMap { name ->
            val files = File(sources, "dev/kestrel/customization/$name").walk().filter { it.isFile && it.extension == "kt" }.toList()
            assertTrue("the package $name has sources", files.isNotEmpty())
            files.filter { LEARNING in it.readText() }.map { "$name/${it.name}" }
        }

        assertEquals(emptyList<String>(), naming)
    }

    private companion object {
        val LOWER = listOf("store", "routes")
        const val LEARNING = "dev.kestrel.customization.learning"
    }
}
