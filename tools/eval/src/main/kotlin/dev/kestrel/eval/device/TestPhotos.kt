package dev.kestrel.eval.device

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Test photos in `Pictures/KestrelTest` on a test device (design D5 of sub-project 6; the port of scripts\lib\Photos.ps1):
 * [add] puts cards dated at noon of a day there and has Android index them, and [remove] deletes the folder again;
 * photo-latest's one card goes where the device's gallery shows it first ([newestCard], [addNewest], [removeNewest]), and the
 * cards that earlier runs left in the camera's folder go before it ([removeLeftoverNewest]). They
 * read only counts of the device's images, never a file name of the owner's or an image.
 */
class TestPhotos(private val device: Device, private val work: Path) {
    /** The number of images that the device's media store holds. */
    fun imageCount(): Int = rows("").size

    /**
     * Puts [count] cards for noon of [day] ("today" or "yesterday", on the device's clock) into the folder and indexes
     * them. It refuses when the device already has an image of that day, which a task would share too, and it removes
     * what it copied when Android does not date every card on that day. Each change on the device (the folder, and each
     * card's copy, date and index) runs inside [change], through which the caller can refuse it once its restore runs.
     */
    fun add(day: String, count: Int, change: (() -> Unit) -> Unit = { it() }) {
        require(count in 1..10) { "A test may add 1 to 10 photos." }
        val offset = PhotoCard.exifOffset(device.read("date +%z").joinToString("").trim())
        val today = LocalDate.parse(device.read("date +%Y-%m-%d").joinToString("").trim())
        val date = when (day) {
            "today" -> today
            "yesterday" -> today.minusDays(1)
            else -> throw IllegalArgumentException("The day must be today or yesterday, not '$day'.")
        }
        val start = date.atStartOfDay().toInstant(ZoneOffset.of(offset)).toEpochMilli()
        val end = date.plusDays(1).atStartOfDay().toInstant(ZoneOffset.of(offset)).toEpochMilli()
        if (rows("").any { row -> row.time()?.let { it in start until end } == true }) {
            throw IllegalStateException("The device already has photos of $date; the test would share them too.")
        }
        val before = imageCount()
        val taken = date.atTime(12, 0)
        try {
            change { device.idempotent("mkdir -p $FOLDER") }
            Files.createDirectories(work)
            for (number in 1..count) {
                val local = work.resolve("kestrel_test_$number.jpg")
                Files.write(local, PhotoCard.jpeg(number, taken, offset))
                val remote = "$FOLDER/kestrel_test_$number.jpg"
                change {
                    device.push(local, remote)
                    device.idempotent("touch -m -d '${taken.format(TOUCH)}' $remote")
                    device.idempotent("content call --uri content://media/ --method scan_file --arg $remote")
                }
            }
            val test = rows(" --where $WHERE")
            val dated = test.count { it.taken != null && it.taken in start until end }
            if (test.size != count || dated != count) {
                throw IllegalStateException("Android indexed ${test.size} of the $count test photos and dated $dated of them on $date.")
            }
        } catch (e: Exception) {
            // A failed removal must not hide why the copy stopped, such as the caller's refusal after Ctrl+C.
            try {
                remove(before)
            } catch (cleanup: Exception) {
                e.addSuppressed(cleanup)
            }
            throw e
        }
    }

    /**
     * photo-latest's card for [folder] (plan 6B): taken a minute ago on the device's clock, named by the second that it is
     * made at, as a camera names each photo anew, and whether its copy will make [folder], which is missing. It changes
     * nothing on the device.
     */
    fun newestCard(folder: String): NewestCard {
        val now = LocalDateTime.parse(device.read("date +%Y-%m-%dT%H:%M:%S").joinToString("").trim())
        val made = device.read("if [ -d $folder ]; then echo present; else echo missing; fi").joinToString("").trim() != "present"
        return NewestCard(now.minusMinutes(1).withSecond(0), folder, "kestrel_test_newest_${now.format(STAMP)}.jpg", made)
    }

    /**
     * Puts [card] into its folder and indexes it, so that it is the newest image. It shares nothing, so it has no refusal
     * of a day that holds the owner's photos; it removes what it copied when Android does not index the card or dates it
     * at another minute than its own, which a viewer would show. Each change runs inside [change]. The card leaves with
     * [removeNewest], which deletes only the card, and its folder only when the card's copy made it, because the folder
     * may be the camera's, which holds the owner's photos.
     */
    fun addNewest(card: NewestCard, change: (() -> Unit) -> Unit = { it() }) {
        val offset = PhotoCard.exifOffset(device.read("date +%z").joinToString("").trim())
        val taken = card.taken
        val before = imageCount()
        try {
            change { device.idempotent("mkdir -p ${card.folder}") }
            Files.createDirectories(work)
            val local = work.resolve(card.name)
            Files.write(local, PhotoCard.jpeg(1, taken, offset))
            change {
                device.push(local, card.path)
                device.idempotent("touch -m -d '${taken.format(TOUCH)}' ${card.path}")
                device.idempotent("content call --uri content://media/ --method scan_file --arg ${card.path}")
            }
            val test = rows(" --where ${card.where}")
            if (test.size != 1) throw IllegalStateException("Android indexed ${test.size} of the 1 test photo.")
            // A viewer shows the time that Android gave the card, which must be the card's, to the minute.
            val time = test.single().time()
            val wanted = taken.toInstant(ZoneOffset.of(offset)).toEpochMilli()
            if (time == null || Math.floorDiv(time, MINUTE) != wanted / MINUTE) {
                val given = time?.let { Instant.ofEpochMilli(it).atOffset(ZoneOffset.of(offset)).toLocalDateTime() }
                throw IllegalStateException("Android dated the test photo ${given ?: "nowhere"} instead of $taken.")
            }
        } catch (e: Exception) {
            try {
                removeNewest(card, before)
            } catch (cleanup: Exception) {
                e.addSuppressed(cleanup)
            }
            throw e
        }
    }

    /** Deletes [card] and its row, and its folder when the card made it; returns whether the device has [before] images again. */
    fun removeNewest(card: NewestCard, before: Int): Boolean {
        device.idempotent("rm -f ${card.path}")
        if (rows(" --where ${card.where}").isNotEmpty()) device.idempotent("content delete --uri $IMAGES --where ${card.where}")
        // rmdir deletes only an empty folder, so a photo that came there meanwhile stays.
        if (card.makesFolder) device.idempotent("rmdir ${card.folder}")
        return rows(" --where ${card.where}").isEmpty() && imageCount() == before
    }

    /**
     * Deletes the newest cards that earlier runs left in the camera's folder, which a run that ended before its restore
     * leaves, and their rows: only files that [newestCard] names, never another photo there. It fails when a row is left.
     */
    fun removeLeftoverNewest() {
        device.idempotent("rm -f $CAMERA/$LEFTOVER")
        if (rows(" --where $WHERE_LEFTOVER").isEmpty()) return
        device.idempotent("content delete --uri $IMAGES --where $WHERE_LEFTOVER")
        check(rows(" --where $WHERE_LEFTOVER").isEmpty()) { "Android still lists a test photo that an earlier run left in $CAMERA." }
    }

    /** Deletes the folder, which deletes its rows, deletes any row that is left, and returns whether the device has [before] images again. */
    fun remove(before: Int): Boolean {
        device.idempotent("rm -rf $FOLDER")
        if (rows(" --where $WHERE").isNotEmpty()) device.idempotent("content delete --uri $IMAGES --where $WHERE")
        return rows(" --where $WHERE").isEmpty() && imageCount() == before
    }

    private fun rows(filter: String): List<Row> =
        device.read("content query --uri $IMAGES --projection _id:datetaken:date_added$filter").filter { ROW.containsMatchIn(it) }.map { line ->
            fun value(name: String) = Regex("\\b$name=(-?\\d+)").find(line)?.groupValues?.get(1)?.toLong()
            Row(value("datetaken"), value("date_added"))
        }

    /** A row's date: DATE_TAKEN in milliseconds, or DATE_ADDED in seconds when it has none, as find_media counts them. */
    private data class Row(val taken: Long?, val added: Long?) {
        fun time(): Long? = taken?.takeIf { it != 0L } ?: added?.let { it * 1000 }
    }

    companion object {
        const val FOLDER = "/storage/emulated/0/Pictures/KestrelTest"

        /** The camera's folder, which Google Photos shows in its Photos tab while its backup is off (photo-latest). */
        const val CAMERA = "/storage/emulated/0/DCIM/Camera"
        const val IMAGES = "content://media/external/images/media"

        /** The where clause of the folder's rows, quoted for the device's shell. */
        const val WHERE = "'_data LIKE '\\''$FOLDER/%'\\'''"

        /** The where clause of the row of the file [path], quoted for the device's shell. */
        fun whereFile(path: String): String = "'_data='\\''$path'\\'''"

        // The names that newestCard gives, as a glob of the shell and of SQLite, and the where clause of their rows in the
        // camera's folder; SQLite's GLOB takes the name's underscores as they are, which LIKE would take for any character.
        private const val LEFTOVER = "kestrel_test_newest_*.jpg"
        private const val WHERE_LEFTOVER = "'_data GLOB '\\''$CAMERA/$LEFTOVER'\\'''"
        private val TOUCH = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
        private val ROW = Regex("^Row: \\d+ ")
        private const val MINUTE = 60_000L
    }
}

/**
 * photo-latest's card: when it was [taken], the [folder] that holds it on the device, its file's [name], and whether its
 * copy [makesFolder], because the folder was missing before it.
 */
data class NewestCard(val taken: LocalDateTime, val folder: String, val name: String, val makesFolder: Boolean) {
    val path: String get() = "$folder/$name"

    /** The where clause of the card's row, quoted for the device's shell. */
    val where: String get() = TestPhotos.whereFile(path)
}
