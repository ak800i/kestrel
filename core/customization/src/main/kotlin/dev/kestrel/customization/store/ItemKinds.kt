package dev.kestrel.customization.store

import dev.kestrel.customization.format.PathCheck

/** The kind of item that a path of the layout makes (plan 8D); plans 8E and 8F add a line for each of their paths. */
internal object ItemKinds {
    fun of(check: PathCheck.Item): ItemKind = when (check) {
        is PathCheck.Instructions -> ItemKind.INSTRUCTIONS
    }
}
