package com.lockcal.agenda

import android.content.Context
import android.graphics.Color
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.TreeMap
import java.util.concurrent.TimeUnit

/** One event as fetched from Google (all-day events use UTC-midnight millis, end exclusive). */
data class Base(
    val title: String, val loc: String, val color: Int, val allDay: Boolean,
    val startMs: Long, val endMs: Long, val calId: String, val type: String,
    val def: Boolean = true   // was this calendar visible (ticked) in Google Calendar?
)

/** One event on one day (multi-day events produce one Ev per day). */
data class Ev(
    val title: String, val loc: String, val color: Int, val allDay: Boolean,
    val startMs: Long, val endMs: Long, val idx: Int, val count: Int, val icon: String
)

data class GCalInfo(val id: String, val name: String, val color: Int, val selected: Boolean)

object GCal {
    private const val API = "https://www.googleapis.com/calendar/v3"
    private const val SCOPE = "https://www.googleapis.com/auth/calendar.readonly"

    fun authRequest(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    /** Access token. Silent once the user has granted access in the app. Never call on the main thread. */
    fun token(ctx: Context): String {
        val r = Tasks.await(Identity.getAuthorizationClient(ctx).authorize(authRequest()), 20, TimeUnit.SECONDS)
        if (r.hasResolution()) throw IOException("Not connected - open LockCal and tap Connect Google Calendar")
        return r.accessToken ?: throw IOException("No access token returned")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun parseColor(s: String): Int =
        try { Color.parseColor(s) } catch (e: Exception) { Color.GRAY }

    private fun get(url: String, tok: String): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.setRequestProperty("Authorization", "Bearer $tok")
            c.connectTimeout = 15000
            c.readTimeout = 20000
            if (c.responseCode != 200) {
                val err = c.errorStream?.bufferedReader()?.readText()?.take(300) ?: ""
                throw IOException("Google API ${c.responseCode}: $err")
            }
            return JSONObject(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
    }

    fun calendarList(tok: String): List<GCalInfo> {
        val out = ArrayList<GCalInfo>()
        var page: String? = null
        do {
            val url = "$API/users/me/calendarList?minAccessRole=reader&maxResults=250" +
                (page?.let { "&pageToken=" + enc(it) } ?: "")
            val j = get(url, tok)
            val items = j.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) {
                val o = items.getJSONObject(i)
                val name = o.optString("summaryOverride", o.optString("summary", "?"))
                out.add(GCalInfo(o.getString("id"), name, parseColor(o.optString("backgroundColor")), o.optBoolean("selected", false)))
            }
            page = j.optString("nextPageToken", "").ifEmpty { null }
        } while (page != null)
        return out
    }

    /** Google's event color palette (colorId -> background color). */
    private fun palette(tok: String): Map<String, Int> {
        val e = get("$API/colors?fields=event", tok).optJSONObject("event") ?: return emptyMap()
        val m = HashMap<String, Int>()
        for (k in e.keys()) m[k] = parseColor(e.getJSONObject(k).optString("background"))
        return m
    }

    private fun utcMs(date: String) = LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    private fun utc(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()

    fun fetch(tok: String, daysAhead: Int, chosen: Set<String>, chosenW: Set<String>): List<Base> {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val f = DateTimeFormatter.ISO_OFFSET_DATE_TIME
        val tmin = enc(today.minusDays(7).atStartOfDay(zone).toOffsetDateTime().format(f))
        val tmax = enc(today.plusDays(daysAhead.toLong()).atStartOfDay(zone).toOffsetDateTime().format(f))
        val pal = palette(tok)
        val cals = calendarList(tok).filter {
            (if (chosen.isEmpty()) it.selected else chosen.contains(it.id)) ||
                (if (chosenW.isEmpty()) it.selected else chosenW.contains(it.id))
        }
        val out = ArrayList<Base>()
        var failed = 0
        var lastErr: IOException? = null

        for (cal in cals) {
            try {
                var page: String? = null
                var guard = 0
                do {
                    val url = "$API/calendars/${enc(cal.id)}/events?singleEvents=true&orderBy=startTime&maxResults=250" +
                        "&timeMin=$tmin&timeMax=$tmax" +
                        "&fields=nextPageToken,items(summary,location,start,end,colorId,eventType,status)" +
                        (page?.let { "&pageToken=" + enc(it) } ?: "")
                    val j = get(url, tok)
                    val items = j.optJSONArray("items") ?: JSONArray()
                    for (i in 0 until items.length()) {
                        val o = items.getJSONObject(i)
                        if (o.optString("status") == "cancelled") continue
                        val s = o.optJSONObject("start") ?: continue
                        val e = o.optJSONObject("end") ?: continue
                        val allDay = s.has("date")
                        val sMs: Long
                        val eMs: Long
                        if (allDay) {
                            sMs = utcMs(s.getString("date")); eMs = utcMs(e.getString("date"))
                        } else {
                            sMs = OffsetDateTime.parse(s.getString("dateTime")).toInstant().toEpochMilli()
                            eMs = OffsetDateTime.parse(e.getString("dateTime")).toInstant().toEpochMilli()
                        }
                        val cid = o.optString("colorId", "")
                        val col = if (cid.isNotEmpty() && pal.containsKey(cid)) pal[cid]!! else cal.color
                        out.add(Base(o.optString("summary", "(No title)"), o.optString("location", ""), col, allDay,
                            sMs, eMs, cal.id, o.optString("eventType", ""), cal.selected))
                    }
                    page = j.optString("nextPageToken", "").ifEmpty { null }
                    guard++
                } while (page != null && guard < 4)
            } catch (e: IOException) {
                failed++
                lastErr = e
            }
        }
        if (cals.isNotEmpty() && failed == cals.size && lastErr != null) throw lastErr
        return out
    }

    // ---- cache (so the wallpaper still draws offline / after a reboot) ----
    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "events_v3.json")

    fun cacheAgeMs(ctx: Context): Long {
        val f = cacheFile(ctx)
        return if (f.exists()) System.currentTimeMillis() - f.lastModified() else Long.MAX_VALUE
    }

    private fun saveCache(ctx: Context, list: List<Base>) {
        val a = JSONArray()
        for (b in list) {
            a.put(JSONObject().put("t", b.title).put("l", b.loc).put("c", b.color).put("a", b.allDay)
                .put("s", b.startMs).put("e", b.endMs).put("k", b.calId).put("y", b.type).put("d", b.def))
        }
        cacheFile(ctx).writeText(a.toString())
    }

    fun loadCache(ctx: Context): List<Base> {
        val f = cacheFile(ctx)
        if (!f.exists()) return emptyList()
        return try {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Base(o.getString("t"), o.getString("l"), o.getInt("c"), o.getBoolean("a"),
                    o.getLong("s"), o.getLong("e"), o.optString("k", ""), o.optString("y", ""), o.optBoolean("d", true))
            }
        } catch (e: Exception) { emptyList() }
    }

    /** Fetch from Google, save to cache, update status. Never on the main thread. */
    fun refresh(ctx: Context, p: Prefs): Int {
        val list = fetch(token(ctx), p.int("days"), p.cals, p.wCals)
        saveCache(ctx, list)
        p.status = "Synced at " + LocalTime.now().withNano(0) + " (" + list.size + " events)"
        try { Widgets.updateAll(ctx, false) } catch (e: Exception) { }
        return list.size
    }

    /** Example events for the live preview when nothing has been synced yet. */
    fun sample(): List<Base> {
        val z = ZoneId.systemDefault()
        val t = LocalDate.now(z)
        fun ms(d: LocalDate, h: Int, m: Int) = d.atTime(h, m).atZone(z).toInstant().toEpochMilli()
        val purple = Color.rgb(142, 124, 240)
        val grey = Color.rgb(97, 124, 150)
        val orange = Color.rgb(230, 124, 115)
        val nowMs = System.currentTimeMillis()
        val teal = Color.rgb(94, 200, 200)
        return listOf(
            Base("Morning standup", "", teal, false, nowMs - 3 * 3600000L, nowMs - 2 * 3600000L, "s", ""),
            Base("Design review", "Meeting room 3", purple, false, nowMs - 1800000L, nowMs + 3600000L, "s", ""),
            Base("Japan trip", "", purple, true, utcMs(t.plusDays(2).toString()), utcMs(t.plusDays(5).toString()), "s", ""),
            Base("Christmas Eve", "", grey, true, utcMs(t.plusDays(6).toString()), utcMs(t.plusDays(7).toString()), "s", ""),
            Base("Dinner with Audrey", "", orange, false, ms(t.plusDays(6), 19, 0), ms(t.plusDays(6), 21, 0), "s", ""),
            Base("Play: Best Of Us", "Esplanade - Theatres on the Bay", purple, false, ms(t.plusDays(8), 19, 30), ms(t.plusDays(8), 21, 0), "s", ""),
            Base("Chinese New Year", "", grey, true, utcMs(t.plusDays(10).toString()), utcMs(t.plusDays(11).toString()), "s", "")
        )
    }

    private fun resolveIcon(b: Base, mode: Int, rules: List<Pair<String, String>>, calIcons: Map<String, String>): String {
        if (mode != 0) return ""
        val t = b.title.lowercase()
        for ((k, v) in rules) {
            if (k.isNotBlank() && t.contains(k.lowercase())) return v
        }
        val ci = calIcons[b.calId]
        if (!ci.isNullOrEmpty()) return ci
        return when (b.type) {
            "birthday" -> "🎂"
            "focusTime" -> "🎯"
            "outOfOffice" -> "🏖️"
            "workingLocation" -> "🏢"
            else -> ""
        }
    }

    /** Events from the calendars chosen for the lock screen (widget = false) or the widgets (widget = true). */
    fun filterFor(list: List<Base>, p: Prefs, widget: Boolean): List<Base> {
        val set = if (widget) p.wCals else p.cals
        return if (set.isEmpty()) list.filter { it.def } else list.filter { set.contains(it.calId) }
    }

    /** Group events by day; multi-day events appear on every day they cover. */
    fun expand(list: List<Base>, daysAhead: Int, p: Prefs, pastDays: Int = 0): Map<LocalDate, List<Ev>> {
        val out = TreeMap<LocalDate, MutableList<Ev>>()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val endDate = today.plusDays(daysAhead.toLong())
        val firstDay = today.minusDays(pastDays.toLong())
        val mode = p.int("iconMode")
        val rules = p.rules()
        val calIcons = p.calIcons()
        val calColors = p.calColors()
        for (b in list) {
            val sd: LocalDate
            val ed: LocalDate // exclusive
            if (b.allDay) {
                sd = utc(b.startMs); ed = utc(b.endMs)
            } else {
                sd = Instant.ofEpochMilli(b.startMs).atZone(zone).toLocalDate()
                val e = Instant.ofEpochMilli(b.endMs).atZone(zone)
                ed = if (b.endMs > b.startMs && e.toLocalTime() == LocalTime.MIDNIGHT) e.toLocalDate()
                else e.toLocalDate().plusDays(1)
            }
            val count = ChronoUnit.DAYS.between(sd, ed).toInt().coerceAtLeast(1)
            var d = if (sd.isBefore(firstDay)) firstDay else sd
            val last = if (ed.isBefore(endDate)) ed else endDate
            val icon = resolveIcon(b, mode, rules, calIcons)
            while (d.isBefore(last)) {
                val idx = ChronoUnit.DAYS.between(sd, d).toInt() + 1
                out.getOrPut(d) { ArrayList() }.add(
                    Ev(b.title, b.loc, calColors[b.calId] ?: b.color, b.allDay, b.startMs, b.endMs, idx, count, icon)
                )
                d = d.plusDays(1)
            }
        }
        out.values.forEach { l -> l.sortWith(compareBy<Ev>({ !it.allDay }, { it.startMs })) }
        return out
    }
}
