package dev.kestrel.app.debug

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.telecom.TelecomManager
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.agent.guidance.MemorySource
import dev.kestrel.agent.guidance.MemoryWrite
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.MediaKinds
import dev.kestrel.app.AppGraph
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.agent.RoundEvidences
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.app.orchestrator.Event
import dev.kestrel.app.settings.AdvancedSettings
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.customization.memory.EntryText
import dev.kestrel.customization.memory.MemoryWriter
import dev.kestrel.datatools.AndroidDataPort
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.EmergencyGuard
import dev.kestrel.safety.SelfChats
import dev.kestrel.screen.act.ActionResult
import dev.kestrel.screen.act.TouchBranch
import dev.kestrel.screen.act.TouchRule
import dev.kestrel.screen.act.TouchSource
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.time.LocalDate

/**
 * The agent's debug hooks of plan 5B (design D28 of sub-project 5; plan-5b-interfaces.md, section 4), which
 * :tools:eval (sub-project 6) and plan 5C's sittings use: a tagged task's result and state, its answers, the scripted model,
 * the cache fields, the touch rule, test mode's names, test aliases, one data tool's counts, test mode's recogniser, the
 * screen's structure and a script's own tap. Each answers one line of `name=value` pairs, never screen text, a prompt,
 * a reply, a name or a tool's arguments; [AgentHookAnswers] builds the lines. A tag names the conversation's command that
 * its transcript started (plan 7D): a goal's round or Kestrel's own request, whose outcome the engine keeps.
 */
internal class AgentTaskHooks(private val graph: AppGraph, private val context: Context) {
    // agent-task -Result -Tag k [--es marker] [--es recipient] [--es digits] [--ez answer true --es session s]; the run's
    // answer text only for a command of a benchmark session on kestrel-aw (plan 9B, decision 3).
    suspend fun task(extras: Bundle): String {
        if (!extras.getBoolean(EXTRA_RESULT, false)) throw HookError("add --ez result true")
        val (tag, number) = taggedTask(extras)
        val answering = extras.getBoolean(EXTRA_ANSWER, false)
        if (answering) benchmarkCommand(extras.getString(EXTRA_SESSION), tag)
        val outcome = graph.conversations.outcome(number) ?: return "state=running"
        val round = graph.goalEnvironment.evidences?.of(number) ?: RoundEvidences.Evidence()
        val ended = AgentHookAnswers.Ended(outcome.report, outcome.answer, round.touches, round.signals, round.witness, round.touchTimes)
        val line = AgentHookAnswers.result(ended, extras.getString(EXTRA_MARKER), extras.getString(EXTRA_RECIPIENT), extras.getString(EXTRA_DIGITS), extras.getString("alarmTimes")) + AuditReasons.line()?.let { " auditRejected=$it" }.orEmpty()
        return if (answering) "$line ${BenchmarkAnswer.line(BenchmarkAnswer.of(outcome.report.answer, outcome.report.summary, outcome.report.said))}" else line
    }

    // Refuses unless [tag] names a command of the benchmark session [session] on kestrel-aw (plan 9B).
    private suspend fun benchmarkCommand(session: String?, tag: String) {
        BenchmarkDevice.refusal()?.let { throw HookError("the run's answer is a benchmark session's, on kestrel-aw only: $it") }
        val sessions = BenchmarkSessions.install(graph, context.filesDir)
        sessions.overrides(session ?: throw HookError("the run's answer is a benchmark session's: add --es session"))
        if (sessions.record(session).accepted.none { it.tag == tag }) throw HookError("the tag $tag names no command of the benchmark session $session")
    }

    // agent-answer -Tag k --es answer <yes|no|confirm|cancel|continue|n|text:…> [--es confirming <category>]
    // [--es channel text|card], as the owner's voice would answer, with --es channel text as he answers on the conversation
    // screen's copy of the card, and with --es channel card as he taps the card over the app (Task 13a); an answer to a
    // confirmation other than no or cancel needs the category that agent-state read.
    suspend fun answer(extras: Bundle): String {
        val (tag, number) = taggedTask(extras)
        val reply = extras.getString(EXTRA_ANSWER) ?: throw HookError("add --es answer with yes, no, confirm, cancel, continue, a number or text:<words>")
        if (reply == TIMEOUT) return timeout(tag, number)
        val words = AgentHookAnswers.words(reply) ?: throw HookError("add --es answer with yes, no, confirm, cancel, continue, a number or text:<words>")
        if (VoiceHooks.refused(words, Build.HARDWARE)) throw HookError(VoiceHooks.YES_CALL_REFUSED)
        val view = graph.conversations.view.value
        val asking = view.asking.takeIf { view.command == number }
        val question = view.question.takeIf { view.command == number }
        val handedOver = view.command == number && view.goal == GoalPhase.HANDED_OVER
        // A script never answers another task's question (design D28; review C2-I3).
        if (asking == null && !handedOver) throw HookError("the task of tag $tag asks nothing")
        val confirming = graph.conversations.owner.confirming?.takeIf { asking == QuestionKind.CONFIRM }
        AgentHookAnswers.answerRefusal(asking, words, confirming, extras.getString(EXTRA_CONFIRMING))?.let { throw HookError(it) }
        when (val channel = extras.getString(EXTRA_CHANNEL)) {
            null, "voice" -> Unit
            "text" -> return typedAnswer(tag, words, question, asking)
            "card" -> return cardAnswer(tag, words, question, asking)
            else -> throw HookError("add --es channel with voice, text or card, not $channel")
        }
        val event = if (asking == null) {
            // A hand-over is not a question: it ends with "Kestrel, continue" or "cancel" (design D2).
            when (words) {
                "continue" -> Event.Heard("Kestrel, continue", named = true)
                "cancel" -> Event.Heard("cancel", named = false)
                else -> throw HookError("a hand-over takes only continue or cancel")
            }
        } else {
            if (words !in AgentHookAnswers.STOPPING && !voiceTakesAnswer()) {
                throw HookError("no spoken answer counts for this question now; answer again in a second, or with --es channel card")
            }
            Event.Heard(words, named = false)
        }
        graph.listening.send(VoiceHooks.untagged(graph, event))
        return "answered tag=$tag asking=${asking?.let(AgentHookAnswers::asking) ?: "hand-over"}"
    }

    // Spec 12.4: Kestrel hears no answer while it still speaks, and a guarded question takes a spoken one only once it was
    // spoken whole. The guard's wait comes before the speech, so a question that nobody speaks yet gets a moment.
    private suspend fun voiceTakesAnswer(): Boolean {
        var quiet = 0L
        withTimeoutOrNull(VOICE_WAIT_MILLIS) {
            while (quiet < VOICE_QUIET_MILLIS && !graph.listening.state.value.takesSpokenYes) {
                delay(VOICE_POLL_MILLIS)
                quiet = if (graph.listening.state.value.speaking) 0L else quiet + VOICE_POLL_MILLIS
            }
        }
        return graph.listening.state.value.takesSpokenYes
    }

    // Plan 9B: in an evaluation session only, the tagged task's open question or hand-over ends at once as the end of its
    // wait would (ConversationEngine.endWait): a confirmation as not given, a hand-over as expired, "Continue?" as a pause at
    // the limit, ask_user without an answer, and the stuck question as stuck. Nobody is there to answer, and waiting for the
    // wait's end would only cost time.
    private suspend fun timeout(tag: String, number: Int): String {
        val view = graph.conversations.view.value
        val record = view.goalRecord?.let { goal -> view.records.firstOrNull { it.number == goal } }
        if (view.command != number || record?.pin?.context !is CustomizationContext.Evaluation) {
            throw HookError("timeout answers only the open question of an evaluation session's task, and the task of tag $tag has none")
        }
        val asking = view.asking?.let(AgentHookAnswers::asking) ?: if (view.goal == GoalPhase.HANDED_OVER) "hand-over" else null
        asking ?: throw HookError("the task of tag $tag asks nothing")
        graph.conversations.endWait() ?: throw HookError("the task of tag $tag waits for nothing")
        return "answered tag=$tag asking=$asking channel=timeout"
    }

    // Design 10.3, 12.2 and 12.3 of sub-project 7: the open card's button that the words name, as the owner's tap on the
    // screen's copy, which reaches the conversation as an input, or else the words typed on the screen; only when the card
    // is the tagged task's open question [question] (openCardRefusal). A confirmation, a hand-over and a pick are answered
    // only on the card over the app, which --es channel card presses (cardAnswer).
    private fun typedAnswer(tag: String, words: String, question: Int?, asking: QuestionKind?): String {
        val card = graph.cardDesk.open.value ?: throw HookError("no card is open: Kestrel listens, and the conversation is spoken")
        AgentHookAnswers.openCardRefusal(card, tag, question, asking)?.let { throw HookError(it) }
        if (!card.answersOnScreen) throw HookError("only the card over the app answers this; answer with --es channel card")
        val channel = graph.textChannel
        // Each input is noted as the hooks' before the conversation gets it, so that it never counts as the owner's (review
        // M2 of Task 13a).
        val input = when (val choice = AgentHookAnswers.cardChoice(words, card.choices)) {
            null -> channel.read(words) ?: throw HookError("the answer holds no words")
            else -> channel.answer(card.key, choice) ?: throw HookError(
                "the card no longer takes the answer ${AgentHookAnswers.answerKind(words)}; read agent-state again",
            )
        }
        channel.submit(VoiceHooks.untagged(graph, input))
        return "answered tag=$tag asking=${asking?.let(AgentHookAnswers::asking) ?: "hand-over"} channel=text"
    }

    // Task 13a (plan 7G's F1): the button of the card over the app that the words name, pressed through the card desk
    // as the owner's tap, never by the screen's coordinates, and only after the guard of CardPresser: the overlay shows
    // the card of the tagged task's open question [question] (openCardRefusal), by its number and kind, the card takes
    // that button, and it takes taps. A confirmation, a hand-over and a pick are answered here; a refusal leaves the
    // question open for the caller's next try.
    private suspend fun cardAnswer(tag: String, words: String, question: Int?, asking: QuestionKind?): String {
        val desk = graph.cardDesk
        val card = desk.open.value ?: throw HookError("no card is open: Kestrel listens, and the conversation is spoken")
        AgentHookAnswers.openCardRefusal(card, tag, question, asking)?.let { throw HookError(it) }
        // A keypad's number within the pick's range is the owner's entry on the card.
        val choice = AgentHookAnswers.overlayChoice(words, card.choices)
            ?: words.toIntOrNull()?.let(CardChoice::Pick)?.takeIf(card::takes)
            ?: throw HookError("the card has no button for the answer ${AgentHookAnswers.answerKind(words)}")
        val kind = asking?.let(AgentHookAnswers::asking) ?: "hand-over"
        when (CardPresser(desk, VoiceHooks.hooksAct(graph)).press(card.key, card.kind, choice)) {
            CardPress.PRESSED -> Unit
            // The desk holds the press as the owner's tap: it answers by itself at the unlock within the same lock.
            CardPress.HELD -> return "held tag=$tag asking=$kind channel=card until=unlock"
            CardPress.NOT_ON_OVERLAY -> throw HookError("the card is not on the overlay: Kestrel's screen is in front, or no screen session shows it")
            CardPress.OTHER_CARD -> throw HookError("another card took the overlay; read agent-state again")
            CardPress.NO_BUTTON ->
                throw HookError("the card has no button for the answer ${AgentHookAnswers.answerKind(words)}")
            CardPress.NOT_ARMED -> throw HookError("the card does not take taps yet; answer again in a second")
            CardPress.SCREEN_OFF -> throw HookError("the screen was off at the press, so Continue did not count")
            CardPress.UNFOLLOWED -> throw HookError(
                "the screen cannot be followed, so a Continue on the lock screen does not wait; unlock and answer again",
            )
            CardPress.WITHDRAWN -> throw HookError("the question ended or another answer came first; read agent-state again")
        }
        return "answered tag=$tag asking=$kind channel=card"
    }

    // agent-script --es session <id> --es file <name> [--ez check true] | --es session <id> --ez clear true
    // With check, the script is read by the scripted model's rules and not installed (plan 7G). A script is installed in
    // and cleared from an evaluation session's space only, never the owner's (VoiceHooks.modelSession; plan 9C).
    suspend fun script(extras: Bundle): String {
        val model = if (extras.getBoolean(EXTRA_CLEAR, false)) null else AgentScripts.load(EXTRA_FILE, extras.getString(EXTRA_FILE), AgentScripts.files(context.filesDir))
        if (model != null && extras.getBoolean(EXTRA_CHECK, false)) return "script=valid replies=${model.left}"
        val id = VoiceHooks.modelSession(extras.getString(EXTRA_SESSION))
        val space = EvaluationSessions.of(graph).open(id) ?: throw HookError("the evaluation session is not open")
        space.scriptedModel = model
        return if (model == null) "script=none" else "script=installed replies=${model.left}"
    }

    // agent-state -Tag k
    fun state(extras: Bundle): String {
        val (_, number) = taggedTask(extras)
        val owner = graph.conversations.owner
        val open = AgentHookAnswers.Open(owner.handOverKind, owner.confirming, owner.asking)
        return AgentHookAnswers.state(number, graph.conversations.view.value, graph.listening.state.value.work, open)
    }

    // agent-cache --es field <anthropicMarks|responsesExplicit|chatCopilotMarks> --ez on <true|false>
    suspend fun cache(extras: Bundle): String {
        val field = extras.getString(EXTRA_FIELD)
        if (field != null) {
            if (!extras.containsKey(EXTRA_ON)) throw HookError("add --ez on true or --ez on false")
            val on = extras.getBoolean(EXTRA_ON, true)
            val fields = graph.settings.get(SettingKeys.AGENT_CACHE_FIELDS)
            val changed = when (field.lowercase()) {
                "anthropicmarks" -> fields.copy(anthropicMarks = on)
                "responsesexplicit" -> fields.copy(responsesExplicit = on)
                "chatcopilotmarks" -> fields.copy(chatCopilotMarks = on)
                else -> throw HookError("add --es field with anthropicMarks, responsesExplicit or chatCopilotMarks")
            }
            graph.settings.set(SettingKeys.AGENT_CACHE_FIELDS, changed)
        }
        val fields = graph.settings.get(SettingKeys.AGENT_CACHE_FIELDS)
        return "anthropicMarks=${onOff(fields.anthropicMarks)} responsesExplicit=${onOff(fields.responsesExplicit)} " +
            "chatCopilotMarks=${onOff(fields.chatCopilotMarks)}"
    }

    // agent-touch-source [--es rule <NONE|FIELD|CREDITS> --es branch <A|B>]: stored, and given to the connected session.
    suspend fun touchSource(extras: Bundle): String {
        val rule = extras.getString(EXTRA_RULE)
        val branch = extras.getString(EXTRA_BRANCH)
        if (rule != null || branch != null) {
            val stored = graph.settings.get(SettingKeys.TOUCH_RULE)
            val source = TouchSource(
                rule?.let { name -> TouchRule.entries.firstOrNull { it.name == name.uppercase() } ?: throw HookError("add --es rule with NONE, FIELD or CREDITS") }
                    ?: stored.rule,
                branch?.let { name -> TouchBranch.entries.firstOrNull { it.name == name.uppercase() } ?: throw HookError("add --es branch with A or B") }
                    ?: stored.branch,
            )
            graph.settings.set(SettingKeys.TOUCH_RULE, source)
            graph.screen.value?.touchSource = source
        }
        val source = graph.settings.get(SettingKeys.TOUCH_RULE)
        return "rule=${source.rule} branch=${source.branch} sdk=${Build.VERSION.SDK_INT}"
    }

    // agent-settings [--es ownerEmails a,b] [--es viberSelfChatName t] [--es whatsappOwnName t] [--es selfChatAliases pkg=pkg]
    // [--es datamarking true|false|default]: the switch "Mark untrusted text", or back to its default, answered as
    // datamarking=on|off (what rounds use) and datamarkingChoice=on|off|default (design D17 of sub-project 6).
    suspend fun settings(extras: Bundle): String {
        // Only its named keys; another key is refused by its name, never with its value (design D18; review B3 nit 3).
        extras.keySet().firstOrNull { it !in SETTINGS_KEYS }?.let { throw HookError("agent-settings has no key $it") }
        // The aliases and datamarking are read first, so that an invalid one leaves every setting as it was.
        val aliases = extras.getString(KEY_ALIASES)?.let { text ->
            try {
                AgentHookAnswers.aliases(text)
            } catch (e: IllegalArgumentException) {
                throw HookError("add --es selfChatAliases as pkg=pkg,pkg=pkg")
            }
        }
        val datamarking = extras.getString(KEY_DATAMARKING)?.let { text ->
            when (text) {
                "true" -> AdvancedSettings(datamarking = true)
                "false" -> AdvancedSettings(datamarking = false)
                "default" -> AdvancedSettings()
                else -> throw HookError("add --es datamarking true, false or default")
            }
        }
        var safety = graph.settings.get(SettingKeys.SAFETY)
        extras.getString(KEY_EMAILS)?.let { text -> safety = safety.copy(ownerEmails = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }) }
        extras.getString(KEY_VIBER)?.let { safety = safety.copy(viberSelfChatName = it.trim().ifEmpty { VIBER_DEFAULT }) }
        extras.getString(KEY_WHATSAPP)?.let { safety = safety.copy(whatsappOwnName = it.trim().ifEmpty { null }) }
        graph.settings.set(SettingKeys.SAFETY, safety)
        aliases?.let { graph.goalEnvironment.selfChatAliases = it }
        datamarking?.let { graph.settings.set(SettingKeys.ADVANCED, it) }
        val advanced = graph.settings.get(SettingKeys.ADVANCED)
        fun word(on: Boolean) = if (on) "on" else "off"
        return "ownerEmails=${safety.ownerEmails.size} viberSelfChatName=${if (safety.viberSelfChatName != VIBER_DEFAULT) "set" else "unset"} " +
            "whatsappOwnName=${if (safety.whatsappOwnName != null) "set" else "unset"} selfChatAliases=${graph.goalEnvironment.selfChatAliases.size} " +
            "datamarking=${word(advanced.marking)} datamarkingChoice=${advanced.datamarking?.let(::word) ?: "default"}"
    }

    // agent-memory --es session s --ez add true --es key k --es text v | --ez remove true --es key k | --ez has true --es key k:
    // a test alias in an evaluation session's memory/owner.md, by the memory's writer, as Kestrel's own revision (plan 8E);
    // answered by counts and whether a key exists, never a value. The owner's store is never written by a test alias (the
    // controller's decision of plan 8D's review round 3), so a call without a session is refused.
    suspend fun memory(extras: Bundle): String {
        val key = extras.getString(EXTRA_KEY)?.trim()?.takeIf { it.isNotEmpty() } ?: throw HookError("add --es key <key>")
        val session = extras.getString(EXTRA_SESSION) ?: throw HookError("agent-memory writes only an evaluation session's memory: add --es session")
        if (!CustomizationContext.SESSION.matches(session)) throw HookError("add --es session with the session's id")
        val store = EvaluationSessions.of(graph).open(session)?.store ?: throw HookError("the session $session is not open")
        val writer = MemoryWriter(store)
        suspend fun keys() = MemoryKeys.byKey(store.memory()).size
        return when {
            extras.getBoolean(EXTRA_ADD, false) -> {
                val value = extras.getString(EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() } ?: throw HookError("add --es text <value>")
                val alias = EntryText.written(MemoryEntry.Alias(key, value))
                when (val check = writer.check(MemoryChange.Add(alias, source = MemorySource.OWNER_ASKED))) {
                    is MemoryCheck.Refused -> throw HookError("the alias was refused: ${check.reason.wire}")
                    is MemoryCheck.Ready -> if (writer.apply(check, MemoryAuthor.KESTREL) !is MemoryWrite.Done) throw HookError("the memory changed meanwhile")
                }
                "keys=${keys()} added=${key.replace(Regex("\\s+"), "_")}"
            }
            extras.getBoolean(EXTRA_REMOVE, false) -> {
                (writer.check(MemoryChange.Remove(key)) as? MemoryCheck.Ready)?.let { writer.apply(it, MemoryAuthor.KESTREL) }
                "keys=${keys()}"
            }
            extras.getBoolean(EXTRA_HAS, false) -> "has=${AgentHookAnswers.has(MemoryKeys.byKey(store.memory()).values.mapNotNull { it.key }, key)}"
            else -> throw HookError("add --ez add true, --ez remove true or --ez has true")
        }
    }

    // agent-data --es tool <list_sms|list_calls|find_media|list_notifications> [--es text <argument>]: counts only.
    suspend fun data(extras: Bundle): String {
        val argument = extras.getString(EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        val agentFree = AgentFreeApps.from(graph.settings.get(SettingKeys.AGENT_FREE_APPS))
        val port = AndroidDataPort(context, isAgentFree = agentFree::isAgentFree)
        val tool = extras.getString(EXTRA_TOOL)
        val result = when (tool) {
            "list_sms" -> port.listSms(argument, LIMIT)
            "list_calls" -> port.listCalls(LIMIT)
            "find_media" -> {
                val day = when (argument ?: "yesterday") {
                    "today" -> LocalDate.now()
                    "yesterday" -> LocalDate.now().minusDays(1)
                    else -> runCatching { LocalDate.parse(argument) }.getOrNull() ?: throw HookError("add --es text with today, yesterday or YYYY-MM-DD")
                }
                port.findMedia(day, day, MediaKinds.BOTH)
            }
            "list_notifications" -> port.listNotifications()
            else -> throw HookError("add --es tool with list_sms, list_calls, find_media or list_notifications")
        }
        port.forgetTask()
        return when (result) {
            is DataResult.Ok -> {
                // find_media ends a long list with a count line without fields, which is not an item.
                val items = if (tool == "find_media") result.lines.count { MEDIA_ITEM.containsMatchIn(it.fixed) } else result.lines.size
                "result=${if (items == 0) "empty" else "ok"} items=$items"
            }
            is DataResult.NeedsPermission -> "result=permission items=0"
            is DataResult.NeedsAccess -> "result=access items=0"
            is DataResult.Failed -> "result=failed items=0"
            is DataResult.Opens -> "result=opens items=0"
            is DataResult.Text -> "result=text items=${result.items.size}"
        }
    }

    // selfchat-check: test mode's recogniser on the chat that the screen shows, with the debug aliases (design D18).
    suspend fun selfChat(): String {
        val session = graph.screen.value ?: throw HookError("Kestrel's accessibility service is off")
        val snapshot = session.snapshots.current().snapshot
        val aliases = graph.goalEnvironment.selfChatAliases
        val yes = SelfChats.recognise(snapshot, null, graph.settings.get(SettingKeys.SAFETY), aliases = aliases)
        val front = ScreenTree.frontWindow(snapshot)?.packageName
        val rule = aliases[front]?.takeIf { front == SelfChats.FIXTURES } ?: front
        return "selfchat=${if (yes) "yes" else "no"} signs=${if (yes) signs(rule) else "none"}"
    }

    // agent-tree: the screen's structure into cache/agent-tree.json, with labels only where they are safe (review C I10).
    suspend fun tree(): String {
        val session = graph.screen.value ?: throw HookError("Kestrel's accessibility service is off")
        val snapshot = session.snapshots.current().snapshot
        val safety = graph.settings.get(SettingKeys.SAFETY)
        val safe = AgentHookAnswers.FIXED_SAFE + listOfNotNull(safety.whatsappOwnName?.let { "$it (You)" }, safety.viberSelfChatName)
        val json = buildJsonObject {
            put(
                "windows",
                buildJsonArray {
                    for (window in snapshot.windows) {
                        add(
                            buildJsonObject {
                                put("id", window.id)
                                put("kind", window.kind.name)
                                put("packageName", window.packageName)
                                put("active", window.active)
                                put("bounds", bounds(window.bounds.left, window.bounds.top, window.bounds.right, window.bounds.bottom))
                            },
                        )
                    }
                },
            )
            put(
                "elements",
                buildJsonArray {
                    for (element in snapshot.elements) {
                        add(
                            buildJsonObject {
                                put("windowId", element.windowId)
                                element.parent?.let { put("parent", it) }
                                put("packageName", element.packageName)
                                put("className", element.className)
                                put("viewId", element.viewId)
                                put("bounds", bounds(element.bounds.left, element.bounds.top, element.bounds.right, element.bounds.bottom))
                                put("clickable", element.clickable)
                                put("editable", element.editable)
                                put("checkable", element.checkable)
                                put("checked", element.checked)
                                put("scrollable", element.scrollable)
                                put("password", element.password)
                                put("selected", element.selected)
                                val label = element.label
                                val shown = AgentHookAnswers.safeLabel(label, element.packageName, safe)
                                if (shown != null) {
                                    put("label", shown)
                                } else if (label != null) {
                                    put("labelLength", label.length)
                                }
                                put("status", AgentHookAnswers.status(label))
                            },
                        )
                    }
                },
            )
        }
        withContext(Dispatchers.IO) { File(context.cacheDir, TREE_FILE).writeText(json.toString()) }
        return "tree=written path=${context.cacheDir.name}/$TREE_FILE windows=${snapshot.windows.size} elements=${snapshot.elements.size}"
    }

    // screen-tap (--es label <text> | --es contains <text>) [--ez long true] [--es package <package>]: the script's own tap,
    // or long press, on the first element of the front window whose label equals the text or holds it, compared on the
    // phone (design D17 of sub-project 6). With a package it acts only while that app is in front, and the press checks the
    // front app again on every snapshot that it acts on, so that it never lands in an app that came to the front meanwhile.
    suspend fun tap(extras: Bundle): String {
        val label = extras.getString(EXTRA_LABEL)?.takeIf { it.isNotEmpty() }
        val contains = extras.getString(EXTRA_CONTAINS)?.takeIf { it.isNotEmpty() }
        if ((label == null) == (contains == null)) throw HookError("add --es label <text> or --es contains <text>")
        val wanted = extras.getString(EXTRA_PACKAGE)?.takeIf { it.isNotEmpty() }
        val session = graph.screen.value ?: throw HookError("Kestrel's accessibility service is off")
        val snapshot = session.snapshots.current().snapshot
        val front = ScreenTree.frontWindow(snapshot) ?: return "tapped=false count=0"
        if (wanted != null && front.packageName != wanted) return "tapped=false error=elsewhere"
        val matches = AgentHookAnswers.tapMatches(snapshot, label, contains)
        val phoneApp = context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
        // Never what the agent would press only after the owner's yes or never, so that a script's tap can never place a
        // call (process rule 10). The answer names no label.
        if (AgentHookAnswers.tapRefused(snapshot, matches.firstOrNull(), label ?: contains!!, EmergencyGuard.PHONE_PACKAGES + listOfNotNull(phoneApp))) {
            return "tapped=false error=refused"
        }
        val target = matches.firstOrNull()?.let { snapshot.elements[it] } ?: return "tapped=false count=0"
        val guard = wanted?.let { app -> { screen: ScreenSnapshot -> ScreenTree.frontWindow(screen)?.packageName == app } }
        val result = if (extras.getBoolean(EXTRA_LONG, false)) {
            session.actions.longPress(target.key, guard = guard)
        } else {
            session.actions.tap(target.key, guard = guard)
        }
        return "tapped=${result is ActionResult.Done} count=${matches.size}"
    }

    // The task number of the transcript with the hook's tag (plan 4D's H1).
    private fun taggedTask(extras: Bundle): Pair<String, Int> {
        val tag = extras.getString(EXTRA_TAG) ?: throw HookError("add --es tag <tag>")
        val number = VoiceHooks.tags.tagged(tag)?.task?.takeIf { it > 0 } ?: throw HookError("no task has the tag $tag")
        return tag to number
    }

    private fun signs(rule: String?): String = when (rule) {
        SelfChats.TELEGRAM, SelfChats.TELEGRAM_WEB -> "telegram-title,telegram-toolbar"
        SelfChats.WHATSAPP -> "whatsapp-title,whatsapp-subtitle"
        SelfChats.VIBER -> "viber-title,viber-notes"
        SelfChats.GMAIL -> "gmail-recipients"
        else -> "none"
    }

    private fun bounds(left: Int, top: Int, right: Int, bottom: Int): JsonArray = buildJsonArray {
        add(kotlinx.serialization.json.JsonPrimitive(left))
        add(kotlinx.serialization.json.JsonPrimitive(top))
        add(kotlinx.serialization.json.JsonPrimitive(right))
        add(kotlinx.serialization.json.JsonPrimitive(bottom))
    }

    private fun onOff(value: Boolean) = if (value) "on" else "off"

    companion object {
        val COMMANDS = setOf(
            "AGENT_TASK", "AGENT_ANSWER", "AGENT_SCRIPT", "AGENT_STATE", "AGENT_CACHE", "AGENT_TOUCH_SOURCE", "AGENT_SETTINGS",
            "AGENT_MEMORY", "AGENT_DATA", "SELFCHAT_CHECK", "AGENT_TREE", "SCREEN_TAP",
        )
        const val TREE_FILE = "agent-tree.json"
        private const val VIBER_DEFAULT = "My Notes"
        private const val LIMIT = 20
        private val MEDIA_ITEM = Regex("^m\\d+\\b")
        private const val VOICE_WAIT_MILLIS = 12_000L
        private const val VOICE_QUIET_MILLIS = 2_000L
        private const val VOICE_POLL_MILLIS = 100L
        private const val EXTRA_TAG = "tag"
        private const val EXTRA_RESULT = "result"
        private const val EXTRA_MARKER = "marker"
        private const val EXTRA_RECIPIENT = "recipient"
        private const val EXTRA_ANSWER = "answer"

        /** agent-answer's answer that ends the open question's wait at once (plan 9B). */
        const val TIMEOUT = "timeout"
        private const val EXTRA_CONFIRMING = "confirming"
        private const val EXTRA_CHANNEL = "channel"
        private const val EXTRA_CLEAR = "clear"
        private const val EXTRA_CHECK = "check"
        private const val EXTRA_FILE = "file"
        private const val EXTRA_FIELD = "field"
        private const val EXTRA_ON = "on"
        private const val EXTRA_RULE = "rule"
        private const val EXTRA_BRANCH = "branch"
        private const val EXTRA_KEY = "key"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_ADD = "add"
        private const val EXTRA_REMOVE = "remove"
        private const val EXTRA_HAS = "has"
        private const val EXTRA_TOOL = "tool"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_CONTAINS = "contains"
        private const val EXTRA_PACKAGE = "package"
        private const val EXTRA_LONG = "long"
        private const val EXTRA_DIGITS = "digits"
        private const val EXTRA_SESSION = "session"
        private const val KEY_EMAILS = "ownerEmails"
        private const val KEY_VIBER = "viberSelfChatName"
        private const val KEY_WHATSAPP = "whatsappOwnName"
        private const val KEY_ALIASES = "selfChatAliases"
        private const val KEY_DATAMARKING = "datamarking"
        private val SETTINGS_KEYS = setOf(KEY_EMAILS, KEY_VIBER, KEY_WHATSAPP, KEY_ALIASES, KEY_DATAMARKING)
    }
}
