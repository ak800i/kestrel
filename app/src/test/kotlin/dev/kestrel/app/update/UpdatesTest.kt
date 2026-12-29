package dev.kestrel.app.update

import dev.kestrel.app.download.NetworkKind
import dev.kestrel.voice.models.DownloadFailure
import dev.kestrel.voice.models.FileDownloader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Kestrel's update of itself (D57), with a stand-in for GitHub and for Android. */
@OptIn(ExperimentalCoroutinesApi::class)
class UpdatesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private class FakePhone : UpdatePhone {
        var updatable = true
        var version = "1.6.0"

        /** How often Kestrel read which version is installed, as every check does first. */
        var reads = 0
        override val installed get() = InstalledKestrel(version.also { check(++reads < 1_000) { "The check never waits" } }, ApkFacts("dev.kestrel", 160, setOf("release"), setOf("arm64-v8a", "x86_64")), updatable)
        override val abis = listOf("arm64-v8a")
        var apk: ApkFacts? = ApkFacts("dev.kestrel", 170, setOf("release"), setOf("arm64-v8a"))
        var network = NetworkKind.UNMETERED
        var allowed = true
        var front = true

        /** Runs whenever Kestrel asks whether its page is in front. */
        var onFront: () -> Unit = {}
        val opened = mutableListOf<File>()
        var pages = 0

        override fun read(apk: File): ApkFacts? = this.apk

        override fun network(): NetworkKind = network

        override fun mayOpenInstaller(): Boolean = allowed

        override fun pageInFront(): Boolean {
            onFront()
            return front
        }

        var calling = false

        override fun inCall(): Boolean = calling

        override fun openInstaller(apk: File): Boolean = opened.add(apk)

        override fun openPage() {
            pages++
        }
    }

    private class FakeStore : UpdateStore {
        override val setting = MutableStateFlow(UpdateSetting())

        override suspend fun change(change: (UpdateSetting) -> UpdateSetting): UpdateSetting = setting.updateAndGet(change)
    }

    private class FakeNotices : UpdateNotices {
        val posted = mutableListOf<String>()

        /** What the notification said, without its going. */
        val told get() = posted.filter { it != "cleared" }

        override fun available(version: String) = note("available $version")

        override fun ready(version: String) = note("ready $version")

        override fun stopped(problem: UpdateProblem) = note("stopped $problem")

        override fun updated(version: String) = note("updated $version")

        override fun clear() = note("cleared")

        private fun note(text: String) {
            posted += text
        }
    }

    private val server = MockWebServer()
    private val client = OkHttpClient.Builder().followRedirects(false).build()
    private val phone = FakePhone()
    private val store = FakeStore()
    private val notices = FakeNotices()
    private val taskRuns = MutableStateFlow(false)
    private var lessonRuns = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val folder get() = File(temporary.root, "updates")
    private val apk = ByteArray(200_000) { (it % 251).toByte() }
    private var now = 1_798_550_000_000L

    /** GitHub's answers in their order, the last one again and again, and the marks that the questions carried. */
    private var answers = listOf<ReleaseAnswer>()
    private val asked = mutableListOf<String?>()

    @Before
    fun start() {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        answers = listOf(ReleaseAnswer.Newest(release("1.7.0"), "one"))
    }

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun release(version: String, bytes: ByteArray = apk) = Release(
        version,
        "What is new.",
        ReleaseFile("kestrel-$version-arm64-v8a.apk", server.url("/$version").toString(), bytes.size.toLong(), sha256(bytes)),
    )

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun updates(scope: CoroutineScope = this.scope, clock: () -> Long = { now }, inTest: TestScope? = null) = Updates(
        scope, phone, store,
        releases = { etag ->
            asked += etag
            answers[(asked.size - 1).coerceAtMost(answers.lastIndex)]
        },
        downloader = { FileDownloader(client) },
        folder = folder,
        taskRuns = taskRuns,
        lessonRuns = { lessonRuns },
        notices = notices,
        clock = clock,
        report = { _, error -> throw error },
        io = inTest?.let { StandardTestDispatcher(it.testScheduler) } ?: Dispatchers.IO,
    )

    private fun body(bytes: ByteArray, code: Int = 200) = MockResponse.Builder().code(code).body(Buffer().write(bytes)).build()

    private suspend fun Updates.now(): UpdatesView = view.first()

    /** Starts the update and gives where it stands once it no longer downloads. */
    private suspend fun Updates.ended(mobileData: Boolean = false, spoken: Boolean = false): UpdateWork {
        start(mobileData, spoken)
        return settled()
    }

    private suspend fun Updates.settled(): UpdateWork = withTimeout(20_000) { view.first { it.work is UpdateWork.Ready || it.work is UpdateWork.Stopped }.work }

    private fun failed(work: UpdateWork) = ((work as UpdateWork.Stopped).problem as UpdateProblem.Download).failure

    // The check

    @Test
    fun aNewerReleaseIsOfferedAndTheNextQuestionCarriesItsMark() = runBlocking {
        answers = listOf(ReleaseAnswer.Newest(release("1.10.0"), "one"), ReleaseAnswer.NotChanged)
        phone.version = "1.9.0"
        val updates = updates()

        assertEquals(CheckOutcome.DONE, updates.checkNow())
        assertEquals("1.10.0", updates.now().offer?.version)
        now += 1000
        assertEquals(CheckOutcome.DONE, updates.checkNow())

        assertEquals(listOf(null, "one"), asked)
        assertEquals(LastCheck(now, CheckOutcome.DONE), updates.now().last)
        assertEquals("1.10.0", updates.now().offer?.version)
    }

    @Test
    fun theSameAndAnOlderReleaseAreNoOffer() = runBlocking {
        for (version in listOf("1.6.0", "1.5.9")) {
            answers = listOf(ReleaseAnswer.Newest(release(version), null))
            val updates = updates()

            assertEquals("Kestrel 1.6.0 is up to date.", updates.check())
            assertNull(updates.now().offer)
        }
        // The installed release's notes stay.
        answers = listOf(ReleaseAnswer.Newest(release("1.6.0"), null))
        assertEquals("1.6.0", updates().apply { checkNow() }.now().news?.version)
    }

    @Test
    fun withoutANetworkAndWhileGitHubLimitsNothingIsAsked() = runBlocking {
        val updates = updates()
        phone.network = NetworkKind.NONE
        assertEquals(CheckOutcome.OFFLINE, updates.checkNow())
        assertTrue(asked.isEmpty())

        phone.network = NetworkKind.METERED
        answers = listOf(ReleaseAnswer.Limited(now + 600_000), ReleaseAnswer.Newest(release("1.7.0"), null))
        assertEquals(CheckOutcome.LIMITED, updates.checkNow())
        now += 599_000
        assertEquals(CheckOutcome.LIMITED, updates.checkNow())
        assertEquals(1, asked.size)
        now += 2_000
        assertEquals(CheckOutcome.DONE, updates.checkNow())
    }

    // Evaluation and test devices run debug builds: no question, no download and no word, by any way.
    @Test
    fun aBuildThatNoReleaseUpdatesAsksAndOffersNothing() = runTest {
        phone.updatable = false
        val previous = File(temporary.newFolder("updates"), "kestrel-1.6.1-arm64-v8a.apk").apply { writeBytes(apk) }
        store.change { it.copy(release = release("1.7.0"), ran = "1.5.0") }
        val updates = updates(backgroundScope, inTest = this)

        updates.atStart()
        backgroundScope.launch { updates.keepChecking() }
        advanceTimeBy(3 * DAY)
        assertNull(updates.checkNow())
        assertEquals("This build is updated from the computer.", updates.check())
        assertEquals("This build is updated from the computer.", updates.update { throw AssertionError("No question") })
        updates.start()
        runCurrent()

        assertTrue("An ineligible build started replacing a previous download", previous.exists())
        assertEquals(UpdatesView(), updates.now())
        assertTrue(asked.isEmpty())
        assertEquals(0, server.requestCount)
        assertTrue(notices.told.isEmpty())
        assertTrue(phone.opened.isEmpty())
    }

    // The daily check

    @Test
    fun aDailyCheckTellsOfEachNewVersionOnce() = runTest {
        answers = listOf(ReleaseAnswer.Newest(release("1.7.0"), "one"), ReleaseAnswer.NotChanged, ReleaseAnswer.Newest(release("1.8.0"), "two"), ReleaseAnswer.NotChanged)
        val updates = updates(backgroundScope, { currentTime }, this)
        backgroundScope.launch { updates.keepChecking() }

        advanceTimeBy(59_000)
        assertTrue(asked.isEmpty())
        advanceTimeBy(5 * DAY)

        assertEquals(5, asked.size)
        assertEquals(listOf("available 1.7.0", "available 1.8.0"), notices.told)
    }

    @Test
    fun aDailyCheckThatDoesNotWorkIsQuietAndComesAgainAnHourLater() = runTest {
        answers = listOf(ReleaseAnswer.NoConnection, ReleaseAnswer.Failed, ReleaseAnswer.Limited(4 * HOUR), ReleaseAnswer.NotChanged)
        store.change { it.copy(last = LastCheck(0, CheckOutcome.DONE)) }
        val updates = updates(backgroundScope, { currentTime }, this)
        backgroundScope.launch { updates.keepChecking() }

        advanceTimeBy(HOUR / 2)
        assertEquals(1, asked.size)
        advanceTimeBy(2 * HOUR)
        assertEquals(3, asked.size)
        // GitHub's own time counts, not the hour.
        advanceTimeBy(HOUR)
        assertEquals(3, asked.size)
        assertEquals(LastCheck(0, CheckOutcome.DONE), updates.now().last)
        advanceTimeBy(2 * HOUR)
        assertEquals(4, asked.size)
        assertTrue(notices.told.isEmpty())
    }

    @Test
    fun theSwitchStopsTheDailyCheckAndARestartDoesNotRepeatIt() = runTest {
        val updates = updates(backgroundScope, { currentTime }, this)
        updates.setAutomatic(false)
        val first = backgroundScope.launch { updates.keepChecking() }
        advanceTimeBy(2 * DAY)
        assertTrue(asked.isEmpty())

        updates.setAutomatic(true)
        advanceTimeBy(HOUR)
        assertEquals(1, asked.size)
        first.cancel()
        backgroundScope.launch { updates(backgroundScope, { currentTime }, this@runTest).keepChecking() }
        advanceTimeBy(20 * HOUR)
        assertEquals(1, asked.size)
    }

    // The server never answers, so the download lasts.
    @Test
    fun aDailyCheckThatComesDueDuringADownloadWaitsForItsEnd() = runTest {
        val updates = updates(backgroundScope, { currentTime }, this)
        updates.checkNow()
        updates.start()
        runCurrent()
        backgroundScope.launch { updates.keepChecking() }
        advanceTimeBy(DAY + 2 * HOUR)
        assertEquals(1, asked.size)

        updates.cancel()
        while (updates.now().work !is UpdateWork.Stopped) Thread.sleep(10)
        advanceTimeBy(HOUR + 1)
        assertEquals(2, asked.size)
    }

    @Test
    fun aSkippedVersionGoesWithItsNotificationAndItsFileAndTheNextOneIsTold() = runTest {
        val updates = updates(backgroundScope, { currentTime }, this)
        backgroundScope.launch { updates.keepChecking() }
        advanceTimeBy(HOUR)
        folder.mkdirs()
        val file = File(folder, "kestrel-1.7.0-arm64-v8a.apk").apply { writeBytes(apk) }

        updates.skip()
        assertTrue(updates.now().skipped)
        assertFalse(file.exists())
        // Also a file that came some other way does not count as ready after the next start.
        file.writeBytes(apk)
        updates(backgroundScope, { currentTime }, this).let { next ->
            next.atStart()
            assertEquals(UpdateWork.Idle, next.now().work)
        }
        assertFalse(file.exists())
        advanceTimeBy(DAY)
        assertEquals(listOf("available 1.7.0", "cleared"), notices.posted)

        answers = listOf(ReleaseAnswer.Newest(release("1.8.0"), "two"))
        advanceTimeBy(DAY)

        assertEquals("available 1.8.0", notices.posted.last())
        assertFalse(updates.now().skipped)
    }
    // The download

    @Test
    fun theUpdateIsDownloadedCheckedAndGivenToAndroidsInstaller() = runBlocking {
        val updates = updates().apply { checkNow() }
        folder.mkdirs()
        File(folder, "kestrel-1.6.5-arm64-v8a.apk").writeText("an older download")
        server.enqueue(body(apk))

        assertEquals(UpdateWork.Ready, updates.ended())

        val file = File(folder, "kestrel-1.7.0-arm64-v8a.apk")
        assertEquals(listOf(file), phone.opened)
        assertArrayEquals(apk, file.readBytes())
        assertEquals(listOf(file.name), folder.list()?.toList())
        assertEquals(170L, store.setting.value.installing)
        // Another tap opens the installer again, without another download.
        updates.start()
        withTimeout(20_000) { while (phone.opened.size < 2) delay(20) }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aFileWithAnotherHashIsDeletedAndNeverReachesAndroid() = runBlocking {
        val updates = updates().apply { checkNow() }
        server.enqueue(body(apk.reversedArray()))

        assertEquals(DownloadFailure.Damaged("kestrel-1.7.0-arm64-v8a.apk"), failed(updates.ended()))

        assertTrue(phone.opened.isEmpty())
        assertEquals(emptyList<String>(), folder.list()?.toList())
    }

    @Test
    fun anApkThatIsNoUpdateOfThisKestrelIsDeletedAndNeverReachesAndroid() = runBlocking {
        val good = checkNotNull(phone.apk)
        val refused = mapOf(
            good.copy(signers = setOf("debug")) to ApkProblem.OTHER_SIGNER,
            good.copy(code = 150) to ApkProblem.NOT_NEWER,
            good.copy(packageName = "org.example") to ApkProblem.OTHER_APP,
            null to ApkProblem.UNREADABLE,
        )
        for ((facts, problem) in refused) {
            phone.apk = facts
            server.enqueue(body(apk))
            val updates = updates().apply { checkNow() }

            assertEquals(UpdateWork.Stopped(UpdateProblem.Refused(problem)), updates.ended())
            assertEquals(emptyList<String>(), folder.list()?.toList())
        }
        assertTrue(phone.opened.isEmpty())
        assertNull(store.setting.value.installing)
    }

    @Test
    fun aCancelledDownloadGoesOnWhereItStopped() = runBlocking {
        val updates = updates().apply { checkNow() }
        server.enqueue(MockResponse.Builder().body(Buffer().write(apk)).throttleBody(80_000, 30, TimeUnit.SECONDS).build())
        updates.start()
        withTimeout(20_000) { updates.view.first { (it.work as? UpdateWork.Downloading)?.doneBytes == 80_000L } }
        updates.cancel()
        assertEquals(UpdateWork.Stopped(UpdateProblem.Cancelled), updates.settled())
        assertTrue(phone.opened.isEmpty())
        assertEquals("bytes were kept", 80_000L, File(folder, "kestrel-1.7.0-arm64-v8a.apk").length())

        // The next start of Kestrel keeps the part, too.
        val next = updates()
        next.atStart()
        server.takeRequest()
        server.enqueue(body(apk.copyOfRange(80_000, apk.size), code = 206))
        assertEquals(UpdateWork.Ready, next.ended())

        assertEquals("bytes=80000-", server.takeRequest().headers["Range"])
        assertEquals(1, phone.opened.size)
    }

    @Test
    fun aNetworkThatCountsItsDataNeedsTheOwnersYes() = runBlocking {
        phone.network = NetworkKind.METERED
        // A slow end of the update: his yes counts from the moment in which the page asks, as a tap at once shows.
        phone.onFront = { Thread.sleep(300) }
        val updates = updates().apply { checkNow() }

        assertEquals(DownloadFailure.MeteredNetwork(), failed(updates.ended()))
        assertEquals(0, server.requestCount)

        server.enqueue(body(apk))
        updates.start(mobileData = true)
        withTimeout(20_000) { updates.view.first { it.work == UpdateWork.Ready } }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aDownloadThatLosesTheWifiKeepsItsPartAndAsks() = runBlocking {
        val large = ByteArray(3_000_000) { (it % 251).toByte() }
        answers = listOf(ReleaseAnswer.Newest(release("1.7.0", large), "one"))
        val updates = updates().apply { checkNow() }
        server.enqueue(MockResponse.Builder().body(Buffer().write(large)).throttleBody(1_000_000, 500, TimeUnit.MILLISECONDS).build())
        updates.start()
        withTimeout(20_000) { updates.view.first { (it.work as? UpdateWork.Downloading)?.doneBytes?.let { done -> done > 0 } == true } }
        phone.network = NetworkKind.METERED

        assertEquals(DownloadFailure.MeteredNetwork(), failed(updates.settled()))
        val part = File(folder, "kestrel-1.7.0-arm64-v8a.apk").length()
        assertTrue("$part", part in 1..<large.size)

        phone.network = NetworkKind.UNMETERED
        server.enqueue(body(large.copyOfRange(part.toInt(), large.size), 206))
        updates.start()
        withTimeout(20_000) { updates.view.first { it.work == UpdateWork.Ready } }
        server.takeRequest()
        assertEquals("bytes=$part-", server.takeRequest().headers["Range"])
    }

    // Android closes the connections of a Wi-Fi that goes, before any check can see the new network.
    @Test
    fun aConnectionThatBreaksOnTheWayToMobileDataAsksToo() = runBlocking {
        val updates = updates().apply { checkNow() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                phone.network = NetworkKind.METERED
                return MockResponse.Builder().body(Buffer().write(apk)).onResponseBody(SocketEffect.CloseSocket()).build()
            }
        }
        assertEquals(DownloadFailure.MeteredNetwork(), failed(updates.ended()))
    }

    @Test
    fun aFullPhoneIsSaidBeforeAnyByteComes() = runBlocking {
        val huge = release("1.7.0").let { it.copy(file = it.file?.copy(size = Long.MAX_VALUE / 4)) }
        answers = listOf(ReleaseAnswer.Newest(huge, null))
        val updates = updates().apply { checkNow() }

        assertTrue(failed(updates.ended()) is DownloadFailure.NotEnoughSpace)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun withoutAndroidsPermissionNothingIsDownloaded() = runBlocking {
        phone.allowed = false
        val updates = updates().apply { checkNow() }

        assertEquals(UpdateWork.Stopped(UpdateProblem.InstallerClosed), updates.ended())
        assertEquals(0, server.requestCount)
        assertEquals("The page's button opens Android's page, never the update itself", 0, phone.pages)
    }

    // A task and the installer

    @Test
    fun noUpdateStartsWhileATaskRunsAndNoInstallerOpensOverOne() = runBlocking {
        taskRuns.value = true
        val updates = updates().apply { checkNow() }
        assertEquals(UpdateWork.Stopped(UpdateProblem.TaskRuns), updates.ended())
        assertEquals(0, server.requestCount)

        // A task that begins while the file comes.
        taskRuns.value = false
        server.enqueue(MockResponse.Builder().body(Buffer().write(apk)).throttleBody(150_000, 300, TimeUnit.MILLISECONDS).build())
        updates.start(spoken = true)
        withTimeout(20_000) { updates.view.first { it.work is UpdateWork.Downloading } }
        taskRuns.value = true
        withTimeout(20_000) { updates.view.first { it.work == UpdateWork.Ready } }

        assertTrue(phone.opened.isEmpty())
        assertEquals(listOf("ready 1.7.0"), notices.told)
    }

    @Test
    fun anOwnerWhoLeftThePageFindsANotificationAndOneWhoAskedAloudTheInstaller() = runBlocking {
        phone.front = false
        val updates = updates().apply { checkNow() }
        server.enqueue(body(apk))
        assertEquals(UpdateWork.Ready, updates.ended())
        assertTrue(phone.opened.isEmpty())
        assertEquals(listOf("ready 1.7.0"), notices.told)

        updates.start(spoken = true)
        withTimeout(20_000) { while (phone.opened.isEmpty()) delay(20) }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun noInstallerOpensOverACall() = runBlocking {
        val updates = updates().apply { checkNow() }
        server.enqueue(body(apk))
        phone.calling = true
        assertEquals(UpdateWork.Ready, updates.ended(spoken = true))
        assertTrue(phone.opened.isEmpty())
        assertEquals(listOf("ready 1.7.0"), notices.told)

        phone.calling = false
        updates.start()
        withTimeout(20_000) { while (phone.opened.isEmpty()) delay(20) }
    }

    // The installer would open over the lesson, which stays on the settings and goes on recording, and an update ends both.
    @Test
    fun theInstallerWaitsForTheEndOfAVoiceLesson() = runBlocking {
        val updates = updates().apply { checkNow() }
        server.enqueue(body(apk))
        lessonRuns = true
        assertEquals(UpdateWork.Ready, updates.ended(spoken = true))
        assertTrue(phone.opened.isEmpty())
        assertEquals(listOf("ready 1.7.0"), notices.told)

        lessonRuns = false
        updates.start()
        withTimeout(20_000) { while (phone.opened.isEmpty()) delay(20) }
        assertEquals(1, server.requestCount)
    }

    // The spoken request

    @Test
    fun updateYourselfChecksAsksOnMobileDataAndStarts() = runBlocking {
        phone.network = NetworkKind.METERED
        val updates = updates()
        val questions = mutableListOf<String>()
        assertEquals("OK, I didn't download it.", updates.update { questions += it; false })
        assertEquals(listOf("Kestrel 1.7.0 is 200 KB, and this network counts its data. Download it now?"), questions)
        assertEquals(0, server.requestCount)

        server.enqueue(body(apk))
        assertEquals(
            "I'm downloading Kestrel 1.7.0, 200 KB. Then Android's installer opens, and you tap Update there.",
            updates.update { true },
        )
        assertEquals(UpdateWork.Ready, updates.settled())
        withTimeout(20_000) { while (phone.opened.isEmpty()) delay(20) }

        // Its file is here, so nothing is left to ask.
        assertEquals("Kestrel 1.7.0 is here. Tap Update in Android's installer.", updates.update { throw AssertionError("No question") })
    }

    @Test
    fun updateYourselfSaysWhyNothingHappens() = runBlocking {
        val updates = updates()
        answers = listOf(ReleaseAnswer.Newest(release("1.6.0"), null))
        assertEquals("Kestrel 1.6.0 is up to date.", updates.update { throw AssertionError() })
        answers = listOf(ReleaseAnswer.Newest(release("1.7.0").copy(file = null), null))
        assertEquals("Kestrel 1.7.0 is out, but it has no file for this phone.", updates.update { throw AssertionError() })
        answers = listOf(ReleaseAnswer.Newest(release("1.7.0"), null))
        phone.allowed = false
        assertEquals(UpdateTexts.ALLOW_FIRST, updates.update { throw AssertionError() })
        assertEquals(1, phone.pages)
        phone.allowed = true
        phone.network = NetworkKind.NONE
        assertEquals(UpdateTexts.problem(UpdateProblem.Download(DownloadFailure.NoNetwork)), updates.update { throw AssertionError() })
        assertEquals("I couldn't check for updates: I can't reach GitHub. Kestrel 1.7.0 is available. It's 200 KB. Say \"Kestrel, update yourself\" to get it.", updates.check())
        assertEquals(0, server.requestCount)
    }

    // After the update

    @Test
    fun aNewVersionTellsOfItselfOnceAndDropsItsFile() = runBlocking {
        updates().apply {
            atStart()
            checkNow()
        }
        folder.mkdirs()
        val file = File(folder, "kestrel-1.7.0-arm64-v8a.apk").apply { writeBytes(apk) }
        // A restart before the installation: the file waits, and nothing is told.
        val waiting = updates().apply { atStart() }
        assertEquals(UpdateWork.Ready, waiting.now().work)
        assertTrue(notices.told.isEmpty())

        phone.version = "1.7.0"
        repeat(2) { updates().atStart() }

        assertEquals(listOf("updated 1.7.0"), notices.told)
        assertFalse(file.exists())
        assertEquals("What is new.", updates().now().news?.notes)
        assertNull(updates().now().offer)
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
    }
}
