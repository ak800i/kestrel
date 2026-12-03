package dev.kestrel.build.audit

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Opcodes
import java.io.File

/**
 * The release audit's rule of the debug source sets' classes (plan 8E; design spec, section 16.1): a release build holds
 * no class compiled from a file that only a debug source set holds, in any module, such as a test hook, `:core:privacy`'s
 * evaluation sessions or an evaluation session's learning switch. A class names its source file (its `SourceFile`
 * attribute, with its package's folder), so a nested, synthetic or extra top-level class of a debug file counts too.
 */
object DebugClasses {
    private val SOURCES = setOf("kt", "java")

    /**
     * The source files, by their path below their source root (such as `dev/kestrel/privacy/SessionStore.kt`), that only a
     * debug source set holds: every source file below [debugRoots], less each path that a source root of [mainRoots]
     * holds too, because a class can then not tell the two files apart.
     */
    fun debugOnlySources(debugRoots: Collection<File>, mainRoots: Collection<File>): Set<String> = paths(debugRoots) - paths(mainRoots)

    /** The path of the source file that a class's [bytes] came from (its package's folder and its `SourceFile`); null without one. */
    fun sourceOf(bytes: ByteArray): String? {
        var name: String? = null
        var source: String? = null
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visit(version: Int, access: Int, className: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
                    name = className
                }

                override fun visitSource(file: String?, debug: String?) {
                    source = file
                }
            },
            ClassReader.SKIP_CODE or ClassReader.SKIP_FRAMES,
        )
        val file = source ?: return null
        val folder = name?.substringBeforeLast('/', "").orEmpty()
        return if (folder.isEmpty()) file else "$folder/$file"
    }

    /** The class entries of [classes] (each with its [sourceOf]) that came from a file of [debugOnly], in order. */
    fun found(classes: Map<String, String?>, debugOnly: Set<String>): List<String> =
        classes.filter { (_, source) -> source != null && source in debugOnly }.keys.sorted()

    private fun paths(roots: Collection<File>): Set<String> = roots.filter { it.isDirectory }.flatMap { root ->
        root.walkTopDown().filter { it.isFile && it.extension in SOURCES }.map { it.relativeTo(root).invariantSeparatorsPath }.toList()
    }.toSet()
}
