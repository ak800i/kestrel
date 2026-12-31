package dev.kestrel.agent.tools

enum class ScreenCondition {
    APPEARS,
    DISAPPEARS,
    ENABLED,
    DISABLED,
    ;

    companion object {
        internal val byName = entries.associateBy { it.name.lowercase() }
    }
}
