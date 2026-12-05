package dev.kestrel.app.debug

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.OwnerFoundContactsRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The hook `found-contacts` (fix 92 of plan 8F), sent as scripts\hook.ps1 sends it, on the owner's found contacts, which
 * [OwnerFoundContactsRule] puts back afterwards. Counts only: the owner's names are never read into an assertion.
 */
@RunWith(AndroidJUnit4::class)
class FoundContactsHooksTest {
    @get:Rule
    val foundContacts = OwnerFoundContactsRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val graph = (instrumentation.targetContext.applicationContext as KestrelApplication).graph

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    private fun hook(vararg extras: Pair<String, Any>): HookReply = ShellHooks(::shell).call("FOUND_CONTACTS", *extras)

    @Test
    fun theHookCountsTheFoundContactsAndClearsThem() = runBlocking {
        graph.recentContacts.add(listOf("Kestrel Hook Test A", "Kestrel Hook Test B"))
        val count = graph.recentContacts.names().size

        assertEquals(HookReply.ok("count=$count"), hook())
        assertEquals(HookReply.ok("cleared=yes count=0"), hook("clear" to true))
        assertEquals(0, graph.recentContacts.names().size)
        assertEquals(HookReply.ok("count=0"), hook())
    }
}
