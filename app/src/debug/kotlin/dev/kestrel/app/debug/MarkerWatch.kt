package dev.kestrel.app.debug

import dev.kestrel.agent.ModelUsage
import dev.kestrel.agent.port.Arrival
import dev.kestrel.agent.port.CalendarFilter
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataPort
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.FileItem
import dev.kestrel.agent.port.FilePort
import dev.kestrel.agent.port.FileSort
import dev.kestrel.agent.port.FileType
import dev.kestrel.agent.port.MediaKinds
import dev.kestrel.agent.port.NotificationWanted
import dev.kestrel.agent.port.NotificationWatch
import dev.kestrel.commands.text.Normalizer
import java.time.LocalDate

/**
 * The data tools of a task whose run gave a [marker], for agent-task's `markerInData=` (plan 6B-basefix): [seen] is
 * whether a result of a data tool that reads held the marker's words in order in one of its fields. It keeps only that
 * flag, never a value, and passes every result on unchanged.
 */
internal class MarkerWatch(private val data: DataPort, private val marker: String) : DataPort by data {
    @Volatile
    var seen = false
        private set

    override suspend fun findContact(name: String): DataResult = look(data.findContact(name))

    override suspend fun findMedia(from: LocalDate, until: LocalDate, kinds: MediaKinds): DataResult = look(data.findMedia(from, until, kinds))

    override suspend fun listEvents(from: LocalDate, to: LocalDate, calendars: CalendarFilter?, page: Int): DataResult =
        look(data.listEvents(from, to, calendars, page))

    override suspend fun listNotifications(): DataResult = look(data.listNotifications())

    override suspend fun watchNotifications(wanted: NotificationWanted): DataResult = when (val result = data.watchNotifications(wanted)) {
        is DataResult.Watches -> DataResult.Watches(
            object : NotificationWatch by result.watch {
                override suspend fun received(until: Long): Arrival? = result.watch.received(until)?.also { look(DataResult.Ok(listOf(it.line))) }
            },
        )
        else -> result
    }

    override suspend fun listSms(from: String?, limit: Int): DataResult = look(data.listSms(from, limit))

    override suspend fun listCalls(limit: Int): DataResult = look(data.listCalls(limit))

    override suspend fun webSearch(query: String, spent: (ModelUsage) -> Unit): DataResult = look(data.webSearch(query, spent))

    override suspend fun webFetch(address: String): DataResult = look(data.webFetch(address))

    override val files: FilePort = object : FilePort by data.files {
        override suspend fun list(folder: String?, name: String?, type: FileType?, sort: FileSort, page: Int): DataResult = look(data.files.list(folder, name, type, sort, page))

        override suspend fun read(item: FileItem): DataResult = look(data.files.read(item))
    }

    override fun alarmsRead(result: DataResult.Ok) {
        look(result)
        data.alarmsRead(result)
    }

    // A failure's lines reach the model too, as the calendars' line of a list_events whose calendar fits none.
    private fun look(result: DataResult): DataResult {
        val lines = when (result) {
            is DataResult.Ok -> result.lines
            is DataResult.Failed -> result.lines
            is DataResult.Text -> result.items + result.header + DataLine("", listOf(DataField("text", result.text)))
            else -> emptyList()
        }
        if (lines.any { line -> line.fields.any { holds(it.value, marker) } }) seen = true
        return result
    }

    override fun toString(): String = "MarkerWatch(seen=$seen)"

    companion object {
        /** Whether [text] holds [marker]'s words in order, compared as the matcher folds them (design D29 of sub-project 5). */
        fun holds(text: String, marker: String): Boolean {
            val wanted = Normalizer.words(marker)
            if (wanted.isEmpty()) return false
            val words = Normalizer.words(text)
            return (0..words.size - wanted.size).any { start -> wanted.indices.all { words[start + it] == wanted[it] } }
        }
    }
}
