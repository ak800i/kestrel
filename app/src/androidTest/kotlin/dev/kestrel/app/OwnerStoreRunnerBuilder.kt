package dev.kestrel.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.internal.runner.junit4.AndroidJUnit4ClassRunner
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.debug.OwnerStoreSnapshots
import dev.kestrel.devicetest.ClassLevelCode
import org.junit.Ignore
import org.junit.Test
import org.junit.internal.runners.ErrorReportingRunner
import org.junit.runner.RunWith
import org.junit.runner.Runner
import org.junit.runners.model.FrameworkMethod
import org.junit.runners.model.RunnerBuilder
import org.junit.runners.model.Statement

/**
 * The runner builder of `:app`'s device tests (the instrumentation argument `runnerBuilder`, which `app/build.gradle.kts`
 * sets; plan 8H, "Changes to the design" 19): it runs every test class with [OwnerStoreGuard] as the outermost rule of each
 * of its tests, outside the class's own rules, `@Before` and `@After`, so that no class can leave the guard out. A class
 * that runs with another runner than AndroidJUnit4, a JUnit 3 class, and a class with `@BeforeClass`, `@AfterClass` or
 * `@ClassRule`, whose code would run once for the class, outside every test and so outside the guard, fail instead of
 * running; a class without tests and an ignored class are left to the runner's own builders.
 *
 * At its first use in a run, when a snapshot of the owner's store that an earlier run left is there, it puts nothing back
 * and fails every class before any test, with what the controller must do; it changes no row and not the file.
 */
class OwnerStoreRunnerBuilder internal constructor(
    private val guard: () -> OwnerStoreGuard,
    private val snapshots: () -> OwnerStoreSnapshots,
) : RunnerBuilder() {
    /** The builder that AndroidJUnitRunner makes from the argument, with the guard and the snapshot of its process. */
    constructor() : this(::OwnerStoreGuard, { OwnerStoreSnapshots.of(InstrumentationRegistry.getInstrumentation().targetContext) })

    // The snapshot that an earlier run left, read once, at the builder's first use in the run.
    private val left: OwnerStoreSnapshots.State by lazy { snapshots().state() }

    override fun runnerForClass(testClass: Class<*>): Runner? {
        if (testClass.isAnnotationPresent(Ignore::class.java)) return null
        if (junit.framework.Test::class.java.isAssignableFrom(testClass)) return ErrorReportingRunner(testClass, unwrappable(testClass, "JUnit 3"))
        if (testClass.methods.none { it.isAnnotationPresent(Test::class.java) }) return null
        (left as? OwnerStoreSnapshots.State.Present)?.let { return ErrorReportingRunner(testClass, AssertionError(OwnerStoreSnapshots.leftover(it.run))) }
        val runner = testClass.getAnnotation(RunWith::class.java)?.value
        if (runner != null && runner != AndroidJUnit4::class) return ErrorReportingRunner(testClass, unwrappable(testClass, runner.java.simpleName))
        ClassLevelCode.of(testClass)?.let { return ErrorReportingRunner(testClass, IllegalStateException("OwnerStoreGuard guards each test, so ${testClass.simpleName}, which has $it code that runs outside its tests, does not run")) }
        return GuardedRunner(testClass, guard())
    }

    private fun unwrappable(testClass: Class<*>, runner: String) =
        IllegalStateException("OwnerStoreGuard wraps only AndroidJUnit4's tests, so ${testClass.simpleName}, which runs with $runner, does not run")

    // AndroidJUnit4's own runner, whose every test runs inside the guard.
    private class GuardedRunner(testClass: Class<*>, private val guard: OwnerStoreGuard) : AndroidJUnit4ClassRunner(testClass) {
        override fun methodBlock(method: FrameworkMethod): Statement = guard.apply(super.methodBlock(method), describeChild(method))
    }
}
