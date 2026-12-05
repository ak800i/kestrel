package dev.kestrel.customization.format

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A skill's SKILL.md and the files that it links to (main spec 22.3.5 and 22.6.1; B72, B73, B74; plan 8F). */
class SkillFormatTest {
    private fun read(text: String) = SkillFormat.read(Layout.check(PATH) as PathCheck.Skill, text.encodeToByteArray())

    private fun notUsed(text: String) = (read(text) as SkillRead.NotUsed).reason

    private fun skill(fields: String, body: String = "Steps.\n") = "---\nname: telegram-photos\ndescription: Share photos.\n$fields---\n$body"

    // B72 and B73: every field of the standard and VS Code's two flags, the body as it is, its links and the unknown keys.
    @Test
    fun aFullSkillIsReadWithEveryFieldItsLinksAndItsUnknownKeys() {
        val text = "---\n" +
            "name: telegram-photos\n" +
            "description: >\n  Share photos to a Telegram chat.\n  Use when the owner asks to send photos.\n" +
            "license: Apache-2.0\n" +
            "compatibility: Android 13 or later\n" +
            "metadata:\n  version: \"1.2\"\n  author: Ana\n" +
            "allowed-tools: Bash  Read\n" +
            "disable-model-invocation: false\n" +
            "user-invocable: true\n" +
            "argument-hint: \"[chat]\"\n" +
            "---\n" +
            "# Steps\n\nSee [the steps](./references/steps.md).\n"

        val read = read(text) as SkillRead.Used

        assertEquals(
            SkillHead(
                name = "telegram-photos",
                description = "Share photos to a Telegram chat. Use when the owner asks to send photos.",
                version = "1.2",
                license = "Apache-2.0",
                compatibility = "Android 13 or later",
                metadata = mapOf("version" to "1.2", "author" to "Ana"),
                allowedTools = listOf("Bash", "Read"),
                modelInvocable = true,
                userInvocable = true,
            ),
            read.head,
        )
        assertEquals("# Steps\n\nSee [the steps](./references/steps.md).\n", read.body)
        assertEquals(listOf("references/steps.md"), read.links)
        assertEquals(listOf("argument-hint"), read.unknownKeys)
        assertEquals(listOf("Grep", "Read"), (read(skill("allowed-tools:\n  - Grep\n  - Read\n")) as SkillRead.Used).head.allowedTools)
    }

    // B72: the name is the folder's, and the description, the compatibility and the metadata keep their limits and types.
    @Test
    fun aNameThatIsNotTheFoldersOrAFieldOutsideItsRuleIsNotUsed() {
        assertEquals(NotUsedReason.SkillName, notUsed("---\nname: telegram\ndescription: d\n---\nx\n"))
        assertEquals(NotUsedReason.Field("name"), notUsed("---\ndescription: d\n---\nx\n"))
        assertEquals(NotUsedReason.Field("description"), notUsed("---\nname: telegram-photos\n---\nx\n"))
        assertEquals(NotUsedReason.Field("description"), notUsed("---\nname: telegram-photos\ndescription: ${"d".repeat(1_025)}\n---\nx\n"))
        assertTrue(read("---\nname: telegram-photos\ndescription: ${"d".repeat(1_024)}\n---\nx\n") is SkillRead.Used)
        assertEquals(NotUsedReason.Field("compatibility"), notUsed(skill("compatibility: ${"c".repeat(501)}\n")))
        assertTrue(read(skill("compatibility: ${"c".repeat(500)}\n")) is SkillRead.Used)
        assertEquals(NotUsedReason.Field("metadata"), notUsed(skill("metadata:\n  - version\n")))
    }

    // B73: each flag alone works, only a YAML boolean is a flag, and a skill that nobody can start is not used.
    @Test
    fun theFlagsAreBooleansAndASkillThatNobodyCanStartIsNotUsed() {
        val modelOff = (read(skill("disable-model-invocation: true\n")) as SkillRead.Used).head
        val userOff = (read(skill("user-invocable: false\n")) as SkillRead.Used).head

        assertEquals(false to true, modelOff.modelInvocable to modelOff.userInvocable)
        assertEquals(true to false, userOff.modelInvocable to userOff.userInvocable)
        assertEquals(NotUsedReason.Field("disable-model-invocation"), notUsed(skill("disable-model-invocation: \"yes\"\n")))
        assertEquals(NotUsedReason.Unreachable, notUsed(skill("disable-model-invocation: true\nuser-invocable: false\n")))
        assertEquals(NotUsedReason.Field("name"), notUsed("Steps without a front matter.\n"))
    }

    // B74: links as CommonMark reads them; only a relative target inside the folder counts, once, in its first order.
    @Test
    fun theLinksAreTheRelativeTargetsInsideTheFolderInTheirOrder() {
        val body = "Read [steps](./references/steps.md) and [the list](references/my%20list.md#part).\n" +
            "Also [data][d], [d] and [again](references/steps.md?q=1).\n\n" +
            "![image](assets/i.png) [web](https://example.com) [mail](mailto:a@example.com) [abs](/etc/x.md) " +
            "[up](../x.md) [frag](#only) `[code](references/code.md)`\n\n" +
            "```\n[fenced](references/fenced.md)\n```\n\n" +
            "[d]: ./data/d.json\n"

        assertEquals(listOf("references/steps.md", "references/my list.md", "data/d.json"), SkillLinks.of(body))
    }

    // Spec 22.6.1: a text file by its extension, in any case, or any text under scripts/; never an image or another text.
    // A JSON file holds JSON, because a file that does not decode is not loadable (fix 93; SkillOperationsTest).
    @Test
    fun aFileIsLoadableWhenItIsTextByItsExtensionOrUnderScripts() {
        val text = "Steps.\n".encodeToByteArray()

        for (file in listOf("a.md", "references/a.txt", "data/a.csv", "references/A.MD", "scripts/run.sh")) {
            assertTrue(file, SkillLinks.loadable(file, text))
        }
        assertTrue(SkillLinks.loadable("data/a.JSON", "\"Steps.\"\n".encodeToByteArray()))
        assertFalse(SkillLinks.loadable("scripts/run.sh", "echo\u0000".encodeToByteArray()))
        assertFalse(SkillLinks.loadable("assets/i.png", text))
        assertFalse(SkillLinks.loadable("references/page.html", text))
    }

    private companion object {
        const val PATH = "skills/telegram-photos/SKILL.md"
    }
}
