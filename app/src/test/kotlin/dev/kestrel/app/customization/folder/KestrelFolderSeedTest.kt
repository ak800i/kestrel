package dev.kestrel.app.customization.folder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Kestrel's folder made for the owner through MediaStore (spec 22.4.1; plan 8D): every failure of MediaStore's is an
 * answer of "not made", never an exception that ends the process (fix round after Task 9, F).
 */
class KestrelFolderSeedTest {
    private class FakeMedia : SeedMedia<Int> {
        var present = false
        var failFind = false
        var failWrite = false
        var failDelete = false
        var givenName = "README.md"
        val made = mutableListOf<Int>()
        val deleted = mutableListOf<Int>()
        val published = mutableListOf<Int>()

        override fun has(folder: String, name: String): Boolean = if (failFind) throw IllegalStateException("query") else present

        override fun insert(folder: String, name: String, mime: String): Int = (made.size + 1).also { made += it }

        override fun write(item: Int, bytes: ByteArray) {
            if (failWrite) throw IOException("write")
        }

        override fun publish(item: Int) {
            published += item
        }

        override fun name(item: Int): String = givenName

        override fun delete(item: Int) {
            if (failDelete) throw IllegalStateException("delete")
            deleted += item
        }
    }

    private val media = FakeMedia()

    @Test
    fun aFolderThatHoldsKestrelsReadmeIsThereAndNothingIsMade() {
        media.present = true

        assertTrue(KestrelFolderSeed.seed(media))
        assertTrue(media.made.isEmpty())
    }

    @Test
    fun aReadmeThatMediaStoreWroteWholeMakesTheFolder() {
        assertTrue(KestrelFolderSeed.seed(media))
        assertEquals(listOf(1), media.published)
        assertTrue(media.deleted.isEmpty())
    }

    @Test
    fun aFirstQueryThatFailsMakesNothing() {
        media.failFind = true

        assertFalse(KestrelFolderSeed.seed(media))
        assertTrue(media.made.isEmpty())
    }

    @Test
    fun aWriteThatFailsDeletesTheItemAndADeleteThatFailsToo() {
        media.failWrite = true

        assertFalse(KestrelFolderSeed.seed(media))
        assertEquals(listOf(1), media.deleted)

        media.failDelete = true
        assertFalse(KestrelFolderSeed.seed(media))
    }

    // The folder was there already, so MediaStore named the new README another way: Kestrel's own item goes, and the
    // folder is there even when that deletion fails.
    @Test
    fun aRenamedReadmeIsDeletedAndTheFolderIsThere() {
        media.givenName = "README (1).md"

        assertTrue(KestrelFolderSeed.seed(media))
        assertEquals(listOf(1), media.deleted)

        media.failDelete = true
        assertTrue(KestrelFolderSeed.seed(media))
    }
}
