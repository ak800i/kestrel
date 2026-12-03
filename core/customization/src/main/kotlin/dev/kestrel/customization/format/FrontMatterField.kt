package dev.kestrel.customization.format

/**
 * The one rule of a front matter's text field (spec 22.3.5; plans 8C and 8E), which instructions and memory files both
 * read: absent or null is [Present] without a value; a text within [limit] is its value; anything else is no field (null),
 * which makes the file "Not used" with the field's name.
 */
internal object FrontMatterField {
    class Present(val value: String?)

    fun text(fields: Map<String, Any?>, key: String, limit: Int?): Present? {
        if (key !in fields || fields[key] == null) return Present(null)
        val value = fields[key] as? String ?: return null
        return if (limit != null && value.length > limit) null else Present(value)
    }
}
