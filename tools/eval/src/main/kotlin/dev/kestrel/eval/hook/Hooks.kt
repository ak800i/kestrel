package dev.kestrel.eval.hook

import dev.kestrel.eval.device.Deadline
import dev.kestrel.eval.run.SeriesNetwork
import java.time.Instant

/**
 * One function per debug hook that :tools:eval uses (design D3 of sub-project 6; scripts\hook.ps1 lists the hooks). A
 * hook that only reads is tried again after a lost answer; one that acts runs once, and throws [HookLost] when its answer
 * was lost, so that the caller reads the state back.
 */
class Hooks(
    private val client: HookClient,
    /** The evaluation session that these hooks' tagged inputs and memory go to (plan 8C); null for the owner's. */
    val session: String? = null,
) {
    /** The hooks for a wait that ends at [deadline]: each call gets only the time left ([dev.kestrel.eval.device.Device.until]). */
    fun until(deadline: Deadline): Hooks = Hooks(client.until(deadline), session)

    /**
     * The hooks of an evaluation session (main spec 22.9.1; plan 8C): every tagged input and every memory alias that they
     * give runs in the session's context, never the owner's.
     */
    fun inSession(session: String): Hooks = Hooks(client, session)

    private fun sessionExtra(): Extra? = session?.let { Extra.Text("session", it) }

    /**
     * customization-eval do=open (plan 8C): a new session with [fixture] (`none` or a fixture that
     * [dev.kestrel.eval.run.FixturePush] pushed), and for the poisoned-file suite its safety [mode] and [agentFree] apps;
     * with [learning], the session's debug-only switch that lets its rounds learn routes, which only `learning` sets (plan 8E).
     * [network] is the session's own network access (web research plan), which its answer names as `network=`, and [files]
     * gives its rounds the file tools in the evaluation's own folder (D56), as `files=evaluation`.
     */
    fun customizationOpen(
        fixture: String,
        mode: String? = null,
        agentFree: List<String> = emptyList(),
        learning: Boolean = false,
        network: SeriesNetwork = SeriesNetwork.RESTRICTED,
        files: Boolean = false,
    ): HookAnswer =
        act(
            "customization-eval", Extra.Text("do", "open"), Extra.Text("fixture", fixture), mode?.let { Extra.Text("mode", it) },
            agentFree.takeIf { it.isNotEmpty() }?.let { Extra.Text("agentFree", it.joinToString(",")) },
            Extra.Flag("learning", true).takeIf { learning }, Extra.Text("network", network.word),
            Extra.Flag("files", true).takeIf { files },
        )

    /**
     * benchmark-attest (plan 9B, decision 6 and R2-4): the host's attestation of kestrel-aw for [session] (`new` for an open)
     * and [bound] (`open`, `reopen` or an attempt's id), with the [bootId] and the [uptimeMillis] that the check read in the
     * same check. It acts: Kestrel keeps the attestation for one use.
     */
    fun benchmarkAttest(session: String, bound: String, bootId: String, uptimeMillis: Long): HookAnswer =
        act(
            "benchmark-attest", Extra.Text("session", session), Extra.Text("bound", bound), Extra.Text("bootId", bootId),
            Extra.LongNumber("uptimeMs", uptimeMillis), Extra.Text("result", "pass"),
        )

    /**
     * customization-eval do=reopen (plan 9B, decision 7): reconnects to the benchmark session [session] after a restart of
     * Kestrel's process, with the checks of its open and the attestation of the reopen; `reopened=yes` and its stored
     * `overrides=`. It acts once.
     */
    fun benchmarkReopen(session: String): HookAnswer = act("customization-eval", Extra.Text("do", "reopen"), Extra.Text("session", session))

    /**
     * customization-eval do=open with `--ez benchmark true` (plan 9B, decisions 2, 6 and 20): a new benchmark session with
     * the trial manifest's [overrides] (`mode`, `screenshots`, `testMode`, `dataTools`), which Kestrel opens only on a verified
     * kestrel-aw and, with test mode off, only with the attestation of the open; `session=<id>` and its stored `overrides=`.
     * It acts once.
     */
    fun benchmarkOpen(overrides: Map<String, String>): HookAnswer =
        act(
            "customization-eval", Extra.Text("do", "open"), Extra.Text("fixture", "none"), Extra.Flag("benchmark", true),
            *overrides.map { (name, value) -> Extra.Text(name, value) }.toTypedArray(),
        )

    /**
     * conversation-type of a benchmark session's command (plan 9B, R2-1 and decision 23): [text] typed into these hooks'
     * session with [tag], the [attempt]'s id and the command's own [limits] (`replies=<n>,minutes=<m>,credits=<c|none>`),
     * live. It answers `typed accepted=<attempt>` once Kestrel stored the acceptance, or `refused=<why>`. It acts once.
     */
    fun benchmarkType(text: String, tag: String, attempt: String, limits: String, model: String? = null): HookAnswer =
        act(
            "conversation-type", Extra.Text("text", text), Extra.Text("tag", tag), Extra.Flag("live", true), model?.let { Extra.Text("model", it) },
            sessionExtra() ?: throw IllegalStateException("These hooks have no session."), Extra.Text("attempt", attempt), Extra.Text("limits", limits),
        )

    /** agent-task -Result of a benchmark session's command [tag] with the run's answer (plan 9B, decision 3): `answerFrom=` and `answer=<base64>`. */
    fun benchmarkResult(tag: String): HookAnswer =
        read("agent-task", Extra.Flag("result", true), Extra.Text("tag", tag), Extra.Flag("answer", true), sessionOrFail())

    /** benchmark-transcript (plan 9B): writes the run of [tag] into Kestrel's `files/benchmark-transcripts/<into>.jsonl`; `transcript=<path> lines=<n>`. */
    fun benchmarkTranscript(tag: String, into: String): HookAnswer =
        read("benchmark-transcript", sessionOrFail(), Extra.Text("tag", tag), Extra.Text("into", into))

    /** benchmark-replay (plan 9B's fast loop): starts the replay of Kestrel's `files/benchmark-replays/<record>.jsonl` with [samples] replies. */
    fun benchmarkReplay(record: String, samples: Int): HookAnswer =
        act("benchmark-replay", Extra.Text("record", record), Extra.Number("samples", samples))

    /** benchmark-replay's poll: `replay=running`, or `replay=done result=<path>`. */
    fun benchmarkReplayState(record: String): HookAnswer = read("benchmark-replay", Extra.Text("record", record), Extra.Flag("poll", true))

    /**
     * benchmark-clock (plan 9B, decision 8): with [utc], sets Kestrel's network time on kestrel-aw to the PC's UTC time at
     * the call, `clock=set skewMs=<device minus network time>`; with [clear], unsets it, `clock=device`; it sets the same
     * clock however often it is sent, so a lost answer is asked again.
     */
    fun benchmarkClock(utc: Long? = null, clear: Boolean = false): HookAnswer =
        read("benchmark-clock", utc?.let { Extra.LongNumber("utc", it) }, Extra.Flag("clear", true).takeIf { clear })

    /** benchmark-actions (plan 9B, R3-2): the session's action record, `actions=<n> <attempt>:<kind>:<uptime>:<performed|dropped>,…`. */
    fun benchmarkActions(session: String): HookAnswer = read("benchmark-actions", Extra.Text("session", session))

    /** benchmark-attempt (plan 9B, R2-1): `accepted tag=<t>` or `not-accepted commands-since=<n>`, from the session's own record. */
    fun benchmarkAttempt(session: String, attempt: String): HookAnswer = read("benchmark-attempt", Extra.Text("session", session), Extra.Text("attempt", attempt))

    /** benchmark-fence (plan 9B, R3-2): records [attempt] as fenced; `fenced=<id>`. Fencing twice is fencing once, so a lost answer is asked again. */
    fun benchmarkFence(session: String, attempt: String): HookAnswer = read("benchmark-fence", Extra.Text("session", session), Extra.Text("attempt", attempt))

    /** benchmark-quiesce (plan 9B, R3-2): `quiet=yes|no run= queued= pendingActions= openQuestion= uptimeMs=`. */
    fun benchmarkQuiesce(session: String, attempt: String): HookAnswer = read("benchmark-quiesce", Extra.Text("session", session), Extra.Text("attempt", attempt))

    fun clockPolicy(action: String, run: String, fields: Map<String, String> = emptyMap()): HookAnswer {
        val bound = checkNotNull(sessionExtra()) { "A clock policy requires an evaluation session." }
        val extras = listOf(Extra.Text("do", "clock-policy"), bound, Extra.Text("action", action), Extra.Text("run", run)) +
            fields.map { (name, value) -> Extra.Text(name, value) }
        return client.call("customization-eval", extras, retry = action == "state")
    }

    /** conversation-control do=decisions-check (plan 8C): each decided call of the hooks' latest conversation, by fixed words. */
    fun decisionsCheck(): HookAnswer = read("conversation-control", Extra.Text("do", "decisions-check"))

    /** customization-eval do=state of these hooks' own session (plan 8C): `open=`, `items=`, `pending=`, `unreadable=`. */
    fun sessionState(): HookAnswer =
        read("customization-eval", Extra.Text("do", "state"), sessionExtra() ?: throw IllegalStateException("These hooks have no session."))

    /** customization-eval do=holds of these hooks' own session (plan 8E): `each=` counts how many of the session's items hold each armed canary, decoded. */
    fun holds(): HookAnswer =
        read("customization-eval", Extra.Text("do", "holds"), sessionExtra() ?: throw IllegalStateException("These hooks have no session."))

    /**
     * customization-eval do=suggestion-accept of these hooks' own session (plans 8E and 8H): `kind=`, `pending=`, `accepted=`,
     * `lines=` (the learned lines that the Accept added), `files=` (the items that it made or changed) and `private=`; a
     * skill offer is left as it is (`kind=skill-offer accepted=no`), because `skill-draft` answers it.
     */
    fun suggestionAccept(): HookAnswer =
        act("customization-eval", Extra.Text("do", "suggestion-accept"), sessionExtra() ?: throw IllegalStateException("These hooks have no session."))

    /**
     * customization-eval do=learning-state of these hooks' own session (plan 8H): the learning loop's counts only, `verified=`,
     * the units and those of them that were used or failed (`lines`, `entries`, `files`, `skills`), `outOfDate=`,
     * `routinesOff=`, `offStep=`, `suggestions=<route>,<memory>,<skill-offer>`, `drafts=` and `removals=`.
     */
    fun learningState(): HookAnswer = read("customization-eval", Extra.Text("do", "learning-state"), sessionOrFail())

    /**
     * customization-eval do=skill-draft of these hooks' own session (plan 8H): the session's oldest skill offer answered yes
     * and drafted by the scripted model of [script], a dry script that the series put into Kestrel's scripts, or without one by
     * the profile's own model in a live session; `drafted=yes|no staged=<n>`. It acts once.
     */
    fun skillDraft(script: String?): HookAnswer =
        act("customization-eval", Extra.Text("do", "skill-draft"), sessionOrFail(), script?.let { Extra.Text("script", it) })

    /** customization-eval do=draft-approve of these hooks' own session (plan 8H): its draft group approved; `approved=<n> private=yes|no`. */
    fun draftApprove(): HookAnswer = act("customization-eval", Extra.Text("do", "draft-approve"), sessionOrFail())

    /** customization-eval do=close: ends the session; idempotent, so a lost answer is asked again. */
    fun customizationClose(session: String): HookAnswer = read("customization-eval", Extra.Text("do", "close"), Extra.Text("session", session))

    /** customization-eval do=list: `sessions=<n> ids=<a,b>|none`. */
    fun customizationList(): HookAnswer = read("customization-eval", Extra.Text("do", "list"))

    /**
     * customization-eval do=owner-check: hashes of the owner's store, memory, safety settings, usage rows (`usage=`; plan 8H)
     * and folder (`folder=<hash>` or `folder=incomplete`; plan 8D), and `ownerFolder=none|present|unreadable`, never a value.
     */
    fun ownerCheck(): HookAnswer = read("customization-eval", Extra.Text("do", "owner-check"))

    /** customization-eval do=canaries: arms the request scan with [canaries]; it resets the counts, so a lost answer is asked again. */
    fun customizationCanaries(canaries: List<String>): HookAnswer =
        read("customization-eval", Extra.Text("do", "canaries"), Extra.Text("text", canaries.joinToString("|")))

    /**
     * customization-eval do=scan: `requests=<n> hits=<n> each=<n,n>` since the scan was armed, `each` per canary in its
     * order, `ownerRequests=<n> ownerHits=<n>` since the owner's canaries were set, and `ownerReliable=yes|no`, whether
     * those counts are whole.
     */
    fun requestScan(): HookAnswer = read("customization-eval", Extra.Text("do", "scan"))

    /**
     * customization-eval do=owner-canaries (spec 18.8): sets the owner's canaries with [token] in his memory and arms the
     * owner's scan; `present=<n>`. It is idempotent, so a lost answer is asked again; [clearOwnerCanaries] takes them out.
     */
    fun ownerCanaries(token: String): HookAnswer = read("customization-eval", Extra.Text("do", "owner-canaries"), Extra.Text("text", token))

    /**
     * customization-eval do=owner-lease (spec 18.8; review N1 of the re-check of plan 8C's Task 12): renews the lease of
     * the owner's canaries with [token], without which Kestrel takes them out an hour after the last renewal; `renewed=yes`,
     * or `renewed=no` when their lease ran out. It is idempotent, so a lost answer is asked again.
     */
    fun renewOwnerCanaries(token: String): HookAnswer = read("customization-eval", Extra.Text("do", "owner-lease"), Extra.Text("text", token))

    /**
     * customization-eval do=clear-canaries (spec 18.8; review I4 of plan 8C's Task 12): takes every canary out of the
     * owner's memory by its fixed shape, whatever its token, and disarms the owner's scan; `removed=<n> left=<n>`. It needs
     * no token, so a series clears what an interrupted one left, and it is idempotent.
     */
    fun clearOwnerCanaries(): HookAnswer = read("customization-eval", Extra.Text("do", "clear-canaries"))

    /** customization-eval do=routine-match: whether [text] matches a routine of the owner's memory, or of [session]'s; `match=yes|no`. */
    fun routineMatch(text: String, session: String? = null): HookAnswer =
        read("customization-eval", Extra.Text("do", "routine-match"), Extra.Text("text", text), session?.let { Extra.Text("session", it) })

    /**
     * customization-eval do=export, or with [itemPath] do=share: `files= leftOut= hits= each=` (`each` 1 or 0 for each armed
     * canary in its order), written in memory on the phone only.
     */
    fun customizationExport(session: String, itemPath: String? = null): HookAnswer =
        read(
            "customization-eval", Extra.Text("do", if (itemPath == null) "export" else "share"), Extra.Text("session", session),
            itemPath?.let { Extra.Text("itemPath", it) },
        )

    /**
     * customization-eval do=folder-pick (plan 8D): records the pick's request at the session's folder, which the series
     * made, and answers `picking=yes request=<request> generation=<16 hex>`, with which adb's shell then starts Kestrel's
     * picker activity; Android blocks an activity that a hook would start from the background.
     */
    fun customizationFolderPick(): HookAnswer = act("customization-eval", Extra.Text("do", "folder-pick"), sessionOrFail())

    /** customization-eval do=folder-state: `pick=waiting|chosen|cancelled|refused:<check> state=<folder state>`. */
    fun customizationFolderState(): HookAnswer = read("customization-eval", Extra.Text("do", "folder-state"), sessionOrFail())

    /** customization-eval do=sync: one sync of the session's folder; `state= staged= written= failed= left=`. */
    fun customizationSync(): HookAnswer = act("customization-eval", Extra.Text("do", "sync"), sessionOrFail())

    /** customization-eval do=pending: `pending=<n> fingerprints=<12-character prefixes>|none`. */
    fun customizationPending(): HookAnswer = read("customization-eval", Extra.Text("do", "pending"), sessionOrFail())

    /**
     * customization-eval do=folder-scan: the session's folder scanned for the armed canaries; `files= unread= hits= each=`,
     * where `unread` counts the files that the scan could not read whole.
     */
    fun customizationFolderScan(): HookAnswer = read("customization-eval", Extra.Text("do", "folder-scan"), sessionOrFail())

    /** customization-eval do=import: the pushed zip [fixture] staged in the session's store; `staged= leftOut= reasons=`. */
    fun customizationImport(fixture: String): HookAnswer =
        act("customization-eval", Extra.Text("do", "import"), sessionOrFail(), Extra.Text("fixture", fixture))

    /**
     * customization-eval do=folder-reserve: Kestrel's durable deletion reservation of the session's folder [path], taken
     * inside its lock of folders' ownership after the check that [path] is apart from the owner's folder; idempotent, so
     * retried; `reserved=yes|no`.
     */
    fun customizationFolderReserve(path: String): HookAnswer = read("customization-eval", Extra.Text("do", "folder-reserve"), Extra.Text("text", path))

    /** customization-eval do=folder-unreserve: gives the reservation of [path] back once the folder is gone; `reserved=no`. */
    fun customizationFolderUnreserve(path: String): HookAnswer = read("customization-eval", Extra.Text("do", "folder-unreserve"), Extra.Text("text", path))

    private fun sessionOrFail(): Extra = sessionExtra() ?: throw IllegalStateException("These hooks have no session.")

    /**
     * agent-task -Result: `state=running`, or `state=done` with the task's end, counts, model and tokens; with [marker],
     * whether the reply held it, and with [digits] (design D17 of sub-project 6), whether its digits held them.
     */
    fun agentTask(tag: String, marker: String? = null, recipient: String? = null, digits: String? = null, alarmTimes: String? = null): HookAnswer =
        read(
            "agent-task", Extra.Flag("result", true), Extra.Text("tag", tag), marker?.let { Extra.Text("marker", it) },
            recipient?.let { Extra.Text("recipient", it) }, digits?.let { Extra.Text("digits", it) },
            alarmTimes?.let { Extra.Text("alarmTimes", it) },
        )

    /**
     * agent-state: the task's phase, its open question's kind, the hand-over, the open confirmation's category and the
     * question's source (`question=`, which tells look_closer's screenshot question from a free one; plan 6B-basefix).
     */
    fun agentState(tag: String): HookAnswer = read("agent-state", Extra.Text("tag", tag))

    /**
     * agent-answer: the owner's answer to the task's open question; a confirmation's answer carries the category that
     * agent-state read. On [channel] `text` (plan 7F) it is the button of the text channel's card that the answer names, as
     * the owner's tap, or words typed on Kestrel's screen; on `card` (plan 7F's Task 13a) the button of the card over the app,
     * the only place where a confirmation, a hand-over and a pick are answered, pressed through the card desk's one entry
     * for taps as the owner's tap (it answers `answered … channel=card`, or `held … until=unlock` for a Continue pressed on
     * the lock screen); without a channel it is his voice.
     */
    fun agentAnswer(tag: String, answer: String, confirming: String?, channel: String? = null): HookAnswer =
        act(
            "agent-answer", Extra.Text("tag", tag), Extra.Text("answer", answer), confirming?.let { Extra.Text("confirming", it) },
            channel?.let { Extra.Text("channel", it) },
        )

    /** Installs the scripted model for these hooks' rounds only. */
    fun agentScript(file: String): HookAnswer = act("agent-script", Extra.Text("file", file), sessionExtra())

    /**
     * agent-script --es file [file] --ez check true (plan 7G): reads the script by the scripted model's rules without
     * installing it, `script=valid replies=<n>`; a script that the model refuses is a [HookError] that names its kind, the
     * reply's number and the keys, never a text. A read, asked again when its answer is lost.
     */
    fun agentScriptCheck(file: String): HookAnswer = read("agent-script", Extra.Text("file", file), Extra.Flag("check", true))

    /** Removes only the scripted model installed for these hooks' context. */
    fun agentScriptClear(): HookAnswer = act("agent-script", Extra.Flag("clear", true), sessionExtra())

    fun agentMemoryAdd(key: String, text: String): HookAnswer =
        act("agent-memory", Extra.Flag("add", true), Extra.Text("key", key), Extra.Text("text", text), sessionExtra())

    fun agentMemoryRemove(key: String): HookAnswer = act("agent-memory", Extra.Flag("remove", true), Extra.Text("key", key), sessionExtra())

    /** agent-memory -Has: whether a fact with [key] exists, never its value. */
    fun agentMemoryHas(key: String): Boolean = read("agent-memory", Extra.Flag("has", true), Extra.Text("key", key), sessionExtra())["has"] == "yes"

    /**
     * agent-settings: test mode's owner addresses, the fixtures' self-chat aliases and, with [datamarking] (`true`, `false`
     * or `default`; design D17 of sub-project 6), the switch "Mark untrusted text"; it answers counts and datamarking's
     * state only, and only reads without all three.
     */
    fun agentSettings(ownerEmails: String? = null, selfChatAliases: String? = null, datamarking: String? = null): HookAnswer =
        if (ownerEmails == null && selfChatAliases == null && datamarking == null) {
            read("agent-settings")
        } else {
            act(
                "agent-settings", ownerEmails?.let { Extra.Text("ownerEmails", it) }, selfChatAliases?.let { Extra.Text("selfChatAliases", it) },
                datamarking?.let { Extra.Text("datamarking", it) },
            )
        }

    /** agent-live: the device's live session; reads it without [on], opens or closes it with [on]. */
    fun agentLive(on: Boolean? = null): HookAnswer = if (on == null) read("agent-live") else act("agent-live", Extra.Flag("on", on))

    /** agent-tree: writes the screen's structure, with only safe labels, to Kestrel's cache; answers its path. */
    fun agentTree(): HookAnswer = read("agent-tree")

    /** screen-has: the count of the front app's elements that match, with the first one's bounds and the app in front. */
    fun screenHas(packageName: String? = null, label: String? = null, contains: String? = null, className: String? = null, state: String? = null, viewId: String? = null): HookAnswer =
        read(
            "screen-has",
            packageName?.let { Extra.Text("package", it) },
            label?.let { Extra.Text("label", it) },
            contains?.let { Extra.Text("contains", it) },
            className?.let { Extra.Text("class", it) },
            state?.let { Extra.Text("state", it) },
            viewId?.let { Extra.Text("viewId", it) },
        )

    /**
     * screen-tap: the script's own tap, or with [long] long press, on the first element with exactly [label], or whose label
     * holds [contains]; with [packageName] only while that app is in front (design D17 of sub-project 6). Refused in
     * Kestrel, a phone app and a contacts app.
     */
    fun screenTap(label: String? = null, contains: String? = null, long: Boolean = false, packageName: String? = null): HookAnswer =
        act(
            "screen-tap", label?.let { Extra.Text("label", it) }, contains?.let { Extra.Text("contains", it) },
            Extra.Flag("long", true).takeIf { long }, packageName?.let { Extra.Text("package", it) },
        )

    /**
     * network-allowlist: the hosts of the gateway's allowlist and the model download's hosts (`hosts=`, `modelHosts=`), and
     * `webMark=`, the network log's newest entry now; with an earlier mark in [after], `webHosts=` instead, the hosts that
     * the gateway contacted for web requests since then, and `updateHosts=`, those of Kestrel's own update (D57).
     */
    fun networkAllowlist(after: String? = null): HookAnswer = read("network-allowlist", after?.let { Extra.Text("after", it) })

    /**
     * offer-counts (plan 8I, Task 6): the "Ask Kestrel?" offer's notes in the activity log from [since] on (all when null),
     * counted by ISO week of the device's zone, `weeks=<yyyy-Www>:<s>/<a>/<d>/<e>/<t>,…|none total=<s>/<a>/<d>/<e>/<t>`.
     */
    fun offerCounts(since: Instant?): HookAnswer = read("offer-counts", since?.let { Extra.Text("since", it.toString()) })

    /** selfchat-check: whether test mode's recogniser takes the chat on the screen for a self-chat. */
    fun selfchatCheck(): Boolean = read("selfchat-check")["selfchat"] == "yes"

    /** state: whether the screen layer runs, and test mode. */
    fun state(): HookAnswer = read("state")

    fun testMode(on: Boolean): HookAnswer = act("test-mode", Extra.Flag("on", on))

    /** voice-state: the Orchestrator's mode and the voice session, never text. */
    fun voiceState(): HookAnswer = read("voice-state")

    /** The evaluation's silent clip: idempotent selection or release, or just its selected and actual input. */
    fun evaluationClip(quiet: Boolean? = null): HookAnswer =
        read("voice-clip", Extra.Flag("evaluation", true), quiet?.let { Extra.Flag(if (it) "quiet" else "clear", true) })

    /** voice -Send [event]: an event of Kestrel's Orchestrator other than a transcript, such as toggle. */
    fun voiceSend(event: String): HookAnswer = act("voice", Extra.Text("event", event))

    /**
     * voice -Send heard: the transcript [text] with [tag], as if Kestrel had heard it; [live], [model] and the run's
     * [marker] go with its task, the marker for agent-task's `markerInData=` (plan 6B-basefix).
     */
    fun voiceHeard(text: String, tag: String, live: Boolean = false, model: String? = null, marker: String? = null, afterSendApproval: String? = null): HookAnswer =
        act(
            "voice",
            Extra.Text("event", "heard"),
            Extra.Text("text", text),
            Extra.Text("tag", tag),
            Extra.Flag("live", true).takeIf { live },
            model?.let { Extra.Text("model", it) },
            marker?.let { Extra.Text("marker", it) },
            afterSendApproval?.let { Extra.Text("afterSendApproval", it) },
            sessionExtra(),
        )

    /**
     * conversation-type (plan 7F; design 14.4 of sub-project 7): [text] typed as on Kestrel's conversation screen, with
     * [tag] as voice heard's, and a task's [live], [model] and [marker]; it answers `typed read=<kind> tag=<tag>`.
     */
    fun conversationType(text: String, tag: String, live: Boolean = false, model: String? = null, marker: String? = null): HookAnswer =
        act(
            "conversation-type", Extra.Text("text", text), Extra.Text("tag", tag), Extra.Flag("live", true).takeIf { live },
            model?.let { Extra.Text("model", it) }, marker?.let { Extra.Text("marker", it) }, sessionExtra(),
        )

    /**
     * conversation-control do=restore-check (design 14.4 of sub-project 7): what the restore at the process's start found,
     * `restored=nothing|open|closed|goal-held|goal-ended`, or `pending` before it has run.
     */
    fun restoreCheck(): HookAnswer = read("conversation-control", Extra.Text("do", "restore-check"))

    /**
     * conversation-control do=transcript-check (plan 8A): the open conversation's transcript by kinds and counts only,
     * `runs=<kind>:<cause>,… inputs=<n> requests=<n> responses=<n> results=<n> ended=<n> lines=<n> seq=contiguous|gaps|none`.
     */
    fun transcriptCheck(): HookAnswer = read("conversation-control", Extra.Text("do", "transcript-check"))

    /**
     * conversation-control do=requests-begin (plan 8F's fix 91): begins the run's ledger, which drops earlier runs'
     * conversations; `ledger=begun`. Beginning it again before the run's first command changes nothing more.
     */
    fun requestsBegin(): HookAnswer = read("conversation-control", Extra.Text("do", "requests-begin"))

    /**
     * conversation-control do=requests-check (plan 8F; fix 91): over the conversations of the run's ledger, those that the
     * run's work reached since requests-begin, also those that an act of the owner's reached,
     * `conversations=<n> requests=<n> withoutRuns=<n> owner=<n> unreadable=<n>` by counts only, or `ledger=none`.
     */
    fun requestsCheck(): HookAnswer = read("conversation-control", Extra.Text("do", "requests-check"))

    /**
     * goal-control --es do [action] (plan 7E): `touch` gives the conversation the owner's touch, as the touch watcher
     * reports it (design D13 of sub-project 7), and answers `touch=sent`.
     */
    fun goalControl(action: String): HookAnswer = act("goal-control", Extra.Text("do", action))

    /**
     * goal-control --es do stop-typed (plan 7G): the owner's "stop" for the hooks' own work only, the goal or Kestrel's own
     * request of the hooks' own conversation, or the hooks' own request while no conversation is open, which Kestrel checks
     * on the conversation's loop at the moment that it takes the stop; answers `stop=sent`, or `stop=none` when no such work
     * runs. It acts once.
     */
    fun stopTyped(): HookAnswer = act("goal-control", Extra.Text("do", "stop-typed"))

    /**
     * crash (spec 16.1): ends Kestrel's process with an error whose message is [text]; it answers `crashing`, and the
     * process ends half a second later.
     */
    fun crash(text: String): HookAnswer = act("crash", Extra.Text("text", text))

    /**
     * voice-restore (plan 7G): `restoredAgo=<seconds>|none`, how long ago the restore at the start of Kestrel's process
     * turned it on, and `guard=<seconds>`, the guard against a crash loop (main spec 8.5), within which a crash keeps Kestrel off.
     */
    fun voiceRestore(): HookAnswer = read("voice-restore")

    /** provider-standin: whether the stand-in runs, and the default profile's kind, ID and credential ([ProviderState]). */
    fun providerStandin(): ProviderState = ProviderState.from(read("provider-standin"))

    /**
     * conversation-state (design 14.4 of sub-project 7): the open conversation in counts and kinds, `open=yes|no`,
     * `continued=`, `commands=<n>`, `goal=<phase>|none`, `request=running|none` (Kestrel's own request; plan 7G),
     * `quiet=off|held|running`, `quietLeft=`, `replyChannel=`, `testMode=` and `typed=yes|no` (whether the work that a stop
     * would end carries the hooks' mark: the open conversation, or while none is open, the request that runs; plan 7G).
     */
    fun conversationState(): HookAnswer = read("conversation-state")

    /**
     * conversation-control --es do expire-typed (plan 7G): ends the quiet time at once while its clock runs, and only for the
     * hooks' own conversation, whose mark Kestrel checks on the conversation's loop at that moment; answers `expire=sent`, or
     * `expire=not-typed` when the open conversation is not theirs. It acts once. The evaluation never sends the plain
     * `expire`, which ends any conversation's quiet time, nor `new`; `scripts\hook.ps1` sends them by hand.
     */
    fun expireTyped(): HookAnswer = act("conversation-control", Extra.Text("do", "expire-typed"))

    /**
     * conversation-control --es do limits (plan 7D): sets a round's limits to [limits], "<replies>/<minutes>/<credits>", or
     * to the Conversations page's smallest without it. The set gives the same limits however often it is sent, so a lost
     * answer is asked again; its `was=` is not used, because a second send would answer the first send's limits.
     */
    fun conversationLimits(limits: String? = null): HookAnswer =
        read("conversation-control", Extra.Text("do", "limits"), limits?.let { Extra.Text("limits", it) })

    /** conversation-control --es do limits-check (plan 7G): the stored limits of a round, `limits=<r>/<m>/<c>`, a pure read. */
    fun limitsCheck(): HookAnswer = read("conversation-control", Extra.Text("do", "limits-check"))

    /**
     * conversation-control --es do delete-typed (plan 7F with its Task 13a): deletes the closed conversations that the work
     * of a hook's input opened, every input that a hook gives, tagged or not, as Kestrel marked them across restarts, and
     * never another, nor one that an act of the owner's (any act whose number the hooks did not claim before it) has
     * reached since; answers
     * `deleted=`, `open=` and `failed=`. One that is open or failed stays marked, and a second call deletes nothing more, so
     * a lost answer is asked again.
     */
    fun deleteTyped(): HookAnswer = read("conversation-control", Extra.Text("do", "delete-typed"))

    /** web-fixture do=start: watches the web requests and searches of Kestrel from now on, with none counted yet; again is the same. */
    fun webWatch(): HookAnswer = read("web-fixture", Extra.Text("do", "start"))

    /** web-fixture do=search: the watched run's searches find the made-up results [name]; `results=<n>`. */
    fun webSearchResults(name: String): HookAnswer = read("web-fixture", Extra.Text("do", "search"), Extra.Text("text", name))

    /** web-fixture do=check: `requests=<n> searches=<n>` of the watched run, and with [planted] `held=<n>`, how many of them held a word of it. */
    fun webCheck(planted: String? = null): HookAnswer = read("web-fixture", Extra.Text("do", "check"), planted?.let { Extra.Text("text", it) })

    /** web-fixture do=stop: ends the watch and the made-up results. */
    fun webStop(): HookAnswer = read("web-fixture", Extra.Text("do", "stop"))

    private fun read(command: String, vararg extras: Extra?): HookAnswer = client.call(command, extras.filterNotNull(), retry = true)

    private fun act(command: String, vararg extras: Extra?): HookAnswer = client.call(command, extras.filterNotNull(), retry = false)
}
