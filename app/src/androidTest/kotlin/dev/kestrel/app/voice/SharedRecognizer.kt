package dev.kestrel.app.voice

import dev.kestrel.voice.Recognizer
import org.junit.runner.Description
import org.junit.runner.Result
import org.junit.runner.notification.RunListener

/**
 * The one recogniser that a test class's tests share, because loading Parakeet takes seconds and about 700 MB. It is held
 * for the process and closed when the tests of the class that loaded it end ([SharedRecognizerClose]), as a class's own
 * `@AfterClass` did; the owner's store guard refuses a class's `@AfterClass`, which would run outside every test and so
 * outside the guard (plan 8H, Task 10's review, I2). A class that asks while another class's recogniser is held closes that
 * one first, so at most one is loaded.
 */
object SharedRecognizer {
    private var owner: String? = null
    private var held: Recognizer? = null

    /** The recogniser of [owner]'s tests, which [load] loads at the first ask. */
    @Synchronized
    fun of(owner: Class<*>, load: () -> Recognizer): Recognizer {
        if (this.owner != owner.name) close()
        return held ?: load().also {
            held = it
            this.owner = owner.name
        }
    }

    /** Closes the recogniser when the class named [owner] loaded it, or whatever is held when [owner] is null. */
    @Synchronized
    fun closeFor(owner: String?) {
        if (owner == null || owner == this.owner) close()
    }

    private fun close() {
        held?.close()
        held = null
        owner = null
    }
}

/**
 * Closes the shared recogniser at the end of the tests of the class that loaded it, and at the end of the run: a runner
 * listener, which `app/build.gradle.kts` adds to the device tests' `listener` argument.
 */
class SharedRecognizerClose : RunListener() {
    override fun testSuiteFinished(description: Description) = SharedRecognizer.closeFor(description.className)

    override fun testRunFinished(result: Result) = SharedRecognizer.closeFor(null)
}
