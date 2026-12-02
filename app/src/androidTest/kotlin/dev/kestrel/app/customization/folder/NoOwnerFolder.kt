package dev.kestrel.app.customization.folder

import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.debug.OwnerFolderPrecondition
import kotlinx.coroutines.runBlocking
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * The precondition of every device test class of plan 8D (review round 5, 1), as the first rule of each
 * (`@get:Rule(order = 0)`), before every other rule and `@Before`: the owner has no folder chosen and no change of it is
 * under way, by the one rule [OwnerFolderPrecondition]; otherwise the test fails with its message before it changes
 * anything. It only reads.
 */
class NoOwnerFolder : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KestrelApplication).graph
            runBlocking { OwnerFolderPrecondition.refusal(OwnerFolderPrecondition.read(graph.settings)) }?.let { throw AssertionError(it) }
            base.evaluate()
        }
    }
}
