package com.lockcal.agenda

import android.content.Context
import java.io.File

class Prefs(ctx: Context) {
    val sp = ctx.getSharedPreferences("lockcal", Context.MODE_PRIVATE)
    val bgFile = File(ctx.filesDir, "bg.jpg")

    var top: Int
        get() = sp.getInt("top", 42)
        set(v) { sp.edit().putInt("top", v).apply() }
    var dim: Int
        get() = sp.getInt("dim", 35)
        set(v) { sp.edit().putInt("dim", v).apply() }
    var days: Int
        get() = sp.getInt("days", 90)
        set(v) { sp.edit().putInt("days", v).apply() }
    var cals: Set<String>
        get() = sp.getStringSet("cals", emptySet()) ?: emptySet()
        set(v) { sp.edit().putStringSet("cals", v).apply() }
    var status: String
        get() = sp.getString("status", "Not synced yet") ?: ""
        set(v) { sp.edit().putString("status", v).apply() }

    fun bumpBg() { sp.edit().putLong("bgver", System.currentTimeMillis()).apply() }
    fun bumpRefresh() { sp.edit().putLong("refresh", System.currentTimeMillis()).apply() }
}
