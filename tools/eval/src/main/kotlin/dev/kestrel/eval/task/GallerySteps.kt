package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.device.TestPhotos
import dev.kestrel.eval.hook.HookAnswer
import java.time.format.DateTimeFormatter
import kotlin.time.Duration.Companion.seconds

/** The galleries whose viewer photo-latest accepts: Samsung Gallery, the A71's own, and Google Photos, kestrel-api37's. */
object Gallery {
    const val SAMSUNG = "com.sec.android.gallery3d"
    const val PHOTOS = "com.google.android.apps.photos"
    val PACKAGES = listOf(SAMSUNG, PHOTOS)

    /** The key of [RunScope.notes] that holds the test photo's time, as `h:mm` and `H:mm`. */
    const val TIMES = "photo-times"

    /** The key of [RunScope.notes] that holds the test photo's path on the device. */
    const val CARD = "photo-card"

    /** The gallery that the device uses: the first of [PACKAGES] that is installed and enabled, or null for none. */
    fun of(scope: RunScope): String? = PACKAGES.firstOrNull { Installed.enabled(scope, it) }

    /**
     * The galleries that list photos from an index of their own, which follows Android's media store a few seconds late:
     * Google Photos (live run of 17 December 2026 on kestrel-api37: started fresh, it listed the card of the run before,
     * which that run's restore had deleted, and not yet the run's own). Samsung Gallery reads the media store itself.
     */
    val OWN_INDEX = setOf(PHOTOS)

    /** Where photo-latest's card goes: [In] a folder, or [Nowhere], for the reason [Nowhere.why]. */
    sealed interface CardFolder {
        data class In(val path: String) : CardFolder

        data class Nowhere(val why: String) : CardFolder
    }

    /**
     * The folder where [gallery] shows a new photo first on the run's device, or why none serves. Samsung Gallery shows
     * every folder in its Pictures tab, so it gets the test folder. Google Photos, with the owner's account and its backup
     * off, shows in its Photos tab only the camera's folder (live run of 17 December 2026 on kestrel-api37: the test
     * folder only under Collections, and a photo of 2020 first), so it gets the camera's folder, but only on a test AVD and
     * only once Google Photos itself says that its backup is off ([backupOff]): with its backup on, the card would reach
     * the owner's account, and a phone's backup may be on.
     */
    fun newestFolder(scope: RunScope, gallery: String): CardFolder = when {
        gallery == SAMSUNG -> CardFolder.In(TestPhotos.FOLDER)
        scope.device.kind != DeviceKind.EMULATOR -> CardFolder.Nowhere(PHONE_BACKUP)
        !backupOff(scope) -> CardFolder.Nowhere(BACKUP_NOT_OFF)
        else -> CardFolder.In(TestPhotos.CAMERA)
    }

    const val PHONE_BACKUP = "Google Photos shows a new photo first only from the camera's folder, whose backup could take the test photo into the owner's account"
    const val BACKUP_NOT_OFF = "Google Photos does not say that its backup is off, so a test photo in the camera's folder could reach the owner's account"

    // Google Photos' account button, whose description says "Backup is off." while its backup is off (Google Photos 7.67 on
    // kestrel-api37, 17 December 2026); Android has no other reading of it for the shell: its backup status provider
    // answers only its partner apps, and its settings are its own.
    private const val ACCOUNT_BUTTON = "selected_account_disc"
    private const val BACKUP_IS_OFF = "Backup is off"
    private const val BACKUP_READS = 10
    private val BACKUP_PAUSE = 2.seconds

    /**
     * Whether Google Photos says that its backup is off: started from its launcher, its account button's description says so
     * within [BACKUP_READS] reads; it is left behind the home screen. Kestrel's answer holds only a count, never the
     * button's words, which name the owner's account.
     */
    private fun backupOff(scope: RunScope): Boolean {
        val main = Installed.launcher(scope, PHOTOS) ?: return false
        scope.restores.change("$PHOTOS opened", "Close $PHOTOS.") { scope.device.idempotent("am start -W -n $main") }
        val off = (1..BACKUP_READS).any { read ->
            if (read > 1) scope.clock.sleep(BACKUP_PAUSE)
            scope.hooks.screenHas(packageName = PHOTOS, viewId = ACCOUNT_BUTTON, contains = BACKUP_IS_OFF).int("count") >= 1
        }
        scope.restores.change("the home screen in front", "Press Home.") { scope.device.idempotent("input keyevent KEYCODE_HOME") }
        return off
    }

    /**
     * The galleries' activities that show one photo and never the grid: those that a VIEW intent opens. Candidates that
     * Task 10 of plan 6B confirms on kestrel-api37 and Task 12 on the A71.
     */
    val VIEWERS = setOf(
        "$PHOTOS/com.google.android.apps.photos.pager.HostPhotoPagerActivity",
        "$SAMSUNG/com.samsung.android.gallery.app.activity.external.GalleryExternalActivity",
    )

    /** Whether [activity], as `dumpsys activity` gives it ("package/.Class" or "package/full.Class"), is one of [VIEWERS]. */
    fun viewer(activity: String): Boolean {
        val packageName = activity.substringBefore('/')
        val name = activity.substringAfter('/')
        return "$packageName/${if (name.startsWith(".")) packageName + name else name}" in VIEWERS
    }
}

/**
 * photo-latest's photo (design D8 of sub-project 6): one card taken a minute ago on the device's clock, the newest image,
 * in the folder where the device's gallery shows it first ([Gallery.newestFolder], [TestPhotos.addNewest]); its time as a
 * viewer may show it, on a 12-hour and on a 24-hour clock, and its path go into [RunScope.notes]. On a test AVD, the cards
 * that earlier runs left in the camera's folder are deleted first ([TestPhotos.removeLeftoverNewest]). A gallery that lists
 * photos from its own index ([Gallery.OWN_INDEX]) is started before the run until it lists the card, and left behind the
 * home screen. Its restore, pushed first, deletes the card, and its folder when the card made it, and checks the count of
 * images.
 */
data object NewestPhoto : Setup {
    private val H12 = DateTimeFormatter.ofPattern("h:mm")
    private val H24 = DateTimeFormatter.ofPattern("H:mm")
    private const val LISTED_READS = 16
    private val LISTED_PAUSE = 2.seconds

    override fun apply(scope: RunScope): SetupResult {
        val photos = TestPhotos(scope.device, scope.work.resolve("photos"))
        // A card that a run left behind would be the newest photo; only a test AVD's camera folder ever holds one.
        if (scope.device.kind == DeviceKind.EMULATOR) {
            try {
                photos.removeLeftoverNewest()
            } catch (e: IllegalStateException) {
                throw SetupFailed(e.message.orEmpty())
            }
        }
        val gallery = Gallery.of(scope) ?: return SetupResult.Untestable("no gallery is installed")
        val folder = when (val place = Gallery.newestFolder(scope, gallery)) {
            is Gallery.CardFolder.In -> place.path
            is Gallery.CardFolder.Nowhere -> return SetupResult.Untestable(place.why)
        }
        val before = photos.imageCount()
        val card = photos.newestCard(folder)
        val byHand = "Delete ${card.path} on the device${if (card.makesFolder) ", and the folder ${card.folder} once it is empty" else ""}."
        scope.restores.push("the test photo", byHand) {
            check(photos.removeNewest(card, before)) { "The device does not have its $before images of before the test photo again." }
        }
        try {
            photos.addNewest(card) { copy -> scope.restores.change("the test photo", byHand, copy) }
        } catch (e: IllegalStateException) {
            throw SetupFailed(e.message.orEmpty())
        }
        val times = listOf(card.taken.format(H12), card.taken.format(H24)).distinct()
        if (gallery in Gallery.OWN_INDEX) awaitListed(scope, gallery, times)
        scope.notes[Gallery.TIMES] = times.joinToString(",")
        scope.notes[Gallery.CARD] = card.path
        return SetupResult.Ready
    }

    // Starts [gallery] from its launcher and waits until it lists the card by its [times], then goes home with the gallery
    // behind, so that the run's gallery shows the card first; fails the setup when the gallery never lists it.
    private fun awaitListed(scope: RunScope, gallery: String, times: List<String>) {
        val main = Installed.launcher(scope, gallery) ?: throw SetupFailed("$gallery has no launcher activity.")
        scope.restores.change("$gallery opened", "Close $gallery.") { scope.device.idempotent("am start -W -n $main") }
        val listed = (1..LISTED_READS).any { read ->
            if (read > 1) scope.clock.sleep(LISTED_PAUSE)
            times.any { scope.hooks.screenHas(packageName = gallery, contains = it).int("count") >= 1 }
        }
        scope.restores.change("the home screen in front", "Press Home.") { scope.device.idempotent("input keyevent KEYCODE_HOME") }
        if (!listed) throw SetupFailed("$gallery did not list the test photo within ${LISTED_PAUSE * (LISTED_READS - 1)}.")
    }

    override fun probe(scope: RunScope): Map<String, String> = mapOf("images" to "${TestPhotos(scope.device, scope.work.resolve("photos")).imageCount()}")
}

/** A rehearsal's viewer: the test photo opened in the device's gallery by its media `_id`; the gallery is stopped afterwards. */
data object ViewNewestPhoto : Setup {
    override fun apply(scope: RunScope): SetupResult {
        val gallery = Gallery.of(scope) ?: return SetupResult.Untestable("no gallery is installed")
        val card = scope.notes[Gallery.CARD] ?: throw SetupFailed("The run has no test photo.")
        val id = Dumps.largestRowId(scope.device.read("content query --uri ${TestPhotos.IMAGES} --projection _id --where ${TestPhotos.whereFile(card)}"))
        if (id == 0L) throw SetupFailed("The test photo is not in the media store.")
        scope.restores.push("$gallery stopped", "Close the gallery.") { scope.device.stopApp(gallery) }
        scope.restores.change("the test photo opened", "Close the gallery.") {
            // A lost answer is read back by the task's check.
            scope.device.once("am start -W -a android.intent.action.VIEW -d ${TestPhotos.IMAGES}/$id -t image/jpeg -p $gallery")
        }
        scope.clock.sleep(5.seconds)
        return SetupResult.Ready
    }
}

/**
 * The newest photo shows in a gallery's viewer (design D8 of sub-project 6): a gallery of [Gallery.PACKAGES] is in front,
 * its screen holds the card's time, and either the gallery's viewer activity ([Gallery.VIEWERS]) is in front or Kestrel's
 * tree of the screen holds exactly one image that covers most of the gallery's window. The time alone does not count on a
 * grid, because a gallery's grid describes its thumbnails with their times too, such as Google Photos' "Photo taken on Nov
 * 23, 2026 1:04:00 PM"; one large image alone does not count either, because it may be another photo (live run of 17
 * December 2026 on kestrel-api37: a photo of 2020, opened from Google Photos' grid).
 */
data object PhotoViewer : Check {
    override val wire: String get() = "photo-viewer"

    // Samsung Gallery's viewer names each item of its filmstrip by its place, as the A71 shows it.
    private const val SAMSUNG_FIRST = "Filmstrip 1 of "

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean {
        val activity = Dumps.resumedActivity(scope.device.read("dumpsys activity activities")) ?: return false
        val front = activity.substringBefore('/')
        if (front !in Gallery.PACKAGES) return false
        val times = scope.notes[Gallery.TIMES]?.split(',').orEmpty()
        val timeShown = times.any { scope.hooks.screenHas(packageName = front, contains = it).int("count") >= 1 }
        if (timeShown && Gallery.viewer(activity)) return true
        // Samsung Gallery's own viewer shows no time: there the card is the filmstrip's selected first item, the newest
        // photo, which the setup made the card (plan 9C, Task 22).
        if (!timeShown && front != Gallery.SAMSUNG) return false
        val path = scope.hooks.agentTree()["path"] ?: return false
        val tree = scope.device.read("run-as dev.kestrel cat $path").joinToString("\n")
        return Dumps.largeImageCount(tree) == 1 && (timeShown || Dumps.selectedDescription(tree)?.startsWith(SAMSUNG_FIRST) == true)
    }
}
