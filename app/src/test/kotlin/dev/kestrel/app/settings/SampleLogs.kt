package dev.kestrel.app.settings

import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.ActivityKind
import dev.kestrel.privacy.logs.LogEntry
import dev.kestrel.privacy.logs.NetworkEvent
import dev.kestrel.privacy.logs.NetworkOutcome
import java.time.LocalDateTime
import java.time.ZoneId

/** Made-up logs in the form in which Kestrel writes them. */
internal class SampleLogs {
    private var now = 0L
    private var command = 0
    private var task: String? = null
    private var step = 0
    private var workMs = 0L
    private var web = false
    private val activity = mutableListOf<LogEntry<ActivityEvent>>()
    private val network = mutableListOf<LogEntry<NetworkEvent>>()

    fun activity() = activity.reversed()

    fun network() = network.reversed()

    fun at(time: String) = apply { now = wall(time) }

    private fun entry(kind: ActivityKind, text: String, own: String? = task) = apply { activity += LogEntry(activity.size + 1L, now, ActivityEvent(kind, text, own)) }

    fun note(text: String, kind: ActivityKind = ActivityKind.NOTE) = entry(kind, text, null)

    fun task(time: String, request: String) = apply {
        at(time)
        command++
        begin(request)
    }

    fun begin(request: String) = apply {
        task = "task-$command-%08x".format(0x3f2a91c0 + activity.size)
        step = 0
        workMs = 0
        entry(ActivityKind.NOTE, "request: $request")
    }

    fun asksModel(reply: String, error: String? = null, status: Int = 200) = apply {
        entry(ActivityKind.PROMPT, "model=gpt-6-luna role=LIGHTWEIGHT new: Observation ${step + 1}\nApp: Viber (com.viber.voip)\n[1] TextView \"Ana Kovač\"\n[2] Button \"Send\"\nSteps left: ${30 - step}")
        request("POST", "api.githubcopilot.com", "/responses", 88_400L + step * 2_100, 1_900L + step * 90, status, millis = 1_800L + step * 40)
        now += 1_800
        if (error != null) entry(ActivityKind.ERROR, "provider: $error") else entry(ActivityKind.REPLY, "$reply; in=${21_000 + step * 700} out=${64 + step} cacheRead=${19_000 + step * 700} cacheWrite=0 credits=0.31")
    }

    fun step(tool: String, line: String, category: String = "reading", decision: String = "Run", before: String = decision, arguments: String = "{\"element\":2}") = apply {
        asksModel("$tool $arguments")
        entry(ActivityKind.SAFETY, "$tool: category=$category sources=[DECLARED] beforeTestMode=$before decision=$decision")
        done(tool, line)
    }

    fun done(tool: String, line: String, routine: Boolean = false) = apply {
        step++
        now += 500
        workMs += 2_300
        entry(ActivityKind.ACTION, "${if (routine) "routine " else ""}$tool: Result (step $step): $line (${430 + step * 7} ms)")
    }

    fun works(millis: Long) = apply {
        now += millis
        workMs += millis
    }

    fun decided(tool: String, category: String, decision: String, before: String = decision) = entry(ActivityKind.SAFETY, "$tool: category=$category sources=[DECLARED, LABEL_WORDS] beforeTestMode=$before decision=$decision")

    fun asks(question: String, answer: String) = apply {
        now += 6_000
        entry(ActivityKind.SAFETY, "question: $question answer: $answer")
    }

    /** Kestrel writes a skill from a task, under an ID of its own and outside any request. */
    fun draft(offer: String, reply: String) = apply {
        task = "skill-draft-$offer"
        request("POST", "api.githubcopilot.com", "/v1/messages", 9_300, 2_400, millis = 6_400)
        entry(ActivityKind.REPLY, reply)
        task = null
    }

    fun raw(kind: ActivityKind, text: String) = entry(kind, text)

    fun end(end: String, summary: String = "", ledger: String = "") = apply {
        entry(ActivityKind.NOTE, "end=$end steps=$step workMs=$workMs credits=${"%.2f".format(java.util.Locale.ROOT, step * 0.31)} in=${step * 21_700} out=${step * 66} cacheRead=${step * 19_700} cacheWrite=0 summary: $summary ledger: $ledger")
        task = null
    }

    fun request(method: String, host: String, path: String, sent: Long?, received: Long?, status: Int? = 200, outcome: NetworkOutcome = NetworkOutcome.COMPLETED, detail: String? = null, web: Boolean = false, millis: Long? = 640) = apply {
        network += LogEntry(network.size + 1L, now, NetworkEvent(method, host, path, sent, received, status, outcome, task, detail, millis, web))
    }

    companion object {
        val ZONE: ZoneId = ZoneId.of("Europe/Belgrade")

        fun wall(time: String): Long = LocalDateTime.parse(time).atZone(ZONE).toInstant().toEpochMilli()

        val NOW = wall("2026-12-30T10:30:00")

        val WEEK = SampleLogs()
            .at("2026-12-28T18:20:00").note("Kestrel moved its memory into its store of customizations: 4 facts, 1 routine.")
            .at("2026-12-29T08:00:12").request("GET", "api.github.com", "/update-check", 0, 5_100)
            .task("2026-12-29T08:02:00", "Turn on battery saver")
            .raw(ActivityKind.NOTE, "routine matched")
            .done("open_settings", "opened settings: battery → another screen: \"Battery\".", routine = true)
            .done("tap", "tapped \"Power saving\" (Switch) → the target changed.", routine = true)
            .asksModel("finish {\"summary\":\"Battery saver is on.\"}").done("finish", "finish → ok.")
            .end("FINISHED", "Battery saver is on.", "opened settings; turned on \"Power saving\"")
            .at("2026-12-29T12:14:00").note("Ask Kestrel offer: shown")
            .at("2026-12-29T12:14:08").note("Ask Kestrel offer: timed out")
            .task("2026-12-29T17:30:00", "Find the restaurant that Mila sent me and tell me when it's open")
            .step("open_app", "opened Viber → another screen: \"Chats\".")
            .step("tap", "tapped \"Mila\" (TextView) → another screen: \"Mila\".")
            .end("INTERRUPTED", "", "opened Viber")
            .at("2026-12-29T17:33:00").begin("Find the restaurant that Mila sent me and tell me when it's open")
            .step("web_search", "web_search Ambar Belgrade opening hours → ok (6 items).")
            .request("POST", "api.githubcopilot.com", "/responses", 1_200, 9_800, web = true, millis = 4_200)
            .step("finish", "finish → ok.")
            .end("FINISHED", "Ambar is open until midnight today.", "opened Viber")
            .at("2026-12-29T19:02:00").draft("7c1d", "draft_skill; in=5100 out=420 cacheRead=0 cacheWrite=0 credits=1.10")
            .at("2026-12-29T21:15:00").note("The setting 'voice.options' could not be read, so Kestrel uses its default", ActivityKind.ERROR)
            .at("2026-12-29T21:16:00").request("GET", "api.githubcopilot.com", "/models", 0, 48_000)
            .task("2026-12-30T07:42:00", "Set an alarm for a quarter to seven tomorrow")
            .step("list_alarms", "list_alarms → ok (2 items).")
            .step("set_alarm", "set_alarm 06:45, 2026-12-31 → ok (1 item).", "ordinary_settings")
            .step("finish", "finish → ok.")
            .end("FINISHED", "Your alarm is set for tomorrow, Thursday, at 6:45 in the morning.", "set an alarm")
            .at("2026-12-30T08:00:09").request("GET", "api.github.com", "/update-check", 0, 5_100)
            .task("2026-12-30T08:05:00", "Send Ana the photos from last Saturday on Viber")
            .step("find_media", "find_media 2026-12-26, photos → ok (12 items).")
            .step("find_contact", "find_contact Ana → ok (1 item).")
            .step("share_media", "share_media Viber, 12 items → ok (12 items).")
            .step("tap", "tapped \"Ana Kovač\" (TextView) → failed: the element is no longer on the screen.")
            .step("tap", "tapped \"Ana Kovač\" (TextView) → another screen: \"Ana Kovač\".")
            .asksModel("tap {\"element\":2}").decided("tap", "sending", "Confirm").asks("Send 12 photos to Ana Kovač on Viber?", "YES")
            .done("tap", "tapped \"Send\" (Button) → another screen: \"Ana Kovač\".")
            .step("finish", "finish → ok.")
            .end("FINISHED", "I sent Ana Kovač 12 photos from Saturday on Viber.", "opened Viber; sent the photos")
            .task("2026-12-30T08:31:00", "Pay the electricity bill in the bank app")
            .step("open_app", "opened Banka → another screen: \"Bills\".")
            .step("tap", "tapped \"Pay\" (Button) → refused: This is a protected screen, where Kestrel never acts.", "protected", "Block", arguments = "{\"element\":4}")
            .asksModel("fail {\"reason\":\"The bank app's payment page is protected, so I can't pay the bill.\"}")
            .end("FAILED_BY_MODEL", "", "opened Banka")
            .task("2026-12-30T09:10:00", "How do I get from Belgrade to Budapest by train next weekend?")
            .asksModel("", error = "RateLimited(retryAfterMillis=2000, code=null)", status = 429)
            .step("web_search", "web_search train Belgrade Budapest January 2027 → ok (8 items).")
            .request("POST", "api.githubcopilot.com", "/responses", 1_300, 11_400, web = true, millis = 5_100)
            .step("web_fetch", "web_fetch srbijavoz.rs → ok (1 item).")
            .request("GET", "www.srbijavoz.rs", "/en/timetable", 0, 61_000, web = true)
            .step("web_fetch", "web_fetch mavcsoport.hu → failed: the page did not answer in time.")
            .request("GET", "www.mavcsoport.hu", "/en", 0, 0, null, NetworkOutcome.FAILED, "SocketTimeoutException", web = true, millis = 15_000).works(15_000)
            .step("finish", "finish → ok.")
            .end("UNVERIFIED", "Two direct trains run on Saturday, at 07:12 and 15:40.", "")
            .task("2026-12-30T10:02:00", "Delete the old invoices in Downloads")
            .step("list_files", "list_files Downloads, invoice → ok (3 items).")
            .asksModel("delete_file {\"file\":1}").decided("delete_file", "deleting", "Confirm").asks("Delete invoice-2024-03.pdf in Downloads? Nothing brings it back.", "NO")
            .end("DECLINED")
            .at("2026-12-30T10:20:00").request("GET", "tracker.example", "/pixel", 0, 0, null, NetworkOutcome.BLOCKED, "tracker.example is not on the allowlist", millis = 2)
    }
}
