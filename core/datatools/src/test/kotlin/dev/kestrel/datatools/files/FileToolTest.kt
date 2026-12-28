package dev.kestrel.datatools.files

import dev.kestrel.agent.port.ApkLookup
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.FileItem
import dev.kestrel.agent.port.FileLookup
import dev.kestrel.agent.port.FileSort
import dev.kestrel.agent.port.FileType
import dev.kestrel.agent.port.InstalledApp
import dev.kestrel.agent.port.IntentSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** The file tools on a folder of the computer that stands for the phone's shared storage (D56). */
class FileToolTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val now = ZonedDateTime.of(2026, 12, 28, 18, 0, 0, 0, ZoneId.of("Europe/Belgrade"))
    private val storage: File by lazy { temporary.newFolder("storage") }
    private var own: List<String> = emptyList()

    // Runs whenever a place in an app's media folder is judged.
    private var onMediaFolder: () -> Unit = {}
    private var installer = true

    // Reads a file whose text is "app|package|version|code" as an APK, and any other as damaged.
    private val apks = object : ApkReader {
        val installed = mutableMapOf<String, InstalledApp>()

        override fun read(file: File): ApkFacts? = file.readText().split('|').takeIf { it.size == 4 }?.let { (app, name, version, code) -> ApkFacts(app, name, version, code.toLong()) }

        override fun installed(packageName: String): InstalledApp? = installed[packageName]
    }
    private val tool = tool(TimeSource.Monotonic)

    private fun tool(time: TimeSource) = FileTool({ FilePlaces(storage, own) { app -> (app == "com.bank.app").also { onMediaFolder() } } }, { now }, FileOffer({ "content://files/${it.name}" }, mapOf("pdf" to "application/pdf")::get), apks, { installer }, time)

    private fun file(path: String, text: String = "x", minutesAgo: Long = 0): File = File(storage, path).apply {
        parentFile!!.mkdirs()
        writeText(text)
        setLastModified(now.minusMinutes(minutesAgo).toInstant().toEpochMilli())
    }

    private fun list(folder: String? = null, name: String? = null, type: FileType? = null, sort: FileSort = FileSort.NEWEST, page: Int = 1): DataResult =
        runBlocking { tool.list(folder, name, type, sort, page) }

    private fun names(result: DataResult): List<String> = (result as DataResult.Ok).lines.map { line -> line.fields.first { it.name == "name" }.value }

    private fun failure(result: DataResult): String = (result as DataResult.Failed).reason

    // The owner's example: the latest APK of the Downloads folder comes first, with its date and its size.
    @Test
    fun theNewestApkOfDownloadComesFirst() {
        file("Download/shopping-2.2.apk", minutesAgo = 60 * 24)
        file("Download/shopping-2.3.apk", "y".repeat(1_200), minutesAgo = 238)
        file("Download/newer.pdf", minutesAgo = 1)
        file("Download/older/hidden-below.apk")

        val result = list("Download", type = FileType.APKS) as DataResult.Ok

        assertEquals(listOf("shopping-2.3.apk", "shopping-2.2.apk"), names(result))
        assertEquals(listOf("f1 · APK · changed today 14:02 · 1 KB", "f2 · APK · changed yesterday 18:00 · 1 B"), result.lines.map { it.fixed })
        assertEquals(DOWNLOADS, result.footer)
    }

    @Test
    fun aFolderListsItsOwnEntriesInTheOrderAskedForAndASearchGoesBelowIt() {
        file("Documents/Bills/Struja račun.pdf", "abc", minutesAgo = 3)
        file("Documents/report.txt", "abcdef", minutesAgo = 2)
        file("Documents/Album.jpg", "a", minutesAgo = 1)

        assertEquals(setOf("Bills", "report.txt", "Album.jpg"), names(list("Documents")).toSet())
        assertEquals(listOf("Album.jpg", "Bills", "report.txt"), names(list("/Documents/", sort = FileSort.NAME)))
        assertEquals("report.txt", names(list("/sdcard/Documents", sort = FileSort.LARGEST)).first())
        assertEquals(listOf("Bills"), names(list("Documents", type = FileType.FOLDERS)))
        assertEquals(listOf("Album.jpg"), names(list("Documents", type = FileType.IMAGES)))
        val found = list(name = "racun struja") as DataResult.Ok
        assertEquals(listOf("Struja račun.pdf"), names(found))
        assertEquals("Documents/Bills", found.lines.single().fields.single { it.name == "in" }.value)
    }

    @Test
    fun aNumberNamesTheSameEntryInEveryListingAndAsAFolder() {
        file("Documents/Bills/a.pdf")
        val folder = (list("Documents") as DataResult.Ok).lines.single().fixed.substringBefore(' ')

        assertEquals(listOf("a.pdf"), names(list(folder)))
        assertEquals(folder, (list("Documents", name = "bills") as DataResult.Ok).lines.first().fixed.substringBefore(' '))
        assertEquals("that is a file and no folder", failure(list("f2")))
        tool.forget()
        assertEquals(FileTool.NO_FOLDER, failure(list(folder)))
    }

    @Test
    fun aLongFolderIsReadInPages() {
        for (number in 1..120) file("Download/%03d.txt".format(number), minutesAgo = number.toLong())

        val second = list("Download", page = 2) as DataResult.Ok

        assertEquals((51..100).map { "%03d.txt".format(it) }, names(second))
        assertEquals("$DOWNLOADS Page 2 of 3, 120 entries in all; page 3 goes on.", second.footer)
        assertEquals("$DOWNLOADS Page 3 of 3, 120 entries in all.", (list("Download", page = 3) as DataResult.Ok).footer)
        assertEquals("the list has only 3 pages", failure(list("Download", page = 4)))
    }

    @Test
    fun anEmptyAndAMissingFolderAreToldApart() {
        File(storage, "Empty").mkdirs()

        assertEquals(DataResult.Ok(emptyList()), list("Empty"))
        assertEquals(FileTool.NO_FOLDER, failure(list("Downloads")))
    }

    // Each place that the file tools stay out of, for a listing of it and for one that passes it.
    @Test
    fun theClosedPlacesAnswerSoAndASearchPassesOverThem() {
        own = listOf("Notes/Kestrel rules")
        val closed = listOf("Documents/Kestrel", "Notes/Kestrel rules", "Android/data/com.a", "Android/obb/com.a", "Android/media/com.bank.app")
        for (folder in closed) file("$folder/secret.txt")
        file("Android/media/com.chat.app/secret.txt")
        file("Documents/Kestrel notes/secret.txt")
        File(temporary.root, "outside").mkdirs()

        for (folder in closed + "documents/KESTREL" + "Download/../Documents/Kestrel" + "../outside") {
            assertEquals(folder, FileTool.CLOSED, failure(list(folder)))
        }
        val found = list(name = "secret") as DataResult.Ok
        assertEquals(setOf("Android/media/com.chat.app", "Documents/Kestrel notes"), found.lines.map { line -> line.fields.single { it.name == "in" }.value }.toSet())
        assertEquals("Kestrel left out 5 entries that are hidden or closed to its file tools.", found.footer)
    }

    @Test
    fun aLinkThatLeadsOutIsNeitherListedNorFollowed() {
        val outside = temporary.newFolder("outside").also { File(it, "secret.txt").writeText("x") }
        file("Download/a.txt")
        try {
            Files.createSymbolicLink(File(storage, "Download/link").toPath(), outside.toPath())
        } catch (e: FileSystemException) {
            assumeNoException("This computer lets no test make a link", e)
        }

        assertEquals(listOf("a.txt"), names(list("Download")))
        assertEquals(emptyList<String>(), names(list(name = "secret")))
        assertEquals(FileTool.CLOSED, failure(list("Download/link")))
    }

    @Test
    fun hiddenFilesAreLeftOutAndCounted() {
        file("Download/.nomedia")
        file("Download/.thumbnails/a.jpg")
        file("Download/a.jpg")

        val result = list("Download", name = "a") as DataResult.Ok

        assertEquals(listOf("a.jpg"), names(result))
        assertEquals("$DOWNLOADS Kestrel left out 2 entries that are hidden or closed to its file tools.", result.footer)
    }

    @Test
    fun aSearchThatTakesTooLongSaysThatItIsNotComplete() {
        for (number in 1..9) file("Download/$number.txt")
        // Each entry that the search passes takes a second: the folder, then its files.
        val result = runBlocking { tool(Clock { 1.seconds }).list(null, "txt", null, FileSort.NEWEST, 1) } as DataResult.Ok

        assertEquals(4, names(result).size)
        assertTrue(result.footer!!.startsWith("$DOWNLOADS The list is not complete: Kestrel stopped after 5 s or 20,000 entries."))
    }

    @Test
    fun aCancelledSearchStops() {
        for (number in 1..50) file("Download/$number.txt")
        var read = 0
        lateinit var searching: Deferred<DataResult>
        val stopping = Clock { 0.seconds.also { if (++read == 3) searching.cancel() } }
        assertThrows(CancellationException::class.java) {
            runBlocking {
                searching = async { tool(stopping).list(null, "txt", null, FileSort.NEWEST, 1) }
                searching.await()
            }
        }
        assertEquals(3, read)
    }

    /** A clock on which [step] passes between two readings. */
    private class Clock(private val step: () -> Duration) : TimeSource {
        override fun markNow() = object : TimeMark {
            private var passed = 0.seconds

            override fun elapsedNow() = passed.also { passed += step() }
        }
    }

    private fun item(number: String): FileItem = (runBlocking { tool.find(number) } as FileLookup.Found).item

    private fun missing(number: String): String = (runBlocking { tool.find(number) } as FileLookup.Failed).reason

    private fun read(number: String): DataResult = runBlocking { tool.read(item(number)) }

    // The content decides what is read, not the name.
    @Test
    fun aTextIsReadByItsContentAndAnythingElseSaysWhatItIs() {
        file("a/1 notes", "Kestrels hover.")
        file("a/2 bill.txt", "%PDF-1.7")
        file("a/3 app.apk", "PK\u0000")
        file("a/4 empty.txt", "")
        file("a/5 id_rsa", "-----BEGIN RSA PRIVATE KEY-----")
        File(storage, "a/6 folder").mkdirs()
        File(storage, "a/7 old.txt").writeBytes(byteArrayOf(0x8A.toByte(), 'a'.code.toByte()))
        list("a", sort = FileSort.NAME)

        assertEquals(DataResult.Text(DataLine("f1", listOf(DataField("name", "1 notes"))), "Kestrels hover."), read("f1"))
        assertEquals("f2 is a document (8 B); read_file reads only plain text. Open it with open_file and read the screen", failure(read("f2")))
        assertEquals("f3 is an APK (3 B); read_file reads only plain text. Open it with install_apk", failure(read("f3")))
        assertEquals(DataResult.Ok(listOf(DataLine("f4 is empty", listOf(DataField("name", "4 empty.txt"))))), read("f4"))
        assertEquals("the file holds a private key, which Kestrel gives to no AI provider", failure(read("f5")))
        assertEquals(FileTool.IS_FOLDER, failure(read("f6")))
        assertEquals("Ša" to FileTool.GUESSED, (read("f7") as DataResult.Text).let { it.text to it.note })
    }

    // The owner says "Downloads", and a live run's audit took Android's "Download" for another folder.
    @Test
    fun theDownloadsFolderIsFoundByTheNameThatPeopleGiveItAndEveryListingOfItSaysSo() {
        file("Download/Bills/a.txt")
        for (folder in listOf("Download", "Downloads", "downloads/Bills", "/sdcard/Downloads", null)) assertEquals(folder, DOWNLOADS, (list(folder) as DataResult.Ok).footer)
        assertEquals("Download/Bills", (target(item("f2"), "Downloads/Bills", "b") as? FileLookup.Found)?.item?.folder)
        file("Music/song.mp3")
        assertEquals(null, (list("Music") as DataResult.Ok).footer)
        // A folder of that very name is itself.
        file("Downloads/own.txt")
        assertEquals(listOf("own.txt"), names(list("Downloads")))
    }

    @Test
    fun aNumberNamesTheFileThatWasListedOrFails() {
        val file = file("a/b.txt", "one")
        list("a")
        assertEquals("a/b.txt" to 3L, item("f1").let { it.path to it.size })
        // Another size with the same time, as of a download that goes on, and another time with the same size.
        file("a/b.txt", "three")
        assertEquals("This file changed since it was listed. List the folder again.", missing("f1"))
        list("a")
        assertEquals(5L, item("f1").size)
        file("a/b.txt", "other", minutesAgo = 1)
        assertEquals(FileTool.CHANGED, missing("f1"))
        file.delete()
        file.mkdirs()
        assertEquals(FileTool.CHANGED, missing("f1"))

        file.delete()
        assertEquals("f1 is no longer there; list the folder again", missing("f1"))
        assertEquals("list_files gave no f2 in this task", missing("f2"))
        file("a/b.txt", "other", minutesAgo = 1)
        own = listOf("a")
        assertEquals(FileTool.CLOSED, missing("f1"))
    }

    @Test
    fun aFolderKeepsItsNumberWhileItsFilesChangeAndLosesItToAFile() {
        val folder = File(storage, "a/Bills").apply { mkdirs() }
        file("a/note.txt")
        list("a", sort = FileSort.NAME)
        file("a/Bills/new.pdf")
        folder.setLastModified(now.minusDays(1).toInstant().toEpochMilli())

        assertEquals("a/Bills", item("f1").path)
        assertEquals(listOf("new.pdf"), names(list("f1")))
        folder.deleteRecursively()
        file("a/Bills")
        assertEquals(FileTool.CHANGED, failure(list("f1")))
        assertEquals(FileTool.CHANGED, refused("f2", "f1"))
    }

    // An unfinished download has another size than when it was listed, so its installer never opens.
    @Test
    fun anApkThatStillGrowsIsNotInstalled() {
        val apk = file("Download/app.apk", "Shopping|com.example.shopping|2.3|2")
        list("Download", type = FileType.APKS)
        assertTrue(runBlocking { tool.apk(item("f1")) } is ApkLookup.Found)

        apk.appendText("3")
        assertEquals(FileTool.CHANGED, missing("f1"))
    }

    // The place that the file goes to is looked at twice, and another app writes there between the two.
    @Test
    fun aFileThatAppearsRightBeforeTheMoveIsNotReplaced() {
        file("Download/a.txt", "mine")
        File(storage, "Android/media/com.chat").mkdirs()
        list("Download")
        val from = item("f1")
        val target = (target(from, "Android/media/com.chat") as FileLookup.Found).item
        var looks = 0
        onMediaFolder = { if (++looks == 2) file("Android/media/com.chat/a.txt", "theirs") }

        assertEquals("${FileTool.TAKEN}; nothing was moved", failure(runBlocking { tool.move(from, target) }))
        assertEquals(listOf("mine", "theirs"), listOf("Download/a.txt", "Android/media/com.chat/a.txt").map { File(storage, it).readText() })
    }

    private fun target(item: FileItem, folder: String? = null, name: String? = null): FileLookup = runBlocking { tool.target(item, folder, name) }

    private fun move(number: String, folder: String? = null, name: String? = null): DataResult = item(number).let { from ->
        runBlocking { tool.move(from, (target(from, folder, name) as FileLookup.Found).item) }
    }

    private fun refused(number: String, folder: String? = null, name: String? = null): String = (target(item(number), folder, name) as FileLookup.Failed).reason

    @Test
    fun aMoveAndARenameKeepTheFileAndItsNumber() {
        file("Download/report.pdf", "content")
        File(storage, "Documents/Bills").mkdirs()
        list("Download")

        assertEquals(DataResult.Ok(listOf(DataLine("moved f1", listOf(DataField("name", "report.pdf"), DataField("in", "Documents/Bills"))))), move("f1", "Documents/Bills"))
        assertEquals("content", File(storage, "Documents/Bills/report.pdf").readText())
        move("f1", "/", "bill.pdf")
        assertEquals("bill.pdf", item("f1").path)
        move("f1", name = "Bill.pdf")
        assertEquals(listOf("Bill.pdf"), storage.list()!!.filter { it.endsWith("pdf") })
        assertEquals("Bill.pdf", item("f1").path)
    }

    @Test
    fun aMovedFoldersFilesKeepTheirNumbers() {
        file("Download/Trip/a.jpg", "a")
        File(storage, "Pictures").mkdirs()
        list("Download/Trip")
        list("Download")

        move("f2", "Pictures")

        assertEquals("Pictures/Trip/a.jpg", item("f1").path)
    }

    @Test
    fun aMoveNeverReplacesAFileAndNeverLeavesTheOpenPlaces() {
        file("Download/a.txt", "a")
        file("Documents/a.txt", "other")
        file("Documents/Kestrel/rules.md")
        File(storage, "Download/Trip/Deep").mkdirs()
        list("Download", sort = FileSort.NAME)
        list(null, sort = FileSort.NAME)

        assertEquals(FileTool.TAKEN, refused("f1", "Documents"))
        assertEquals(FileTool.CLOSED, refused("f1", "Documents/Kestrel"))
        assertEquals(FileTool.CLOSED, refused("f1", "../"))
        assertEquals(FileTool.CLOSED, refused("f2", "Documents", "kestrel"))
        assertEquals(FileTool.NO_FOLDER, refused("f1", "Bills"))
        assertEquals("the place to move to is a file and no folder", refused("f1", "Documents/a.txt"))
        assertEquals("a folder cannot go into itself", refused("f2", "Download/Trip/Deep"))
        assertEquals("it is already there under that name", refused("f1", "Download"))
        for (name in listOf("..", "a/b", "a\nb", "x".repeat(256))) assertEquals(name, "that is no name for a file", refused("f1", name = name))
        assertEquals("f3", (list(null, sort = FileSort.NAME) as DataResult.Ok).lines.first { it.fields.first().value == "Documents" }.fixed.substringBefore(' '))
        assertEquals("this folder stays where it is: Android's or Kestrel's own files are in it", refused("f3", "Download"))
        assertEquals("other", File(storage, "Documents/a.txt").readText())
    }

    // The owner agreed to this file at this place, so a change since then stops the step.
    @Test
    fun aFileThatChangedAfterTheYesIsNeitherMovedNorDeleted() {
        file("Download/a.txt", "one")
        File(storage, "Documents").mkdirs()
        list("Download")
        val agreed = item("f1")
        val target = (target(agreed, "Documents") as FileLookup.Found).item

        file("Documents/a.txt", "taken")
        assertEquals("${FileTool.TAKEN}; nothing was moved", failure(runBlocking { tool.move(agreed, target) }))
        file("Download/a.txt", "longer")
        val changed = "f1 changed or went meanwhile; nothing was done. List the folder again"
        assertEquals(changed, failure(runBlocking { tool.move(agreed, target) }))
        assertEquals(changed, failure(runBlocking { tool.delete(agreed) }))
        File(storage, "Download/a.txt").delete()
        assertEquals(changed, failure(runBlocking { tool.delete(agreed) }))
        assertEquals("taken", File(storage, "Documents/a.txt").readText())
    }

    @Test
    fun onlyAFileOrAnEmptyFolderIsDeletedAndItsNumberNamesNothingLater() {
        file("Download/a.txt")
        file("Download/Full/.hidden")
        File(storage, "Download/Old").mkdirs()
        list("Download", sort = FileSort.NAME)

        assertEquals(FileTool.FULL, runBlocking { tool.undeletable(item("f2")) })
        assertEquals(FileTool.FULL, failure(runBlocking { tool.delete(item("f2")) }))
        for (number in listOf("f1", "f3")) {
            assertNull(runBlocking { tool.undeletable(item(number)) })
            assertTrue(runBlocking { tool.delete(item(number)) } is DataResult.Ok)
        }
        assertEquals(listOf("Full"), File(storage, "Download").list()!!.toList())
        file("Download/a.txt", "another")
        assertEquals("list_files gave no f1 in this task", missing("f1"))
        assertEquals("f4", (list("Download", name = "a.txt") as DataResult.Ok).lines.single().fixed.substringBefore(' '))
    }

    // The app that opens the file may read that file and no other.
    @Test
    fun aFileIsOfferedAloneWithItsTypeAndAnApkOnlyToTheInstaller() {
        for (name in listOf("1.PDF", "2.xyz", "3.apk")) file("a/$name")
        File(storage, "a/4").mkdirs()
        list("a", sort = FileSort.NAME)
        fun open(number: String) = runBlocking { tool.open(item(number)) }

        for ((number, name, type) in listOf(Triple("f1", "1.PDF", "application/pdf"), Triple("f2", "2.xyz", FileOffer.UNKNOWN))) {
            val address = "content://files/$name"
            assertEquals(IntentSpec("android.intent.action.VIEW", address, type = type, readable = listOf(address), ownFile = true), (open(number) as DataResult.Opens).intent)
        }
        assertEquals("f3 is an APK; use install_apk", failure(open("f3")))
        assertEquals(FileTool.IS_FOLDER, failure(open("f4")))
    }

    @Test
    fun anApkIsReadFromItsFileAndOnlyWhenKestrelMayOpenTheInstaller() {
        file("a/1.apk", "Shopping|com.example.shopping|2.3|23")
        file("a/2.apk", "damaged")
        file("a/3.apks", "Shopping|com.example.shopping|2.3|23")
        list("a", sort = FileSort.NAME)
        fun apk(number: String) = runBlocking { tool.apk(item(number)) }
        apks.installed["com.example.shopping"] = InstalledApp("2.2", 22, 1)

        val found = (apk("f1") as ApkLookup.Found).apk
        assertEquals(listOf("Shopping", "com.example.shopping", "2.3", 23L, InstalledApp("2.2", 22, 1)), listOf(found.app, found.packageName, found.version, found.code, found.installed))
        assertEquals(IntentSpec("android.intent.action.VIEW", "content://files/1.apk", type = FileOffer.APK, readable = listOf("content://files/1.apk"), ownFile = true), found.installer)
        for (number in listOf("f2", "f3")) {
            assertEquals(ApkLookup.Failed("$number is no file that Kestrel can read as an APK, such as a split package or a damaged file"), apk(number))
        }

        installer = false
        for (number in listOf("f1", "f2")) {
            assertEquals(ApkLookup.Failed("Kestrel may not open Android's installer; the owner can allow it in Kestrel's settings under All files access"), apk(number))
        }
    }

    // A folder that holds Kestrel's or Android's own stays where it is.
    @Test
    fun aFolderAroundAClosedPlaceIsFixed() {
        val places = FilePlaces(storage, listOf("Notes/Kestrel")) { false }

        for (path in listOf("Documents", "Notes", "Android", "Android/media", "Android/media/com.chat.app")) assertTrue(path, places.fixed(path))
        for (path in listOf("Download", "Documents/Bills", "Android/media/com.chat.app/Media")) assertTrue(path, !places.fixed(path))
    }

    @Test
    fun aFolderThatCannotBeReadSaysSo() {
        val listing = FileListing(FilePlaces(storage, emptyList()) { false }, null, null, TimeSource.Monotonic)

        assertThrows(IOException::class.java) { runBlocking { listing.read(File(storage, "gone"), FileSort.NAME) } }
    }

    private companion object {
        const val DOWNLOADS = "\"Download\" is the phone's Downloads folder."
    }
}
