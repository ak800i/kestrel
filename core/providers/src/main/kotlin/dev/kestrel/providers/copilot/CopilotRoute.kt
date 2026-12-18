package dev.kestrel.providers.copilot

import dev.kestrel.providers.chat.RequestStyle

/** Match only fixed relative API paths. A style preference chooses between advertised routes; it never creates one. */
class CopilotRoute private constructor(val path: String, val style: RequestStyle) {
    companion object {
        private val styles = mapOf(
            "/messages" to RequestStyle.ANTHROPIC, "/chat/completions" to RequestStyle.CHAT_COMPLETIONS, "/responses" to RequestStyle.RESPONSES,
        )
        private val gemini = Regex("(?:^|[-_.])gemini(?:$|[-_.])")

        fun at(path: String?): CopilotRoute? {
            path ?: return null
            val style = styles[path.removeSuffix("/").removePrefix("/v1")] ?: return null
            return CopilotRoute(path, style)
        }

        fun choose(id: String, vendor: String?, routes: List<CopilotRoute>): CopilotRoute? {
            val preferred = when {
                vendor.equals("Anthropic", ignoreCase = true) || "claude" in id.lowercase() -> RequestStyle.ANTHROPIC
                gemini.containsMatchIn(id.lowercase()) -> RequestStyle.CHAT_COMPLETIONS
                else -> RequestStyle.RESPONSES
            }
            return listOf(preferred, RequestStyle.RESPONSES, RequestStyle.CHAT_COMPLETIONS, RequestStyle.ANTHROPIC)
                .firstNotNullOfOrNull { style -> routes.firstOrNull { it.style == style } }
        }
    }
}
