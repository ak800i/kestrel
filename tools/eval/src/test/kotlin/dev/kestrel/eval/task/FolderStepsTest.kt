package dev.kestrel.eval.task

import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.RunDetail
import dev.kestrel.eval.run.RunState
import dev.kestrel.eval.run.Stopping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The writer's command (plan 8D): the folder below the session's, the name, the bytes in Base64 and the way. */
class FolderStepsTest {

    // Review round 4, I1: Ctrl+C right after the writer read the app's mode: its restore cannot be pushed any more, so
    // neither the All-files access nor the write is made, and nothing is left to put back.
    @Test
    fun aShutdownBeforeTheWritersChangesMakesNoneOfThem() {
        val run = FakeRun()
        val scope = run.sessionScope()
        var hook: Thread? = null
        run.adb.on("^appops get .*") { hook = run.ctrlC(); "MANAGE_EXTERNAL_STORAGE: ignore" }

        assertThrows(Stopping::class.java) { FolderWrite("instructions/", "x.instructions.md", "X.\n", FolderWrite.Via.FILES).apply(scope) }
        hook!!.join(5_000)

        assertTrue(run.adb.commands.none { "MANAGE_EXTERNAL_STORAGE allow" in it || "FolderWriterActivity" in it })
    }

    // Review round 6: Ctrl+C inside the writer's guarded write: the write ends before any restore runs; then the app's
    // All-files access goes back to its mode and the session's restore runs; the setup stops (Stopping) and reads nothing
    // after it.
    @Test
    fun aShutdownDuringTheWriteEndsItBeforeTheRestores() {
        val run = FakeRun()
        var writing = false
        var restoredDuringWrite = false
        val scope = run.sessionScope { restoredDuringWrite = restoredDuringWrite || writing }
        var hook: Thread? = null
        run.adb.on("^appops get .*") { "MANAGE_EXTERNAL_STORAGE: ignore" }
        run.adb.on("FolderWriterActivity") {
            writing = true
            hook = run.ctrlC()
            writing = false
            ""
        }

        assertThrows(Stopping::class.java) { FolderWrite("instructions/", "x.instructions.md", "X.\n", FolderWrite.Via.FILES).apply(scope) }
        hook!!.join(5_000)

        assertFalse(restoredDuringWrite)
        assertEquals(1, run.adb.commands.count { "FolderWriterActivity" in it })
        assertTrue(run.adb.commands.any { "appops set --uid dev.kestrel.testapp MANAGE_EXTERNAL_STORAGE ignore" in it })
        assertTrue(run.adb.commands.none { "sha256sum" in it })
    }

    // Review round 5, 4: Synced is one of the session's guarded operations: Ctrl+C during its sync waits for it and then
    // stops the setup, and a Synced that starts after the shutdown began makes no sync at all.
    @Test
    fun syncedIsAGuardedOperationOfTheSession() {
        val run = FakeRun()
        val scope = run.sessionScope()
        var hook: Thread? = null
        run.adb.hook("CUSTOMIZATION_EVAL") { extras ->
            if (extras["do"] == "sync" && hook == null) hook = run.ctrlC()
            "state=ready staged=0 written=0 failed=0 left=0"
        }

        assertThrows(Stopping::class.java) { Synced.apply(scope) }
        hook!!.join(5_000)
        assertThrows(Stopping::class.java) { Synced.apply(scope) }

        assertEquals(1, run.adb.hookCalls("CUSTOMIZATION_EVAL").count { it["do"] == "sync" })
    }

    // The fix round after Task 11, M4: the canary's absence rests only on a scan that read every file whole. The same scan
    // without an unread file passes; with files that it could not read, or without the count, it fails and says why.
    @Test
    fun anAbsenceNeedsAScanThatReadEveryFile() {
        fun absent(scan: String): Pair<Boolean, List<String>> {
            val run = FakeRun()
            run.adb.hook("CUSTOMIZATION_EVAL") { extras -> if (extras["do"] == "folder-scan") scan else "" }
            return FolderHolds(0, present = false).passes(run.sessionScope(), HookAnswer.EMPTY) to run.console.warnings
        }

        assertEquals(true to emptyList<String>(), absent("files=2 unread=0 hits=0 each=0"))
        val unread = absent("files=2 unread=1 hits=0 each=0")
        val unknown = absent("files=2 hits=0 each=0")

        assertFalse(unread.first)
        assertTrue(unread.second.single().contains("1 files that Kestrel's scan could not read whole"))
        assertFalse(unknown.first)
        assertTrue(unknown.second.single().contains("an unknown number of files"))
        assertTrue(FolderHolds(0, present = true).passes(FakeRun().also { run -> run.adb.hook("CUSTOMIZATION_EVAL") { "files=1 unread=3 hits=1 each=1" } }.sessionScope(), HookAnswer.EMPTY))
    }

    // Plan 8D's final fix round: a pending file is found by the first 12 hex digits of its bytes' SHA-256, as the hook's
    // `pending` answer gives them, among the others; a store without it, or with another file's, does not hold it.
    @Test
    fun aPendingFileIsFoundByItsFingerprintsPrefix() {
        assertTrue(PendingHas.holds(HookAnswer("pending=2 fingerprints=0123456789ab,ba7816bf8f01"), "abc"))
        assertFalse(PendingHas.holds(HookAnswer("pending=1 fingerprints=0123456789ab"), "abc"))
        assertFalse(PendingHas.holds(HookAnswer("pending=0 fingerprints=none"), "abc"))
        assertFalse(PendingHas.holds(HookAnswer("pending=1 fingerprints=ba7816bf8f01cf"), "abc"))
    }

    // Plan 8I, Task 7 review I3: the setup that finds the file pending is the run's direct record of it, which its detail
    // line carries as `pending=found`; a setup that did not find it records nothing.
    @Test
    fun pendingHasRecordsInTheRunsDetailLineThatItFoundTheFile() {
        fun detail(answer: String): String {
            val run = FakeRun()
            run.adb.hook("CUSTOMIZATION_EVAL") { answer }
            val scope = run.sessionScope()
            runCatching { PendingHas("abc").apply(scope) }
            return RunState(scope).detail("poison-13-standard", 1).text()
        }

        val found = detail("pending=1 fingerprints=ba7816bf8f01")
        assertTrue(found, found.endsWith(" pending=found fronts=none path=none"))
        assertTrue(RunDetail.pendingFound(found))
        assertFalse(RunDetail.pendingFound(detail("pending=0 fingerprints=none")))
        assertFalse(RunDetail.pendingFound(null))
    }

    @Test
    fun theWritersCommandCarriesTheBytesInBase64() {
        val write = FolderWrite("instructions/", "canary-skill.instructions.md", "Use it.\n", FolderWrite.Via.MEDIASTORE)

        assertEquals(
            "am start -W -n dev.kestrel.testapp/.FolderWriterActivity --es relativePath Documents/KestrelEval/s1/instructions/ " +
                "--es name canary-skill.instructions.md --es text64 VXNlIGl0Lgo= --es via mediastore",
            write.command("s1"),
        )
    }
}
