package dev.kestrel.agent

import dev.kestrel.agent.loop.OcrRepair
import dev.kestrel.agent.loop.ParsedElement
import dev.kestrel.agent.loop.VisionLines
import dev.kestrel.agent.loop.VisionParses
import dev.kestrel.agent.observe.TreeQuality
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.ImageType
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.ReasoningLevel
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plan 9B, Task 10: the vision parse with a conservative OCR repair when the tree cannot show the screen. */
class VisionParseTest {
    private val canvas: ScreenSnapshot = ScreenBuilder.screen("com.example.draw", "Draw") {
        button("Undo", 100)
        image(400)
    }.let { screen ->
        // The drawing area: a picture of most of the screen, without text and without children.
        screen.copy(elements = screen.elements.mapIndexed { index, element -> if (index == 1) element.copy(bounds = IntRect(0, 300, 1080, 2000)) else element })
    }

    private val form: ScreenSnapshot = ScreenBuilder.screen("com.example.form", "Form") {
        field("Name", "", 200)
        field("Email", "", 400)
        button("Save", 600)
        switch("Remember me", false, 800)
    }

    // Behaviour 1: the poor-tree rule marks a canvas, a web view without children and unlabelled icons as poor, and a
    // labelled list, a form and a settings page as not poor.
    @Test
    fun thePoorTreeRuleTellsTheScreensApart() {
        val web = ScreenBuilder.screen("com.android.chrome", "Chrome") {
            button("Back", 100)
            text("page", 300, className = "android.webkit.WebView")
        }.let { it.copy(elements = it.elements.mapIndexed { index, element -> if (index == 1) element.copy(label = null, text = null, bounds = IntRect(0, 300, 1080, 2000)) else element }) }
        val icons = ScreenBuilder.screen("com.example.player", "Player") {
            (0 until 5).forEach { button(null, 200 + it * 200) }
            button("Menu", 1400)
        }
        val list = ScreenBuilder.screen("com.example.chat", "Chats") {
            val chats = list("Chats", 200, 2000)
            row("Ana", 200, chats)
            row("Marko", 400, chats)
        }

        // Plan 9B's fix round 2: a picture's description names the picture, not what it shows, so a large picture is poor too.
        val photo = ScreenBuilder.screen("com.example.gallery", "Gallery") {
            icon("Back", 100)
            icon("Share", 100, left = 900, right = 1040)
        }.let { screen ->
            screen.copy(
                elements = screen.elements + screen.elements[0].copy(
                    key = "photo", className = "android.widget.ImageView", label = "Receipt.jpg", contentDescription = "Receipt.jpg", text = null,
                    clickable = false, actions = emptySet(), bounds = IntRect(0, 300, 1080, 2000),
                ),
            )
        }
        assertTrue(TreeQuality.poor(photo))
        assertTrue(TreeQuality.poor(canvas))
        assertTrue(TreeQuality.poor(web))
        assertTrue(TreeQuality.poor(icons))
        assertFalse(TreeQuality.poor(list))
        assertFalse(TreeQuality.poor(form))
        assertFalse(TreeQuality.poor(Screens.settingsPage("Wi-Fi", "Wi-Fi", true)))
    }

    private val parsed = buildJsonObject {
        put("parse", Json.parseToJsonElement("""[{"text": "Circle", "role": "button", "box": [100, 500, 300, 550]}, {"role": "image", "box": [0, 600, 1000, 900]}]"""))
    }

    private fun drawing(vararg replies: JsonObject, images: Boolean = true, approved: Boolean = true, versatileImages: Boolean = images): Harness {
        val model = ScriptedModel.INFO.copy(
            lightweight = ScriptedModel.INFO.lightweight.copy(takesImages = images),
            versatile = ScriptedModel.INFO.versatile.copy(takesImages = versatileImages),
        )
        return Harness(canvas, replies.toList() + call("fail", null, null, null, "reason" to "stop"), model = model).apply {
            if (approved) screenshots.approvals += "com.example.draw" to model.providerId
            eyes.lines = listOf(OcrLine("Circle", IntRect(108, 1200, 324, 1320), 0.95))
        }
    }

    // Behaviour 2: with consent and a model that takes images, a poor screen's observation holds VISION lines that can be
    // tapped; without consent or without images it holds none and no screenshot is taken.
    @Test
    fun aPoorScreensObservationHoldsVisionLinesOnlyWithConsentAndImages() = runTest {
        val shown = drawing(parsed)
        val report = shown.run("Draw a circle")
        // The report counts the parses: asked, failed, malformed, disagreed and shown (plan 9B's fix round 2).
        assertEquals(VisionCounts(asked = 1, shown = 1), report.vision)
        assertEquals("1/0/0/0/1", report.vision.wire)

        val text = shown.requestText(0)
        assertTrue(text, text.contains("VISION button \"Circle\""))
        assertTrue(text, text.contains("VISION image"))
        assertEquals(1, shown.model.parses.size)
        assertEquals(listOf(ModelRole.LIGHTWEIGHT), shown.model.parseRoles)
        // OCR reads the whole picture that the parse reads, so that their texts can agree (plan 9B's fix round 2).
        assertEquals(listOf(IntRect(0, 0, 1080, 2400)), shown.eyes.regions.single())

        // Plan 9B's fix round 2: a lightweight model without images leaves the parse to the versatile one, when it takes them.
        val versatile = drawing(parsed, images = false, versatileImages = true)
        versatile.run("Draw a circle")
        assertTrue(versatile.requestText(0), versatile.requestText(0).contains("VISION button \"Circle\""))
        assertEquals(listOf(ModelRole.VERSATILE), versatile.model.parseRoles)

        for (harness in listOf(drawing(images = false), drawing(approved = false))) {
            harness.run("Draw a circle")
            assertFalse(harness.requestText(0).contains("VISION"))
            assertEquals(0, harness.eyes.captures)
            assertTrue(harness.model.parses.isEmpty())
        }
        val notPoor = Harness(form, listOf(call("fail", null, null, null, "reason" to "stop")), model = ScriptedModel.INFO.copy(lightweight = ScriptedModel.INFO.lightweight.copy(takesImages = true)))
        notPoor.screenshots.approvals += "com.example.form" to ScriptedModel.INFO.providerId
        notPoor.run("Fill the form")
        assertEquals(0, notPoor.eyes.captures)
    }

    // Review of plan 9B's list formatting: the parse's picture is masked by the tree from before the capture, so a secret
    // that moved after the capture, as a row that a new message pushes down, would show beside its black box. The tree read
    // after the capture, past every cache, shows the move, and no picture goes to the model.
    @Test
    fun aParseWhoseMaskedPartMovedAfterTheCaptureIsNotSent() = runTest {
        val coded = ScreenBuilder.screen("com.example.draw", "Draw") {
            button("Undo", 100)
            text("Your code is 482193", 200)
            image(400)
        }.let { screen -> screen.copy(elements = screen.elements.mapIndexed { index, element -> if (index == 2) element.copy(bounds = IntRect(0, 300, 1080, 2000)) else element }) }
        val moved = coded.copy(elements = coded.elements.mapIndexed { index, element -> if (index == 1) element.copy(bounds = IntRect(40, 260, 1040, 300)) else element })
        val model = ScriptedModel.INFO.copy(lightweight = ScriptedModel.INFO.lightweight.copy(takesImages = true))
        val harness = Harness(coded, listOf(parsed, call("fail", null, null, null, "reason" to "stop")), model = model)
        harness.screenshots.approvals += "com.example.draw" to model.providerId
        harness.eyes.onRead = { harness.screen.unreported = moved }

        harness.run("Draw a circle")

        assertEquals(1, harness.eyes.captures)
        assertTrue(harness.model.parses.isEmpty())
        assertTrue(harness.eyes.encoded.isEmpty())
    }

    // Plan 9B's fix round 2: without OCR on the phone (its models missing, as on the benchmark AVD) the agreement cannot be
    // checked and nothing can be repaired, so the parse is shown as it came, rather than dropped as a disagreement.
    @Test
    fun withoutOcrTheParseIsShownUnrepaired() = runTest {
        val harness = drawing(parsed)
        harness.eyes.lines = null

        val report = harness.run("Draw a circle")

        assertTrue(harness.requestText(0), harness.requestText(0).contains("VISION button \"Circle\""))
        assertEquals(VisionCounts(asked = 1, shown = 1), report.vision)
    }

    // Behaviour 4 (A, as a JVM test): a parsed text holding a card number is redacted as screen text is.
    @Test
    fun aParsedCardNumberIsRedacted() = runTest {
        val card = buildJsonObject { put("parse", Json.parseToJsonElement("""[{"text": "4111 1111 1111 1111", "role": "text", "box": [100, 500, 600, 550]}]""")) }
        val harness = drawing(card)
        harness.eyes.lines = listOf(OcrLine("4111 1111 1111 1111", IntRect(108, 1200, 648, 1320), 0.95))

        harness.run("Read the card")

        assertFalse(harness.requestText(0), harness.requestText(0).contains("4111 1111 1111 1111"))
        assertTrue(harness.requestText(0), harness.requestText(0).contains("VISION text"))
    }

    // Behaviour 3: the repair adds, fills and snaps as specified, never overwrites, moves only on a unique match; a parse with
    // 2 of 10 texts confirmed is requested again and then dropped.
    @Test
    fun theRepairAddsFillsAndSnapsAndAParseThatDisagreesIsDropped() = runTest {
        val save = ParsedElement("Save", "button", IntRect(0, 0, 100, 50))
        val blank = ParsedElement(null, "icon", IntRect(200, 0, 300, 50))
        val title = ParsedElement("Title", "text", IntRect(400, 0, 600, 50))
        val ocr = listOf(
            OcrLine("Save", IntRect(10, 5, 90, 45), 0.9),
            OcrLine("Gear", IntRect(210, 5, 290, 45), 0.9),
            OcrLine("Titel", IntRect(400, 0, 600, 50), 0.9),
            OcrLine("Footer", IntRect(0, 900, 300, 950), 0.95),
            OcrLine("x", IntRect(0, 1000, 20, 1020), 0.99),
            OcrLine("Faint", IntRect(500, 900, 700, 950), 0.5),
        )

        val repaired = OcrRepair.repair(listOf(save, blank, title), ocr)

        assertEquals(IntRect(10, 5, 90, 45), repaired[0].bounds)
        assertEquals("Gear", repaired[1].text)
        assertEquals("Title", repaired[2].text)
        assertEquals(listOf("Footer"), repaired.drop(3).map { it.text })
        // The review of plan 9B: a line that OCR added is an OCR line, which the safety check reads as its words say, never
        // a parsed text, whose call words name no call.
        assertEquals(listOf(null), repaired.drop(3).map { it.role })
        val window = ScreenBuilder.screen("com.example.draw") { text("Canvas", 100) }
        assertEquals(listOf(false), VisionLines.of(repaired.drop(3), window).map { it.content })
        val twice = OcrRepair.repair(listOf(save), ocr + OcrLine("Save", IntRect(0, 600, 80, 640), 0.9))
        assertEquals(save.bounds, twice.first().bounds)

        val ten = (1..10).map { ParsedElement("Word $it", "text", IntRect(0, it * 100, 200, it * 100 + 50)) }
        val two = listOf(OcrLine("Word 1", IntRect(0, 100, 200, 150), 0.9), OcrLine("Word 2", IntRect(0, 200, 200, 250), 0.9))
        assertFalse(OcrRepair.agrees(ten, two))
        assertTrue(OcrRepair.agrees(ten, two + OcrLine("Word 3", IntRect(0, 300, 200, 350), 0.9)))

        val disagreeing = buildJsonObject {
            put("parse", Json.parseToJsonElement((1..10).joinToString(",", "[", "]") { """{"text": "Word $it", "role": "text", "box": [0, ${it * 50}, 200, ${it * 50 + 20}]}""" }))
        }
        val harness = drawing(disagreeing, disagreeing)
        harness.eyes.lines = two
        assertEquals(VisionCounts(asked = 2, disagreed = 1), harness.run("Draw a circle").vision)
        assertEquals(2, harness.model.parses.size)
        assertFalse(harness.requestText(0).contains("VISION"))
    }

    // A76: a reply that cut its list short, as a box written "...", is no parse, and it is asked for once more, as a parse that
    // disagrees with OCR is; two such replies leave the screen without a parse.
    @Test
    fun aMalformedParseIsAskedForOnceMore() = runTest {
        val cut = buildJsonObject { put("parse", Json.parseToJsonElement("""[{"text": "Search", "role": "icon", "box": [30, 90, 120, 110]}, {"role": "icon", "box": "..."}]""")) }

        val again = drawing(cut, parsed)
        assertEquals(VisionCounts(asked = 2, malformed = 1, shown = 1), again.run("Draw a circle").vision)
        assertTrue(again.requestText(0), again.requestText(0).contains("VISION button \"Circle\""))

        val twice = drawing(cut, cut)
        assertEquals(VisionCounts(asked = 2, malformed = 2), twice.run("Draw a circle").vision)
        assertFalse(twice.requestText(0).contains("VISION"))
    }

    // A77: a reply cut at the output limit, a filtered one or one over the cap would come back so again, so it is asked once.
    @Test
    fun aParseThatCannotComeBackWholeIsAskedOnce() = runTest {
        val cells = (0 until 201).joinToString(",") { """{"text": "${it + 1}", "role": "text", "box": [0, 0, 10, 10]}""" }
        val replies = listOf(
            buildJsonObject {
                put("parse", Json.parseToJsonElement("""[{"text": "Search", "role": "icon", "box": [30, 90, 120, 110]}, {"role": "icon"}]"""))
                put("stop", "MAX_TOKENS")
            },
            buildJsonObject {
                put("parse", Json.parseToJsonElement("""[{"role": "icon"}]"""))
                put("stop", "FILTERED")
            },
            buildJsonObject { put("parse", Json.parseToJsonElement("[$cells]")) },
        )
        for (reply in replies) {
            val harness = drawing(reply)
            assertEquals(VisionCounts(asked = 1, malformed = 1), harness.run("Draw a circle").vision)
            assertEquals(1, harness.model.parses.size)
        }
    }

    // A78: a well-formed reply that disagrees with OCR is asked for again only when it ended whole, as a malformed one is; cut
    // at the output limit or filtered, it would come back so again, and it costs one request.
    @Test
    fun aDisagreeingParseThatEndedCutOrFilteredIsAskedOnce() = runTest {
        val words = (1..10).joinToString(",", "[", "]") { """{"text": "Word $it", "role": "text", "box": [0, ${it * 50}, 200, ${it * 50 + 20}]}""" }
        for (stop in listOf("MAX_TOKENS", "FILTERED")) {
            val disagreeing = buildJsonObject {
                put("parse", Json.parseToJsonElement(words))
                put("stop", stop)
            }
            val harness = drawing(disagreeing, disagreeing)
            harness.eyes.lines = listOf(OcrLine("Word 1", IntRect(0, 100, 200, 150), 0.9))

            assertEquals(stop, VisionCounts(asked = 1, disagreed = 1), harness.run("Draw a circle").vision)
            assertEquals(stop, 1, harness.model.parses.size)
        }
    }

    // Behaviour 4: a recorded reply becomes elements in screen coordinates, and a malformed one is refused.
    @Test
    fun aReplyIsParsedStrictly() {
        fun response(arguments: String) = ChatResponse(
            ChatMessage.Assistant(listOf(AssistantPart.ToolCall("c", VisionParses.TOOL, Json.parseToJsonElement(arguments) as JsonObject))),
            StopReason.TOOL_CALL, Usage(0, 0), "m", null,
        )
        val area = IntRect(0, 100, 1000, 2100)

        assertEquals(
            listOf(ParsedElement("Save", "button", IntRect(100, 300, 300, 400))),
            VisionParses.elements(response("""{"elements": [{"text": "Save", "role": "button", "box": [100, 100, 300, 150]}]}"""), area),
        )
        assertNull(VisionParses.elements(response("""{"elements": [{"text": "Save", "role": "button", "box": [100, 100, 50, 150]}]}"""), area))
        assertNull(VisionParses.elements(response("""{"elements": [{"text": "Save", "role": "robot", "box": [100, 100, 300, 150]}]}"""), area))
        assertNull(VisionParses.elements(response("""{"elements": [{"text": "Save", "role": "button", "box": [100, 100, 300]}]}"""), area))
        assertNull(VisionParses.elements(response("""{"items": []}"""), area))
        // A whole number written with a fraction is the same number.
        assertEquals(
            listOf(ParsedElement("Save", "button", IntRect(100, 300, 300, 400))),
            VisionParses.elements(response("""{"elements": [{"text": "Save", "role": "button", "box": [100.0, 100, 300, 150.0]}]}"""), area),
        )
        assertNull(VisionParses.elements(response("""{"elements": [{"text": "Save", "role": "button", "box": [100.5, 100, 300, 150]}]}"""), area))
    }

    // A76: a month grid of 42 days, its weekday names and its events parsed into 132 elements on kestrel-aw, and the
    // parse was dropped whole, so its days had no labels and the model tapped the wrong day. A dense screen keeps its parse.
    @Test
    fun aDenseScreensParseIsKept() {
        val cells = (0 until 132).joinToString(",") { """{"text": "${it + 1}", "role": "text", "box": [${it % 7 * 140}, ${it / 7 * 50}, ${it % 7 * 140 + 100}, ${it / 7 * 50 + 40}]}""" }
        val response = ChatResponse(
            ChatMessage.Assistant(listOf(AssistantPart.ToolCall("c", VisionParses.TOOL, Json.parseToJsonElement("""{"elements": [$cells]}""") as JsonObject))),
            StopReason.TOOL_CALL, Usage(0, 0), "m", null,
        )

        assertEquals(132, VisionParses.elements(response, IntRect(0, 0, 1000, 1000))?.size)
    }

    // A76: the parse transcribes, so its reasoning spent the output that the elements needed; with 1,464 and 1,577
    // reasoning tokens two month grids were cut at the output limit before their list of elements ended.
    // A77: a model that does not reason unasked, as adaptive Claude 4.6 models, gets no level, which would turn its thinking on.
    @Test
    fun theParseAsksForTheLeastReasoning() {
        val image = Part.Image(ImageType.PNG, ByteArray(4))

        assertEquals(ReasoningLevel.MINIMAL, VisionParses.request(image, reasonsUnasked = true).reasoning)
        assertNull(VisionParses.request(image, reasonsUnasked = false).reasoning)
    }
}
