package dev.kestrel.eval.device

/**
 * A device's media store for the tests of the test photos: the owner's rows and the test folder's, which a scan adds and
 * `rm -rf` deletes. The device's date is 2026-11-23 in +01:00, so "yesterday" is 2026-11-22.
 */
class FakeMedia(adb: FakeAdb) {
    val owner = mutableListOf("Row: 0 _id=12, datetaken=1700000000000, date_added=1700000000")
    val test = mutableListOf<String>()

    /** The DATE_TAKEN that a scan gives the newest card: 13:04 of 2026-11-23 in +01:00, a minute before 13:05:30. */
    var newestTaken = 1795435440000L

    /** Whether the device has a camera folder, DCIM/Camera, before the newest card. */
    var camera = false

    /** The rows of newest cards that earlier runs left in the camera's folder, and whether their files are there too. */
    val leftovers = mutableListOf<String>()
    var leftoverFiles = false

    init {
        adb.on("^date \\+%z$") { "+0100" }
        adb.on("^date \\+%Y-%m-%d$") { "2026-11-23" }
        adb.on("^content query --uri content://media/external/images/media --projection _id:datetaken:date_added$") {
            (owner + leftovers + test).joinToString("\n").ifEmpty { "No result found." }
        }
        adb.on("^content query .* --where ") { test.joinToString("\n").ifEmpty { "No result found." } }
        // Noon of 2026-11-22 in +01:00 is 1795345200000 ms.
        adb.on("^content call --uri content://media/ --method scan_file --arg (\\S+)$") {
            val taken = if (it.groupValues[1].contains("/kestrel_test_newest_")) newestTaken else 1795345200000L
            test.add("Row: ${test.size} _id=${100 + test.size}, datetaken=$taken, date_added=1795345300")
            ""
        }
        adb.on("^if \\[ -d (\\S+) \\]; then echo present; else echo missing; fi$") {
            if (camera && it.groupValues[1].endsWith("/DCIM/Camera")) "present" else "missing"
        }
        adb.on("^rm -rf ") { test.clear(); "" }
        // The newest card is the only test row, so deleting its file deletes every test row.
        adb.on("^rm -f \\S+/kestrel_test_newest_\\d{8}_\\d{6}\\.jpg$") { test.clear(); "" }
        adb.on("^rmdir ") { "" }
        val leftover = Regex.escape("${TestPhotos.CAMERA}/kestrel_test_newest_*.jpg")
        adb.on("^rm -f $leftover$") { leftoverFiles = false; "" }
        adb.on("^content query .* --where .*GLOB.*$leftover") { leftovers.joinToString("\n").ifEmpty { "No result found." } }
        adb.on("^content delete .* --where .*GLOB.*$leftover") { leftovers.clear(); "" }
    }
}
