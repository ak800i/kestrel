package dev.kestrel.agent

import dev.kestrel.agent.goal.ResumeCause
import dev.kestrel.agent.goal.ResumeNote
import dev.kestrel.agent.goal.TraceEntry
import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceBudgets
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.guidance.InstructionFile
import dev.kestrel.agent.guidance.PinnedSkill
import dev.kestrel.agent.loop.RunGuidance
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.InputPartKind
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The owner's skills in a run: the index, `skill`'s search and loads, and loaded texts in the history (spec 22.6.2 and 22.6.3; plan 8F). */
class SkillsTest {
    private val fail = call("fail", null, null, null, "reason" to "I stop here.")
    private val travel = FakeGuidance.file("travel", Applies.OnDemand, "Book with Ana.\n", description = "How the owner books trips.")
    private val photos = FakeGuidance.skill("photos", "Share photos to a Telegram chat.", "Open the gallery.\n", version = "1.2", links = listOf("references/albums.md"))
    private val albums = FakeGuidance.linkRevision("photos", "references/albums.md") to "Albums by year.\n"
    private val links = "Files that this skill links to; load one with skill, its name and the file: "

    private fun skill(vararg arguments: Pair<String, Any?>) = call("skill", null, null, null, *arguments)

    private fun guidance(files: List<InstructionFile>, skills: List<PinnedSkill>, budgets: GuidanceBudgets = GuidanceBudgets.DEFAULT, started: String? = null) =
        RunGuidance(files, skills, budgets, Redactor(Vault()), emptyList(), started)

    private fun harness(replies: List<JsonObject>, vararg skills: PinnedSkill, model: ModelInfo = ScriptedModel.INFO) =
        Harness(Screens.chats(), replies, model = model).apply { guidance.skills = skills.toList() }

    private fun Harness.results() = goal.events.filterIsInstance<TurnEvent.ResultSent>()

    private fun Harness.part(kind: InputPartKind): String? = goal.events.filterIsInstance<TurnEvent.RunInput>().single().parts.singleOrNull { it.kind == kind }?.text

    // The loaded text of a result: everything below its result line.
    private fun TurnEvent.ResultSent.loaded(): String = line!!.substringAfter('\n')

    // A body of about [tokens] tokens.
    private fun body(tokens: Int) = "Keep it short. ".repeat(tokens * 7 / 30 + 1)

    // A card number that a load's cut would split if the load cut the text before it redacted it (plan 8F, fix 93, I3): a
    // body of [filler] with the card at the place where a load of [filler] alone is cut, so that the cut falls inside it.
    private fun straddling(filler: String, load: (String) -> String): String {
        val kept = load(filler).lines()[1].removePrefix("  ").length
        return filler.substring(0, kept - CARD.length / 2) + CARD + filler.substring(kept - CARD.length / 2 + CARD.length)
    }

    // Spec 22.6.2 and 22.5.4 (plan 8F, fix 93, I3): a loaded text is redacted whole before it is cut, so no part of a card
    // number across the cut is left readable: a SKILL.md's at its 5,000 tokens and a linked file's at its 3,000.
    @Test
    fun aCardAcrossTheCutOfASkillIsRedactedWholeBeforeTheCut() {
        val filler = "word ".repeat(6_000)
        fun load(body: String) = guidance(emptyList(), listOf(FakeGuidance.skill("cards", "Cards.", body))).let { it.load(it.named("cards")!!).text.text }

        val text = load(straddling(filler, ::load))

        assertFalse("a part of the card is readable", DIGITS.containsMatchIn(text))
        assertTrue(text.endsWith(GuidanceText.CUT_LINE) && text.contains("[CARD_1]"))
    }

    @Test
    fun aCardAcrossTheCutOfASkillsLinkedFileIsRedactedWholeBeforeTheCut() {
        val filler = "word ".repeat(4_000)
        val link = photos.links.single()
        fun load(text: String) = guidance(emptyList(), listOf(photos)).loadFile(photos, link, text).text.text

        val text = load(straddling(filler, ::load))

        assertFalse("a part of the card is readable", DIGITS.containsMatchIn(text))
        assertTrue(text.endsWith(GuidanceText.CUT_LINE) && text.contains("[CARD_1]"))
    }

    // Spec 22.6.2: the index lists the skills that the model may start with the instructions files, by name; a skill that
    // the owner starts himself is absent; a long description is cut at 300, on one line. That a SKILL.md which nobody can
    // start is never pinned is :core:customization's (SkillFormat's "Not used").
    @Test
    fun theIndexListsAModelInvocableSkillWithTheInstructionsFilesByName() {
        val own = FakeGuidance.skill("own", "Only the owner starts it.", "Do it.\n", modelInvocable = false)
        val zebra = FakeGuidance.skill("zebra", "word\nnext " + "x".repeat(400), "Do it.\n")

        val standing = guidance(listOf(travel), listOf(zebra, own, photos)).standing()!!.text.text

        assertEquals(
            listOf(GuidanceText.INDEX_HEADER, "- photos: Share photos to a Telegram chat.", "- travel: How the owner books trips.", "- zebra: word next " + "x".repeat(290) + "…"),
            standing.lines(),
        )
    }

    // Spec 22.6.2 (plan 8F, fix 93): a skill that the owner starts himself, which `skill` may not load, hides no
    // instructions file of its name: the file stays in the index and loads by that name.
    @Test
    fun aSkillThatTheOwnerStartsHimselfHidesNoInstructionsFileOfItsName() {
        val owners = guidance(listOf(travel), listOf(FakeGuidance.skill("travel", "Only the owner starts it.", "Do it.\n", modelInvocable = false)))

        assertEquals(listOf(GuidanceText.INDEX_HEADER, "- travel: How the owner books trips."), owners.standing()!!.text.text.lines())
        assertTrue(owners.named("travel") is RunGuidance.Named.Instructions)
    }

    // Spec 22.6.2 (plan 8F, fix 93): a skill that `skill` may load takes its name, and the instructions file of that name,
    // which no load by the name would bring, is in no index and no search.
    @Test
    fun aSkillThatSkillMayLoadHidesTheInstructionsFileOfItsNameFromTheIndexAndTheSearch() {
        val models = guidance(listOf(travel), listOf(FakeGuidance.skill("travel", "Books trips by skill.", "Do it.\n")))

        assertEquals(listOf(GuidanceText.INDEX_HEADER, "- travel: Books trips by skill."), models.standing()!!.text.text.lines())
        assertTrue(models.named("travel") is RunGuidance.Named.Skill)
        assertEquals(1, models.search("books trips")!!.count)
    }

    // Spec 22.6.2: past its 1,000 tokens the index shows its last entries by name only; past that, one line counts the rest.
    @Test
    fun anIndexOverItsBudgetShowsItsLastEntriesByNameOnlyThenTheCountLine() {
        val described = (1..30).map { FakeGuidance.skill("skill-%02d".format(it), "Does a thing for the owner. ".repeat(6), "Do it.\n") }
        val named = (1..200).map { FakeGuidance.skill("a-long-skill-name-that-fills-the-index-quickly-%03d".format(it), "Does it.", "Do it.\n") }

        val some = guidance(emptyList(), described.reversed()).standing()!!.text.text.lines()
        val many = guidance(emptyList(), named).standing()!!.text.text.lines()

        val full = some.drop(1).takeWhile { it.contains(": ") }
        assertTrue(full.isNotEmpty() && full.size < 30)
        assertEquals(described.drop(full.size).map { "- ${it.name}" }, some.drop(1 + full.size))
        assertTrue(GuidanceText.tokens(some.joinToString("\n")) <= 1_000)
        val shown = many.drop(1).dropLast(1)
        assertEquals(named.take(shown.size).map { "- ${it.name}" }, shown)
        assertEquals("${200 - shown.size} more; use skill with a query to find them.", many.last())
        assertTrue(GuidanceText.tokens(many.joinToString("\n")) <= 1_000)
    }

    // Plan 8H, Task 6, behaviour 1 (spec 22.6.2; "Changes to the design" 12): within its budget the index is 8F's text for
    // the same entries, in the order by name, whatever their last uses.
    @Test
    fun anIndexWithinItsBudgetIsTheSameTextWhateverTheUses() {
        val zebra = FakeGuidance.skill("zebra", "Zebras.", "Do it.\n")
        val plain = guidance(listOf(travel), listOf(zebra, photos)).standing()!!.text.text

        val used = guidance(
            listOf(FakeGuidance.file("travel", Applies.OnDemand, "Book with Ana.\n", description = "How the owner books trips.", lastUse = 5L)),
            listOf(FakeGuidance.skill("zebra", "Zebras.", "Do it.\n", lastUse = 9L), photos),
        ).standing()!!.text.text

        assertEquals(plain, used)
    }

    // Plan 8H, Task 6, behaviour 2 (spec 22.6.2; "Changes to the design" 12): past the budget, the entries that show their
    // names only are the least recently used, the never used after the used and among them by name, and every shown line
    // keeps its place in the order by name, so that full and name-only lines are interleaved.
    @Test
    fun pastItsBudgetTheIndexShowsTheLeastRecentlyUsedByNameOnlyInTheOrderByName() {
        fun described(number: Int, lastUse: Long?) =
            FakeGuidance.skill("skill-%02d".format(number), "Does a thing for the owner. ".repeat(6), "Do it.\n", lastUse = lastUse)

        // The last five by name are the only used ones; the others were never used.
        val lastFive = guidance(emptyList(), (1..30).map { described(it, if (it > 25) 100L - it else null) }).standing()!!.text.text.lines()
        // Every one used, the later by name the more recently.
        val allUsed = guidance(emptyList(), (1..30).reversed().map { described(it, it.toLong()) }).standing()!!.text.text.lines()

        val names = (1..30).map { "skill-%02d".format(it) }
        assertEquals(names, lastFive.drop(1).map { it.removePrefix("- ").substringBefore(':') })
        val fullOfFive = lastFive.drop(1).filter { it.contains(": ") }.map { it.removePrefix("- ").substringBefore(':') }
        assertTrue(fullOfFive.size in 6 until 30)
        assertEquals(names.take(fullOfFive.size - 5) + names.takeLast(5), fullOfFive)
        assertEquals(names, allUsed.drop(1).map { it.removePrefix("- ").substringBefore(':') })
        val nameOnly = allUsed.drop(1).filterNot { it.contains(": ") }.map { it.removePrefix("- ") }
        assertTrue(nameOnly.isNotEmpty() && nameOnly.size < 30)
        assertEquals(names.take(nameOnly.size), nameOnly)
        assertTrue(GuidanceText.tokens(lastFive.joinToString("\n")) <= 1_000 && GuidanceText.tokens(allUsed.joinToString("\n")) <= 1_000)
    }

    // Plan 8H, Task 6, behaviour 3 (spec 22.6.2; "Changes to the design" 12): past the names' budget, the "N more" line
    // counts the least recently used, in its unchanged text, and the names shown keep the order by name.
    @Test
    fun pastTheNamesBudgetTheCountLineCountsTheLeastRecentlyUsed() {
        val names = (1..200).map { "a-long-skill-name-that-fills-the-index-quickly-%03d".format(it) }
        // The even ones were used, the later by name the more recently; the odd ones never.
        val skills = names.mapIndexed { at, name -> FakeGuidance.skill(name, "Does it.", "Do it.\n", lastUse = (at + 1).takeIf { it % 2 == 0 }?.toLong()) }

        val lines = guidance(emptyList(), skills.shuffled(java.util.Random(7))).standing()!!.text.text.lines()

        val shown = lines.drop(1).dropLast(1)
        assertTrue(shown.isNotEmpty() && shown.size < 100)
        val mostRecent = names.filterIndexed { at, _ -> (at + 1) % 2 == 0 }.takeLast(shown.size)
        assertEquals(mostRecent.map { "- $it" }, shown)
        assertEquals("${200 - shown.size} more; use skill with a query to find them.", lines.last())
        assertTrue(GuidanceText.tokens(lines.joinToString("\n")) <= 1_000)
    }

    // Spec 22.6.2 and 22.6.3: a query finds a skill that holds half of its words, and never one that the owner starts himself.
    @Test
    fun aQueryFindsASkillByHalfItsWordsAndNeverOneThatTheOwnerStartsHimself() {
        val own = FakeGuidance.skill("own-photos", "Share photos privately.", "Do it.\n", modelInvocable = false)

        val found = guidance(listOf(travel), listOf(own, photos)).search("photos garden")!!

        assertEquals(1, found.count)
        assertEquals(GuidanceText.INDEX_HEADER + "\n- photos: Share photos to a Telegram chat.", found.text.text)
    }

    // Spec 22.6.2: a skill loads under its header with its version and the line of its linked files; a skill without a
    // version has none; a skill wins over an instructions file of the same name (plan 8F, change to the design 2).
    @Test
    fun aSkillLoadsUnderItsHeaderWithItsVersionAndItsLinksAndWinsOverAnInstructionsFile() = runTest {
        val plain = FakeGuidance.skill("plain", "Plain steps.", "Do it plainly.\n")
        val same = FakeGuidance.file("photos", Applies.OnDemand, "Instructions about photos.\n", description = "Photos.")
        val harness = harness(listOf(skill("name" to "photos"), skill("name" to "plain"), fail), photos, plain).apply { guidance.files = listOf(same) }

        harness.run("Send my photos")

        val (first, second) = harness.results().take(2)
        assertEquals(
            "Result (step 1): loaded the owner's skill \"photos\".\nThe owner's skill photos, version 1.2 (skills/photos/SKILL.md):\n  Open the gallery.\n" +
                links + "references/albums.md.",
            first.line,
        )
        assertEquals("Result (step 2): loaded the owner's skill \"plain\".\nThe owner's skill plain (skills/plain/SKILL.md):\n  Do it plainly.", second.line)
    }

    // Spec 22.6.2: a linked file loads by the skill's name and the file under its header; a file that the pinned skill does
    // not link to is refused with its sentence. Which files a SKILL.md links to (no image, no path out of its folder) is
    // :core:customization's (SkillLinks; SkillFormatTest).
    @Test
    fun aLinkedFileLoadsUnderItsHeaderAndAnUnlinkedFileIsRefused() = runTest {
        val replies = listOf("references/albums.md", "references/other.md").map { skill("name" to "photos", "file" to it) } + fail
        val harness = harness(replies, photos).apply { guidance.skillTexts = mapOf(albums) }

        harness.run("Send my photos")

        val lines = harness.results().take(2).map { it.line }
        assertEquals(
            "Result (step 1): loaded the file \"references/albums.md\" of the owner's skill \"photos\".\n" +
                "The owner's skill file (skills/photos/references/albums.md):\n  Albums by year.",
            lines[0],
        )
        for ((at, line) in lines.drop(1).withIndex()) assertEquals("Result (step ${at + 2}): Kestrel loads only the files that the skill's SKILL.md links to.", line)
    }

    // Spec 22.6.2 (plan 8F, change to the design 19): a SKILL.md over 5,000 tokens is cut with its line, and its header,
    // body, cut line and links' line together stay within 5,000.
    @Test
    fun aLongSkillIsCutAndItsWholeTextStaysWithinItsBudget() = runTest {
        val long = FakeGuidance.skill("long", "Long.", body(7_000), links = listOf("a.md", "b.md", "c.md"))
        val harness = harness(listOf(skill("name" to "long"), fail), long)

        harness.run("Do the long thing")

        val text = harness.results().first().loaded()
        assertTrue(text.startsWith("The owner's skill long (skills/long/SKILL.md):\n  Keep it short."))
        assertTrue(text.endsWith("\n" + GuidanceText.CUT_LINE + "\n" + links + "a.md, b.md, c.md."))
        assertTrue(GuidanceText.tokens(text) <= 5_000)
        assertTrue(GuidanceText.tokens(text) > 4_900)
    }

    // Plan 8F, change to the design 19: links that alone would pass 5,000 tokens are cut at whole paths within a fifth of
    // the budget, with the number left out; a file left out of the line still loads by the skill's name and the file.
    @Test
    fun aLongListOfLinksIsCutAtWholePathsAndAFileLeftOutOfItStillLoads() = runTest {
        val files = (1..2_000).map { "references/a-file-with-a-long-name-%04d.md".format(it) }
        val many = FakeGuidance.skill("many", "Many files.", "Pick one.\n", links = files)
        val harness = harness(listOf(skill("name" to "many"), skill("name" to "many", "file" to files.last()), fail), many).apply {
            guidance.skillTexts = mapOf(FakeGuidance.linkRevision("many", files.last()) to "The last one.\n")
        }

        harness.run("Pick a file")

        val (load, file) = harness.results().take(2)
        val line = load.loaded().lines().last()
        assertTrue(line.startsWith(links))
        assertTrue(GuidanceText.tokens(line) <= 1_000)
        val listed = line.removePrefix(links).removeSuffix(".").split(", ")
        val shown = listed.dropLast(1)
        assertTrue(shown.size in 1 until files.size)
        assertEquals(files.take(shown.size), shown)
        assertEquals("and ${files.size - shown.size} more", listed.last())
        assertEquals(CallStatus.DONE, file.status)
        assertTrue(file.loaded().endsWith("  The last one."))
    }

    // Spec 22.6.2: a linked file over 3,000 tokens is cut with its line.
    @Test
    fun aLongLinkedFileIsCutAtItsBudget() = runTest {
        val harness = harness(listOf(skill("name" to "photos", "file" to "references/albums.md"), fail), photos).apply {
            guidance.skillTexts = mapOf(albums.first to body(4_500))
        }

        harness.run("Send my photos")

        val text = harness.results().first().loaded()
        assertTrue(text.endsWith("\n" + GuidanceText.CUT_LINE))
        assertTrue(GuidanceText.tokens(text) in 2_900..3_000)
    }

    // Spec 22.6.2: a load that would pass the run's 12,000 tokens is refused, and no earlier message of the request changes.
    @Test
    fun aLoadPastTheRunsBudgetIsRefusedAndTheEarlierMessagesStayByteForByte() = runTest {
        val skills = (1..3).map { FakeGuidance.skill("big-$it", "Big $it.", body(6_000)) }
        val harness = harness(skills.map { skill("name" to it.name) } + fail, *skills.toTypedArray())

        harness.run("Do the big things")

        val results = harness.results().take(3)
        assertEquals(listOf(CallStatus.DONE, CallStatus.DONE, CallStatus.FAILED), results.map { it.status })
        assertEquals("Result (step 3): This run has loaded as much as it can; work with what is loaded.", results[2].line)
        val before = harness.model.requests[2].messages
        assertEquals(before, harness.model.requests[3].messages.take(before.size))
    }

    // Spec 22.6.2 and D54: while the step that holds a load is in the request, loading it again says so; once a
    // compaction's last stage left the step out, the same load works again. The budget is the floor's, which the load and
    // two screens of [LONG_LIST] lines pass, and the load gives up no shrunk form before its step goes whole.
    @Test
    fun aLoadIsAlreadyLoadedWhileItsStepIsInTheRequestAndLoadsAgainOnceItWasLeftOut() = runTest {
        val small = ScriptedModel.INFO.copy(
            lightweight = ScriptedModel.INFO.lightweight.copy(contextWindow = FLOOR_WINDOW),
            versatile = ScriptedModel.INFO.versatile.copy(contextWindow = FLOOR_WINDOW),
        )
        val big = FakeGuidance.skill("big", "Big.", body(5_000))
        val tap = call("tap", "Ana Petrović", null, null, "reason" to "open the chat", "category" to "reading")
        val read = call("tap", "Hello", null, null, "reason" to "read it", "category" to "reading")
        val harness = harness(listOf(skill("name" to "big"), skill("name" to "big"), tap, read, skill("name" to "big"), fail), big, model = small).apply {
            val messages = (1..LONG_LIST).map { "Message number $it with a long text" }
            screen.onTap("Ana Petrović", Screens.chat("Ana Petrović", "Hello", *messages.toTypedArray()))
            screen.onTap("Hello", Screens.chats(*(1..LONG_LIST).map { "Contact number $it with a long name" }.toTypedArray()))
        }

        harness.run("Do the big thing")

        val results = harness.results()
        assertEquals("Result (step 2): Already loaded at step 1.", results[1].line)
        // The first four requests hold every step; the fifth, after the second long screen, left the oldest out, and its event
        // names that step and says that a compaction came before it (plan 9A, Task 6).
        val sent = harness.goal.events.filterIsInstance<TurnEvent.RequestSent>().take(5)
        assertEquals(listOf(0, 0, 0, 0, 1), sent.map { it.leftOut })
        assertEquals(listOf(emptyList(), emptyList(), emptyList(), emptyList(), listOf(1)), sent.map { it.leftOutSteps })
        assertEquals(listOf(false, false, false, false, true), sent.map { it.compactedAt != null })
        assertTrue(harness.requestText(4).contains("earlier steps left out.)"))
        assertEquals(CallStatus.DONE, results[4].status)
        assertTrue(results[4].line!!.startsWith("Result (step 5): loaded the owner's skill \"big\"."))
    }

    // Spec 22.6.2 and section 11.2: after a provider refused a shrunk history, the run only grows, and a load appends to
    // what the provider accepted without rewriting an earlier message, also when a later step brings a new screen.
    @Test
    fun afterAProvidersRefusalTheRunGrowsOnlyAndALoadAppends() = runTest {
        val claude = ScriptedModel.INFO.copy(lightweight = ScriptedModel.INFO.lightweight.copy(signedThinking = true))
        val open = call("tap", "Ana Petrović", null, null, "reason" to "open the chat", "category" to "reading")
        val read = call("tap", "Hello", null, null, "reason" to "read it", "category" to "reading")
        val later = call("tap", "Later", null, null, "reason" to "read on", "category" to "reading")
        val refused = buildJsonObject { put("error", "BadRequest") }
        val harness = harness(listOf(open, read, refused, skill("name" to "photos"), later, fail), photos, model = claude).apply {
            screen.onTap("Ana Petrović", Screens.chat("Ana Petrović", "Hello"))
            screen.onTap("Hello", Screens.chat("Ana Petrović", "Hello", "Later"))
            screen.onTap("Later", Screens.chat("Ana Petrović", "Hello", "Later", "Done"))
        }

        harness.run("Send my photos")

        assertEquals(CallStatus.DONE, harness.results().single { it.tool == "skill" }.status)
        val requests = harness.model.requests.map { it.messages }
        assertEquals(6, requests.size)
        for (at in 3 until requests.lastIndex) assertEquals(requests[at], requests[at + 1].take(requests[at].size))
    }

    // Spec 22.6.2: a resumed run starts with nothing loaded; its task message names what the goal's earlier runs loaded,
    // and loading one of them works.
    @Test
    fun aResumedRunNamesItsEarlierLoadsAndLoadsThemAgain() = runTest {
        val harness = harness(listOf(skill("name" to "photos"), fail), photos)

        harness.run(TaskRequest(Harness.ID, "Send my photos", resume = ResumeNote(ResumeCause.INTERRUPTION, emptyList(), loaded = listOf("photos", "travel"))))

        assertTrue(harness.part(InputPartKind.TASK)!!.contains("\nEarlier runs of this goal loaded with skill: photos, travel. Load them again if the task needs them.\n"))
        assertEquals(CallStatus.DONE, harness.results().first().status)
    }

    // Spec 22.6.3: a skill with disable-model-invocation, its SKILL.md and its files, is refused without its `/`, and loads
    // in a command that the owner started with it.
    @Test
    fun aSkillThatTheOwnerStartsHimselfLoadsOnlyInACommandThatHeStartedWithIt() = runTest {
        val own = FakeGuidance.skill("own", "Only the owner starts it.", "Do it my way.\n", modelInvocable = false, links = listOf("notes.md"))
        val notes = FakeGuidance.linkRevision("own", "notes.md") to "My notes.\n"
        val replies = listOf(skill("name" to "own"), skill("name" to "own", "file" to "notes.md"), fail)
        val without = harness(replies, own).apply { guidance.skillTexts = mapOf(notes) }
        val slashed = harness(replies.drop(1), own).apply { guidance.skillTexts = mapOf(notes) }

        without.run("Do it")
        slashed.run(TaskRequest(Harness.ID, "Do it", skill = "own"))

        assertEquals(listOf("Result (step 1): The owner starts this skill himself.", "Result (step 2): The owner starts this skill himself."), without.results().take(2).map { it.line })
        assertTrue(slashed.part(InputPartKind.GUIDANCE)!!.contains("The owner's skill own (skills/own/SKILL.md):\n  Do it my way."))
        assertEquals(CallStatus.DONE, slashed.results().first().status)
        assertTrue(slashed.results().first().loaded().endsWith("  My notes."))
    }

    // Spec 22.6.3: a skill that the owner started with its `/` is in the context under its header and counts in the run's
    // budget of loaded texts; loading it says so; a `/name` that names no skill that he may start adds nothing.
    @Test
    fun aStartedSkillIsInTheContextAndCountsInTheRunsBudget() = runTest {
        val started = FakeGuidance.skill("started", "Started.", body(6_000))
        val first = FakeGuidance.skill("first", "First.", body(6_000))
        val second = FakeGuidance.skill("second", "Second.", body(6_000))
        val hidden = FakeGuidance.skill("hidden", "Not for the slash.", "Hidden.\n", userInvocable = false)
        val harness = harness(listOf(skill("name" to "started"), skill("name" to "first"), skill("name" to "second"), fail), started, first, second)
        val nothing = harness(listOf(fail), started, hidden)
        val notStartable = harness(listOf(fail), started, hidden)

        harness.run(TaskRequest(Harness.ID, "Do it", skill = "started"))
        nothing.run(TaskRequest(Harness.ID, "Do it", skill = "nothing"))
        notStartable.run(TaskRequest(Harness.ID, "Do it", skill = "hidden"))

        assertTrue(harness.part(InputPartKind.GUIDANCE)!!.startsWith("The owner's skill started (skills/started/SKILL.md):\n  Keep it short."))
        assertTrue(goalReferences(harness).contains(GuidanceReference("skills/started/SKILL.md", "r-started")))
        val lines = harness.results().take(3).map { it.line!!.substringBefore('\n') }
        assertEquals(
            listOf(
                "Result (step 1): Already in the context.",
                "Result (step 2): loaded the owner's skill \"first\".",
                "Result (step 3): This run has loaded as much as it can; work with what is loaded.",
            ),
            lines,
        )
        assertNull(nothing.part(InputPartKind.GUIDANCE))
        assertNull(notStartable.part(InputPartKind.GUIDANCE))
    }

    // Spec 22.6.3 (plan 8F, gate 94): a run whose context holds the skill that the owner started traces it for the record
    // once; a `/name` of no skill or of one that he may not start traces nothing, because it started nothing.
    @Test
    fun aStartedSkillIsTracedForTheRecordAndASlashThatStartedNoSkillIsNot() = runTest {
        val started = FakeGuidance.skill("started", "Started.", "Do it.\n")
        val hidden = FakeGuidance.skill("hidden", "Not for the slash.", "Hidden.\n", userInvocable = false)
        val harness = harness(listOf(fail), started)
        val nothing = harness(listOf(fail), started, hidden)
        val notStartable = harness(listOf(fail), started, hidden)

        harness.run(TaskRequest(Harness.ID, "Do it", skill = "started"))
        nothing.run(TaskRequest(Harness.ID, "Do it", skill = "nothing"))
        notStartable.run(TaskRequest(Harness.ID, "Do it", skill = "hidden"))

        assertEquals(listOf(TraceEntry.SkillStarted), harness.goal.traces.filterIsInstance<TraceEntry.SkillStarted>())
        assertEquals(emptyList<TraceEntry>(), nothing.goal.traces.filterIsInstance<TraceEntry.SkillStarted>())
        assertEquals(emptyList<TraceEntry>(), notStartable.goal.traces.filterIsInstance<TraceEntry.SkillStarted>())
    }

    // Spec 22.6.2 and section 11.7: the first load of a text is a data step with progress; a refused load is neither.
    @Test
    fun theFirstLoadIsADataStepWithProgressAndARefusedLoadIsNone() = runTest {
        val refused = skill("name" to "nothing")
        val finish = call("finish", null, null, null, "summary" to "Loaded.", "evidence" to listOf(mapOf("step" to 3)))
        val harness = harness(listOf(refused, refused, skill("name" to "photos"), refused, refused, refused, finish), photos)

        val report = harness.run("Send my photos")

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(List(6) { ModelRole.LIGHTWEIGHT } + ModelRole.VERSATILE, harness.model.roles)
    }

    // Spec 22.6.2 (plan 8F, change to the design 4): each name that skill loaded, a skill's file under its skill's name, is
    // traced once in a run; a refused load is not.
    @Test
    fun eachLoadedNameIsTracedOncePerRun() = runTest {
        val replies = listOf(skill("name" to "photos"), skill("name" to "photos", "file" to "references/albums.md"), skill("name" to "nothing"), skill("name" to "travel"), fail)
        val harness = harness(replies, photos).apply {
            guidance.files = listOf(travel)
            guidance.skillTexts = mapOf(albums)
        }

        harness.run("Send my photos")

        assertEquals(listOf(TraceEntry.Loaded("photos"), TraceEntry.Loaded("travel")), harness.goal.traces.filterIsInstance<TraceEntry.Loaded>())
    }

    // Spec 22.5.4: a skill's body enters redacted once: a code becomes its placeholder, a literal placeholder `(OTP_1)`,
    // and hidden characters go.
    @Test
    fun aSkillsBodyEntersRedactedOnce() = runTest {
        val coded = FakeGuidance.skill("coded", "Codes.", "Pay with 4111 1111 1111 1111.\u200B Type [OTP_1] where it asks.\n")
        val harness = harness(listOf(skill("name" to "coded"), fail), coded)

        harness.run("Pay")

        val text = harness.results().first().loaded()
        assertTrue(text, text.contains("Pay with [CARD_1]. Type (OTP_1) where it asks."))
        assertFalse(text.contains("4111"))
        assertFalse(text.contains("\u200B"))
    }

    private fun goalReferences(harness: Harness): List<GuidanceReference> = harness.goal.events.filterIsInstance<TurnEvent.RunInput>().single().references

    private companion object {
        // A window whose quarter is below the floor (the fixed part, two full observations and the reply), so that the
        // budget is the floor's.
        const val FLOOR_WINDOW = 32_000
        const val LONG_LIST = 120
        const val CARD = "4111 1111 1111 1111"

        // Four digits in a row: any readable part of the card's groups.
        val DIGITS = Regex("[0-9]{4}")
    }
}
