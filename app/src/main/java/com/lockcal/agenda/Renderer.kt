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
import kotlin.math.abs

object Fonts {
    val NAMES: List<Pair<String, String>> = listOf(
        "serif" to "Serif", "sans" to "Sans-serif", "light" to "Sans light", "medium" to "Sans medium",
        "black" to "Sans black", "condensed" to "Condensed", "mono" to "Monospace",
        "casual" to "Casual", "cursive" to "Cursive", "custom" to "My own font file"
    )
    private val cache = HashMap<String, Typeface>()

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
        th: Int = Resources.getSystem().displayMetrics.heightPixels
    ): Bitmap? {
        if (!p.bgFile.exists()) return null
        return try {
            val path = p.bgFile.path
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

    private fun lighten(c: Int, f: Float): Int {
        fun m(v: Int) = (v + (255 - v) * f).toInt()
        return Color.rgb(m(Color.red(c)), m(Color.green(c)), m(Color.blue(c)))
    }

    private fun alpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    private fun fit(t: String, p: Paint, maxW: Float): String {
        val mw = maxOf(maxW, 20f)
        if (p.measureText(t) <= mw) return t
        val n = p.breakText(t, true, mw - p.measureText("…"), null)
        return t.substring(0, n.coerceAtLeast(0)) + "…"
    }

    fun draw(cv: Canvas, w: Int, h: Int, bg: Bitmap?, days: Map<LocalDate, List<Ev>>, p: Prefs) {
        cv.drawColor(Color.BLACK)
        if (bg != null) {
            val s = maxOf(w / bg.width.toFloat(), h / bg.height.toFloat())
            val dw = bg.width * s
            val dh = bg.height * s
            cv.drawBitmap(bg, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG))
        }
        cv.drawColor(Color.argb(p.int("dim") * 255 / 100, 0, 0, 0))

        val d = w / 1185f // all sizes are "design pixels" for a 1185px-wide screen
        val hSize = p.int("hSize") * d
        val tSize = p.int("tSize") * d
        val dSize = p.int("dSize") * d
        val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.int("hColor"); textSize = hSize; typeface = Fonts.get(p, "h") }
        val eFace = Fonts.get(p, "e")
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = tSize; typeface = eFace }
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dSize; typeface = eFace }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val iconPx = p.int("iconSize") * d
        val emoji = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = iconPx }
        val circleR = iconPx * 0.9f
        val iconMode = p.int("iconMode")

        val dateF = DateTimeFormatter.ofPattern(DATE_FORMATS[p.int("dateFmt").coerceIn(0, DATE_FORMATS.size - 1)], Locale.getDefault())
        val timeF = DateTimeFormatter.ofPattern(if (p.bool("h24")) "HH:mm" else "h:mm a", Locale.getDefault())
        fun t(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(timeF)

        val left = p.int("margin") * d
        val right = w - left
        var y = h * p.int("top") / 100f
        val limit = h * p.int("bottom") / 100f
        val gap = p.int("gap") * d
        val dayGap = p.int("dayGap") * d
        val headBlock = hSize * 1.2f + p.int("hGap") * d
        val singleH = maxOf(p.int("pillH") * d, tSize * 1.75f, circleR * 2 + 10 * d)
        val tallH = maxOf(p.int("tallH") * d, (tSize + dSize) * 1.65f)
        val pillAlpha = p.int("pillA") * 255 / 100
        val corner = p.int("corner") / 100f
        val whiteText = p.bool("whiteText")
        val compact = p.bool("compact")
        val rel = p.bool("relLabel")
        val maxDay = p.int("maxDay")
        val maxTotal = p.int("maxTotal")
        val today = LocalDate.now()
        var shown = 0

        val dark = Color.argb(230, 25, 25, 35)
        val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        // icon strings starting with "o:" are drawn as line-art outlines of the emoji
        fun plainIcon(cx: Float, cy: Float, icon: String, tint: Int) {
            if (icon.startsWith("o:") && icon.length > 2) {
                val ob = Outline.get(icon.substring(2), (iconPx * 1.25f).toInt(), tint)
                cv.drawBitmap(ob, cx - ob.width / 2f, cy - ob.height / 2f, bmpPaint)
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

        if (days.isEmpty()) {
            cv.drawText("No upcoming events", left, y + hSize, head)
            return
        }

        loop@ for ((date, all) in days) {
            val evs = if (maxDay > 0) all.take(maxDay) else all
            if (evs.isEmpty()) continue
            if (maxTotal > 0 && shown >= maxTotal) break
            val f = evs[0]
            val fH = if (!f.allDay && f.count == 1 && !compact) tallH else singleH
            if (y + headBlock + fH > limit) break

            val diff = ChronoUnit.DAYS.between(today, date)
            val prefix = if (rel && diff == 0L) "Today · " else if (rel && diff == 1L) "Tomorrow · " else ""
            cv.drawText(prefix + date.format(dateF), left, y + hSize * 0.95f, head)
            y += headBlock

            for (e in evs) {
                if (maxTotal > 0 && shown >= maxTotal) break@loop
                val tall = !e.allDay && e.count == 1 && !compact
                val ph = if (tall) tallH else singleH
                if (y + ph > limit) break@loop

                val col = e.color
                fill.style = Paint.Style.FILL
                fill.color = alpha(col, pillAlpha)
                val rr = if (tall) 16 * d * corner else (ph / 2) * corner
                cv.drawRoundRect(RectF(left, y, right, y + ph), rr, rr, fill)
                val tc = if (whiteText) Color.WHITE else lighten(col, 0.45f)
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
    }
}

/** Turns any emoji into dark line art (silhouette + inner edges), cached per emoji/size/colour. */
object Outline {
    private val cache = HashMap<String, Bitmap>()

    @Synchronized
    fun get(emoji: String, px: Int, color: Int): Bitmap =
        cache.getOrPut("$emoji|$px|$color") { build(emoji, maxOf(px, 8), color) }

    private fun build(emoji: String, n: Int, color: Int): Bitmap {
        val k = 4                 // work at 4x, then average down
        val s = n * k
        val src = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = s * 0.85f; textAlign = Paint.Align.CENTER }
        val fm = paint.fontMetrics
        Canvas(src).drawText(emoji, s / 2f, s / 2f - (fm.ascent + fm.descent) / 2f, paint)
        val pix = IntArray(s * s)
        src.getPixels(pix, 0, s, 0, 0, s, s)
        src.recycle()

        val a = FloatArray(s * s)
        val l = FloatArray(s * s)
        for (i in pix.indices) {
            val c = pix[i]
            a[i] = (c ushr 24).toFloat()
            l[i] = 0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)
        }
        var m = FloatArray(s * s)
        for (y in 1 until s - 1) {
            for (x in 1 until s - 1) {
                val i = y * s + x
                val ga = abs(a[i + 1] - a[i - 1]) + abs(a[i + s] - a[i - s])
                val gl = (abs(l[i + 1] - l[i - 1]) + abs(l[i + s] - l[i - s])) * (a[i] / 255f)
                val e = maxOf(ga, gl * 0.9f)
                m[i] = ((e - 40f) * 3f).coerceIn(0f, 255f)
            }
        }
        repeat(2) { // thicken the line (3x3 max filter)
            val nx = FloatArray(s * s)
            for (y in 1 until s - 1) {
                for (x in 1 until s - 1) {
                    var mx = 0f
                    for (dy in -1..1) for (dx in -1..1) {
                        val v = m[(y + dy) * s + x + dx]
                        if (v > mx) mx = v
                    }
                    nx[y * s + x] = mx
                }
            }
            m = nx
        }
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        val res = IntArray(n * n)
        for (y in 0 until n) {
            for (x in 0 until n) {
                var sum = 0f
                for (dy in 0 until k) for (dx in 0 until k) sum += m[(y * k + dy) * s + x * k + dx]
                res[y * n + x] = Color.argb((sum / (k * k)).toInt(), r, g, b)
            }
        }
        return Bitmap.createBitmap(res, n, n, Bitmap.Config.ARGB_8888)
    }
}
