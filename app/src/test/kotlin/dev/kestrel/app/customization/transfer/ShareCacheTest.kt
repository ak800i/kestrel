package dev.kestrel.app.customization.transfer

import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.store.ApprovedFile
import dev.kestrel.customization.transfer.ZipExport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipInputStream

/** The share's zip in Kestrel's cache (spec 22.3.8; plan 8C): written, deleted when the share returns, swept after an hour. */
class ShareCacheTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private var now = 10_000_000L
    private val cache by lazy { ShareCache(temporary.newFolder(ShareCache.FOLDER), { now }) }
    private val plan = ZipExport.plan(
        listOf(ApprovedFile.checked(WriteGate(), "i1", "instructions/travel.instructions.md", "A\n".encodeToByteArray(), private = false)),
    )

    @Test
    fun aShareIsAZipOfItsFileAndGoesWhenTheShareReturns() {
        val file = cache.write(plan, "travel")

        assertTrue(file.name.startsWith("travel-") && file.name.endsWith(".zip"))
        val names = ZipInputStream(file.inputStream()).use { zip -> generateSequence { zip.nextEntry }.map { it.name }.toList() }
        assertEquals(listOf("instructions/travel.instructions.md"), names)
        cache.delete(file)
        assertFalse(file.exists())
    }

    @Test
    fun aShareOlderThanAnHourIsSweptAndANewerOneStays() {
        val old = cache.write(plan, "old")
        now += ShareCache.HOUR_MILLIS - 1
        val newer = cache.write(plan, "newer")
        assertEquals(0, cache.sweep())
        now += 1

        assertEquals(1, cache.sweep())

        assertFalse(old.exists())
        assertTrue(newer.exists())
    }
}
