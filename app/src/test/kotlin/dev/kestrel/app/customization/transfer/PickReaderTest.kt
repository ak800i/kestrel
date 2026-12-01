package dev.kestrel.app.customization.transfer

import dev.kestrel.customization.transfer.ImportChecks
import dev.kestrel.customization.transfer.LeftOut
import dev.kestrel.customization.transfer.LeftOutReason
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

/** A picked folder's walk and a picked file's bounded read (spec 22.3.6 and 22.3.8; plan 8C). */
class PickReaderTest {
    private class Node(override val name: String, private val kids: List<Node>? = null, private val text: String = "x\n") : PickedNode {
        var listed = 0

        override val folder: Boolean get() = kids != null

        override fun children(): List<PickedNode> {
            listed++
            return kids.orEmpty()
        }

        override fun open(): InputStream = ByteArrayInputStream(text.encodeToByteArray())
    }

    // Spec 22.3.6: the walk opens a folder at most one level below the layout's depth, so that a file there is named as
    // too deep, and never opens a hidden folder.
    @Test
    fun aFolderIsWalkedToOneLevelBelowTheLayoutsDepthAndNeverIntoAHiddenFolder() {
        val deepest = Node("g", listOf(Node("h.instructions.md")))
        val hidden = Node(".git", listOf(Node("config")))
        val e = Node("e", listOf(Node("f.md"), deepest))
        val tree = Node(
            "",
            listOf(
                Node("instructions", listOf(Node("travel.instructions.md", text = "---\ndescription: a\n---\nA\n"))),
                hidden,
                Node("a", listOf(Node("b", listOf(Node("c", listOf(Node("d", listOf(e)))))))),
            ),
        )

        val walked = PickReader.walk(tree)

        assertEquals(listOf("a/b/c/d/e/f.md", "instructions/travel.instructions.md"), walked.entries.map { it.path })
        assertEquals(1, e.listed)
        assertEquals(0, deepest.listed)
        assertEquals(0, hidden.listed)
        assertFalse(walked.cut)
        val read = ImportChecks.read(walked.entries)
        assertEquals(listOf("instructions/travel.instructions.md"), read.files.map { it.path })
        assertEquals(listOf(LeftOut("a/b/c/d/e/f.md", LeftOutReason.TOO_DEEP)), read.leftOut)
    }

    // Spec 22.3.6: a zipped folder's wrapper takes nothing off the depth, which counts from the pick by ImportChecks' one
    // rule, so that the walk lists, and the import names, every file one level too deep inside the wrapper too.
    @Test
    fun aWrapperFolderIsWalkedByTheImportsOneDepthRule() {
        val deepest = Node("f", listOf(Node("g.instructions.md")))
        val e = Node("e", listOf(Node("x.instructions.md"), deepest))
        val tree = Node(
            "",
            listOf(
                Node(
                    "Kestrel",
                    listOf(
                        Node("instructions", listOf(Node("travel.instructions.md", text = "---\ndescription: a\n---\nA\n"))),
                        Node("b", listOf(Node("c", listOf(Node("d", listOf(e)))))),
                    ),
                ),
            ),
        )

        val walked = PickReader.walk(tree)

        assertEquals(listOf("Kestrel/b/c/d/e/x.instructions.md", "Kestrel/instructions/travel.instructions.md"), walked.entries.map { it.path })
        assertEquals(1, e.listed)
        assertEquals(0, deepest.listed)
        val read = ImportChecks.read(walked.entries)
        assertEquals(listOf("instructions/travel.instructions.md"), read.files.map { it.path })
        assertEquals(listOf(LeftOut("Kestrel/b/c/d/e/x.instructions.md", LeftOutReason.TOO_DEEP)), read.leftOut)
    }

    // The walk lists at most its cap, and says that it stopped; a pick's name is cleaned for the screen.
    @Test
    fun theWalkStopsAtItsCapAndAPicksNameIsCleaned() {
        val tree = Node("", (1..5).map { Node("n$it.instructions.md") })

        val walked = PickReader.walk(tree, cap = 3)

        assertEquals(3, walked.entries.size)
        assertTrue(walked.cut)
        assertEquals("trips.zip", PickReader.clean("trips\u0000.zip"))
        assertEquals("trips.zip", PickReader.clean("\u202Etrips\u200B.zip\u2066"))
        assertEquals("an import", PickReader.clean(" \n "))
        assertEquals(64, PickReader.clean("x".repeat(100)).length)
    }

    // Spec 22.3.6: a pick is read to its limit plus one byte, and no further.
    @Test
    fun aPickIsReadToItsLimitAndNoFurther() {
        var reads = 0L
        val endless = object : InputStream() {
            override fun read(): Int {
                reads++
                return 7
            }
        }

        assertNull(PickReader.bounded(endless, 1_000))
        assertTrue(reads <= 1_001)
        assertArrayEquals(byteArrayOf(1, 2, 3), PickReader.bounded(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3))
    }
}
