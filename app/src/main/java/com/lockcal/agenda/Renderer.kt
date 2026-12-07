package com.lockcal.agenda

import android.content.res.Resources
import android.graphics.*
import android.media.ExifInterface
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

object Fonts {
    val NAMES: List<Pair<String, String>> = listOf(
        "serif" to "Serif", "sans" to "Sans-serif", "light" to "Sans light", "medium" to "Sans medium",
        "black" to "Sans black", "condensed" to "Condensed", "mono" to "Monospace",
        "casual" to "Casual", "cursive" to "Cursive", "custom" to "My own font file"
    )
    private val cache = HashMap<String, Typeface>()
    private val OUT = listOf("Light", "Regular", "Medium", "SemiBold", "Bold")

    /** Noto Emoji (monochrome) in the chosen line weight, bundled in assets/fonts. */
    @Synchronized
    fun outline(p: Prefs): Typeface {
        val i = p.int("outW").coerceIn(0, OUT.size - 1)
        return cache.getOrPut("outline|" + i) {
            try { Typeface.createFromAsset(p.assets, "fonts/NotoEmoji-" + OUT[i] + ".ttf") } catch (e: Exception) { Typeface.DEFAULT }
        }
    }

    /** Forces text (outline) presentation so Android uses the mono font instead of the colour emoji. */
    fun outlineText(s: String): String = s.replace("\uFE0F", "").replace("\uFE0E", "") + "\uFE0E"

    /** who = "h" (date headers) or "e" (events). */
    @Synchronized
    fun get(p: Prefs, who: String): Typeface {
        val key = p.str(who + "Font", "serif")
        val style = (if (p.bool(who + "Bold")) Typeface.BOLD else 0) or (if (p.bool(who + "Italic")) Typeface.ITALIC else 0)
        val ck = key + "|" + style + "|" + (if (key == "custom") p.fontFile.lastModified() else 0L)
        return cache.getOrPut(ck) {
            val base: Typeface = when (key) {
                "sans" -> Typeface.SANS_SERIF
                "light" -> Typeface.create("sans-serif-light", Typeface.NORMAL)
                "medium" -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                "black" -> Typeface.create("sans-serif-black", Typeface.NORMAL)
                "condensed" -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
                "mono" -> Typeface.MONOSPACE
                "casual" -> Typeface.create("casual", Typeface.NORMAL)
                "cursive" -> Typeface.create("cursive", Typeface.NORMAL)
                "custom" -> try { Typeface.createFromFile(p.fontFile) } catch (e: Exception) { Typeface.SERIF }
                else -> Typeface.SERIF
            }
            Typeface.create(base, style)
        }
    }
}

object Renderer {
    val DATE_FORMATS = listOf("EEEE, MMMM d", "EEE, MMM d", "d MMMM", "EEEE d/M", "MMM d", "EEEE")

    /**
     * Decodes the ORIGINAL image at the highest quality that is still useful for this screen:
     * it only shrinks (by powers of two) while the result stays at least screen-sized, so it is
     * never upscaled. EXIF rotation is applied.
     */
    fun loadBg(
        p: Prefs,
        tw: Int = Resources.getSystem().displayMetrics.widthPixels,
        th: Int = Resources.getSystem().displayMetrics.heightPixels,
        file: java.io.File = p.bgFile
    ): Bitmap? {
        if (!file.exists()) return null
        return try {
            val path = file.path
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, o)
            val rot = try {
                when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                    6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f
                }
            } catch (e: Exception) { 0f }
            val swap = rot == 90f || rot == 270f
            val rw = if (swap) o.outHeight else o.outWidth
            val rh = if (swap) o.outWidth else o.outHeight
            var s = 1
            while (rw / (s * 2) >= tw && rh / (s * 2) >= th) s *= 2
            var bmp: Bitmap? = null
            while (bmp == null && s <= 64) {
                bmp = try {
                    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
                        inSampleSize = s
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    })
                } catch (e: OutOfMemoryError) { null }
                if (bmp == null) s *= 2
            }
            if (bmp != null && rot != 0f) {
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true)
            }
            bmp
        } catch (e: Throwable) { null }
    }

    fun lighten(c: Int, f: Float): Int {
        fun m(v: Int) = (v + (255 - v) * f).toInt()
        return Color.rgb(m(Color.red(c)), m(Color.green(c)), m(Color.blue(c)))
    }

    fun alpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    fun fit(t: String, p: Paint, maxW: Float): String {
        val mw = maxOf(maxW, 20f)
        if (p.measureText(t) <= mw) return t
        val n = p.breakText(t, true, mw - p.measureText("…"), null)
        return t.substring(0, n.coerceAtLeast(0)) + "…"
    }

    fun drawCover(cv: Canvas, bg: Bitmap, w: Int, h: Int, p: Prefs? = null, prefix: String = "") {
        val zoom = (p?.int(prefix + "bgZoom") ?: 100) / 100f
        val px = (p?.int(prefix + "bgX") ?: 50) / 100f
        val py = (p?.int(prefix + "bgY") ?: 50) / 100f
        val blur = p?.int(prefix + "bgBlur") ?: 0
        val s = maxOf(w / bg.width.toFloat(), h / bg.height.toFloat()) * zoom
        val dw = bg.width * s
        val dh = bg.height * s
        val left = -(dw - w) * px
        val top = -(dh - h) * py
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        if (blur <= 0) {
            cv.drawBitmap(bg, null, RectF(left, top, left + dw, top + dh), paint)
            return
        }
        val key = System.identityHashCode(bg).toString() + "|" + w + "x" + h + "|" + zoom + "|" + px + "|" + py + "|" + blur
        val blurred = BgCache.get(key) {
            val lw = 360
            val lh = maxOf(1, (lw.toLong() * h / w).toInt())
            val k = lw / w.toFloat()
            val small = Bitmap.createBitmap(lw, lh, Bitmap.Config.ARGB_8888)
            Canvas(small).drawBitmap(bg, null, RectF(left * k, top * k, (left + dw) * k, (top + dh) * k), paint)
            val out = Blur.apply(small, maxOf(1, (blur * 0.12f).toInt()))
            small.recycle()
            out
        }
        cv.drawBitmap(blurred, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), paint)
    }

    fun draw(
        cv: Canvas, w: Int, h: Int, bg: Bitmap?, days: Map<LocalDate, List<Ev>>, p: Prefs,
        background: Boolean = true,
        topPct: Int = p.int("top"),
        bottomPct: Int = p.int("bottom"),
        dOverride: Float = 0f,
        emptyText: String = "No upcoming events",
        pillOverride: Int = -1,
        textOverride: Int = 0,
        headOverride: Int = 0,
        todayMode: Boolean = false
    ) {
        if (background) {
            cv.drawColor(Color.BLACK)
            if (bg != null) drawCover(cv, bg, w, h, p, "")
            cv.drawColor(Color.argb(p.int("dim") * 255 / 100, 0, 0, 0))
        }

        val d = if (dOverride > 0f) dOverride else w / 1185f // sizes are "design pixels" for a 1185px-wide screen
        val hSize = p.int("hSize") * d
        val tSize = p.int("tSize") * d
        val dSize = p.int("dSize") * d
        val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (headOverride != 0) headOverride else p.int("hColor"); textSize = hSize; typeface = Fonts.get(p, "h") }
        val eFace = Fonts.get(p, "e")
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = tSize; typeface = eFace }
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dSize; typeface = eFace }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val cdPaint = Paint(head).apply { textSize = dSize * 1.1f; textAlign = Paint.Align.RIGHT; alpha = 170 }
        val todayHead = Paint(head).apply {
            textSize = hSize * p.int("todayScale") / 100f
            if (p.bool("todayBold")) {
                typeface = Typeface.create(head.typeface, if (p.bool("hItalic")) Typeface.BOLD_ITALIC else Typeface.BOLD)
            }
        }
        val todayBlank = p.int("todayBlank") * d
        val iconPx = p.int("iconSize") * d
        val emoji = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = iconPx }
        val circleR = iconPx * 0.9f
        val iconMode = p.int("iconMode")

        val dateF = DateTimeFormatter.ofPattern(DATE_FORMATS[p.int("dateFmt").coerceIn(0, DATE_FORMATS.size - 1)], Locale.getDefault())
        val timeF = DateTimeFormatter.ofPattern(if (p.bool("h24")) "HH:mm" else "h:mm a", Locale.getDefault())
        fun t(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(timeF)

        val left = p.int("margin") * d
        val right = w - left
        var y = h * topPct / 100f
        val limit = h * bottomPct / 100f
        val gap = p.int("gap") * d
        val dayGap = p.int("dayGap") * d
        val headBlock = hSize * 1.2f + p.int("hGap") * d
        val singleH = maxOf(p.int("pillH") * d, tSize * 1.75f, circleR * 2 + 10 * d)
        val tallH = maxOf(p.int("tallH") * d, (tSize + dSize) * 1.65f)
        val pillAlpha = (if (pillOverride >= 0) pillOverride else p.int("pillA")) * 255 / 100
        val corner = p.int("corner") / 100f
        val whiteText = p.bool("whiteText")
        val compact = p.bool("compact")
        val rel = p.bool("relLabel")
        val maxDay = p.int("maxDay")
        val maxTotal = p.int("maxTotal")
        val hideEnded = p.bool("hideEnded")
        val nowStyle = p.int("nowStyle")
        val countdown = p.int("countdown") == 1
        val now = System.currentTimeMillis()
        val today = LocalDate.now()
        var shown = 0

        val dark = Color.argb(230, 25, 25, 35)
        val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        // icon strings starting with "o:" are drawn as line-art outlines of the emoji
        val outPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Fonts.outline(p)
            textSize = iconPx * 1.05f   // measured: matches the colour emoji's size
        }
        fun plainIcon(cx: Float, cy: Float, icon: String, tint: Int) {
            if (icon.startsWith("o:") && icon.length > 2) {
                outPaint.color = tint
                cv.drawText(Fonts.outlineText(icon.substring(2)), cx, cy + iconPx * 0.39f, outPaint)
            } else {
                cv.drawText(icon, cx, cy + iconPx * 0.36f, emoji)
            }
        }
        fun badge(cx: Float, cy: Float, col: Int, icon: String) {
            fill.style = Paint.Style.FILL
            fill.color = lighten(col, 0.25f)
            cv.drawCircle(cx, cy, circleR, fill)
            if (icon.isNotEmpty()) {
                plainIcon(cx, cy, icon, dark)
            } else {
                val gw = circleR * 7 / 16
                val gh = circleR * 6 / 16
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = 1.8f * d
                fill.color = dark
                cv.drawRoundRect(RectF(cx - gw, cy - gh, cx + gw, cy + gh), 2 * d, 2 * d, fill)
                fill.style = Paint.Style.FILL
            }
        }

        if (days.isEmpty() && !todayMode) {
            cv.drawText(emptyText, left, y + hSize, head)
            return
        }

        // In "today mode" the Today section always comes first, even when it has no events.
        val sections = LinkedHashMap<LocalDate, List<Ev>>()
        if (todayMode) sections[today] = days[today] ?: emptyList()
        for ((k, v) in days) if (!(todayMode && k == today)) sections[k] = v

        loop@ for ((date, all) in sections) {
            val isTodayHead = todayMode && date == today
            val live = if (hideEnded) all.filter { it.allDay || it.endMs > now } else all
            val evs = if (maxDay > 0) live.take(maxDay) else live
            if (evs.isEmpty() && !isTodayHead) continue
            if (maxTotal > 0 && shown >= maxTotal && !isTodayHead) break
            val hp = if (isTodayHead) todayHead else head
            val hs = hp.textSize
            val hb = hs * 1.2f + p.int("hGap") * d
            val fH = if (evs.isEmpty()) todayBlank else {
                val f = evs[0]
                if (!f.allDay && f.count == 1 && !compact) tallH else singleH
            }
            if (y + hb + fH > limit) break

            val diff = ChronoUnit.DAYS.between(today, date)
            val prefix = if (isTodayHead) "Today · " else if (rel && diff == 0L) "Today · " else if (rel && diff == 1L) "Tomorrow · " else ""
            cv.drawText(prefix + date.format(dateF), left, y + hs * 0.95f, hp)
            if (countdown && !isTodayHead) {
                val cdText = when {
                    diff == 0L -> if (rel) "" else "today"
                    diff == 1L -> if (rel) "" else "tomorrow"
                    diff < 14 -> "in $diff days"
                    diff < 60 -> "in ${diff / 7} weeks"
                    else -> "in ${diff / 30} months"
                }
                if (cdText.isNotEmpty()) cv.drawText(cdText, right - 24 * d, y + hs * 0.95f, cdPaint)
            }
            y += hb
            if (evs.isEmpty()) {
                y += todayBlank + dayGap
                continue
            }

            for (e in evs) {
                if (maxTotal > 0 && shown >= maxTotal) break@loop
                val tall = !e.allDay && e.count == 1 && !compact
                val ph = if (tall) tallH else singleH
                if (y + ph > limit) break@loop

                val col = e.color
                val isNow = !e.allDay && e.startMs <= now && now < e.endMs
                fill.style = Paint.Style.FILL
                fill.color = alpha(col, if (isNow && nowStyle == 1) maxOf(pillAlpha, 120) else pillAlpha)
                val rr = if (tall) 16 * d * corner else (ph / 2) * corner
                cv.drawRoundRect(RectF(left, y, right, y + ph), rr, rr, fill)
                if (isNow && nowStyle == 2) {
                    fill.style = Paint.Style.STROKE
                    fill.strokeWidth = 2.5f * d
                    fill.color = col
                    cv.drawRoundRect(RectF(left + 1.25f * d, y + 1.25f * d, right - 1.25f * d, y + ph - 1.25f * d), rr, rr, fill)
                    fill.style = Paint.Style.FILL
                }
                val tc = if (textOverride != 0) textOverride else if (whiteText) Color.WHITE else lighten(col, 0.45f)
                title.color = tc
                small.color = alpha(tc, 190)

                val badgeIcon = if (iconMode == 0) e.icon else ""
                if (tall) {
                    val marker = p.int("tallMarker")
                    val barW = p.int("barW") * d
                    val cy = y + ph / 2
                    var tx: Float
                    if (marker == 1 && iconMode != 2) {
                        val cx = left + circleR + 9 * d
                        badge(cx, cy, col, badgeIcon)
                        tx = cx + circleR + 15 * d
                    } else {
                        fill.style = Paint.Style.FILL
                        fill.color = col
                        cv.drawRoundRect(RectF(left + 10 * d, y + 14 * d, left + 10 * d + barW, y + ph - 14 * d), barW / 2, barW / 2, fill)
                        tx = left + 10 * d + barW + 18 * d
                        if (marker == 2 && badgeIcon.isNotEmpty()) {
                            plainIcon(tx + iconPx * 0.6f, cy, badgeIcon, tc)
                            tx += iconPx * 1.5f
                        }
                    }
                    val rw = small.measureText("00:00 PM") + 36 * d
                    val block = tSize + dSize * 1.25f
                    val b1 = y + (ph - block) / 2 + tSize * 0.85f
                    val b2 = b1 + dSize * 1.3f
                    cv.drawText(fit(e.title, title, right - tx - rw), tx, b1, title)
                    if (e.loc.isNotBlank()) cv.drawText(fit(e.loc.replace("\n", " "), small, right - tx - rw), tx, b2, small)
                    small.textAlign = Paint.Align.RIGHT
                    cv.drawText(t(e.startMs), right - 24 * d, b1, small)
                    cv.drawText(t(e.endMs), right - 24 * d, b2, small)
                    small.textAlign = Paint.Align.LEFT
                } else {
                    val cy = y + ph / 2
                    var tx = left + 28 * d
                    if (iconMode != 2) {
                        val cx = left + circleR + 9 * d
                        badge(cx, cy, col, badgeIcon)
                        tx = cx + circleR + 15 * d
                    }
                    val rt = if (e.count > 1) "Day ${e.idx}/${e.count}" else if (!e.allDay) t(e.startMs) else ""
                    val reserve = if (rt.isNotEmpty()) small.measureText(rt) + 44 * d else 30 * d
                    cv.drawText(fit(e.title, title, right - tx - reserve), tx, cy + tSize * 0.36f, title)
                    if (rt.isNotEmpty()) {
                        small.textAlign = Paint.Align.RIGHT
                        cv.drawText(rt, right - 24 * d, cy + dSize * 0.36f, small)
                        small.textAlign = Paint.Align.LEFT
                    }
                }
                shown++
                y += ph + gap
            }
            y += dayGap
        }
        if (shown == 0 && !todayMode) cv.drawText(emptyText, left, y + hSize, head)
    }
}

/** Keeps the last few blurred backdrops so they are not recomputed on every draw. */
object BgCache {
    private val map = LinkedHashMap<String, Bitmap>()

    @Synchronized
    fun get(key: String, build: () -> Bitmap): Bitmap {
        val hit = map[key]
        if (hit != null) return hit
        val b = build()
        map[key] = b
        while (map.size > 4) map.remove(map.keys.first())
        return b
    }
}

/** Fast 3-pass box blur (approximates a Gaussian) for the backdrop blur option. */
object Blur {
    fun apply(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        val a = IntArray(w * h)
        src.getPixels(a, 0, w, 0, 0, w, h)
        val b = IntArray(w * h)
        repeat(3) {
            pass(a, b, w, h, radius, true)
            pass(b, a, w, h, radius, false)
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(a, 0, w, 0, 0, w, h)
        return out
    }

    private fun pass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val lines = if (horizontal) h else w
        val len = if (horizontal) w else h
        val step = if (horizontal) 1 else w
        val div = 2 * r + 1
        for (l in 0 until lines) {
            val base = if (horizontal) l * w else l
            var sr = 0
            var sg = 0
            var sb = 0
            for (i in -r..r) {
                val c = src[base + i.coerceIn(0, len - 1) * step]
                sr += (c shr 16) and 255
                sg += (c shr 8) and 255
                sb += c and 255
            }
            for (i in 0 until len) {
                dst[base + i * step] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val add = src[base + (i + r + 1).coerceAtMost(len - 1) * step]
                val sub = src[base + (i - r).coerceAtLeast(0) * step]
                sr += ((add shr 16) and 255) - ((sub shr 16) and 255)
                sg += ((add shr 8) and 255) - ((sub shr 8) and 255)
                sb += (add and 255) - (sub and 255)
            }
        }
    }
}
