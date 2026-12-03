package dev.kestrel.build.audit

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File

/** The release audit of the debug source sets' classes (plan 8E; design spec, section 16.1). */
class DebugClassesTest {
    @get:Rule
    val folder = TemporaryFolder()

    // Every module's debug source sets, such as `:core:privacy`'s SessionStore, beside their main source sets.
    private fun roots(): Pair<List<File>, List<File>> {
        val root = folder.root
        fun source(path: String) = File(root, path).apply { parentFile.mkdirs(); writeText("// made up\n") }
        source("app/src/debug/kotlin/dev/kestrel/app/debug/EvaluationSessions.kt")
        source("core/privacy/src/debug/kotlin/dev/kestrel/privacy/SessionStore.kt")
        source("core/privacy/src/debug/kotlin/dev/kestrel/privacy/Shared.kt")
        source("core/privacy/src/main/kotlin/dev/kestrel/privacy/PrivacyStore.kt")
        source("core/privacy/src/main/kotlin/dev/kestrel/privacy/Shared.kt")
        val debug = listOf("app", "core/privacy").map { File(root, "$it/src/debug/kotlin") }
        val main = listOf("app", "core/privacy").map { File(root, "$it/src/main/kotlin") }
        return debug to main
    }

    // A class's bytes as the compiler writes them, with the name of the source file that it came from.
    private fun compiled(name: String, source: String): ByteArray = ClassWriter(0).run {
        visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null)
        visitSource(source, null)
        visitEnd()
        toByteArray()
    }

    // A release build's classes may hold no class compiled from a file that only a debug source set holds, in any module.
    @Test
    fun aClassOfAnotherModulesDebugSourceSetIsFoundInARelease() {
        val (debug, main) = roots()
        val debugOnly = DebugClasses.debugOnlySources(debug, main)
        val classes = mapOf(
            "dev/kestrel/privacy/SessionStore.class" to compiled("dev/kestrel/privacy/SessionStore", "SessionStore.kt"),
            "dev/kestrel/privacy/GatedSettingsDao.class" to compiled("dev/kestrel/privacy/GatedSettingsDao", "SessionStore.kt"),
            "dev/kestrel/app/debug/EvaluationSessions\$Opened.class" to compiled("dev/kestrel/app/debug/EvaluationSessions\$Opened", "EvaluationSessions.kt"),
            "dev/kestrel/privacy/PrivacyStore.class" to compiled("dev/kestrel/privacy/PrivacyStore", "PrivacyStore.kt"),
            "dev/kestrel/other/SessionStore.class" to compiled("dev/kestrel/other/SessionStore", "SessionStore.kt"),
        ).mapValues { DebugClasses.sourceOf(it.value) }

        assertEquals(
            listOf("dev/kestrel/app/debug/EvaluationSessions\$Opened.class", "dev/kestrel/privacy/GatedSettingsDao.class", "dev/kestrel/privacy/SessionStore.class"),
            DebugClasses.found(classes, debugOnly),
        )
    }

    // A file whose path a main source set holds too is no debug-only file, and a release of main classes is clean.
    @Test
    fun aReleaseOfMainClassesIsClean() {
        val (debug, main) = roots()
        val debugOnly = DebugClasses.debugOnlySources(debug, main)
        val classes = mapOf(
            "dev/kestrel/privacy/PrivacyStore.class" to compiled("dev/kestrel/privacy/PrivacyStore", "PrivacyStore.kt"),
            "dev/kestrel/privacy/SharedKt.class" to compiled("dev/kestrel/privacy/SharedKt", "Shared.kt"),
            "kotlin/Unit.class" to ClassWriter(0).run { visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "kotlin/Unit", null, "java/lang/Object", null); visitEnd(); toByteArray() },
        ).mapValues { DebugClasses.sourceOf(it.value) }

        assertEquals(setOf("dev/kestrel/app/debug/EvaluationSessions.kt", "dev/kestrel/privacy/SessionStore.kt"), debugOnly)
        assertEquals(emptyList<String>(), DebugClasses.found(classes, debugOnly))
    }
}
