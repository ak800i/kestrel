package dev.kestrel.app.customization.transfer

import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.store.ApprovedFile
import dev.kestrel.customization.transfer.ZipExport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

/**
 * The share's zips in Kestrel's cache (spec 22.3.8; plan 8C): each goes when the share sheet returns, whichever screen
 * that reaches, or an hour after it was written, and a zip that an earlier process left goes at the next sweep after its hour.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ShareCacheTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val plan = ZipExport.plan(
        listOf(ApprovedFile.checked(WriteGate(), "i1", "instructions/travel.instructions.md", "A\n".encodeToByteArray(), private = false)),
    )

    private fun TestScope.cache(folder: File = temporary.newFolder(ShareCache.FOLDER)) =
        ShareCache(folder, { START + testScheduler.currentTime }, backgroundScope, StandardTestDispatcher(testScheduler))

    // The share's return deletes by the folder, not by what one screen remembered, so a recreated screen deletes it too.
    @Test
    fun aShareIsAZipOfItsFileAndGoesWhenTheShareReturns() = runTest {
        val cache = cache()
        val first = cache.write(plan, "travel")
        val second = cache.write(plan, "travel")

        assertTrue(first.name.startsWith("travel-") && first.name.endsWith(".zip"))
        val names = ZipInputStream(first.inputStream()).use { zip -> generateSequence { zip.nextEntry }.map { it.name }.toList() }
        assertEquals(listOf("instructions/travel.instructions.md"), names)

        assertEquals(2, cache.clear())

        assertFalse(first.exists())
        assertFalse(second.exists())
    }

    @Test
    fun aShareGoesAnHourAfterItWasWrittenWithoutASweep() = runTest {
        val cache = cache()
        val file = cache.write(plan, "travel")

        advanceTimeBy(ShareCache.HOUR_MILLIS - 1)
        runCurrent()
        assertTrue(file.exists())
        advanceTimeBy(1)
        runCurrent()

        assertFalse(file.exists())
    }

    // A process that ended before its hour left its zip; the next start's sweep deletes it once its hour has passed.
    @Test
    fun aZipThatAnEarlierProcessLeftIsSweptAfterItsHour() = runTest {
        val folder = temporary.newFolder(ShareCache.FOLDER)
        val left = File(folder, "old-00000000.zip").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(START)
        }
        val cache = cache(folder)
        advanceTimeBy(ShareCache.HOUR_MILLIS - 1)
        assertEquals(0, cache.sweep())
        assertTrue(left.exists())
        advanceTimeBy(1)

        assertEquals(1, cache.sweep())

        assertFalse(left.exists())
    }

    private companion object {
        const val START = 10_000_000L
    }
}
