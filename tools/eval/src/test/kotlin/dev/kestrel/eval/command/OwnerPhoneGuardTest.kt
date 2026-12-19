package dev.kestrel.eval.command

import dev.kestrel.eval.Cli
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.run.AccountsChanged
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnerPhoneGuardTest {
    private val fake = FakeEnvironment()
    private val phone = FakeAdb("R58N66RVD7Z", "SM-A715F", "", 33)
    private var accounts = "Account {name=test, type=com.google}"
    private var provider = "standin=off profile=copilot copilot=1 id=fake-id credential=present"
    private var owner = "store=a1 folder=b1 ownerFolder=none memory=c1 settings=d1 usage=e1"
    private val order = mutableListOf<String>()

    init {
        fake.devices[phone.serial] = phone
        phone.on("^dumpsys account$") { accounts }
        phone.hook("PROVIDER_STANDIN") { provider }
        phone.hook("CUSTOMIZATION_EVAL") { order += "read"; owner }
    }

    private val session = Session(fake.environment, phone.serial)

    @Test fun aLockedPhoneStopsTheInventoryBeforeLaunchingClock() {
        phone.on("^dumpsys activity activities$") { "mKeyguardShowing=true" }
        assertEquals(Cli.EXIT_REFUSED, fake.cli("clock-alarms", "count", "--device", phone.serial))
        assertTrue(fake.output.contains("locked"))
        assertTrue(phone.commands.none { it.startsWith("am ") || it.startsWith("input ") })
    }

    @Test fun anotherForegroundAppStopsBeforeAnyScreenAction() {
        phone.on("^dumpsys activity activities$") { "mKeyguardShowing=false" }
        phone.on("^am start .*SHOW_ALARMS.*") { "Status: ok" }
        phone.on("^dumpsys window displays$") { "mCurrentFocus=Window{123 u0 other.app/.Main}" }
        assertEquals(Cli.EXIT_REFUSED, fake.cli("clock-alarms", "count", "--device", phone.serial))
        assertTrue(fake.output.contains("incomplete"))
        assertTrue(phone.commands.none { it.startsWith("input ") || "force-stop" in it || "pm clear" in it })
    }

    @Test
    fun nonLiveReadsBeforeAndAfterRestoresEvenWithAnAbsentCredential() {
        provider = provider.replace("present", "missing")
        session.guarded {
            order += "body"
            session.restores.push("test", "restore") { order += "restore"; owner = owner.replace("a2", "a1") }
            owner = owner.replace("a1", "a2")
        }
        assertEquals(listOf("read", "body", "restore", "read"), order)
    }

    @Test
    fun aLiveRunWithoutACredentialStopsBeforePreflight() {
        provider = provider.replace("present", "missing")
        assertEquals(Cli.EXIT_REFUSED, fake.cli("run", "--device", phone.serial, "--task", "dark-mode", "--live"))
        assertTrue(fake.output.contains("credential"))
        assertTrue(phone.commands.none { it.startsWith("pm ") || it.startsWith("am ") })
    }

    @Test
    fun anUnreadableOwnerStatePreventsTheBody() {
        for (answer in listOf("ownerFolder=none", "store=a1 folder=b1", "store=a1 folder=b1 ownerFolder=present")) {
            owner = answer
            var ran = false
            assertThrows(Refusal::class.java) { session.guarded { ran = true } }
            assertFalse(ran)
        }
    }

    @Test
    fun aDifferentGoogleAccountCountFails() {
        assertThrows(AccountsChanged::class.java) { session.guarded { accounts += "\n$accounts" } }
    }

    @Test
    fun aLostCredentialFails() {
        assertThrows(AccountsChanged::class.java) { session.guarded { provider = provider.replace("present", "missing") } }
    }

    @Test
    fun aReplacedOrDeletedProfileFailsWithoutPrintingIds() {
        val initial = provider
        for (after in listOf(initial.replace("fake-id", "new-id"), "standin=off profile=none copilot=0 id=none credential=none")) {
            provider = initial
            val error = assertThrows(AccountsChanged::class.java) { session.guarded { provider = after } }
            assertFalse(error.message.orEmpty().contains("fake-id"))
        }
    }

    @Test
    fun aChangedStoreOrFolderFails() {
        val initial = owner
        for (after in listOf(initial.replace("a1", "a2"), initial.replace("b1", "b2"), initial.replace("none", "present"))) {
            owner = initial
            assertThrows(AccountsChanged::class.java) { session.guarded { owner = after } }
        }
    }

    @Test
    fun theOriginalFailureKeepsTheOwnerCheckFailureAsSuppressed() {
        val original = IllegalStateException("body")
        val failure = assertThrows(IllegalStateException::class.java) {
            session.guarded { owner = owner.replace("a1", "a2"); throw original }
        }
        assertSame(original, failure)
        assertTrue(failure.suppressed.single() is AccountsChanged)
    }
}
