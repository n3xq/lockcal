package com.lockcal.agenda

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Instances
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.TreeMap

data class Ev(
    val title: String, val loc: String, val color: Int, val allDay: Boolean,
    val startMs: Long, val endMs: Long, val idx: Int, val count: Int
)

data class CalInfo(val id: Long, val name: String, val account: String)

object CalRepo {
    fun hasPerm(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private fun utc(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()

    fun calendars(ctx: Context): List<CalInfo> {
        val out = ArrayList<CalInfo>()
        if (!hasPerm(ctx)) return out
        val proj = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME
        )
        ctx.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) out.add(CalInfo(c.getLong(0), c.getString(1) ?: "?", c.getString(2) ?: ""))
        }
        return out
    }

    /** Events grouped by day. Multi-day events appear on every day they cover. */
    fun load(ctx: Context, daysAhead: Int, selected: Set<String>): Map<LocalDate, List<Ev>> {
        val out = TreeMap<LocalDate, MutableList<Ev>>()
        if (!hasPerm(ctx)) return out
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val endDate = today.plusDays(daysAhead.toLong())
        val b = Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(b, today.atStartOfDay(zone).toInstant().toEpochMilli())
        ContentUris.appendId(b, endDate.atStartOfDay(zone).toInstant().toEpochMilli())
        val proj = arrayOf(
            Instances.TITLE, Instances.EVENT_LOCATION, Instances.BEGIN, Instances.END,
            Instances.ALL_DAY, Instances.EVENT_COLOR, Instances.CALENDAR_COLOR
        )
        val ids = selected.mapNotNull { it.toLongOrNull() }
        val sel = if (ids.isEmpty()) null else "${Instances.CALENDAR_ID} IN (${ids.joinToString(",")})"

        ctx.contentResolver.query(b.build(), proj, sel, null, "${Instances.BEGIN} ASC")?.use { c ->
            while (c.moveToNext()) {
                val begin = c.getLong(2)
                val end = c.getLong(3)
                val allDay = c.getInt(4) == 1
                // Per-event color if set in Google Calendar, else the calendar's color
                val col = (if (c.isNull(5)) c.getInt(6) else c.getInt(5)) or (0xFF shl 24)

                val sd: LocalDate
                val ed: LocalDate // exclusive
                if (allDay) {
                    sd = utc(begin); ed = utc(end)
                } else {
                    sd = Instant.ofEpochMilli(begin).atZone(zone).toLocalDate()
                    val e = Instant.ofEpochMilli(end).atZone(zone)
                    ed = if (end > begin && e.toLocalTime() == LocalTime.MIDNIGHT) e.toLocalDate()
                    else e.toLocalDate().plusDays(1)
                }
                val count = ChronoUnit.DAYS.between(sd, ed).toInt().coerceAtLeast(1)
                var d = if (sd.isBefore(today)) today else sd
                val last = if (ed.isBefore(endDate)) ed else endDate
                val title = c.getString(0) ?: "(No title)"
                val loc = c.getString(1) ?: ""
                while (d.isBefore(last)) {
                    val idx = ChronoUnit.DAYS.between(sd, d).toInt() + 1
                    out.getOrPut(d) { ArrayList() }.add(Ev(title, loc, col, allDay, begin, end, idx, count))
                    d = d.plusDays(1)
                }
            }
        }
        out.values.forEach { l -> l.sortWith(compareBy<Ev>({ !it.allDay }, { it.startMs })) }
        return out
    }
}
