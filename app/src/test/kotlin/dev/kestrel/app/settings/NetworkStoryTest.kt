package dev.kestrel.app.settings

import dev.kestrel.privacy.logs.NetworkEvent
import dev.kestrel.privacy.logs.NetworkOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NetworkStoryTest {
    private fun event(method: String, path: String, web: Boolean = false, status: Int? = 200, outcome: NetworkOutcome = NetworkOutcome.COMPLETED, detail: String? = null) =
        NetworkEvent(method, "host.example", path, 10, 20, status, outcome, web = web, detail = detail)

    @Test
    fun aRequestIsNamedByWhatItWasFor() {
        val purposes = mapOf(
            ContactPurpose.PROVIDER to event("POST", "/v1/responses"),
            ContactPurpose.SEARCH to event("POST", "/v1/responses", web = true),
            ContactPurpose.PAGE to event("GET", "/models", web = true),
            ContactPurpose.MODELS to event("GET", "/v1/models"),
            ContactPurpose.UPDATE_CHECK to event("GET", "/update-check"),
            ContactPurpose.UPDATE_DOWNLOAD to event("GET", "/update-download"),
            ContactPurpose.SPEECH_MODELS to event("GET", "/model-download"),
            ContactPurpose.NOT_ALLOWED to event("GET", "/pixel", status = null, outcome = NetworkOutcome.BLOCKED),
        )

        assertEquals(ContactPurpose.entries.toSet(), purposes.keys)
        assertEquals(purposes.keys.toList(), purposes.values.map(ContactPurpose::of))
    }

    @Test
    fun aTasksRequestsStandTogetherByWhomTheyWentTo() {
        val log = SampleLogs.WEEK
        val request = "How do I get from Belgrade to Budapest by train next weekend?"
        val task = log.activity().single { it.event.text == "request: $request" }.event.taskId

        val part = NetworkStory.of(log.network()).single { it.task == task }

        assertEquals(listOf(ContactPurpose.PROVIDER to 5, ContactPurpose.SEARCH to 1, ContactPurpose.PAGE to 2), part.contacts.map { it.purpose to it.requests.size })
        assertEquals("www.srbijavoz.rs, www.mavcsoport.hu", NetworkWords.hosts(part.contacts.last().events))
        assertEquals(Traffic(0, 61_000), Traffic.of(part.contacts.last().events))
        assertEquals("2 didn't work", NetworkWords.problems(part.events))
    }

    @Test
    fun everyRequestIsShownOnceInTheOrderInWhichThePartsBegan() {
        val entries = SampleLogs.WEEK.network()

        val parts = NetworkStory.of(entries)

        assertEquals(entries.map { it.id }.sorted(), parts.flatMap { part -> part.contacts.flatMap { contact -> contact.requests.map { it.id } } }.sorted())
        assertEquals(parts.map { it.atMillis }.sorted(), parts.map { it.atMillis })
    }

    @Test
    fun kestrelsOwnRequestsOfOnePurposeAreOnePartUntilSomethingElseComes() {
        val log = SampleLogs().at("2026-12-30T08:00:00")
        repeat(3) { log.request("GET", "github.com", "/model-download", 0, 100) }
        log.request("GET", "api.github.com", "/update-check", 0, 5).request("GET", "huggingface.co", "/model-download", 0, 100)

        assertEquals(listOf(3, 1, 1), NetworkStory.of(log.network()).map { it.events.size })
    }

    @Test
    fun theRoundsOfOneRequestAreOnePartUnlessAnotherStandsBetweenThem() {
        val log = SampleLogs()
        for ((minute, words) in listOf("Call Ana", "Call Ana", "Call Mila", "Call Ana").withIndex()) log.task("2026-12-30T09:0$minute:00", words).asksModel("home {}")
        val parts = NetworkStory.of(log.network())
        val requests = parts.zip(listOf("Call Ana", "Call Ana", "Call Mila", "Call Ana")).associate { (part, words) -> part.task!! to words }

        assertEquals(listOf(2, 1, 1), NetworkStory.joined(parts, requests).map { it.events.size })
        assertEquals(4, NetworkStory.joined(parts, emptyMap()).size)
    }

    @Test
    fun aRequestSaysInPlainWordsWhyItGotNoAnswer() {
        assertNull(NetworkWords.reason(event("GET", "/")))
        assertEquals("The server was busy, or a limit was reached.", NetworkWords.reason(event("POST", "/", status = 429)))
        assertEquals("The server had a problem.", NetworkWords.reason(event("POST", "/", status = 503)))
        assertEquals("The server didn't answer in time.", NetworkWords.reason(event("GET", "/", status = null, outcome = NetworkOutcome.FAILED, detail = "SocketTimeoutException")))
        assertEquals("Kestrel doesn't allow this address, so it sent nothing.", NetworkWords.reason(event("GET", "/", status = null, outcome = NetworkOutcome.BLOCKED)))
    }

    @Test
    fun aRunningOrABlockedRequestCountsNoBytes() {
        val running = event("POST", "/", outcome = NetworkOutcome.RUNNING).copy(requestBytes = null, responseBytes = null)

        assertNull(Traffic.of(listOf(running, event("GET", "/", status = null, outcome = NetworkOutcome.BLOCKED))))
        assertEquals(Traffic(10, 20), Traffic.of(listOf(running, event("POST", "/"))))
    }

    @Test
    fun theRequestOfATaskIsTheOneBeforeItsNetworkRequests() {
        val log = SampleLogs().task("2026-12-30T09:00:00", "Call Ana").asksModel("home {}").end("FINISHED")
            .task("2026-12-30T09:05:00", "Call Mila").asksModel("home {}").asksModel("home {}")
        val (ana, mila) = NetworkStory.of(log.network()).map { it.task!! }

        fun found(task: String) = RequestFinder(task).also { finder -> log.activity().all(finder::visit) }.request

        assertEquals("Call Mila", found(mila))
        // Read back from the end, Mila's request comes first, so that a task without one never gets another's.
        assertNull(found(ana))
    }
}
