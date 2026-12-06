package dev.kestrel.customization.store

import dev.kestrel.customization.gate.GateResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

/** The rows' payloads (main spec 22.3.2; plan 8C): fixed words for every kind, and an unknown frame read as none. */
class RowCodecTest {
    @Test
    fun aRevisionsAndACandidatesPayloadsKeepTheirBytesAndTheirKindsAsFixedWords() {
        val content = byteArrayOf(0, 1, 2, -1)
        val revision = RowCodec.revision(RowCodec.revisionPayload(content, "f1", Origin.Import(3, "trips.zip"), private = true, base = "r0", path = "instructions/a.instructions.md"))!!
        val candidate = RowCodec.candidate(RowCodec.candidatePayload(content, "f2", Origin.OwnerEditor, "r1", "instructions/a.instructions.md", GateResult.Secret("CARD"), index = 3))!!

        assertArrayEquals(content, revision.content)
        assertEquals(Origin.Import(3, "trips.zip"), revision.origin)
        assertTrue(revision.private)
        assertEquals("r0", revision.base)
        assertEquals("instructions/a.instructions.md", revision.path)
        assertArrayEquals(content, candidate.bytes)
        assertEquals(GateResult.Secret("CARD"), candidate.gate)
        assertEquals(3, candidate.index)
        val stored = String(RowCodec.candidatePayload(content, "f2", Origin.OwnerEditor, null, "p", GateResult.Passes, index = 0), Charsets.UTF_8)
        assertTrue(stored.contains("\"type\":\"owner-editor\""))
        assertTrue(stored.contains("\"type\":\"passes\""))
    }

    @Test
    fun aPayloadInAnUnknownFormatIsReadAsNone() {
        assertNull(RowCodec.revision(byteArrayOf(9, 0, 0, 0, 1, 123)))
        assertNull(RowCodec.candidate(byteArrayOf()))
        assertNull(RowCodec.item("not json".encodeToByteArray()))
    }

    // Each usage row has one meaning, so a row of one kind is never read as another.
    @Test
    fun eachUsagePayloadIsReadOnlyAsItsOwnKind() {
        val ignored = RowCodec.ignoredPayload(RowCodec.IgnoredVersions(listOf("f1")))
        val newPaths = RowCodec.newPathsPayload(RowCodec.NewPathsIgnored(mapOf("instructions/a.instructions.md" to listOf("f2"))))
        val imports = RowCodec.importsPayload(RowCodec.ImportCount(4))
        val pins = RowCodec.pinsPayload(RowCodec.OpenPins(listOf(listOf("r1"))))

        assertEquals(listOf("f1"), RowCodec.ignored(ignored)!!.fingerprints)
        assertEquals(mapOf("instructions/a.instructions.md" to listOf("f2")), RowCodec.newPaths(newPaths)!!.byPath)
        assertEquals(4, RowCodec.imports(imports)!!.count)
        assertEquals(listOf(listOf("r1")), RowCodec.pins(pins)!!.pins)
        assertNull(RowCodec.ignored(pins))
        assertNull(RowCodec.pins(imports))
        assertNull(RowCodec.imports(newPaths))
        assertNull(RowCodec.newPaths(ignored))
    }

    // Plan 8D: a row that plan 8C stored, without a candidate's kind or an item's folder, reads as a change without a folder;
    // plan 8E: and without its index, as the first of its staging.
    @Test
    fun aRowOfPlan8CReadsAsAChangeWithoutAFolder() {
        val header = """{"fingerprint":"f","origin":{"type":"import","number":1,"name":"a.zip"},"base":null,"path":"instructions/x.instructions.md","gate":{"type":"passes"}}"""
            .encodeToByteArray()
        val frame = ByteBuffer.allocate(5 + header.size + 2).put(1).putInt(header.size).put(header).put("ab".encodeToByteArray()).array()

        val candidate = RowCodec.candidate(frame)!!
        val item = RowCodec.item("""{"path":"instructions/x.instructions.md","approved":"r1"}""".encodeToByteArray())!!

        assertEquals(CandidateKind.CHANGE, candidate.kind)
        assertEquals(0, candidate.index)
        assertNull(candidate.source)
        assertEquals(GateResult.Passes, candidate.gate)
        assertNull(item.folder)
        assertEquals("r1", item.approved)
    }

    // Plan 8E's final fix round (M3): the failed runs of a first proposal, a suggestion and a converted note keep their
    // stored word "strikes", so that the rows that kestrel-api37 holds read as before, and new rows are written with it;
    // plan 8H writes a line's usage with it too.
    @Test
    fun theFailedRunsOfARouteKeepTheirStoredWord() {
        val proposal = """{"proposals":[{"packageName":"p","appLabel":"P","path":"tap \"A\"","version":null,"language":null,"created":1,"proposals":2,"strikes":3}]}"""
        val suggestion = """{"suggestions":[{"id":"s","kind":"route","packageName":"p","appLabel":"P","path":"tap \"A\"","version":null,"language":null,"created":1,"proposals":2,"strikes":4}]}"""
        val entry = """{"item":"i","line":"l","provenance":"learned","proposals":2,"strikes":5,"converted":[{"version":null,"language":null,"proposals":2,"strikes":5,"created":1}],"uses":0,"since":null}"""

        val proposals = RowCodec.proposals(proposal.encodeToByteArray())!!
        val suggestions = RowCodec.suggestions(suggestion.encodeToByteArray())!!
        val usage = RowCodec.entry(entry.encodeToByteArray())!!

        assertEquals(3, proposals.proposals.single().failedRuns)
        assertEquals(4, suggestions.suggestions.single().failedRuns)
        assertEquals(5, usage.converted.single().failedRuns)
        assertEquals(proposal, RowCodec.proposalsPayload(proposals).decodeToString())
        assertEquals(suggestion, RowCodec.suggestionsPayload(suggestions).decodeToString())
        assertEquals(entry, RowCodec.entryPayload(usage).decodeToString())
    }

    // Plan 8H (spec 22.3.2): a line's row exactly as plan 8E wrote it, its failed runs as "failedRuns" and without uses or a
    // stamp, reads as no uses and not stamped, with every other field as stored, so that kestrel-api37's rows need no conversion.
    @Test
    fun anEntryUsageAsPlan8EWroteItReadsWithNoUsesAndNoStamp() {
        val stored = """{"item":"i","line":"l","provenance":"owner","proposals":2,"failedRuns":5,"converted":[{"version":"1","language":"en","proposals":2,"strikes":5,"created":7}]}"""

        val usage = RowCodec.entry(stored.encodeToByteArray())!!

        assertEquals("i", usage.item)
        assertEquals("l", usage.line)
        assertEquals(Provenance.OWNER, usage.provenance)
        assertEquals(2, usage.proposals)
        assertEquals(5, usage.failedRuns)
        assertEquals(listOf(Triple("1", "en", 7L)), usage.converted.map { Triple(it.version, it.language, it.created) })
        assertEquals(0, usage.uses)
        assertNull(usage.since)
    }

    // Plan 8H: a line's uses and stamp, and its failed runs by the one word "strikes".
    @Test
    fun anEntryUsageWithUsesAndAStampWritesItsWireShapeAndReadsBackEqual() {
        val usage = EntryUsage("i", "l", Provenance.LEARNED, 2, 1, emptyList(), uses = 3, since = UseStamp(time = 10, tasks = 4))

        val payload = RowCodec.entryPayload(usage)
        val read = RowCodec.entry(payload)!!

        assertEquals(
            """{"item":"i","line":"l","provenance":"learned","proposals":2,"strikes":1,"converted":[],"uses":3,"since":{"time":10,"tasks":4}}""",
            payload.decodeToString(),
        )
        assertEquals(listOf("i", "l", Provenance.LEARNED, 2, 1, 3, 10L, 4L), listOf(read.item, read.line, read.provenance, read.proposals, read.failedRuns, read.uses, read.since!!.time, read.since!!.tasks))
        assertEquals(payload.decodeToString(), RowCodec.entryPayload(read).decodeToString())
    }

    // Plan 8H (spec 22.8.2 and 22.8.3): an item's usage, a skill's, a routine's or an instructions file's own text, with a
    // routine's replays and its turning off.
    @Test
    fun anItemUsageWritesItsWireShapeAndReadsBackEqual() {
        val usage = ItemUsage("item1", Provenance.LEARNED, uses = 2, since = UseStamp(5, 1), failedRuns = 1, replays = Replays(2, RoutineOff(step = 3, at = 9)))
        val bare = """{"of":"item2","provenance":"owner"}"""

        val payload = RowCodec.itemUsagePayload(usage)
        val read = RowCodec.itemUsage(payload)!!
        val plain = RowCodec.itemUsage(bare.encodeToByteArray())!!

        assertEquals(
            """{"of":"item1","provenance":"learned","uses":2,"since":{"time":5,"tasks":1},"strikes":1,"replays":{"failedInRow":2,"off":{"step":3,"at":9}}}""",
            payload.decodeToString(),
        )
        assertEquals(listOf("item1", Provenance.LEARNED, 2, 5L, 1L, 1, 2, 3, 9L), listOf(read.of, read.provenance, read.uses, read.since!!.time, read.since!!.tasks, read.failedRuns, read.replays!!.failedInRow, read.replays!!.off!!.step, read.replays!!.off!!.at))
        assertEquals(payload.decodeToString(), RowCodec.itemUsagePayload(read).decodeToString())
        assertEquals(listOf("item2", Provenance.OWNER, 0, 0), listOf(plain.of, plain.provenance, plain.uses, plain.failedRuns))
        assertNull(plain.since)
        assertNull(plain.replays)
        assertEquals(
            """{"of":"item2","provenance":"owner","uses":0,"since":null,"strikes":0,"replays":{"failedInRow":1,"off":null}}""",
            RowCodec.itemUsagePayload(ItemUsage("item2", Provenance.OWNER, replays = Replays(1))).decodeToString(),
        )
    }

    // Plan 8H (RowCodec's rule): no usage payload is read as another kind, the new ones included.
    @Test
    fun noUsagePayloadDecodesAsAnother() {
        val entry = RowCodec.entryPayload(EntryUsage("i", "l", Provenance.LEARNED, 2, 1))
        val item = RowCodec.itemUsagePayload(ItemUsage("i", Provenance.LEARNED))
        val verified = RowCodec.verifiedPayload(RowCodec.VerifiedTasks(3))
        val others = listOf(
            RowCodec.ignoredPayload(RowCodec.IgnoredVersions(listOf("f1"))),
            RowCodec.signaturesPayload(RowCodec.Signatures(mapOf("s" to 2))),
            RowCodec.suggestionsPayload(RowCodec.Suggestions(listOf(RowCodec.Suggestion("s", "route", "p", "P", "tap \"A\"", null, null, 1)))),
            RowCodec.proposalsPayload(RowCodec.RouteProposals(listOf(RowCodec.RouteProposal("p", "P", "tap \"A\"", null, null, 1)))),
            RowCodec.importsPayload(RowCodec.ImportCount(4)),
            verified,
        )
        val readers = listOf<(ByteArray) -> Any?>(RowCodec::ignored, RowCodec::signatures, RowCodec::suggestions, RowCodec::proposals, RowCodec::imports, RowCodec::verified)

        assertEquals(3L, RowCodec.verified(verified)!!.verified)
        assertNull(RowCodec.itemUsage(entry))
        assertNull(RowCodec.entry(item))
        for (other in others) {
            assertNull(RowCodec.entry(other))
            assertNull(RowCodec.itemUsage(other))
        }
        for (read in readers) {
            assertNull(read(entry))
            assertNull(read(item))
        }
        assertNull(RowCodec.imports(verified))
        assertNull(RowCodec.verified(RowCodec.importsPayload(RowCodec.ImportCount(4))))
    }

    // Plan 8H (privacy): a usage's toString prints counts and kinds only, never an id or a time.
    @Test
    fun theUsagesToStringPrintsCountsAndKindsOnly() {
        val stamp = UseStamp(time = 1_234_567, tasks = 42)
        val off = RoutineOff(step = 3, at = 7_654_321)
        val replays = Replays(failedInRow = 2, off = off)
        val usage = ItemUsage("secretitemid", Provenance.LEARNED, uses = 5, since = stamp, failedRuns = 1, replays = replays)

        val printed = listOf(stamp, off, replays, usage).map(Any::toString)

        assertEquals(
            listOf(
                "UseStamp(tasks=42)",
                "RoutineOff(step=3)",
                "Replays(failedInRow=2, off=RoutineOff(step=3))",
                "ItemUsage(provenance=LEARNED, uses=5, stamped=true, failedRuns=1, replays=Replays(failedInRow=2, off=RoutineOff(step=3)))",
            ),
            printed,
        )
        assertTrue(printed.none { "1234567" in it || "7654321" in it || "secretitemid" in it })
    }
}
