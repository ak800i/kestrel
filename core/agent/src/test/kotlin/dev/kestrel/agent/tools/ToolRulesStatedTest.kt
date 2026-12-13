package dev.kestrel.agent.tools

import dev.kestrel.agent.CallRule
import dev.kestrel.agent.goal.ChecklistCheck
import dev.kestrel.agent.goal.ChecklistDraft
import dev.kestrel.agent.goal.ChecklistRules
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.providers.chat.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 11.4 (plan 9A, C4): every rule of Kestrel's checks of a call is classified, and each stated rule is told to the model. */
class ToolRulesStatedTest {
    @Test
    fun everyRuleOfTheChecksIsClassifiedOnPurpose() {
        // The map's keys are rules, so the rules that it leaves out are all that can differ.
        assertEquals("rules without a statement", emptySet<CallRule>(), CallRule.entries.toSet() - RuleStatements.ALL.keys)
    }

    @Test
    fun everyStatedRuleIsASentenceOfItsToolsDescriptionOrItsArguments() {
        val stated = RuleStatements.ALL.values.mapNotNull {
            when (it) {
                is Statement.Stated -> it
                is Statement.FormOrTypeBut -> it.stated
                Statement.FormOrType -> null
            }
        }.distinct()
        for (statement in stated) {
            val tools = statement.tool?.let { listOf(Tools.spec(it) ?: error("no tool ${statement.tool}")) }
                ?: Tools.ALL.filter { statement.argument in Tools.argumentNames(it.name) }
            assertTrue("no tool has the argument ${statement.argument}", tools.isNotEmpty())
            for (tool in tools) {
                val description = statement.argument?.let { description(tool, it) } ?: tool.description
                assertTrue("${tool.name} ${statement.argument.orEmpty()} does not say: ${statement.sentence}", statement.sentence in description)
            }
        }
    }

    @Test
    fun twoItemsDoingAreRefusedAndUpdateChecklistSaysSo() {
        val drafts = listOf(ChecklistDraft(null, "Open Clock", ItemState.DOING), ChecklistDraft(null, "Set the alarms", ItemState.DOING))
        assertEquals(CallRule.CHECKLIST_DOING, (ChecklistRules.check(drafts, null, emptySet(), 1) as ChecklistCheck.Refused).rule)
        assertTrue("At most one step is doing at a time." in Tools.spec(Tools.UPDATE_CHECKLIST)!!.description)
    }

    /** The description of [tool]'s argument [path]: a property, or a property of an array's items below the array's name. */
    private fun description(tool: ToolSpec, path: String): String {
        var schema: JsonObject = tool.parameters
        for ((index, name) in path.split('.').withIndex()) {
            if (index > 0) schema = schema["items"] as JsonObject
            schema = (schema["properties"] as JsonObject)[name] as? JsonObject ?: error("${tool.name} has no argument $path")
        }
        return (schema["description"] as JsonPrimitive).content
    }
}
