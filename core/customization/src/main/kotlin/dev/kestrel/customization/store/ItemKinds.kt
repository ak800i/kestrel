package dev.kestrel.customization.store

import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.PathRefusal

/** The kind of item that a path makes (plans 8D, 8E and 8F). */
internal object ItemKinds {
    fun of(check: PathCheck.Item): ItemKind = when (check) {
        is PathCheck.Instructions -> ItemKind.INSTRUCTIONS
        is PathCheck.Memory -> ItemKind.MEMORY
        is PathCheck.Skill -> ItemKind.SKILL
        is PathCheck.Routine -> ItemKind.ROUTINE
        is PathCheck.SkillFile -> ItemKind.SKILL_FILE
    }

    /** The kind of the item at [path]: an item path of the layout's, or the store's own `facts` item; null for any other path. */
    fun ofPath(path: String): ItemKind? = when (val check = Layout.check(path)) {
        is PathCheck.Item -> of(check)
        is PathCheck.Refused -> ItemKind.FACTS.takeIf { check.reason == PathRefusal.STORE_ONLY }
    }
}
