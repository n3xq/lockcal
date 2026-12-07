package com.lockcal.agenda

import android.app.Activity
import android.app.AlertDialog
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.media.ExifInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.auth.api.identity.Identity
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var statusTv: TextView
    private lateinit var preview: ImageView
    private lateinit var content: LinearLayout
    private val ui = Handler(Looper.getMainLooper())
    private val previewRunnable = Runnable { renderPreview() }
    private val widgetRunnable = Runnable {
        Thread { try { Widgets.updateAll(applicationContext, false) } catch (e: Exception) { } }.start()
    }
    private var previewBg: Bitmap? = null

    private val EMOJIS = listOf(
        "📅", "✈️", "🎂", "🍽️", "🏋️", "📝", "🎄", "🎉", "🎓", "💼", "📞", "🏥",
        "🦷", "🚗", "🏠", "⚽", "🎵", "🎬", "🛒", "💊", "🐶", "❤️", "⭐", "🔔",
        "📌", "🏖️", "🎯", "🏢", "🧳", "🚆", "🍻", "☕", "🎁", "📚", "💻", "🧘",
        "🏃", "🚴", "🏊", "🎮", "🛍️", "💇", "🔧", "🧹", "👶", "💍", "🙏", "🕌",
        "⛪", "🎃", "🎆", "🌙", "📷", "🎤", "🍕", "🍜", "✂️", "🧾", "💰", "📬",
        "🤝", "🎧", "👥", "🎙️", "🎭", "🎨", "🛫", "🍔", "🍷", "🏸", "🎾", "🏀"
    )

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this)
        val dm = resources.displayMetrics

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        preview = ImageView(this).apply {
            setBackgroundColor(Color.BLACK)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        root.addView(preview, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (dm.heightPixels * 0.40f).toInt()))
        val sv = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 96)
        }
        sv.addView(content)
        root.addView(sv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        section("Setup")
        btn("1. Connect Google Calendar") { connect() }
        btn("2. Choose backdrop from gallery") {
            startActivityForResult(Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI), 2)
        }
        btn("Remove backdrop (plain black)") {
            prefs.bgFile.delete(); prefs.bump("bgver"); previewBg = null; schedulePreview(); toast("Removed")
        }
        btn("3. Calendars on the lock screen") { pickCalendars(false) }
        btn("Colour per calendar (overrides Google's colour)") { calColorsDialog() }
        btn("4. Set as live wallpaper") { setLive() }
        btn("Fallback: set static lock screen image now") { setStatic() }

        section("Sync with Google")
        choice("Sync", "syncMin",
            listOf("every time the screen turns on", "every 5 min", "every 10 min", "every 15 min", "every 30 min", "every hour"),
            listOf(0, 5, 10, 15, 30, 60))
        btn("Sync now") { syncNow() }
        statusTv = label(statusText())

        section("Backdrop framing (lock screen)")
        slider("Zoom (%)", "bgZoom", 100, 300)
        slider("Horizontal position (0 = left, 100 = right)", "bgX", 0, 100)
        slider("Vertical position (0 = top, 100 = bottom)", "bgY", 0, 100)
        slider("Blur", "bgBlur", 0, 100)

        section("Layout")
        slider("Agenda starts at (% of screen height)", "top", 5, 85)
        slider("Agenda ends at (% of screen height)", "bottom", 30, 100)
        slider("Days ahead", "days", 7, 365)
        slider("Max events per day (0 = all)", "maxDay", 0, 15)
        slider("Max events in total (0 = all)", "maxTotal", 0, 60)
        slider("Side margin", "margin", 0, 150)
        slider("Event bar height", "pillH", 30, 150)
        slider("Timed event bar height (2-line)", "tallH", 50, 220)
        slider("Space between events", "gap", 0, 80)
        slider("Space between days", "dayGap", 0, 150)
        slider("Space under date header", "hGap", 0, 60)
        slider("Corner roundness (%)", "corner", 0, 100)
        slider("Event bar opacity (%)", "pillA", 0, 100)
        slider("Backdrop dimming (%)", "dim", 0, 90)
        check("Compact timed events (single line, time on the right)", "compact")
        choice("Timed event marker (events with a time)", "tallMarker",
            listOf("Colour bar only", "Icon circle (like all-day events)", "Colour bar + icon"))
        slider("Colour bar thickness", "barW", 2, 30)

        section("Smart options")
        check("Hide events that have already ended today", "hideEnded")
        choice("Highlight the event happening now", "nowStyle", listOf("Off", "Stronger colour", "Outline"))
        choice("Countdown labels", "countdown", listOf("Off", "On the date header (today, tomorrow, in 3 days...)"))

        section("Text")
        fontChoice("Date header font", "hFont")
        check("Header bold", "hBold")
        check("Header italic", "hItalic")
        fontChoice("Event font", "eFont")
        check("Events bold", "eBold")
        check("Events italic", "eItalic")
        btn("Load my own font file (.ttf / .otf)") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }, 5)
        }
        slider("Date header size", "hSize", 12, 80)
        slider("Event title size", "tSize", 12, 70)
        slider("Time / location size", "dSize", 10, 60)
        colorChoice("Date header colour", "hColor")
        check("Event text always white", "whiteText")
        val today = LocalDate.now()
        choice("Date format", "dateFmt", Renderer.DATE_FORMATS.map { today.format(DateTimeFormatter.ofPattern(it)) })
        check("Show Today / Tomorrow in headers", "relLabel")
        check("24-hour times", "h24")

        section("Icons")
        choice("Icons", "iconMode", listOf("Auto: keyword rules, then calendar icon, then event type", "Default symbol only (ignores rules and calendar icons)", "No icons"))
        slider("Icon size", "iconSize", 12, 36)
        choice("Outline thickness", "outW", listOf("Light", "Regular", "Medium", "Semi-bold", "Bold"))
        btn("Keyword → icon rules") { editRules() }
        btn("Icon per calendar") { calIconsDialog() }

        section("Widgets (add them from your home screen's widget list)")
        choice("Widget background", "wBg",
            listOf("Transparent", "Dark (semi-transparent)", "Backdrop image (widget's own if set, else wallpaper's)"))
        btn("Choose widget backdrop from gallery (separate from wallpaper)") {
            startActivityForResult(Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI), 6)
        }
        btn("Remove widget backdrop (use the wallpaper image)") {
            prefs.widgetBgFile.delete(); prefs.bump("wbgver"); schedulePreview()
            toast("Widgets will use the wallpaper image")
        }
        slider("Widget backdrop dimming (%)", "wDim", 0, 90)
        slider("Widget backdrop zoom (%)", "wbgZoom", 100, 300)
        slider("Widget backdrop horizontal position", "wbgX", 0, 100)
        slider("Widget backdrop vertical position", "wbgY", 0, 100)
        slider("Widget backdrop blur", "wbgBlur", 0, 100)
        btn("Calendars in the widgets") { pickCalendars(true) }
        slider("Dark background opacity (%)", "wOpacity", 0, 100)
        slider("Widget corner radius", "wRadius", 0, 40)
        slider("Widget event box opacity (%)", "wPillA", 0, 100)
        choice("Widget event text colour", "wTextMode", listOf("Same as lock screen", "Custom colour"))
        colorChoice("Widget event text colour (custom)", "wTextColor")
        choice("Widget date colour", "wDateMode", listOf("Same as lock screen", "Custom colour"))
        colorChoice("Widget date colour (custom)", "wDateColor")
        slider("Widget text size (%)", "wText", 50, 250)
        check("Daily widget: continue with upcoming days if there is room", "dailyMore")
        check("Daily widget: always show a Today section, even with no events", "dailyToday")
        slider("Today header size (% of other date headers)", "todayScale", 100, 200)
        check("Today header bold", "todayBold")
        slider("Blank space when Today has no events", "todayBlank", 0, 200)
        choice("Weekly widget starts on", "wkStart", listOf("Today (rolling 7 days)", "Monday", "Sunday", "Saturday"))
        slider("Weekly widget: max events per day (0 = as many as fit)", "wkMax", 0, 12)
        btn("Refresh widgets now") {
            Thread { try { Widgets.updateAll(applicationContext, true) } catch (e: Exception) { } }.start()
            toast("Refreshing widgets...")
        }
    }

    override fun onResume() {
        super.onResume()
        statusTv.text = statusText()
        renderPreview()
    }

    // ---------- small UI helpers ----------
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun label(t: String): TextView =
        TextView(this).apply { text = t; setPadding(0, 28, 0, 0) }.also { content.addView(it) }

    private fun section(t: String) {
        label(t).apply { textSize = 18f; setTypeface(typeface, Typeface.BOLD); setPadding(0, 64, 0, 0) }
    }

    private fun btn(t: String, f: () -> Unit): Button =
        Button(this).apply { text = t; isAllCaps = false; setOnClickListener { f() } }.also { content.addView(it) }

    private fun schedulePreview() {
        ui.removeCallbacks(previewRunnable)
        ui.postDelayed(previewRunnable, 120)
        ui.removeCallbacks(widgetRunnable)
        ui.postDelayed(widgetRunnable, 700)
    }

    private fun slider(name: String, key: String, lo: Int, hi: Int) {
        val tv = label("$name: ${prefs.int(key)}")
        content.addView(SeekBar(this).apply {
            max = hi - lo
            progress = prefs.int(key).coerceIn(lo, hi) - lo
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    tv.text = "$name: ${p + lo}"
                    if (fromUser) { prefs.put(key, p + lo); schedulePreview() }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
    }

    private fun check(name: String, key: String) {
        content.addView(CheckBox(this).apply {
            text = name
            isChecked = prefs.bool(key)
            setOnCheckedChangeListener { _, v -> prefs.put(key, v); schedulePreview() }
        })
    }

    private fun choice(name: String, key: String, options: List<String>, values: List<Int>? = null) {
        val b = Button(this).apply { isAllCaps = false }
        fun cur(): Int =
            if (values == null) prefs.int(key).coerceIn(0, options.size - 1)
            else values.indexOf(prefs.int(key)).coerceAtLeast(0)
        fun upd() { b.text = "$name: ${options[cur()]}" }
        upd()
        b.setOnClickListener {
            AlertDialog.Builder(this).setTitle(name)
                .setSingleChoiceItems(options.toTypedArray(), cur()) { dlg, i ->
                    prefs.put(key, if (values == null) i else values[i])
                    upd(); schedulePreview(); dlg.dismiss()
                }.show()
        }
        content.addView(b)
    }

    private fun fontChoice(name: String, key: String) {
        val keys = Fonts.NAMES.map { it.first }
        val labels = Fonts.NAMES.map { it.second }
        val b = Button(this).apply { isAllCaps = false }
        fun cur(): Int = keys.indexOf(prefs.str(key, "serif")).coerceAtLeast(0)
        fun upd() { b.text = "$name: ${labels[cur()]}" }
        upd()
        b.setOnClickListener {
            AlertDialog.Builder(this).setTitle(name)
                .setSingleChoiceItems(labels.toTypedArray(), cur()) { dlg, i ->
                    if (keys[i] == "custom" && !prefs.fontFile.exists()) {
                        toast("Load your font file first (button below)")
                    } else {
                        prefs.put(key, keys[i]); upd(); schedulePreview()
                    }
                    dlg.dismiss()
                }.show()
        }
        content.addView(b)
    }

    private fun colorChoice(name: String, key: String) {
        val b = Button(this).apply { isAllCaps = false }
        fun upd() { b.text = name + ": " + String.format("#%06X", prefs.int(key) and 0xFFFFFF) }
        upd()
        b.setOnClickListener {
            colorDialog(name, prefs.int(key)) { c -> prefs.put(key, c); upd(); schedulePreview() }
        }
        content.addView(b)
    }

    private fun colorDialog(name: String, cur: Int, onReset: (() -> Unit)? = null, onPick: (Int) -> Unit) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 24, 48, 0) }
        val et = EditText(this).apply { setText(String.format("#%06X", cur and 0xFFFFFF)) }
        col.addView(et)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val presets = intArrayOf(0x000000, 0x333333, 0xFFFFFF, 0x8E7CF0, 0x5EC8C8, 0xF28BB0, 0xF4A261, 0xFFD166, 0xB0B7C3, 0x7BD88F)
        for (c in presets) {
            val sw = TextView(this).apply {
                setBackgroundColor(c or (0xFF shl 24))
                setOnClickListener { et.setText(String.format("#%06X", c)) }
            }
            row.addView(sw, LinearLayout.LayoutParams(0, 90, 1f).apply { setMargins(4, 16, 4, 0) })
        }
        col.addView(row)
        val dlgB = AlertDialog.Builder(this).setTitle(name).setView(col)
            .setPositiveButton("OK") { _, _ ->
                try {
                    onPick(Color.parseColor(et.text.toString().trim()) or (0xFF shl 24))
                } catch (e: Exception) { toast("Invalid hex colour, use e.g. #8E7CF0") }
            }
            .setNegativeButton("Cancel", null)
        if (onReset != null) dlgB.setNeutralButton("Use Google's colour") { _, _ -> onReset() }
        dlgB.show()
    }

    private fun statusText(): String {
        val f = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
        val draw = if (Stats.lastDraw == 0L) "not yet (wallpaper not running)" else f.format(java.util.Date(Stats.lastDraw))
        val m = prefs.int("syncMin")
        val every = if (m == 0) "every time the screen turns on" else "at most every $m min (checked when the screen turns on or off)"
        return "${prefs.status}\nLast wallpaper redraw: $draw\nGoogle sync: $every"
    }

    // ---------- live preview ----------
    private fun renderPreview() {
        try {
            val dm = resources.displayMetrics
            val pw = dm.widthPixels / 2
            val ph = dm.heightPixels / 2
            val bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
            if (previewBg == null) previewBg = Renderer.loadBg(prefs, pw, ph)
            val cache = GCal.loadCache(this)
            val list = if (cache.isEmpty()) GCal.sample() else GCal.filterFor(cache, prefs, false)
            Renderer.draw(Canvas(bmp), pw, ph, previewBg, GCal.expand(list, prefs.int("days"), prefs), prefs)
            preview.setImageBitmap(bmp)
        } catch (e: Exception) { }
    }

    // ---------- icons ----------
    private fun calColorsDialog() {
        toast("Loading calendars...")
        Thread {
            try {
                val cals = GCal.calendarList(GCal.token(this))
                runOnUiThread { showCalColors(cals) }
            } catch (e: Exception) {
                runOnUiThread { toast("Error: ${e.message}") }
            }
        }.start()
    }

    private fun showCalColors(cals: List<GCalInfo>) {
        val m = prefs.calColors()
        val items = cals.map { c ->
            val v = m[c.id]
            c.name + "   " + (if (v == null) "Google's colour" else String.format("#%06X", v and 0xFFFFFF))
        }
        AlertDialog.Builder(this).setTitle("Colour per calendar (tap one)")
            .setItems(items.toTypedArray()) { _, i ->
                val c = cals[i]
                colorDialog(c.name, m[c.id] ?: c.color, {
                    m.remove(c.id)
                    prefs.saveCalColors(m)
                    schedulePreview()
                    showCalColors(cals)
                }) { col ->
                    m[c.id] = col
                    prefs.saveCalColors(m)
                    schedulePreview()
                    showCalColors(cals)
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun iconLabel(s: String) = if (s.startsWith("o:")) s.substring(2) + " (outline)" else s

    private fun pickIcon(title: String, allowClear: Boolean, startOutline: Boolean = false, onPick: (String) -> Unit) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 16, 24, 0) }
        val outlineCb = CheckBox(this).apply { text = "Outline style (line-art version)"; isChecked = startOutline }
        col.addView(outlineCb)
        val grid = GridLayout(this).apply { columnCount = 6 }
        var dlg: AlertDialog? = null
        fun fillGrid() {
            grid.removeAllViews()
            val outline = outlineCb.isChecked
            for (e in EMOJIS) {
                val cell = TextView(this).apply {
                    text = if (outline) Fonts.outlineText(e) else e
                    textSize = 26f
                    gravity = Gravity.CENTER
                    if (outline) {
                        typeface = Fonts.outline(prefs)
                        setTextColor(Color.DKGRAY)
                    }
                }
                cell.layoutParams = GridLayout.LayoutParams().apply { width = 120; height = 120 }
                cell.setOnClickListener {
                    dlg?.dismiss()
                    onPick(if (outlineCb.isChecked) "o:" + e else e)
                }
                grid.addView(cell)
            }
        }
        fillGrid()
        outlineCb.setOnCheckedChangeListener { _, _ -> fillGrid() }
        col.addView(ScrollView(this).apply { addView(grid) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.38f).toInt()))
        val et = EditText(this).apply { hint = "or type / paste any emoji" }
        col.addView(et)
        val builder = AlertDialog.Builder(this).setTitle(title).setView(col)
            .setPositiveButton("Use typed") { _, _ ->
                val t = et.text.toString().trim()
                if (t.isNotEmpty()) onPick(if (outlineCb.isChecked) "o:" + t else t)
            }
            .setNegativeButton("Cancel", null)
        if (allowClear) builder.setNeutralButton("Default symbol") { _, _ -> onPick("") }
        dlg = builder.show()
    }

    private fun editRules() {
        val rules = prefs.rules()
        val items = ArrayList<String>()
        for (r in rules) items.add(r.first + "  →  " + iconLabel(r.second))
        items.add("+ Add rule")
        items.add("Reset to defaults")
        AlertDialog.Builder(this).setTitle("Event title contains … → icon")
            .setItems(items.toTypedArray()) { _, i ->
                when {
                    i < rules.size -> ruleActions(rules, i)
                    i == rules.size -> addRule(rules)
                    else -> {
                        prefs.sp.edit().remove("rules").apply()
                        prefs.bump("rulesver")
                        toast("Rules reset")
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun ruleActions(rules: MutableList<Pair<String, String>>, i: Int) {
        val r = rules[i]
        AlertDialog.Builder(this).setTitle(r.first + "  →  " + iconLabel(r.second))
            .setPositiveButton("Change icon") { _, _ ->
                pickIcon(r.first, false, r.second.startsWith("o:")) { ic ->
                    rules[i] = Pair(r.first, ic)
                    prefs.saveRules(rules)
                    editRules()
                }
            }
            .setNeutralButton("Delete") { _, _ ->
                rules.removeAt(i)
                prefs.saveRules(rules)
                editRules()
            }
            .setNegativeButton("Back") { _, _ -> editRules() }
            .show()
    }

    private fun addRule(rules: MutableList<Pair<String, String>>) {
        val et = EditText(this).apply { hint = "word in the event title, e.g. dentist" }
        AlertDialog.Builder(this).setTitle("New rule")
            .setView(et)
            .setPositiveButton("Next: pick icon") { _, _ ->
                val kw = et.text.toString().trim().lowercase()
                if (kw.isEmpty()) {
                    toast("Type a word first")
                } else {
                    pickIcon(kw, false) { ic ->
                        rules.add(Pair(kw, ic))
                        prefs.saveRules(rules)
                        editRules()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun calIconsDialog() {
        toast("Loading calendars...")
        Thread {
            try {
                val cals = GCal.calendarList(GCal.token(this))
                runOnUiThread { showCalIcons(cals) }
            } catch (e: Exception) {
                runOnUiThread { toast("Error: ${e.message}") }
            }
        }.start()
    }

    private fun showCalIcons(cals: List<GCalInfo>) {
        val m = prefs.calIcons()
        val items = cals.map { c ->
            val ic = m[c.id]
            (if (ic.isNullOrEmpty()) "(default)" else iconLabel(ic)) + "   " + c.name
        }
        AlertDialog.Builder(this).setTitle("Icon per calendar (tap one to set)")
            .setItems(items.toTypedArray()) { _, i ->
                pickIcon(cals[i].name, true, (m[cals[i].id] ?: "").startsWith("o:")) { ic ->
                    if (ic.isEmpty()) m.remove(cals[i].id) else m[cals[i].id] = ic
                    prefs.saveCalIcons(m)
                    showCalIcons(cals)
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ---------- Google ----------
    private fun connect() {
        Identity.getAuthorizationClient(this).authorize(GCal.authRequest())
            .addOnSuccessListener { r ->
                if (r.hasResolution()) {
                    try {
                        startIntentSenderForResult(r.pendingIntent!!.intentSender, 3, null, 0, 0, 0)
                    } catch (e: Exception) { toast("Failed: ${e.message}") }
                } else {
                    toast("Connected")
                    syncNow()
                }
            }
            .addOnFailureListener { toast("Sign-in failed: ${it.message}") }
    }

    private fun syncNow() {
        toast("Syncing...")
        Thread {
            val msg = try {
                val n = GCal.refresh(this, prefs)
                prefs.bump("refresh")
                "Synced $n events"
            } catch (e: Exception) {
                prefs.status = "Error: ${e.message}"
                "Error: ${e.message}"
            }
            runOnUiThread { statusTv.text = statusText(); toast(msg); renderPreview() }
        }.start()
    }

    private fun pickCalendars(widget: Boolean) {
        Thread {
            try {
                val cals = GCal.calendarList(GCal.token(this))
                runOnUiThread { showCalendarDialog(cals, widget) }
            } catch (e: Exception) {
                runOnUiThread { toast("Error: ${e.message}") }
            }
        }.start()
    }

    private fun showCalendarDialog(cals: List<GCalInfo>, widget: Boolean) {
        val sel = if (widget) prefs.wCals else prefs.cals
        val checked = BooleanArray(cals.size) { if (sel.isEmpty()) cals[it].selected else sel.contains(cals[it].id) }
        AlertDialog.Builder(this)
            .setTitle(if (widget) "Calendars in the widgets" else "Calendars on the lock screen")
            .setMultiChoiceItems(cals.map { it.name }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("Save") { _, _ ->
                val ids = cals.filterIndexed { i, _ -> checked[i] }.map { it.id }.toSet()
                if (widget) prefs.wCals = ids else prefs.cals = ids
                syncNow()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- wallpaper ----------
    private fun setLive() {
        try {
            startActivity(Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(this, AgendaWallpaperService::class.java)
            ))
        } catch (e: Exception) {
            startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
        }
    }

    private fun setStatic() {
        val dm = resources.displayMetrics
        Thread {
            try {
                try { GCal.refresh(this, prefs) } catch (e: Exception) { }
                val bmp = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
                Renderer.draw(Canvas(bmp), bmp.width, bmp.height, Renderer.loadBg(prefs),
                    GCal.expand(GCal.filterFor(GCal.loadCache(this), prefs, false), prefs.int("days"), prefs), prefs)
                WallpaperManager.getInstance(this).setBitmap(bmp, null, true, WallpaperManager.FLAG_LOCK)
                runOnUiThread { toast("Lock screen updated") }
            } catch (e: Exception) {
                runOnUiThread { toast("Failed: ${e.message}") }
            }
        }.start()
    }

    // ---------- results: 2 = gallery image, 3 = Google consent, 5 = font file ----------
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 3) {
            if (res == RESULT_OK) {
                try {
                    Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data)
                    toast("Connected")
                    syncNow()
                } catch (e: Exception) { toast("Failed: ${e.message}") }
            } else toast("Google sign-in cancelled")
            return
        }
        val uri = data?.data
        if (res != RESULT_OK || uri == null) return
        if (req == 5) { loadFont(uri); return }
        if (req != 2 && req != 6) return
        val target = if (req == 6) prefs.widgetBgFile else prefs.bgFile
        val verKey = if (req == 6) "wbgver" else "bgver"
        Thread {
            try {
                contentResolver.openInputStream(uri)!!.use { i ->
                    FileOutputStream(target).use { o -> i.copyTo(o) }
                }
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(target.path, o)
                if (o.outWidth <= 0) {
                    target.delete()
                    throw Exception("not a readable image")
                }
                prefs.bump(verKey)
                if (req == 2) previewBg = null
                runOnUiThread {
                    toast((if (req == 6) "Widget backdrop saved" else "Backdrop saved") + " at original quality (${o.outWidth}x${o.outHeight})")
                    schedulePreview()
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Could not load image: ${e.message}") }
            }
        }.start()
    }

    private fun loadFont(uri: android.net.Uri) {
        Thread {
            try {
                contentResolver.openInputStream(uri)!!.use { i ->
                    FileOutputStream(prefs.fontFile).use { o -> i.copyTo(o) }
                }
                Typeface.createFromFile(prefs.fontFile) // throws if it is not a valid font
                prefs.bump("fontver")
                runOnUiThread { toast("Font loaded. Choose \"My own font file\" for headers or events."); schedulePreview() }
            } catch (e: Exception) {
                prefs.fontFile.delete()
                runOnUiThread { toast("That file isn't a usable font") }
            }
        }.start()
    }
}
