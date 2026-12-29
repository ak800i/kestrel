package dev.kestrel.app.update

import dev.kestrel.app.download.NetworkKind
import dev.kestrel.app.download.downloadBlockedBy
import dev.kestrel.conversation.local.RequestUpdates
import dev.kestrel.voice.models.DownloadException
import dev.kestrel.voice.models.DownloadFailure
import dev.kestrel.voice.models.FileDownload
import dev.kestrel.voice.models.FileDownloader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** The installed Kestrel. [updatable]: it is a release, so that a release can install over it. */
internal class InstalledKestrel(val version: String, val apk: ApkFacts, val updatable: Boolean) {
    /** How [release] compares with this Kestrel: above 0 when it is newer. */
    fun compare(release: Release): Int {
        val installed = AppVersion.of(version) ?: return 0
        return AppVersion.of(release.version)?.compareTo(installed) ?: 0
    }
}

/** What the update needs from the phone. */
internal interface UpdatePhone {
    /** Reads files at its first use, so call it off the main thread. */
    val installed: InstalledKestrel
    val abis: List<String>

    /** The facts of a downloaded [apk], or null when Android reads none from it. */
    fun read(apk: File): ApkFacts?

    fun network(): NetworkKind

    /** Whether Android lets Kestrel open its installer. */
    fun mayOpenInstaller(): Boolean

    /** Whether the owner looks at Kestrel's settings, where the update's page is. */
    fun pageInFront(): Boolean

    /** Whether a call rings or lasts, an app's own call too. */
    fun inCall(): Boolean

    /** Opens Android's installer for [apk], where the owner taps Update himself; false when Kestrel cannot open it now. */
    fun openInstaller(apk: File): Boolean

    /** Opens the update's page, when Android lets Kestrel. */
    fun openPage()
}

/** The update's one notification, which each call replaces. */
internal interface UpdateNotices {
    fun available(version: String)

    fun ready(version: String)

    fun stopped(problem: UpdateProblem)

    fun updated(version: String)

    fun clear()
}

/** Why an update stopped. */
sealed interface UpdateProblem {
    /** A task runs, and the installation would end it. */
    data object TaskRuns : UpdateProblem

    /** The owner has not let Kestrel open Android's installer yet. */
    data object InstallerClosed : UpdateProblem

    data object Cancelled : UpdateProblem

    data class Download(val failure: DownloadFailure) : UpdateProblem

    /** The file is no update of this Kestrel, so Kestrel deleted it. */
    data class Refused(val problem: ApkProblem) : UpdateProblem
}

/** Where an update stands. */
sealed interface UpdateWork {
    data object Idle : UpdateWork

    data class Downloading(val doneBytes: Long, val totalBytes: Long) : UpdateWork

    /** The checked APK is on the phone, and Android's installer opens at the owner's next tap, if it did not open already. */
    data object Ready : UpdateWork

    data class Stopped(val problem: UpdateProblem) : UpdateWork
}

/**
 * What the page About Kestrel shows of the updates. [offer] is a newer release, [skipped] when the owner skipped it, and
 * [news] the installed one, for its notes.
 */
data class UpdatesView(
    val updatable: Boolean = false,
    val automatic: Boolean = true,
    val checking: Boolean = false,
    val last: LastCheck? = null,
    val offer: Release? = null,
    val skipped: Boolean = false,
    val news: Release? = null,
    val work: UpdateWork = UpdateWork.Idle,
    val taskRuns: Boolean = false,
)

/**
 * Kestrel's update of itself (D57): it asks [releases] for the newest release, downloads its APK with [downloader] into
 * [folder], checks it, and opens Android's installer. It never installs, and it downloads only what the owner asked for.
 *
 * A build that no release can install over (a debug build, or one with another signer) asks nothing and offers nothing, so
 * that evaluation and test devices never change by themselves.
 *
 * There is one check and one download at a time. The download, with the installer after it, runs in [scope], which outlives
 * the page. The APK's file keeps its name while it comes, so that the next download goes on with it; it goes when another
 * release takes its place, when it fails a check and when it is installed.
 *
 * While [taskRuns] nothing is downloaded, and the installer opens neither then nor while [lessonRuns], a lesson of the
 * owner's voice (section 8.3), which stays on the settings under it, nor over a call.
 */
internal class Updates(
    private val scope: CoroutineScope,
    private val phone: UpdatePhone,
    private val store: UpdateStore,
    private val releases: suspend (etag: String?) -> ReleaseAnswer,
    private val downloader: () -> FileDownloader,
    private val folder: File,
    private val taskRuns: Flow<Boolean>,
    private val lessonRuns: () -> Boolean,
    private val notices: UpdateNotices,
    private val clock: () -> Long,
    private val report: (String, Throwable) -> Unit,
    private val io: CoroutineContext = Dispatchers.IO,
) : RequestUpdates {
    private val checks = Mutex()
    private val checking = MutableStateFlow(false)
    private val work = MutableStateFlow<UpdateWork>(UpdateWork.Idle)
    private var job: Job? = null

    val view: Flow<UpdatesView> = flow { emit(phone.installed) }.flowOn(io).let { installed ->
        combine(installed, store.setting, checking, work, taskRuns) { kestrel, setting, checking, work, taskRuns ->
            if (!kestrel.updatable) return@combine UpdatesView()
            val offer = offer(kestrel, setting)
            UpdatesView(
                updatable = true,
                automatic = setting.automatic,
                checking = checking,
                last = setting.last,
                offer = offer,
                skipped = offer != null && offer.version == setting.skipped,
                news = setting.release?.takeIf { kestrel.compare(it) == 0 },
                work = work,
                taskRuns = taskRuns,
            )
        }
    }

    private fun offer(kestrel: InstalledKestrel, setting: UpdateSetting): Release? = setting.release?.takeIf { kestrel.updatable && kestrel.compare(it) > 0 }

    private suspend fun installed(): InstalledKestrel = withContext(io) { phone.installed }

    private suspend fun offer(): Release? = offer(installed(), store.setting.first())

    private val busy: Boolean get() = synchronized(this) { job?.isCompleted == false }

    // The start of Kestrel

    /**
     * Once at each start of Kestrel: a version that runs for the first time tells of itself, and what is left of a download
     * goes, unless it is the offered release's.
     */
    suspend fun atStart() {
        val kestrel = installed()
        if (!kestrel.updatable) return
        val before = store.setting.first()
        val ran = before.ran?.let(AppVersion::of)
        val now = AppVersion.of(kestrel.version) ?: return
        store.change { it.copy(ran = kestrel.version) }
        if (ran != null && ran < now) notices.updated(kestrel.version)
        val file = offer(kestrel, before)?.takeIf { it.version != before.skipped }?.file
        tidy(file)
        if (file != null && target(file).length() == file.size) work.compareAndSet(UpdateWork.Idle, UpdateWork.Ready)
    }

    /**
     * Checks once a day while Kestrel runs and the owner's switch is on, and never without a release's build. It looks at
     * the wall clock every hour, because a sleeping phone stops a longer wait. A check that did not work leaves the page as it
     * was and is tried again an hour later.
     */
    suspend fun keepChecking() {
        if (!installed().updatable) return
        store.setting.map { it.automatic }.distinctUntilChanged().collectLatest { on ->
            delay(START_WAIT)
            while (on) {
                val wait = untilDue(store.setting.first())
                when {
                    wait > 0 -> delay(wait.milliseconds.coerceAtMost(1.hours))
                    // A download keeps its release until it has ended, so the check waits as after one that did not work.
                    busy || check(byOwner = false) != CheckOutcome.DONE -> delay(1.hours)
                }
            }
        }
    }

    private fun untilDue(setting: UpdateSetting): Long {
        val now = clock()
        // A check from the future comes from a clock that was wrong, so it does not count.
        val daily = setting.checkedAt?.takeIf { it <= now }?.let { it + 1.days.inWholeMilliseconds - now } ?: 0
        return maxOf(daily, limitLeft(setting, now))
    }

    private fun limitLeft(setting: UpdateSetting, now: Long): Long = setting.limitedUntil?.minus(now)?.takeIf { it <= 1.days.inWholeMilliseconds } ?: 0

    // The check

    /** Asks GitHub for the newest release now, for the button and the spoken request; null for a build that updates otherwise. */
    suspend fun checkNow(): CheckOutcome? = check(byOwner = true)

    // A new version is told once by a notification, unless the owner sees the answer to his own check.
    private suspend fun check(byOwner: Boolean): CheckOutcome? = checks.withLock {
        val kestrel = installed()
        if (!kestrel.updatable) return null
        // The release that comes now stays the offered one until its download has ended.
        if (busy) return CheckOutcome.DONE
        checking.value = true
        try {
            val outcome = ask()
            val now = clock()
            val setting = store.change { stored ->
                stored.copy(
                    last = if (byOwner || outcome == CheckOutcome.DONE) LastCheck(now, outcome) else stored.last,
                    checkedAt = if (outcome == CheckOutcome.DONE) now else stored.checkedAt,
                )
            }
            val offer = offer(kestrel, setting)?.takeIf { it.file != null }
            if (byOwner) notices.clear()
            if (offer != null && offer.version != setting.noticed) {
                if (!byOwner) notices.available(offer.version)
                store.change { it.copy(noticed = offer.version) }
            }
            outcome
        } finally {
            checking.value = false
        }
    }

    private suspend fun ask(): CheckOutcome {
        val setting = store.setting.first()
        if (limitLeft(setting, clock()) > 0) return CheckOutcome.LIMITED
        if (phone.network() == NetworkKind.NONE) return CheckOutcome.OFFLINE
        return when (val answer = releases(setting.etag?.takeIf { setting.release != null })) {
            is ReleaseAnswer.Newest -> {
                store.change { it.copy(release = answer.release, etag = answer.etag) }
                // What the page said of an earlier release's file goes with it.
                if (answer.release.file != setting.release?.file) work.value = UpdateWork.Idle
                CheckOutcome.DONE
            }
            ReleaseAnswer.NotChanged -> CheckOutcome.DONE
            is ReleaseAnswer.Limited -> {
                store.change { it.copy(limitedUntil = answer.until) }
                CheckOutcome.LIMITED
            }
            ReleaseAnswer.NoConnection -> CheckOutcome.OFFLINE
            ReleaseAnswer.Failed -> CheckOutcome.FAILED
        }
    }

    suspend fun setAutomatic(on: Boolean) {
        store.change { it.copy(automatic = on) }
    }

    /** "Skip this version": its notification and its file go, and neither comes back by itself. */
    suspend fun skip() {
        val offer = offer() ?: return
        store.change { it.copy(skipped = offer.version) }
        synchronized(this) { job }?.let {
            it.cancel()
            it.join()
        }
        tidy(keep = null)
        work.value = UpdateWork.Idle
        notices.clear()
    }

    // The download and the installer

    /**
     * Starts the update to the offered release, unless one runs: the download, or the rest of it, the checks, and Android's
     * installer. [mobileData]: the owner agreed to a network that counts its data. [spoken]: he asked for it in words, so
     * the installer opens wherever he looks; otherwise it opens while he is on the page, and a notification waits for him
     * when he is not.
     */
    fun start(mobileData: Boolean = false, spoken: Boolean = false): Unit = synchronized(this) {
        if (busy) return
        job = scope.launch {
            val end = try {
                update(mobileData, spoken) ?: work.value
            } catch (e: CancellationException) {
                finish(UpdateWork.Stopped(UpdateProblem.Cancelled))
                throw e
            } catch (e: DownloadException) {
                UpdateWork.Stopped(UpdateProblem.Download(e.failure))
            } catch (e: Exception) {
                report("Kestrel's update", e)
                UpdateWork.Stopped(UpdateProblem.Download(DownloadFailure.Unexpected))
            }
            if (end is UpdateWork.Stopped && !phone.pageInFront()) notices.stopped(end.problem)
            finish(end)
        }
    }

    // The page shows the end only when the next start counts: a tap in between would do nothing.
    private fun finish(end: UpdateWork): Unit = synchronized(this) {
        job = null
        work.value = end
    }

    /** Stops the download; what came stays for the next one. */
    fun cancel(): Unit = synchronized(this) { job?.cancel() }

    private suspend fun update(mobileData: Boolean, spoken: Boolean): UpdateWork? {
        val release = offer() ?: return null
        val file = release.file ?: return null
        if (taskRuns.first()) return UpdateWork.Stopped(UpdateProblem.TaskRuns)
        // Before the download, because Android may end Kestrel when the owner allows it.
        if (!phone.mayOpenInstaller()) return UpdateWork.Stopped(UpdateProblem.InstallerClosed)
        tidy(file)
        val target = target(file)
        download(file, target, mobileData)
        val kestrel = installed()
        val apk = withContext(io) { phone.read(target) }
        ApkCheck.problem(apk, kestrel.apk, phone.abis)?.let { problem ->
            tidy(keep = null)
            return UpdateWork.Stopped(UpdateProblem.Refused(problem))
        }
        store.change { it.copy(installing = apk?.code) }
        // Installing ends Kestrel's process, and a task or a lesson with it.
        val opened = !taskRuns.first() && !lessonRuns() && !phone.inCall() && (spoken || phone.pageInFront()) && phone.openInstaller(target)
        if (opened) notices.clear() else notices.ready(release.version)
        return UpdateWork.Ready
    }

    private suspend fun download(file: ReleaseFile, target: File, mobileData: Boolean) {
        var done = target.length().coerceAtMost(file.size)
        val missing = file.size - done
        if (missing > 0) {
            // Android's installer makes a copy of the APK, and the new version comes beside the old one.
            val needed = missing + 2 * file.size
            val free = folder.usableSpace
            if (free < needed) throw DownloadException(DownloadFailure.NotEnoughSpace(needed, free))
            work.value = UpdateWork.Downloading(done, file.size)
        }
        downloader().fetch(FileDownload(file.name, file.url, file.size, file.sha256, target), gate = { downloadBlockedBy(phone.network(), mobileData) }) { bytes ->
            done += bytes
            work.value = UpdateWork.Downloading(done, file.size)
        }
    }

    private fun target(file: ReleaseFile) = File(folder, file.name)

    /** Deletes every file of the folder but [keep]'s. */
    private suspend fun tidy(keep: ReleaseFile?): Unit = withContext(io) {
        folder.mkdirs()
        folder.listFiles().orEmpty().filter { it.name != keep?.name }.forEach { it.delete() }
    }

    // The spoken and typed requests

    override suspend fun check(): String {
        val outcome = checkNow() ?: return UpdateTexts.OTHER_BUILD
        return UpdateTexts.found(outcome, offer(), installed().version)
    }

    override suspend fun update(agrees: suspend (question: String) -> Boolean): String {
        if (!installed().updatable) return UpdateTexts.OTHER_BUILD
        if (busy) return UpdateTexts.RUNS_ALREADY
        val outcome = checkNow() ?: return UpdateTexts.OTHER_BUILD
        val offer = offer()
        val file = offer?.file ?: return UpdateTexts.found(outcome, offer, installed().version)
        if (!phone.mayOpenInstaller()) {
            phone.openPage()
            return UpdateTexts.ALLOW_FIRST
        }
        val missing = target(file).length() < file.size
        val blocked = if (missing) downloadBlockedBy(phone.network(), mobileData = false) else null
        if (blocked == DownloadFailure.NoNetwork) return UpdateTexts.problem(UpdateProblem.Download(blocked))
        val metered = blocked is DownloadFailure.MeteredNetwork
        if (metered && !agrees(UpdateTexts.meteredQuestion(offer.version, file.size))) return UpdateTexts.NOT_DOWNLOADED
        start(mobileData = metered, spoken = true)
        return UpdateTexts.started(offer.version, file.size, missing)
    }

    private companion object {
        /** The first check waits, so that it does not slow the start of Kestrel. */
        val START_WAIT = 1.minutes
    }
}
