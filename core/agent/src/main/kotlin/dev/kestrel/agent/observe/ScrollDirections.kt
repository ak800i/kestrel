package dev.kestrel.agent.observe

import dev.kestrel.agent.port.Direction
import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScrollAxis

/**
 * The directions in which an element offers to scroll, from its actions and its axis: a directional action, or a forward or
 * backward action along the element's known axis. The observation's "scroll down (more below)" and a far scroll's page by
 * the list's own scroll (plan 9B, A88b) read this one rule.
 */
internal object ScrollDirections {
    fun offered(element: ScreenElement): Set<Direction> {
        val actions = element.actions
        val axis = element.scrollAxis
        return Direction.entries.filterTo(linkedSetOf()) { direction ->
            when (direction) {
                Direction.UP -> ElementAction.SCROLL_UP in actions || (axis == ScrollAxis.VERTICAL && ElementAction.SCROLL_BACKWARD in actions)
                Direction.DOWN -> ElementAction.SCROLL_DOWN in actions || (axis == ScrollAxis.VERTICAL && ElementAction.SCROLL_FORWARD in actions)
                Direction.LEFT -> ElementAction.SCROLL_LEFT in actions || (axis == ScrollAxis.HORIZONTAL && ElementAction.SCROLL_BACKWARD in actions)
                Direction.RIGHT -> ElementAction.SCROLL_RIGHT in actions || (axis == ScrollAxis.HORIZONTAL && ElementAction.SCROLL_FORWARD in actions)
            }
        }
    }
}
