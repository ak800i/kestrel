package dev.kestrel.customization.gate

import dev.kestrel.commands.text.Normalizer
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.customization.format.ValuesRead
import dev.kestrel.safety.Placeholders
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.ScreenLine
import dev.kestrel.safety.Vault

/**
 * The one gate between the encrypted store and every plain copy that Kestrel writes, an export or a share now and the
 * folder from plan 8D (spec 22.3.3; D41): a revision passes only when its bytes are UTF-8 text without NUL, and in each
 * reading, the source as written and the values that every reader of the format decodes from it, there is no
 * placeholder and the redactor of section 12.6 finds no secret. Both readings are read as the model reads a text, without
 * its hidden characters, so that a zero-width character inside a placeholder or between a card number's groups hides
 * nothing. Each check uses a fresh vault, so that no value of a task's vault is involved.
 *
 * The decoded reading is [GateReading]'s, by [path]: a Markdown file's front matter (plan 8C), whatever
 * Kestrel's own rules for its prompts say about that front matter, and it fails closed: a front matter that no reader can
 * decode never passes. Its lines go through the redactor's one pass over joined texts, each entry's key beside its value
 * and a list's items side by side, so that a secret split over several values is found as a screen's would be. Plan
 * 8E adds the memory entries' JSON strings and the `facts` item's values by their paths (`MemoryFormat.values`,
 * `FactsFormat.values`); plan 8F adds the strings and numbers of every JSON file of a skill folder, its `routine.json`
 * and any other (`JsonValues`), which a prompt reads decoded too (`SkillFileText`).
 */
class WriteGate {
    fun check(path: String, bytes: ByteArray): GateResult {
        val text = when (val read = TextFile.read(bytes)) {
            is TextRead.Text -> read.text
            is TextRead.Refused -> return GateResult.NotText
        }
        val decoded = when (val values = decoded(path, text)) {
            ValuesRead.None -> emptyList()
            ValuesRead.Unreadable -> return GateResult.Undecodable
            is ValuesRead.Values -> values.lines
        }
        if ((listOf(text) + decoded.flatten()).any { Placeholders.holdsOne(Normalizer.visible(it)) }) return GateResult.Placeholder
        val redactor = Redactor(Vault())
        val screen = decoded.mapIndexed { index, line -> ScreenLine(line.map { ScreenLine.Part(it) }, visualLine = index) }
        // The texts hold no placeholder of their own, so every placeholder in the redacted texts is a secret's.
        val redacted = listOf(redactor.redact(text)) + redactor.screen(screen).lines.flatten()
        return redacted.firstNotNullOfOrNull { Placeholders.PATTERN.find(it) }?.let { GateResult.Secret(it.groupValues[1]) } ?: GateResult.Passes
    }

    private fun decoded(path: String, text: String): ValuesRead = GateReading.of(path, text)
}
