package dev.kestrel.screen.act

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext

/** An edit never goes into a text that it was not planned on, whenever the app changes the field (design spec, section 9.7). */
class EditWriterTest {
    /**
     * A field whose app puts [draft] into it right before Kestrel's read number [atRead], or between Kestrel's comparison
     * and its write ([atWrite]).
     */
    private class Field(
        var text: String?,
        override val connected: Boolean = true,
        val takesCommits: Boolean = true,
        val takesSets: Boolean = true,
        val shown: (String) -> String = { it },
        val draft: String? = null,
        val atRead: Int = 0,
        val atWrite: Boolean = false,
    ) : EditedField {
        var reads = 0
        var writes = 0
        val threads = mutableSetOf<String>()

        override fun read(): String? {
            threads += Thread.currentThread().name
            if (++reads == atRead) text = draft
            return text
        }

        override fun commit(edit: FieldEdit) {
            writes++
            threads += Thread.currentThread().name
            if (atWrite) text = draft
            if (takesCommits) text = shown(text!!.replaceRange(edit.start, edit.end, edit.replacement))
        }

        override fun set(edit: FieldEdit): Boolean {
            writes++
            threads += Thread.currentThread().name
            if (takesSets) text = shown(edit.result)
            return takesSets
        }

        override suspend fun shows(edit: FieldEdit): Boolean = read() == edit.result
    }

    private suspend fun add(field: Field, text: String, held: String, atStart: Boolean, io: CoroutineDispatcher = Dispatchers.Unconfined): EditEnd = EditWriter(io).write(field) { now ->
        Insertions.offset(now, held, atStart)?.let { FieldEdit(now, it, it, text, it + text.length, it + text.length) }
    }

    @Test
    fun aDraftThatComesWhileTheEditWaitsForItsThreadStopsIt() = runTest {
        val start = Field("")
        val end = Field("")

        val ends = listOf(
            add(start, "Gate 1", held = "", atStart = true, io = waiting { start.text = "2 bags" }),
            add(end, "2 bags", held = "", atStart = false, io = waiting { end.text = "Gate 1" }),
        )

        assertEquals(listOf("2 bags", "Gate 1"), listOf(start.text, end.text))
        assertEquals(listOf(EditEnd.CHANGED, EditEnd.CHANGED), ends)
        assertEquals(listOf(0, 0), listOf(start.writes, end.writes))
    }

    // The threads of an edit's work, while [change] happens before the work gets its thread.
    private fun waiting(change: () -> Unit) = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            change()
            block.run()
        }
    }

    // A read waits up to 5 s for an app that does not answer (AccessibilityInteractionClient), so none may hold the caller's
    // thread, which can be the main thread.
    @Test
    fun theFieldIsReadAndWrittenOnTheWritersThreadAlone() {
        Executors.newSingleThreadExecutor { Thread(it, "blocking") }.asCoroutineDispatcher().use { io ->
            for (field in listOf(Field("Gate 1"), Field("Gate 1", takesCommits = false), Field("Gate 1", connected = false))) {
                runBlocking { add(field, ", 2 bags", held = "Gate 1", atStart = false, io) }

                assertEquals("Gate 1, 2 bags", field.text)
                assertEquals(setOf("blocking"), field.threads.map { it.substringBefore(" @") }.toSet())
            }
        }
    }

    // A command plans its range on the text that it read; the field can change before the editor's first read of it.
    @Test
    fun aRangeOfAnotherTextIsNotReplaced() = runTest {
        suspend fun replaceAll(field: Field, held: String, password: Boolean = false) = EditWriter(Dispatchers.Unconfined).write(field) { now ->
            FieldEdit.replacing(now, held, password, 0, held.length, "tea", 3, 3)
        }
        for (connected in listOf(true, false)) {
            val draft = Field("draft", connected)
            assertEquals("draft" to EditEnd.CHANGED, replaceAll(draft, held = "").let { draft.text to it })
            assertEquals("tea", Field("draft", connected).also { replaceAll(it, held = "draft") }.text)
            // A web editor turns a space into a no-break space, and a password shows only as many dots.
            assertEquals("tea", Field("green\u00A0tea", connected).also { replaceAll(it, held = "green tea") }.text)
            assertEquals("tea", Field("••••", connected).also { replaceAll(it, held = "abcd", password = true) }.text)
            assertEquals("•••", Field("•••", connected).also { replaceAll(it, held = "abcd", password = true) }.text)
        }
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
