package dev.kestrel.app.debug.spike

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spike S11's answers (main spec 19; plan 8D): facts by fixed words, never a path or an address. */
@OptIn(ExperimentalCoroutinesApi::class)
class FolderSpikeAnswersTest {
    private var records = emptyMap<String, SpikeRecord>()
    private val lock = Mutex()
    private val picks = SpikePicks({ block -> lock.withLock { block() } }, { records }) { records = it }
    private val own = { _: String, _: String -> true }

    // Review round 5, 3: a result that arrives after forget cleared the records, one for an older request, and a second
    // one for the same request are dropped, and no grant is taken for any of them.
    @Test
    fun aResultIsTakenOnlyWhileItsRequestIsStillAsked() = runTest {
        val taken = mutableListOf<String>()
        picks.request("a", "Documents/KestrelEval/0123456789abcdef0123456789abcdef", "g1", readOnly = false)
        picks.forget { 0 }

        assertEquals(SpikePicks.DROPPED, picks.deliver("a", "g1", "t1", "rwp", own) { taken += it })
        picks.request("a", "Documents/KestrelEval/0123456789abcdef0123456789abcdef", "g2", readOnly = false)
        assertEquals(SpikePicks.DROPPED, picks.deliver("a", "g1", "t1", "rwp", own) { taken += it })
        assertEquals(SpikePicks.PICKED, picks.deliver("a", "g2", "t2", "rwp", own) { taken += it })
        assertEquals(SpikePicks.DROPPED, picks.deliver("a", "g2", "t3", "rwp", own) { taken += it })

        assertEquals(listOf("t2"), taken)
        assertEquals("t2", records.getValue("a").tree)
    }

    // Review round 5, 3: forget during a result under way waits for it, in the one lock, and then releases its grant, which
    // the record named as taking before the grant was taken; nothing is left recorded, and no grant is left unrecorded.
    @Test
    fun forgetWaitsForAResultUnderWayAndReleasesItsGrant() = runTest {
        val taking = CompletableDeferred<Unit>()
        val released = mutableListOf<String>()
        picks.request("a", "Documents/KestrelEval/0123456789abcdef0123456789abcdef", "g1", readOnly = false)

        val delivery = launch { picks.deliver("a", "g1", "t1", "rwp", own) { taking.await() } }
        runCurrent()
        val forgetting = launch { picks.forget { trees -> released += trees; trees.size } }
        runCurrent()
        assertEquals(SpikePicks.TAKING, records.getValue("a").outcome)
        assertTrue(released.isEmpty())
        taking.complete(Unit)
        delivery.join()
        forgetting.join()

        assertEquals(listOf("t1"), released)
        assertTrue(records.isEmpty())
    }

    // Fix round after Task 9, E: two labels that picked the same tree name one grant, which forget releases once.
    @Test
    fun forgetReleasesATreeThatTwoLabelsNameOnce() = runTest {
        val released = mutableListOf<String>()
        for (label in listOf("a", "b")) {
            picks.request(label, "Documents/KestrelEval/0123456789abcdef0123456789abcdef", "g-$label", readOnly = false)
            picks.deliver(label, "g-$label", "t1", "rwp", own) { }
        }

        picks.forget { trees -> released += trees; trees.size }

        assertEquals(listOf("t1"), released)
    }

    // Plan 8D's amendment of 2026-12-02: the script opens the picker through adb with the generation that the request
    // answered; the activity opens it only for the request that is still asked, never for an older, a forgotten or an
    // answered one.
    @Test
    fun thePickerOpensOnlyForTheRequestThatIsStillAsked() = runTest {
        assertEquals("picking=a generation=g1", picks.request("a", "Documents/KestrelEval/0123456789abcdef0123456789abcdef", "g1", readOnly = true))

        assertEquals("Documents/KestrelEval/0123456789abcdef0123456789abcdef", picks.pending("a", "g1")?.initial)
        assertTrue(picks.pending("a", "g1")!!.readOnly)
        assertNull(picks.pending("a", "g0"))
        assertNull(picks.pending("b", "g1"))
        picks.deliver("a", "g1", null, "", own) {}
        assertNull(picks.pending("a", "g1"))
        picks.forget { 0 }
        assertNull(picks.pending("a", "g1"))
    }

    @Test
    fun theFourChecksAreAnsweredInTheirOrderByFixedWords() {
        val answer = FolderSpikeAnswers.checks(
            FolderSpikeAnswers.Checks(tree = true, flags = "rwp", persisted = "rw", canCreate = true, children = 3, probe = true, probeDeleted = false),
        )

        assertEquals("tree=yes flags=rwp persisted=rw create=yes children=3 probe=yes probeDeleted=no", answer)
    }

    @Test
    fun aStateNamesTheGrantTheRootAndTheFlagsAndAFailureOnlyByItsClass() {
        val answer = FolderSpikeAnswers.state(persisted = "r", root = FolderSpikeAnswers.Root.Failed("FileNotFoundException"), canCreate = null)

        assertEquals("persisted=r root=failed:FileNotFoundException create=unknown", answer)
        assertFalse("/" in answer || "content:" in answer)
    }
}
