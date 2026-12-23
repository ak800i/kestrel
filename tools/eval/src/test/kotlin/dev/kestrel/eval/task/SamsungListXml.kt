package dev.kestrel.eval.task

import java.nio.file.Files
import java.nio.file.Path

/** Synthetic windows of Samsung Clock's alarm list, built on the A71's scrubbed recording `show-alarms-top.xml`. */
internal object SamsungListXml {
    const val APP = ClockApp.SAMSUNG
    private val fixtures = Path.of("../../core/agent/src/test/resources/dev/kestrel/agent/clock/samsung")
    val list: String = Files.readString(fixtures.resolve("show-alarms-top.xml"))
    val placeholder = """<node resource-id="$APP:id/alarm_list_cardView" />"""
    private val switchStart = """<node package="$APP" resource-id="$APP:id/alarm_onoff_switch""""

    fun fixture(name: String): String = Files.readString(fixtures.resolve("$name.xml"))

    fun node(id: String, extra: String = "", children: String = "", bounds: String = "[50,1100][850,1300]") =
        """<node package="$APP" resource-id="$APP:id/$id" bounds="$bounds" $extra>$children</node>"""

    fun card(repeat: String, name: String = "K123abcd", time: String = "14:25", bounds: String = "[50,1100][850,1300]"): String {
        val text = node("alarm_item_time", """text="$time"""", bounds = bounds) +
            node("alarm_name", """text="$name"""", bounds = bounds) + node("alarm_onoff_switch", """checkable="true" checked="true"""", bounds = bounds)
        val item = node("alarm_list_item", """content-desc="$time, $repeat, $name, On, Double tap to edit." """, text, bounds)
        return node("alarm_list_cardView", children = item, bounds = bounds)
    }

    /** The list with one card; [after] are rows of the list after the card's own row. */
    fun screen(repeat: String, name: String = "K123abcd", time: String = "14:25", after: String = ""): String =
        list.replace("$placeholder</node>", card(repeat, name, time) + "</node>" + after)

    /** The list with one card that names its ring date: [spoken] as its description says it, [shown] as its text shows it. */
    fun dated(spoken: String, shown: String, name: String = "K123abcd", time: String = "14:25"): String =
        screen(spoken, name, time).replace(switchStart, node("alarm_list_alert_date", """text="$shown" content-desc="$spoken, """") + switchStart)
}
