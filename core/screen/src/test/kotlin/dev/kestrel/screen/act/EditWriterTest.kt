package dev.kestrel.screen.act

import dev.kestrel.screen.act.WriteWay.COMMIT
import dev.kestrel.screen.act.WriteWay.NODE
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext

/**
 * Every write into a text field is a verified edit (design spec, section 9.7): of one field, planned on one text, written only
 * while both still hold, and made only when the field then shows it.
 */
class EditWriterTest {
    /**
     * Two fields of one app: the edit's [text], and [other], which gets what comes through the input connection while the
     * edit's field does not own the input. [beforeRead] runs before each read with its number, and [beforeSend] between
     * Kestrel's comparison and its write.
     */
    private class Field(
        var text: String?,
        val takesCommits: Boolean = true,
        val takesSets: Boolean = true,
        val shows: (String) -> String = { it },
        val beforeRead: Field.(Int) -> Unit = {},
        val beforeSend: Field.() -> Unit = {},
    ) : EditedField {
        var other = ""
        var ownsInput = true
        var reads = 0
        val sent = mutableListOf<WriteWay>()
        val threads = mutableSetOf<String>()

        override fun read(): FieldNow? {
            threads += Thread.currentThread().name
            beforeRead(++reads)
            return text?.let { FieldNow(it, it.length, it.length, ownsInput) }
        }

        override fun send(edit: FieldEdit, way: WriteWay): Boolean {
            threads += Thread.currentThread().name
            sent += way
            beforeSend()
            if (way == NODE) return takesSets.also { if (it) text = shows(edit.result) }
            if (!ownsInput) {
                other += edit.replacement
            } else if (takesCommits) {
                text = shows(text!!.replaceRange(edit.start, edit.end, edit.replacement))
            }
            return true
        }
    }

    private val both = listOf(COMMIT, NODE)
    private val verified = mutableListOf<String>()

    private suspend fun write(field: Field, ways: List<WriteWay> = both, io: CoroutineDispatcher = Dispatchers.Unconfined, plan: (FieldNow) -> FieldEdit?): EditEnd =
        EditWriter(io, tries = 1, pollMillis = 1).write(field, ways, { verified += it }, plan)

    private suspend fun add(field: Field, text: String, held: String, atStart: Boolean = false, ways: List<WriteWay> = both, io: CoroutineDispatcher = Dispatchers.Unconfined): EditEnd =
        write(field, ways, io) { FieldEdit.adding(it.text, held, text, atStart) }

    @Test
    fun anEditGoesInByTheFirstWayThatTheFieldTakesAndItsTextIsVerified() = runTest {
        val cases = listOf(
            Triple(Field("Gate 1"), both, COMMIT),
            Triple(Field("Gate 1"), listOf(NODE), NODE),
            Triple(Field("Gate 1", takesCommits = false), both, NODE),
            Triple(Field("Gate 1", takesSets = false), listOf(NODE, COMMIT), COMMIT),
        )
        for ((field, ways, way) in cases) {
            assertEquals(EditEnd.Made(way, "Gate 1, 2 bags"), add(field, ", 2 bags", held = "Gate 1", ways = ways))
            assertEquals("Gate 1, 2 bags", field.text)
        }
        assertEquals(List(cases.size) { "Gate 1, 2 bags" }, verified)
    }

    // The focus went to another field of the same app: the newest input is that field's, while this one keeps its text.
    @Test
    fun anEditGoesIntoNoFieldOnceItsOwnLostTheInput() = runTest {
        val before = Field("").apply { ownsInput = false }
        assertEquals(EditEnd.Changed, add(before, "2 bags", held = ""))
        assertEquals(Triple("", "", emptyList<WriteWay>()), Triple(before.text, before.other, before.sent))

        // Lost in the moment of the write: the text may be in the other field now, so nothing more is written.
        val during = Field("", beforeSend = { ownsInput = false })
        assertEquals(EditEnd.OtherText, add(during, "2 bags", held = ""))
        assertEquals(Triple("", "2 bags", listOf(COMMIT)), Triple(during.text, during.other, during.sent))
        val alone = Field("", beforeSend = { ownsInput = false })
        assertEquals(EditEnd.OtherText, add(alone, "2 bags", held = "", ways = listOf(COMMIT)))
        assertEquals(emptyList<String>(), verified)
    }

    // The app puts its draft into the field before each read in turn, or right after the comparison.
    @Test
    fun aTextThatTheAppChangedIsNeverJoinedOverwrittenOrTakenForTheEdit() = runTest {
        val wrong = mutableListOf<String>()
        for (atStart in listOf(true, false)) {
            for (ways in listOf(both, listOf(NODE), listOf(COMMIT), listOf(NODE, COMMIT))) {
                for (atRead in 1..7) {
                    val field = Field("", takesCommits = false, takesSets = ways.first() == COMMIT, beforeRead = { if (it == atRead) text = "Gate 1" })
                    verified.clear()

                    val end = add(field, "2 bags", held = "", atStart = atStart, ways = ways)

                    val came = field.reads >= atRead
                    val right = when {
                        !came && field.text == "2 bags" -> end is EditEnd.Made && verified == listOf("2 bags")
                        !came -> end == EditEnd.NotTaken && field.text == "" && verified.isEmpty()
                        else -> field.text == "Gate 1" && verified.isEmpty() && end == if (field.sent.isEmpty()) EditEnd.Changed else EditEnd.OtherText
                    }
                    if (!right) wrong += "$ways, atStart=$atStart, before read $atRead: ${field.text}, $end, $verified"
                }
            }
        }
        assertEquals(emptyList<String>(), wrong)
        val joined = Field("", beforeSend = { text = "2 bags" })
        assertEquals(EditEnd.OtherText, add(joined, "Gate 1", held = "", atStart = true))
        assertEquals("Gate 12 bags", joined.text)
        assertEquals(emptyList<String>(), verified)
    }

    @Test
    fun aFieldThatRewritesTheEditOrIsGoneTookNothingAsPlanned() = runTest {
        assertEquals(EditEnd.OtherText, add(Field("", shows = String::uppercase), "typed", held = ""))
        assertEquals(EditEnd.NotTaken, add(Field("Gate 1", takesCommits = false, takesSets = false), "!", held = "Gate 1"))
        assertEquals(EditEnd.Gone, add(Field(null), "typed", held = ""))
        assertEquals(EditEnd.OtherText, add(Field("", beforeSend = { text = null }, takesCommits = false, takesSets = false), "typed", held = ""))
        assertEquals(emptyList<String>(), verified)
    }

    // An app that ignored Enter and brought back its draft in the meantime started no new line.
    @Test
    fun aNewLineIsOnlyTheLineBreakAndItsIndent() = runTest {
        suspend fun newLine(field: Field, held: String) = write(field, listOf(COMMIT)) {
            FieldEdit.replacing(it.text, held, it.selectionStart, it.selectionEnd, "\n", shown = Shown.NEW_LINE)
        }
        assertEquals(EditEnd.OtherText, newLine(Field("", takesCommits = false, beforeSend = { text = "draft" }), held = ""))
        assertEquals(EditEnd.OtherText, newLine(Field("  one", shows = { "$it- " }), held = "  one"))
        assertEquals(emptyList<String>(), verified)
        assertEquals(EditEnd.Made(COMMIT, "  one\n  "), newLine(Field("  one", shows = { "$it  " }), held = "  one"))
        assertEquals(EditEnd.Made(COMMIT, "one\n"), newLine(Field("one"), held = "one"))
    }

    // Kestrel cannot read the clipboard, but a paste changes only what was selected: the history gets the text that shows it.
    @Test
    fun aPasteIsVerifiedByTheTextAroundIt() = runTest {
        suspend fun paste(shows: String) = write(Field("Gate 1, 2 bags", shows = { shows }), listOf(NODE)) {
            FieldEdit.replacing(it.text, "Gate 1, 2 bags", 5, 6, "", shown = Shown.PASTED)
        }
        assertEquals(EditEnd.Made(NODE, "Gate B12, 2 bags"), paste("Gate B12, 2 bags"))
        assertEquals(listOf("Gate B12, 2 bags"), verified)
        for (other in listOf("Gate , 2 bags", "Gate B12, 3 bags", "Door B12, 2 bags", "draft")) assertEquals(other, EditEnd.OtherText, paste(other))
        assertEquals(listOf("Gate B12, 2 bags"), verified)
    }

    // "Stop" cancels the command while the edit waits for its read-back: the history must still learn what went in.
    @Test
    fun anEditThatWentInBeforeACancelIsStillVerifiedAndNothingFollowsIt() = runTest {
        for (taken in listOf(true, false)) {
            verified.clear()
            var job: Job? = null
            // The app shows the text only at the read-back's second look.
            val field = Field("", takesCommits = false, beforeRead = { if (taken && it == 3) text = "2 bags" }, beforeSend = { job!!.cancel() })
            launch {
                job = coroutineContext.job
                add(field, "2 bags", held = "")
            }.join()
            assertEquals(if (taken) listOf("2 bags") else emptyList(), verified.toList())
            assertEquals(listOf(COMMIT), field.sent)
        }
    }

    // A read waits up to 5 s for an app that does not answer (AccessibilityInteractionClient), so none may hold the caller's
    // thread, which can be the main thread; and the field can change while the edit waits for its own thread.
    @Test
    fun theFieldIsReadAndWrittenOnTheWritersThreadAlone() {
        Executors.newSingleThreadExecutor { Thread(it, "blocking") }.asCoroutineDispatcher().use { io ->
            for (field in listOf(Field("Gate 1"), Field("Gate 1", takesCommits = false))) {
                assertTrue(runBlocking { add(field, ", 2 bags", held = "Gate 1", io = io) } is EditEnd.Made)
                assertEquals(setOf("blocking"), field.threads.map { it.substringBefore(" @") }.toSet())
            }
        }
        val late = Field("")
        val waiting = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                late.text = "Gate 1"
                block.run()
            }
        }
        assertEquals(EditEnd.Changed, runBlocking { add(late, "2 bags", held = "", io = waiting) })
        assertEquals("Gate 1", late.text)
    }
}
