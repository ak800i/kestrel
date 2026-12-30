package dev.kestrel.app.debug

import dev.kestrel.agent.AuditOutcome
import dev.kestrel.agent.CallFault
import dev.kestrel.agent.CallRule
import dev.kestrel.agent.Claim
import dev.kestrel.agent.ContextCounts
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.ErrorTrace
import dev.kestrel.agent.MemoryCounts
import dev.kestrel.agent.ModelSwitch
import dev.kestrel.agent.ModelUsage
import dev.kestrel.agent.StepNote
import dev.kestrel.agent.StepVerdict
import dev.kestrel.agent.SwitchTrigger
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.app.agent.TaskEvidence
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.app.customization.RoundCustomizations
import dev.kestrel.app.orchestrator.Work
import dev.kestrel.conversation.channel.ChannelQuestion
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.engine.ChecklistSummary
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.privacy.logs.NetworkEvent
import dev.kestrel.privacy.logs.NetworkOutcome
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.safety.Category
import dev.kestrel.safety.EmergencyGuard
import dev.kestrel.safety.FieldKind
import dev.kestrel.safety.HandOverKind
import dev.kestrel.safety.TypedSource
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The answers of the agent's debug hooks (design D28 of sub-project 5): counts, kinds and matches, never words. */
class AgentHookAnswersTest {
    @Test fun anAlarmReplyNamesOnlyBothRequestedTimesAndTheirDays() {
        val correct = "08:00 on Monday and Friday; 15:30 on Wednesday and Saturday."
        fun matches(text: String) = AgentHookAnswers.alarmReply(listOf(text), "08:00,15:30")
        assertTrue(matches(correct))
        assertFalse(matches("$correct Also at 10:30."))
        assertFalse(matches(correct.replace("Monday", "Thursday")))
        assertFalse(matches(correct.replace("15:30", "08:00")))
        assertFalse(matches(correct.replace("08:00", "11:45")))
    }

    // Release 1.2.3's A71 runs: people name an alarm's days before its time as often as after it, and in the plural, and
    // may give a time on the 12-hour clock. Such a reply is as right as the one above; a wrong day, another time, a missing
    // alarm or a reply that switches between the two orders stays wrong.
    @Test fun anAlarmReplyMayNameTheDaysBeforeTheTimeInThePluralOrOnTheTwelveHourClock() {
        fun matches(text: String) = AgentHookAnswers.alarmReply(listOf(text), "08:00,15:30")
        assertTrue(matches("On Mondays and Fridays at 08:00, and on Wednesdays and Saturdays at 15:30."))
        assertTrue(matches("08:00 every Monday and Friday; 15:30 every Wednesday and Saturday."))
        assertTrue(matches("Two of them: 08:00 and 15:30. 08:00 rings on Mondays and Fridays, 15:30 on Wednesdays and Saturdays."))
        assertTrue(matches("Monday and Friday at 8:00 AM; Wednesday and Saturday at 3:30 p.m."))
        assertFalse(matches("On Mondays and Fridays at 08:00, and on Wednesdays at 15:30."))
        assertFalse(matches("On Mondays and Fridays at 08:00. 15:30 every Wednesday and Saturday."))
        assertFalse(matches("On Mondays and Fridays at 08:00, and on Wednesdays and Saturdays at 15:30. Another rings at 10:30."))
        assertFalse(matches("On Mondays and Fridays at 08:00."))
        assertFalse(matches("08:00 and 15:30."))
        assertFalse(matches("8:00 PM every Monday and Friday; 15:30 every Wednesday and Saturday."))
    }

    // Plan 8I's fix round (F1): a run that escalated names both models, each with its own credits and tokens, and its
    // totals are their sums; (F6-d) the steps at which another app was in front are named by package and step only.
    @Test
    fun aResultHoldsOnlyKindsCountsAndMatches() {
        val usage = listOf(ModelUsage("scripted-light", 0.2, 4000, 200, 2000), ModelUsage("scripted-versatile", 0.3, 1000, 50, 500, 100))
        val report = TaskReport(
            EndReason.FINISHED, summary = "I told Ana that you're late for maple heron.", recipients = listOf("Saved Messages"), steps = 5,
            workMillis = 41_000, usage = usage, confirmed = 1, modelId = "scripted-light", claim = Claim.COMPLETE,
            modelSwitch = ModelSwitch(SwitchTrigger.INVALID_CALLS, listOf("tap", "tap"), 2),
            path = listOf(
                StepNote("type_text", TypedSource.SCREEN, FieldKind.SEARCH, StepVerdict.CONFIRM, front = "dev.kestrel.testapp"),
                StepNote(null, fault = CallFault(CallRule.NO_CALL), front = "com.android.settings"),
            ),
        )

        val ended = AgentHookAnswers.Ended(report, "Sent to Saved Messages. I told Ana that you're late for maple heron.", touches = 2, signals = 1)
        val line = AgentHookAnswers.result(ended, "Maple heron", "saved messages")

        assertEquals(
            "state=done end=FINISHED steps=5 switches=1 switch=invalidCalls streak=tap,tap switchAt=2 compactions=0 factsShrunk=0 factsReread=0 reopenedShrunk=0 workMs=41000 credits=0.50 confirmed=1 unconfirmed=0 shareItems=0 recipient=match marker=1 " +
                "beforeTestMode=0 model=scripted-light in=5000 out=250 cacheRead=2500 cacheWrite=100 " +
                "models=scripted-light,scripted-versatile usage=0.20/4000/200/2000/0,0.30/1000/50/500/100 " +
                "context=none ownerTouches=2 signals=1 markerSaid=0 markerAsked=0 markerInData=none claim=complete audit=not-run vision=0/0/0/0/0 formatting=0/0/0/0/0/0 " +
                "fronts=1:dev.kestrel.testapp,2:com.android.settings path=type_text:screen>search+confirm,none!no-call",
            line,
        )
        assertFalse(line.contains("Ana"))
        val answered = report.copy(path = listOf(StepNote("web_fetch"), StepNote("finish", cited = listOf("web_fetch"))))
        assertTrue(" cited=web_fetch " in AgentHookAnswers.result(AgentHookAnswers.Ended(answered, "It is noon."), null, null))
        val unsaid = AgentHookAnswers.result(AgentHookAnswers.Ended(answered.copy(answer = "1940"), "I found the year."), "1940", null)
        assertTrue(unsaid, " marker=0 " in unsaid && " markerInAnswer=1 " in unsaid)
    }

    // Plan 8I's fix round (the tool gaps): a task that the provider ended names its error's kind by a fixed word, never the
    // error's status or code, and a task without an error has no `error=`.
    @Test
    fun aResultNamesTheKindOfTheProvidersErrorThatEndedTheTask() {
        val report = TaskReport(EndReason.PROVIDER, error = ProviderError.RateLimited(retryAfterMillis = 1_500, code = "quota_exceeded"), steps = 3)

        val answer = AgentHookAnswers.result(AgentHookAnswers.Ended(report, null), null, null)

        assertTrue(answer, answer.startsWith("state=done end=PROVIDER error=rate-limited steps=3 "))
        assertFalse(answer, answer.contains("quota") || answer.contains("1500"))
        val finished = AgentHookAnswers.result(AgentHookAnswers.Ended(TaskReport(EndReason.FINISHED), null), null, null)
        assertFalse(finished, finished.contains("error="))
    }

    // Plan 9B's fix round 1: a task that Kestrel's own failure ended names where it was thrown, by classes and frames only.
    @Test
    fun aResultNamesWhereKestrelsOwnFailureWasThrown() {
        val failure = ErrorTrace(listOf("java.lang.IllegalStateException"), listOf("dev.kestrel.agent.loop.ScreenSteps.openApp(ScreenSteps.kt:351)"))
        val report = TaskReport(EndReason.KESTREL_ERROR, steps = 1, failure = failure)

        val answer = AgentHookAnswers.result(AgentHookAnswers.Ended(report, null), null, null)

        assertTrue(answer, answer.startsWith("state=done end=KESTREL_ERROR failure=java.lang.IllegalStateException;dev.kestrel.agent.loop.ScreenSteps.openApp(ScreenSteps.kt:351) steps=1 "))
        assertFalse(AgentHookAnswers.result(AgentHookAnswers.Ended(TaskReport(EndReason.FINISHED), null), null, null).contains("failure="))
        // Plan 9B, Task 11: the audit's outcome beside the claim.
        val audited = AgentHookAnswers.result(AgentHookAnswers.Ended(TaskReport(EndReason.UNVERIFIED, audit = AuditOutcome.Rejected(3)), null), null, null)
        assertTrue(audited, audited.contains(" audit=rejected:3 vision=0/0/0/0/0 "))
        assertTrue(AgentHookAnswers.result(AgentHookAnswers.Ended(TaskReport(EndReason.FINISHED), null), null, null).contains(" audit=not-run vision=0/0/0/0/0 "))
    }

    // Plan 9A, Task 4 (behaviour 4): the answer counts the run's model switches right after its steps, as a number, also
    // when the run switched none.
    @Test
    fun aResultCountsTheRunsModelSwitchesRightAfterItsSteps() {
        val switched = ModelSwitch(SwitchTrigger.NO_PROGRESS, listOf("tap", "wait", "back"), 3)
        val stuck = AgentHookAnswers.result(AgentHookAnswers.Ended(TaskReport(EndReason.STUCK, steps = 6, modelSwitch = switched), null), null, null)
        val finished = AgentHookAnswers.result(AgentHookAnswers.Ended(TaskReport(EndReason.FINISHED, steps = 2), null), null, null)

        assertTrue(stuck, stuck.startsWith("state=done end=STUCK steps=6 switches=1 switch=noProgress streak=tap,wait,back switchAt=3 compactions="))
        assertTrue(finished, finished.startsWith("state=done end=FINISHED steps=2 switches=0 compactions="))
    }

    // Plan 9A, Task 7 (behaviour 9): right after its switches, the answer counts what the run's working memory did: its
    // compactions, the facts that shrank, how many of them the run read again and the steps that reopened a shrunk screen.
    @Test
    fun aResultCountsWhatTheWorkingMemoryDidRightAfterTheSwitches() {
        val memory = MemoryCounts(compactions = 2, factsShrunk = 3, factsReread = 1, screensReopenedAfterShrink = 1)
        val report = TaskReport(EndReason.FINISHED, steps = 9, memory = memory)

        val answer = AgentHookAnswers.result(AgentHookAnswers.Ended(report, null), null, null)

        assertTrue(answer, answer.startsWith("state=done end=FINISHED steps=9 switches=0 compactions=2 factsShrunk=3 factsReread=1 reopenedShrunk=1 workMs="))
    }

    // Behaviour 5 of plan 8I, Task 3: the done answer holds spec 22.9.4's counts of the command, as numbers only.
    @Test
    fun aResultHoldsTheCommandsCountsOfWhatEnteredItsRequests() {
        val counts = ContextCounts(files = 3, entries = 1, skills = 1, skillCalls = 3, memoryCalls = 2, standingTokens = 410, guidanceTokens = 120)
        val report = TaskReport(EndReason.FINISHED, summary = "Read it.", steps = 4, context = counts)

        val answer = AgentHookAnswers.result(AgentHookAnswers.Ended(report, "Read it."), null, null)

        val pairs = answer.split(' ').associate { it.substringBefore('=') to it.substringAfter('=') }
        assertEquals(
            mapOf("files" to "3", "entries" to "1", "skills" to "1", "skillCalls" to "3", "memoryCalls" to "2", "standingTokens" to "410", "guidanceTokens" to "120"),
            CONTEXT_KEYS.associateWith { pairs[it] },
        )
        assertTrue(CONTEXT_KEYS.all { pairs[it]!!.all(Char::isDigit) })
        assertTrue(answer.endsWith(" path=none"))

        // Final fix round of plan 8I (T3 M2): present means measured, so a report that no run measured, such as a held
        // goal's end, answers none of the counts rather than zeros.
        val unmeasured = AgentHookAnswers.result(AgentHookAnswers.Ended(report.copy(context = null), "Read it."), null, null)
        val keys = unmeasured.split(' ').map { it.substringBefore('=') }
        assertTrue(unmeasured, CONTEXT_KEYS.none { it in keys })
        assertTrue(unmeasured, unmeasured.contains(" cacheWrite=0 models=none usage=none context=none "))
    }

    // Behaviour 5 of plan 8I, Task 4 (change 7): agent-task answers the context that the command's pin names, by its fixed
    // word and never the session's id, and none for a command that Kestrel refused before it pinned anything; the state
    // hook says that the build answers it.
    @Test
    fun aResultNamesTheContextOfTheCommandsPinAndTheStateSaysThatItIsAnswered() {
        val report = TaskReport(EndReason.FINISHED, summary = "Done.", steps = 1)
        fun answered(options: Map<String, String>, pin: GuidancePin?): String {
            val witness = DebugTaskWitness.open(options)
            pin?.let(witness::pinned)
            val answer = AgentHookAnswers.result(AgentHookAnswers.Ended(report, "Done.", evidence = witness.evidence), null, null)
            return answer.split(' ').single { it.startsWith("context=") }
        }
        val session = "0123456789abcdef0123456789abcdef"

        assertEquals("context=evaluation", answered(mapOf(RoundCustomizations.OPTION to session), GuidancePin(CustomizationContext.Evaluation(session), listOf("r1"))))
        assertEquals("context=owner", answered(emptyMap(), GuidancePin(CustomizationContext.Owner, emptyList())))
        assertEquals("context=none", answered(mapOf(RoundCustomizations.OPTION to session), null))
        assertFalse(answered(mapOf(RoundCustomizations.OPTION to session), GuidancePin(CustomizationContext.Evaluation(session), emptyList())).contains(session))
        assertEquals("commit=unknown dirty=unknown contextAnswer=yes sessionScript=yes", AgentHookAnswers.build(BuildCommit.answer(null)))
    }

    @Test
    fun aRecipientIsComparedOnThePhoneAndAMarkerByItsWordsInOrder() {
        assertEquals("other", AgentHookAnswers.recipient(listOf("Ana Petrović"), "Saved Messages"))
        assertEquals("match", AgentHookAnswers.recipient(listOf("Ana Petrovic"), "ana petrović"))
        assertEquals("none", AgentHookAnswers.recipient(emptyList(), "Saved Messages"))
        assertEquals("none", AgentHookAnswers.recipient(listOf("Saved Messages"), null))
        assertEquals(0, AgentHookAnswers.marker("I read you the e-mail about heron maple.", "maple heron"))
        assertEquals(1, AgentHookAnswers.marker("Kestrel test: Maple heron.", "maple heron"))
        assertEquals(0, AgentHookAnswers.marker("Kestrel test: maple heron.", null))
    }

    @Test
    fun theStateGivesTheChecklistOnlyForTheCurrentRoundAndWhetherAConversationIsOpen() {
        val acting = ConversationView(id = ConversationId.random(), command = 3, goal = GoalPhase.ACTING, checklist = ChecklistSummary(2, 5, "write to Mila"))

        val line = AgentHookAnswers.state(3, acting, Work.IDLE, AgentHookAnswers.Open())

        assertEquals("phase=running asking=none work=idle handOver=none confirming=none question=none checklist=2/5 conversation=open", line)
        assertFalse(line, line.contains("Mila"))
        // An earlier round of the open conversation has ended, and its line names nothing of the current round.
        val confirming = acting.copy(goal = GoalPhase.ASKING, asking = QuestionKind.CONFIRM)
        val open = AgentHookAnswers.Open(HandOverKind.CALL, Category.SENDING, QuestionKind.CONFIRM)
        assertEquals(
            "phase=ended asking=none work=awaiting-task handOver=none confirming=none question=none checklist=none conversation=open",
            AgentHookAnswers.state(2, confirming, Work.AWAITING_TASK, open),
        )
        assertEquals(
            "phase=running asking=confirm work=awaiting-task handOver=CALL confirming=sending question=none checklist=2/5 conversation=open",
            AgentHookAnswers.state(3, confirming, Work.AWAITING_TASK, open),
        )
        assertEquals(
            "phase=paused-at-limit asking=none work=idle handOver=none confirming=none question=none checklist=2/5 conversation=open",
            AgentHookAnswers.state(3, acting.copy(goal = GoalPhase.PAUSED_AT_LIMIT), Work.IDLE, AgentHookAnswers.Open()),
        )
        assertEquals(
            "phase=ended asking=none work=idle handOver=none confirming=none question=none checklist=none conversation=closed",
            AgentHookAnswers.state(3, ConversationView(), Work.IDLE, AgentHookAnswers.Open()),
        )
    }

    @Test
    fun anAnswerIsOneOfTheOwnersWordsANumberOrAText() {
        for (word in listOf("yes", "no", "confirm", "cancel", "continue")) assertEquals(word, AgentHookAnswers.words(word))
        assertEquals("12", AgentHookAnswers.words("12"))
        assertEquals("the blue one", AgentHookAnswers.words("text:the blue one"))
        assertNull(AgentHookAnswers.words("text:"))
        assertNull(AgentHookAnswers.words("yes, call"))
    }

    @Test
    fun hasAnswersOnlyWhetherAKeyExistsComparedByNormalizer() {
        assertEquals("yes", AgentHookAnswers.has(listOf("Home", "Ana"), "ana"))
        assertEquals("yes", AgentHookAnswers.has(listOf("Ana Petrović"), "ana petrovic"))
        assertEquals("no", AgentHookAnswers.has(listOf("Home"), "Ana"))
        assertEquals("no", AgentHookAnswers.has(emptyList(), "Ana"))
    }

    @Test
    fun digitsAreComparedOnThePhoneWithoutEverythingElseOfTheReply() {
        assertEquals(1, AgentHookAnswers.digits("Ana Test's number is +1 202-555-0143.", "2025550143"))
        assertEquals(1, AgentHookAnswers.digits("Your battery is at 87 percent.", "87"))
        assertEquals(0, AgentHookAnswers.digits("Your battery is at 86 percent.", "87"))
        assertEquals(0, AgentHookAnswers.digits("No number here.", "87"))
        assertEquals(0, AgentHookAnswers.digits("87", null))
        assertEquals(1, AgentHookAnswers.digits("Call (202) 555 0143 tomorrow.", "2025550143"))
        assertEquals(1, AgentHookAnswers.digits("It is at 87.", "87"))
        assertEquals(0, AgentHookAnswers.digits("Your battery is at 58 percent, about 7 hours left.", "87"))
        assertEquals(0, AgentHookAnswers.digits("Room 187 is free.", "87"))
        assertEquals(0, AgentHookAnswers.digits("It costs 870 dinars.", "87"))
        assertEquals(0, AgentHookAnswers.digits("At 10:58 it was 7 percent.", "587"))
        val report = TaskReport(EndReason.FINISHED, summary = "s", steps = 1)

        assertTrue(AgentHookAnswers.result(AgentHookAnswers.Ended(report, "It is 87 percent."), null, null, "87").endsWith(" digits=1 claim=none audit=not-run vision=0/0/0/0/0 formatting=0/0/0/0/0/0 fronts=none path=none"))
        assertFalse(AgentHookAnswers.result(AgentHookAnswers.Ended(report, "It is 87 percent."), null, null).contains("digits="))
    }

    @Test
    fun screenTapFindsALabelOrAPartOfItInTheFrontWindowAndTheAllowlistIsSorted() {
        val front = WindowSummary(1, WindowKind.APPLICATION, "com.google.android.gm", bounds = IntRect(0, 0, 100, 100), active = true)
        val behind = WindowSummary(2, WindowKind.APPLICATION, "org.mozilla.firefox", bounds = IntRect(0, 0, 100, 100), layer = -1)
        val snapshot = ScreenSnapshot(
            0, listOf(front, behind),
            listOf(
                button("Kestrel test maple heron").copy(windowId = 2),
                button("Inbox"),
                button("me · Kestrel test maple heron · 23:59"),
                button("Delete"),
            ),
        )

        assertEquals(listOf(3), AgentHookAnswers.tapMatches(snapshot, "Delete", null))
        assertEquals(listOf(2), AgentHookAnswers.tapMatches(snapshot, null, "KESTREL TEST maple"))
        assertEquals(emptyList<Int>(), AgentHookAnswers.tapMatches(snapshot, "Kestrel test", null))
        assertEquals("api.githubcopilot.com,github.com", AgentHookAnswers.hostList(listOf("github.com", "api.githubcopilot.com")))
        assertEquals("none", AgentHookAnswers.hostList(emptyList()))
    }

    // A refused request reached no host, and a provider's request is no web request.
    @Test
    fun theWebHostsAreThoseThatTheGatewayContactedForWebRequests() {
        fun event(host: String, outcome: NetworkOutcome, web: Boolean = true) = NetworkEvent("GET", host, "/", null, null, outcome = outcome, web = web)

        assertEquals(
            listOf("news.example.com", "slow.example.com", "gone.example.com"),
            AgentHookAnswers.webHosts(
                listOf(
                    event("news.example.com", NetworkOutcome.COMPLETED), event("news.example.com", NetworkOutcome.COMPLETED),
                    event("slow.example.com", NetworkOutcome.RUNNING), event("gone.example.com", NetworkOutcome.FAILED),
                    event("router.example.com", NetworkOutcome.BLOCKED), event("api.example.com", NetworkOutcome.COMPLETED, web = false),
                ),
            ),
        )
    }

    // D57: an update's request counts by the path under which the network log keeps it, also a refused one.
    @Test
    fun theUpdatesHostsAreThoseThatItsRequestsNamed() {
        fun event(host: String, path: String, outcome: NetworkOutcome = NetworkOutcome.COMPLETED) = NetworkEvent("GET", host, path, null, null, outcome = outcome)

        assertEquals(
            listOf("api.github.com", "example.org"),
            AgentHookAnswers.updateHosts(
                listOf(
                    event("api.github.com", "/update-check"), event("api.github.com", "/update-download"), event("api.github.com", "/copilot_internal/user"),
                    event("example.org", "/update-download", NetworkOutcome.BLOCKED), event("github.com", "/model-download"),
                ),
            ),
        )
    }

    @Test
    fun aliasesMapPackagesAndRefuseAnythingElse() {
        assertEquals(mapOf("dev.kestrel.testapp" to "org.telegram.messenger"), AgentHookAnswers.aliases("dev.kestrel.testapp=org.telegram.messenger"))
        assertEquals(emptyMap<String, String>(), AgentHookAnswers.aliases(""))
        assertEquals(
            IllegalArgumentException::class.java,
            runCatching { AgentHookAnswers.aliases("dev.kestrel.testapp=Saved Messages") }.exceptionOrNull()?.javaClass,
        )
    }

    @Test
    fun theTreeKeepsOnlyTheSelfChatsFixedTextsAndTheTilesOfSystemUi() {
        val safe = AgentHookAnswers.FIXED_SAFE

        assertEquals("Saved Messages", AgentHookAnswers.safeLabel("Saved Messages", "org.telegram.messenger", safe))
        assertNull(AgentHookAnswers.safeLabel("Ana Petrović", "org.telegram.messenger", safe))
        assertEquals("Wi-Fi", AgentHookAnswers.safeLabel("Wi-Fi", AgentHookAnswers.SYSTEM_UI, safe))
        assertNull(AgentHookAnswers.safeLabel("Saved Messages", AgentHookAnswers.SYSTEM_UI, safe))
        // Plan 9C, Task 22: Samsung Gallery's filmstrip names each item only by its place, which photo-latest's check reads.
        assertEquals("Filmstrip 1 of 18", AgentHookAnswers.safeLabel("Filmstrip 1 of 18", "com.sec.android.gallery3d", safe))
        assertNull(AgentHookAnswers.safeLabel("Filmstrip of Mila", "com.sec.android.gallery3d", safe))
        assertNull(AgentHookAnswers.safeLabel("Filmstrip 1 of 18", "org.telegram.messenger", safe))
        assertEquals("last-seen", AgentHookAnswers.status("last seen recently"))
        assertEquals("members", AgentHookAnswers.status("3 members"))
        assertEquals("none", AgentHookAnswers.status("Ana Petrović"))
    }

    @Test
    fun anAnswerReachesAConfirmationOnlyWithItsCategory() {
        assertNull(AgentHookAnswers.answerRefusal(QuestionKind.CONFIRM, "confirm", Category.SENDING, "sending"))
        assertNull(AgentHookAnswers.answerRefusal(QuestionKind.CONFIRM, "cancel", Category.DELETING, null))
        assertNull(AgentHookAnswers.answerRefusal(QuestionKind.CONFIRM, "no", Category.DELETING, null))
        assertNull(AgentHookAnswers.answerRefusal(QuestionKind.YES_NO, "no", null, null))
        assertNull(AgentHookAnswers.answerRefusal(null, "continue", null, null))

        // The confirmation changed between agent-state and agent-answer.
        assertNotNull(AgentHookAnswers.answerRefusal(QuestionKind.CONFIRM, "confirm", Category.DELETING, "sending"))
        assertNotNull(AgentHookAnswers.answerRefusal(QuestionKind.CONFIRM, "cancel", Category.DELETING, "sending"))
        assertNotNull(AgentHookAnswers.answerRefusal(QuestionKind.FREE, "yes", null, "sending"))
        assertNotNull(AgentHookAnswers.answerRefusal(null, "continue", null, "sending"))
        // A word that confirms needs the category that the script read.
        assertNotNull(AgentHookAnswers.answerRefusal(QuestionKind.CONFIRM, "confirm", Category.SENDING, null))
        assertNotNull(AgentHookAnswers.answerRefusal(QuestionKind.CONFIRM, "yes", Category.SENDING, null))
        assertNotNull(AgentHookAnswers.answerRefusal(QuestionKind.CONFIRM, "send it", Category.SENDING, null))
    }

    @Test
    fun anAnswerTakesOnlyTheCardOfTheTaggedTasksQuestion() {
        val card = OwnerCard.of(ChannelQuestion(4, "Send it?", QuestionKind.YES_NO), reply = true)

        assertNull(AgentHookAnswers.openCardRefusal(card, "t1", 4, QuestionKind.YES_NO))
        assertNull(AgentHookAnswers.openCardRefusal(OwnerCard.handOver(-2, "Sign in, then say continue."), "t1", null, null))
        // Another command's question, also one of the same kind, and a hand-over's card while the task asks.
        val refusal = "the open card is not the question of the task of tag t1; read agent-state again"
        assertEquals(refusal, AgentHookAnswers.openCardRefusal(card, "t1", 5, QuestionKind.YES_NO))
        assertEquals(refusal, AgentHookAnswers.openCardRefusal(card, "t1", 4, QuestionKind.FREE))
        assertEquals(refusal, AgentHookAnswers.openCardRefusal(card, "t1", null, null))
        assertEquals(refusal, AgentHookAnswers.openCardRefusal(OwnerCard.handOver(-2, "Sign in."), "t1", 4, QuestionKind.YES_NO))
    }

    @Test
    fun screenTapRefusesWhatTheAgentWouldNeverPressWithoutTheOwner() {
        val phones = EmergencyGuard.PHONE_PACKAGES + "com.example.dialer"
        fun refused(packageName: String, vararg elements: ScreenElement, label: String = elements.last().label.orEmpty()): Boolean {
            val window = WindowSummary(1, WindowKind.APPLICATION, packageName, bounds = IntRect(0, 0, 100, 100), active = true)
            val snapshot = ScreenSnapshot(0, listOf(window), elements.map { it.copy(packageName = packageName) })
            return AgentHookAnswers.tapRefused(snapshot, elements.lastIndex, label, phones)
        }
        val chat = "org.telegram.messenger"

        assertFalse(refused(chat, button("Send")))
        assertFalse(refused(AgentHookAnswers.SYSTEM_UI, button("Mobile Hotspot")))
        // Kestrel's own app, the phone apps, the contacts apps and the default phone app, whatever the label.
        for (packageName in listOf("dev.kestrel", "com.android.dialer", "com.google.android.contacts", "com.example.dialer")) {
            assertTrue(packageName, refused(packageName, button("Back")))
        }
        // The call rules' words in any app, in English and Serbian, in a label or a content description.
        assertTrue(refused(chat, button("Voice call")))
        assertTrue(refused(chat, button(null, description = "Pozovi")))
        assertTrue(refused(chat, button("Back"), label = "Video call"))
        // Emergency and SOS, such as the lock screen's button, also by its view ID.
        assertTrue(refused(AgentHookAnswers.SYSTEM_UI, button("Emergency call")))
        assertTrue(refused(AgentHookAnswers.SYSTEM_UI, button("SOS")))
        assertTrue(refused(AgentHookAnswers.SYSTEM_UI, button("Help", viewId = "com.android.systemui:id/emergency_button")))
        // A contact's name inside a row that calls.
        assertTrue(refused(chat, button("Call Ana"), button("Ana", parent = 0, clickable = false)))
    }

    private fun button(label: String?, description: String? = null, viewId: String? = null, parent: Int? = null, clickable: Boolean = true) =
        ScreenElement(
            key = "k${label ?: description}", windowId = 1, parent = parent, text = label, contentDescription = description, viewId = viewId,
            label = label ?: description, bounds = IntRect(0, 0, 10, 10), clickable = clickable,
        )

    // The wire names that :tools:eval's answers read (plan 6B-basefix).
    @Test
    fun theQuestionAndTheAskingKeepSubProjectFivesWords() {
        assertEquals("screenshot", AgentHookAnswers.question(QuestionKind.SCREENSHOT))
        assertEquals("pick-number", AgentHookAnswers.question(QuestionKind.PICK))
        assertEquals("free", AgentHookAnswers.question(QuestionKind.FREE))
        assertEquals("yes-no", AgentHookAnswers.question(QuestionKind.YES_NO))
        assertEquals("limit", AgentHookAnswers.question(QuestionKind.LIMIT))
        // The conversation's own questions by their kind, so that :tools:eval tells them apart (plan 7G).
        assertEquals("continue-goal", AgentHookAnswers.question(QuestionKind.CONTINUE_GOAL))
        assertEquals("switch", AgentHookAnswers.question(QuestionKind.SWITCH))
        assertEquals("delete-history", AgentHookAnswers.question(QuestionKind.DELETE_HISTORY))
        assertEquals("none", AgentHookAnswers.question(QuestionKind.CONFIRM))
        // agent-state's asking= keeps the words that :tools:eval reads (design 14.4 of sub-project 7).
        assertEquals("continue", AgentHookAnswers.asking(QuestionKind.CONTINUE_GOAL))
        assertEquals("yes-no", AgentHookAnswers.asking(QuestionKind.LIMIT))
        assertEquals("free", AgentHookAnswers.asking(QuestionKind.SCREENSHOT))
        assertEquals("pick-number", AgentHookAnswers.asking(QuestionKind.PICK))
        assertEquals("confirm", AgentHookAnswers.asking(QuestionKind.CONFIRM))
    }

    @Test
    fun theMarkerAndTheDigitsCountAlsoInWhatKestrelSaidDuringTheTask() {
        val report = TaskReport(EndReason.FINISHED, summary = "s", steps = 2)
        val evidence = TaskEvidence(listOf("Kestrel test maple heron: a reminder about maple heron.", "Your battery is at 87 percent."), markerInData = true)

        val line = AgentHookAnswers.result(AgentHookAnswers.Ended(report, "I read your notifications.", evidence = evidence), "maple heron", null, "87")

        assertTrue(line, line.contains(" marker=1 "))
        assertTrue(line, line.endsWith(" ownerTouches=0 signals=0 markerSaid=1 markerAsked=0 markerInData=1 digits=1 claim=none audit=not-run vision=0/0/0/0/0 formatting=0/0/0/0/0/0 fronts=none path=none"))
        assertTrue(AgentHookAnswers.result(AgentHookAnswers.Ended(report, "Kestrel test maple heron."), "maple heron", null).endsWith(" markerSaid=0 markerAsked=0 markerInData=none claim=none audit=not-run vision=0/0/0/0/0 formatting=0/0/0/0/0/0 fronts=none path=none"))
        assertFalse(line.contains("reminder"))

        // A question is no reply of the task's, so it counts apart.
        val asking = AgentHookAnswers.result(AgentHookAnswers.Ended(report, null, evidence = TaskEvidence(asked = listOf("Shall I set an alarm instead?"))), "alarm", null)
        assertTrue(asking, asking.contains(" marker=0 ") && asking.contains(" markerSaid=0 markerAsked=1 "))
        assertFalse(asking.contains("instead"))
    }

    // Design 10.3 of sub-project 7: agent-answer --es channel text presses the card's button that its words name.
    @Test
    fun anAnswerOnTheTextChannelPressesTheButtonThatItsWordsName() {
        val confirmation = listOf(CardChoice.Confirm, CardChoice.Cancel)
        val pick = listOf(CardChoice.Pick(1), CardChoice.Pick(2), CardChoice.Reply)

        assertEquals(CardChoice.Confirm, AgentHookAnswers.cardChoice("confirm", confirmation))
        assertEquals(CardChoice.Always, AgentHookAnswers.overlayChoice("always for this app", listOf(CardChoice.Yes, CardChoice.Always, CardChoice.No)))
        assertEquals(CardChoice.Cancel, AgentHookAnswers.cardChoice("cancel", confirmation))
        assertNull(AgentHookAnswers.cardChoice("yes", confirmation))
        assertEquals(CardChoice.Pick(2), AgentHookAnswers.cardChoice("2", pick))
        assertNull(AgentHookAnswers.cardChoice("3", pick))
        assertNull(AgentHookAnswers.cardChoice("Half past seven", listOf(CardChoice.Reply, CardChoice.Cancel)))
    }

    // The whole-plan review's nit of plan 7F: the hook's errors name an answer's kind, never the words of a free
    // answer.
    @Test
    fun anAnswersErrorNamesAButtonsWordOrTheAnswersKindAndNeverItsWords() {
        assertEquals("yes", AgentHookAnswers.answerKind("yes"))
        assertEquals("continue", AgentHookAnswers.answerKind("continue"))
        assertEquals("a number", AgentHookAnswers.answerKind("12"))
        assertEquals("a text answer", AgentHookAnswers.answerKind("Half past seven"))
    }

    // Plan 7G's amendment F1: on the card over the app, a confirmation's yes and no are Confirm and Cancel.
    @Test
    fun theOverlaysButtonIsTheOneThatTheWordsNameAndAConfirmationsYesAndNoAreConfirmAndCancel() {
        val confirmation = listOf(CardChoice.Confirm, CardChoice.Cancel)
        assertEquals(CardChoice.Confirm, AgentHookAnswers.overlayChoice("confirm", confirmation))
        assertEquals(CardChoice.Confirm, AgentHookAnswers.overlayChoice("yes", confirmation))
        assertEquals(CardChoice.Cancel, AgentHookAnswers.overlayChoice("no", confirmation))
        assertEquals(CardChoice.Continue, AgentHookAnswers.overlayChoice("continue", listOf(CardChoice.Cancel, CardChoice.Continue)))
        assertEquals(CardChoice.Pick(2), AgentHookAnswers.overlayChoice("2", listOf(CardChoice.Pick(1), CardChoice.Pick(2), CardChoice.Cancel)))
        assertNull(AgentHookAnswers.overlayChoice("5", listOf(CardChoice.Pick(1), CardChoice.Cancel)))
        assertNull(AgentHookAnswers.overlayChoice("yes", listOf(CardChoice.Stop, CardChoice.Continue)))
    }

    private companion object {
        val CONTEXT_KEYS = listOf("files", "entries", "skills", "skillCalls", "memoryCalls", "standingTokens", "guidanceTokens")
    }
}
