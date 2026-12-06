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
    val startMs: Long, val endMs: Long, val icon: String
)

/** One event on one day (multi-day events produce one Ev per day). */
data class Ev(
    val title: String, val loc: String, val color: Int, val allDay: Boolean,
    val startMs: Long, val endMs: Long, val idx: Int, val count: Int, val icon: String
)

data class GCalInfo(val id: String, val name: String, val color: Int, val selected: Boolean)

object GCal {
    const val STALE_MS = 10 * 60 * 1000L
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

    private fun iconFor(type: String, title: String): String {
        val t = title.lowercase()
        return when {
            type == "birthday" || t.contains("birthday") -> "🎂"
            type == "focusTime" -> "🎯"
            type == "outOfOffice" -> "🏖️"
            type == "workingLocation" -> "🏢"
            Regex("flight|trip|travel|vacation").containsMatchIn(t) -> "✈️"
            Regex("dinner|lunch|brunch|breakfast").containsMatchIn(t) -> "🍽️"
            Regex("gym|workout").containsMatchIn(t) -> "🏋️"
            Regex("exam|quiz").containsMatchIn(t) -> "📝"
            t.contains("christmas") -> "🎄"
            else -> ""
        }
    }

    private fun utcMs(date: String) = LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    private fun utc(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()

    fun fetch(tok: String, daysAhead: Int, chosen: Set<String>): List<Base> {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val f = DateTimeFormatter.ISO_OFFSET_DATE_TIME
        val tmin = enc(today.atStartOfDay(zone).toOffsetDateTime().format(f))
        val tmax = enc(today.plusDays(daysAhead.toLong()).atStartOfDay(zone).toOffsetDateTime().format(f))
        val pal = palette(tok)
        val cals = calendarList(tok).filter { if (chosen.isEmpty()) it.selected else chosen.contains(it.id) }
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
                        val title = o.optString("summary", "(No title)")
                        out.add(Base(title, o.optString("location", ""), col, allDay, sMs, eMs,
                            iconFor(o.optString("eventType", ""), title)))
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
    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "events.json")

    fun cacheAgeMs(ctx: Context): Long {
        val f = cacheFile(ctx)
        return if (f.exists()) System.currentTimeMillis() - f.lastModified() else Long.MAX_VALUE
    }

    private fun saveCache(ctx: Context, list: List<Base>) {
        val a = JSONArray()
        for (b in list) {
            a.put(JSONObject().put("t", b.title).put("l", b.loc).put("c", b.color).put("a", b.allDay)
                .put("s", b.startMs).put("e", b.endMs).put("i", b.icon))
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
                    o.getLong("s"), o.getLong("e"), o.getString("i"))
            }
        } catch (e: Exception) { emptyList() }
    }

    /** Fetch from Google, save to cache, update status. Never on the main thread. */
    fun refresh(ctx: Context, p: Prefs): Int {
        val list = fetch(token(ctx), p.days, p.cals)
        saveCache(ctx, list)
        p.status = "Synced at " + LocalTime.now().withNano(0) + " (" + list.size + " events)"
        return list.size
    }

    /** Group events by day; multi-day events appear on every day they cover. */
    fun expand(list: List<Base>, daysAhead: Int): Map<LocalDate, List<Ev>> {
        val out = TreeMap<LocalDate, MutableList<Ev>>()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val endDate = today.plusDays(daysAhead.toLong())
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
            var d = if (sd.isBefore(today)) today else sd
            val last = if (ed.isBefore(endDate)) ed else endDate
            while (d.isBefore(last)) {
                val idx = ChronoUnit.DAYS.between(sd, d).toInt() + 1
                out.getOrPut(d) { ArrayList() }.add(
                    Ev(b.title, b.loc, b.color, b.allDay, b.startMs, b.endMs, idx, count, b.icon)
                )
                d = d.plusDays(1)
            }
        }
        out.values.forEach { l -> l.sortWith(compareBy<Ev>({ !it.allDay }, { it.startMs })) }
        return out
    }
}
