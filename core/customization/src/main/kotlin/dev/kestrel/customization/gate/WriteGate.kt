package dev.kestrel.customization.gate

import dev.kestrel.commands.text.Normalizer
import dev.kestrel.customization.format.FrontMatter
import dev.kestrel.customization.format.FrontMatterRead
import dev.kestrel.customization.format.TextFile
import dev.kestrel.customization.format.TextRead
import dev.kestrel.safety.Placeholders
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault

/**
 * The one gate between the encrypted store and every plain copy that Kestrel writes, an export or a share now and the
 * folder from plan 8D (spec 22.3.3; D41): a revision passes only when its bytes are UTF-8 text without NUL, and in each
 * reading, the source as written and every value that a reader of the format decodes from it, there is no placeholder
 * and the redactor of section 12.6 changes nothing. The redactor reads a text without its hidden characters, so the
 * comparison is with the text's visible form: a zero-width character alone changes nothing, but one that splits a card
 * number hides nothing. Each check uses a fresh vault, so that no value of a task's vault is involved. The decoded
 * readings of this plan are a Markdown file's front matter's keys and scalars (`FrontMatterRead.Fields.scalars`), which
 * [path] tells; plans 8E and 8F add the memory entries' JSON strings and `routine.json`'s strings by their paths.
 */
class WriteGate {
    fun check(path: String, bytes: ByteArray): GateResult {
        val text = when (val read = TextFile.read(bytes)) {
            is TextRead.Text -> read.text
            is TextRead.Refused -> return GateResult.NotText
        }
        val readings = listOf(text) + decoded(path, text)
        if (readings.any { Placeholders.holdsOne(it) }) return GateResult.Placeholder
        val redactor = Redactor(Vault())
        for (reading in readings) {
            val redacted = redactor.redact(reading)
            if (redacted != Normalizer.visible(reading)) {
                val tag = Placeholders.PATTERN.find(redacted)?.groupValues?.get(1)
                return GateResult.Secret(tag ?: UNKNOWN)
            }
        }
        return GateResult.Passes
    }

    // The values that a reader decodes from [text] at [path]: a Markdown file's front matter. A front matter that cannot
    // be read has none, and its source is still checked.
    private fun decoded(path: String, text: String): List<String> =
        if (!path.endsWith(MARKDOWN)) emptyList() else (FrontMatter.read(text) as? FrontMatterRead.Fields)?.scalars.orEmpty()

    private companion object {
        const val MARKDOWN = ".md"

        // A change that no placeholder names, which the redactor's (KIND_n) of a literal placeholder would be; the
        // placeholder check comes first, so it does not happen today.
        const val UNKNOWN = "SECRET"
    }
}
