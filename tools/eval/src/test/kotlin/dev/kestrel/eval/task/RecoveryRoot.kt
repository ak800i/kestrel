package dev.kestrel.eval.task

import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** A root of its own for one test's recovery records, under the module's build folder, never the checkout's eval\local. */
internal object RecoveryRoot {
    fun fresh(): Path = Files.createDirectories(Path.of("build", "recovery-tests", UUID.randomUUID().toString()).toAbsolutePath())
}
