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
    // stored word "strikes", so that the rows that kestrel-api37 holds read as before, and new rows are written with it.
    @Test
    fun theFailedRunsOfARouteKeepTheirStoredWord() {
        val proposal = """{"proposals":[{"packageName":"p","appLabel":"P","path":"tap \"A\"","version":null,"language":null,"created":1,"proposals":2,"strikes":3}]}"""
        val suggestion = """{"suggestions":[{"id":"s","kind":"route","packageName":"p","appLabel":"P","path":"tap \"A\"","version":null,"language":null,"created":1,"proposals":2,"strikes":4}]}"""
        val entry = """{"item":"i","line":"l","provenance":"learned","proposals":2,"failedRuns":5,"converted":[{"version":null,"language":null,"proposals":2,"strikes":5,"created":1}]}"""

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
}
