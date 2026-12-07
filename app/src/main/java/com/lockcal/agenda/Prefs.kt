package com.lockcal.agenda

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** In-process counters shown on the settings screen. */
object Stats {
    @Volatile var lastDraw = 0L
}

class Prefs(ctx: Context) {
    val sp = ctx.getSharedPreferences("lockcal", Context.MODE_PRIVATE)
    val bgFile = File(ctx.filesDir, "bg.img")
    val fontFile = File(ctx.filesDir, "font.ttf")
    val widgetBgFile = File(ctx.filesDir, "wbg.img")
    val assets: android.content.res.AssetManager = ctx.applicationContext.assets

    companion object {
        /** Defaults. Sizes are in "design pixels" for a 1185px-wide screen and scale to the real screen. */
        val DEF: Map<String, Int> = mapOf(
            "top" to 42, "bottom" to 92, "dim" to 15, "days" to 90, "maxDay" to 0, "maxTotal" to 0,
            "hSize" to 30, "tSize" to 28, "dSize" to 22,
            "pillH" to 50, "tallH" to 85, "margin" to 45, "gap" to 10, "dayGap" to 35, "hGap" to 8,
            "pillA" to 24, "corner" to 100, "whiteText" to 0, "h24" to 0, "dateFmt" to 0, "relLabel" to 0,
            "compact" to 0, "tallMarker" to 0, "barW" to 8,
            "hideEnded" to 0, "nowStyle" to 0, "countdown" to 0, "outW" to 2,
            "wBg" to 1, "wDim" to 25, "wPillA" to 30,
            "wTextMode" to 1, "wTextColor" to -16777216, "wDateMode" to 1, "wDateColor" to -16777216,
            "dailyToday" to 1, "todayScale" to 125, "todayBold" to 1, "todayBlank" to 24,
            "bgZoom" to 100, "bgX" to 50, "bgY" to 50, "bgBlur" to 0,
            "wbgZoom" to 100, "wbgX" to 50, "wbgY" to 50, "wbgBlur" to 0, "wOpacity" to 55, "wRadius" to 18, "wText" to 100, "dailyMore" to 0, "wkStart" to 1, "wkMax" to 5, "hBold" to 0, "hItalic" to 1, "eBold" to 0, "eItalic" to 1,
            "iconMode" to 0, "iconSize" to 18, "syncMin" to 10, "hColor" to -1
        )
        val DEFAULT_RULES: List<Pair<String, String>> = listOf(
            "birthday" to "🎂", "flight" to "✈️", "trip" to "✈️", "travel" to "✈️", "vacation" to "✈️",
            "dinner" to "🍽️", "lunch" to "🍽️", "brunch" to "🍽️", "breakfast" to "🍽️",
            "gym" to "🏋️", "workout" to "🏋️", "exam" to "📝", "quiz" to "📝", "christmas" to "🎄"
        )
    }

    fun int(k: String): Int = sp.getInt(k, DEF[k] ?: 0)
    fun bool(k: String): Boolean = int(k) == 1
    fun str(k: String, d: String): String = sp.getString(k, d) ?: d

    fun put(k: String, v: Int) { sp.edit().putInt(k, v).apply() }
    fun put(k: String, v: Boolean) { sp.edit().putInt(k, if (v) 1 else 0).apply() }
    fun put(k: String, v: String) { sp.edit().putString(k, v).apply() }
    /** Change a dummy value so the wallpaper service notices and redraws. */
    fun bump(k: String) { sp.edit().putLong(k, System.currentTimeMillis()).apply() }

    /** Calendars shown in the widgets (empty = the ones visible in Google Calendar). */
    var wCals: Set<String>
        get() = sp.getStringSet("wCals", emptySet()) ?: emptySet()
        set(v) { sp.edit().putStringSet("wCals", v).apply() }

    fun calColors(): MutableMap<String, Int> {
        val s = sp.getString("calColors", null) ?: return HashMap()
        return try {
            val o = JSONObject(s)
            val m = HashMap<String, Int>()
            for (k in o.keys()) m[k] = o.getInt(k)
            m
        } catch (e: Exception) {
            HashMap()
        }
    }

    fun saveCalColors(m: Map<String, Int>) {
        val o = JSONObject()
        for ((k, v) in m) o.put(k, v)
        sp.edit().putString("calColors", o.toString()).apply()
    }

    var cals: Set<String>
        get() = sp.getStringSet("cals", emptySet()) ?: emptySet()
        set(v) { sp.edit().putStringSet("cals", v).apply() }

    var status: String
        get() = sp.getString("status", "Not synced yet") ?: ""
        set(v) { sp.edit().putString("status", v).apply() }

    fun rules(): MutableList<Pair<String, String>> {
        val s = sp.getString("rules", null) ?: return DEFAULT_RULES.toMutableList()
        return try {
            val a = JSONArray(s)
            (0 until a.length()).map { i ->
                val o = a.getJSONArray(i)
                Pair(o.getString(0), o.getString(1))
            }.toMutableList()
        } catch (e: Exception) {
            DEFAULT_RULES.toMutableList()
        }
    }

    fun saveRules(r: List<Pair<String, String>>) {
        val a = JSONArray()
        for ((k, v) in r) a.put(JSONArray().put(k).put(v))
        sp.edit().putString("rules", a.toString()).apply()
    }

    fun calIcons(): MutableMap<String, String> {
        val s = sp.getString("calIcons", null) ?: return HashMap()
        return try {
            val o = JSONObject(s)
            val m = HashMap<String, String>()
            for (k in o.keys()) m[k] = o.getString(k)
            m
        } catch (e: Exception) {
            HashMap()
        }
    }

    fun saveCalIcons(m: Map<String, String>) {
        val o = JSONObject()
        for ((k, v) in m) o.put(k, v)
        sp.edit().putString("calIcons", o.toString()).apply()
    }
}
