package dev.kestrel.app

import android.content.Context
import android.text.format.DateFormat
import dev.kestrel.agent.port.ClockForm
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

/** The form of the phone's times now, by Android's 12/24-hour setting. */
internal val Context.clockForm: ClockForm get() = if (DateFormat.is24HourFormat(this)) ClockForm.TWENTY_FOUR else ClockForm.TWELVE

/** [wall] as the settings pages show it, such as "29 Dec 2026, 18:04:09", in the words of Kestrel's language. */
internal fun ClockForm.dateAndTime(wall: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(wall).atZone(zone).let { "${DATE.format(it)}, ${timeWithSeconds(it)}" }
