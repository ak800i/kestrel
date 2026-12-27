package dev.kestrel.screen.act

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** An edit never goes into a text that it was not planned on, whenever the app changes the field (design spec, section 9.7). */
class EditWriterTest {
    /**
     * A field whose app puts [draft] into it right before Kestrel's read number [atRead], while a call waits for the
     * connection's thread ([whileWaiting]), or between Kestrel's comparison and its write ([atWrite]).
     */
    private class Field(
        var text: String?,
        override val connected: Boolean = true,
        val takesCommits: Boolean = true,
        val takesSets: Boolean = true,
        val shown: (String) -> String = { it },
        val draft: String? = null,
        val atRead: Int = 0,
        val whileWaiting: Boolean = false,
        val atWrite: Boolean = false,
    ) : EditedField {
        var reads = 0
        var writes = 0

        override fun read(): String? {
            if (++reads == atRead) text = draft
            return text
        }

        override suspend fun <T> atConnection(block: () -> T): T {
            if (whileWaiting) text = draft
            return block()
        }

        override fun commit(edit: FieldEdit) {
            writes++
            if (atWrite) text = draft
            if (takesCommits) text = shown(text!!.replaceRange(edit.start, edit.end, edit.replacement))
        }

        override fun set(edit: FieldEdit): Boolean {
            writes++
            if (takesSets) text = shown(edit.result)
            return takesSets
        }

        override suspend fun shows(text: String): Boolean = read() == text
    }

    private suspend fun add(field: Field, text: String, held: String, atStart: Boolean): EditEnd = EditWriter.write(field) { now ->
        Insertions.offset(now, held, atStart)?.let { FieldEdit(now, it, it, text, it + text.length, it + text.length) }
    }

    @Test
    fun aDraftThatComesWhileTheEditWaitsForTheConnectionStopsIt() = runTest {
        val start = Field("", draft = "2 bags", whileWaiting = true)
        val end = Field("", draft = "Gate 1", whileWaiting = true)

        val ends = listOf(add(start, "Gate 1", held = "", atStart = true), add(end, "2 bags", held = "", atStart = false))

        assertEquals(listOf("2 bags", "Gate 1"), listOf(start.text, end.text))
        assertEquals(listOf(EditEnd.CHANGED, EditEnd.CHANGED), ends)
        assertEquals(listOf(0, 0), listOf(start.writes, end.writes))
    }

    // The draft comes before each read in turn, also the last one before the set-text action, which writes the whole field.
    @Test
    fun aDraftThatComesBeforeAnyReadIsNeitherJoinedNorOverwritten() = runTest {
        val wrong = mutableListOf<String>()
        for (atStart in listOf(true, false)) {
            for ((name, connected) in listOf("no connection" to false, "commits ignored" to true)) {
                for (atRead in 1..5) {
                    val field = Field("", connected, takesCommits = false, draft = "Gate 1", atRead = atRead)

                    val end = add(field, "2 bags", held = "", atStart = atStart)

                    val came = field.reads >= atRead
                    val stopped = if (field.writes == 0) EditEnd.CHANGED else EditEnd.OTHER_TEXT
                    val right = if (came) "Gate 1" to stopped else "2 bags" to EditEnd.SET
                    if (field.text to end != right) wrong += "$name, atStart=$atStart, before read $atRead: ${field.text}, $end"
                }
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    // Android gives no write that depends on the field's text, so only the read-back finds a change right before it.
    @Test
    fun aTextThatWasJoinedAfterTheComparisonIsNoSuccess() = runTest {
        val start = Field("", draft = "2 bags", atWrite = true)
        val end = Field("", draft = " and Gate 1", atWrite = true)

        val ends = listOf(add(start, "Gate 1", held = "", atStart = true), add(end, "2 bags", held = "", atStart = false))

        assertEquals(listOf("Gate 12 bags", "2 bags and Gate 1"), listOf(start.text, end.text))
        assertEquals(listOf(EditEnd.OTHER_TEXT, EditEnd.OTHER_TEXT), ends)
    }

    @Test
    fun anEditGoesThroughTheConnectionElseThroughSetText() = runTest {
        val cases = listOf(
            Field("Gate 1") to EditEnd.COMMITTED,
            Field("Gate 1", connected = false) to EditEnd.SET,
            Field("Gate 1", takesCommits = false) to EditEnd.SET,
        )
        for ((field, end) in cases) {
            assertEquals(end, add(field, ", 2 bags", held = "Gate 1", atStart = false))
            assertEquals("Gate 1, 2 bags", field.text)
        }
    }

    @Test
    fun aFieldThatKeepsItsTextTookNothingAndOneThatRewritesTheEditHoldsAnotherText() = runTest {
        assertEquals(EditEnd.NOT_TAKEN, add(Field("Gate 1", takesCommits = false, takesSets = false), "!", held = "Gate 1", atStart = false))
        val capitals = Field("", shown = String::uppercase)
        assertEquals(EditEnd.OTHER_TEXT, add(capitals, "typed", held = "", atStart = false))
        assertEquals("TYPED", capitals.text)
        assertEquals(EditEnd.GONE, add(Field(null), "typed", held = "", atStart = false))
    }
}
