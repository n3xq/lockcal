package com.lockcal.agenda

import android.graphics.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object Renderer {
    fun loadBg(p: Prefs): Bitmap? {
        if (!p.bgFile.exists()) return null
        return try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(p.bgFile.path, o)
            var s = 1
            while (maxOf(o.outWidth, o.outHeight) / s > 2400) s *= 2
            BitmapFactory.decodeFile(p.bgFile.path, BitmapFactory.Options().apply { inSampleSize = s })
        } catch (e: Throwable) { null }
    }

    private fun lighten(c: Int, f: Float): Int {
        fun m(v: Int) = (v + (255 - v) * f).toInt()
        return Color.rgb(m(Color.red(c)), m(Color.green(c)), m(Color.blue(c)))
    }

    private fun alpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    private fun fit(t: String, p: Paint, maxW: Float): String {
        if (p.measureText(t) <= maxW) return t
        val n = p.breakText(t, true, maxW - p.measureText("…"), null)
        return t.substring(0, n.coerceAtLeast(0)) + "…"
    }

    fun draw(cv: Canvas, w: Int, h: Int, bg: Bitmap?, days: Map<LocalDate, List<Ev>>, p: Prefs) {
        cv.drawColor(Color.BLACK)
        if (bg != null) {
            val s = maxOf(w / bg.width.toFloat(), h / bg.height.toFloat())
            val dw = bg.width * s
            val dh = bg.height * s
            cv.drawBitmap(bg, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        cv.drawColor(Color.argb(p.dim * 255 / 100, 0, 0, 0))

        val d = w / 1185f // layout was designed at 1185px wide
        val serif = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 30 * d; typeface = serif }
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 28 * d; typeface = serif }
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 22 * d; typeface = serif }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val emoji = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 18 * d }
        val dateF = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.getDefault())
        val timeF = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())
        fun t(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(timeF)

        val left = 45 * d
        val right = w - 45 * d
        var y = h * p.top / 100f
        val limit = h - 190 * d

        if (days.isEmpty()) {
            cv.drawText("No upcoming events", left, y + 28 * d, head)
            return
        }

        loop@ for ((date, evs) in days) {
            val f = evs[0]
            val firstH = if (!f.allDay && f.count == 1) 85 * d else 50 * d
            if (y + 44 * d + firstH > limit) break
            cv.drawText(date.format(dateF), left, y + 28 * d, head)
            y += 44 * d

            for (e in evs) {
                val tall = !e.allDay && e.count == 1
                val ph = if (tall) 85 * d else 50 * d
                if (y + ph > limit) break@loop
                val col = e.color
                val rr = if (tall) 16 * d else ph / 2

                fill.style = Paint.Style.FILL
                fill.color = alpha(col, 60)
                cv.drawRoundRect(RectF(left, y, right, y + ph), rr, rr, fill)
                title.color = lighten(col, 0.45f)
                small.color = alpha(lighten(col, 0.45f), 190)

                if (tall) {
                    fill.color = col
                    cv.drawRoundRect(RectF(left + 10 * d, y + 14 * d, left + 16 * d, y + ph - 14 * d), 3 * d, 3 * d, fill)
                    val tx = left + 34 * d
                    val maxW = right - tx - 150 * d
                    small.textAlign = Paint.Align.LEFT
                    cv.drawText(fit(e.title, title, maxW), tx, y + 36 * d, title)
                    if (e.loc.isNotBlank()) cv.drawText(fit(e.loc.replace("\n", " "), small, maxW), tx, y + 68 * d, small)
                    small.textAlign = Paint.Align.RIGHT
                    cv.drawText(t(e.startMs), right - 24 * d, y + 36 * d, small)
                    cv.drawText(t(e.endMs), right - 24 * d, y + 68 * d, small)
                    small.textAlign = Paint.Align.LEFT
                } else {
                    val cy = y + ph / 2
                    val cx = left + 25 * d
                    fill.color = lighten(col, 0.25f)
                    cv.drawCircle(cx, cy, 16 * d, fill)
                    if (e.icon.isNotEmpty()) {
                        cv.drawText(e.icon, cx, cy + 6.5f * d, emoji)
                    } else {
                        fill.style = Paint.Style.STROKE
                        fill.strokeWidth = 1.8f * d
                        fill.color = Color.argb(230, 25, 25, 35)
                        cv.drawRoundRect(RectF(cx - 7 * d, cy - 6 * d, cx + 7 * d, cy + 6 * d), 2 * d, 2 * d, fill)
                        fill.style = Paint.Style.FILL
                    }
                    val tx = left + 56 * d
                    val reserve = if (e.count > 1) 140 * d else 30 * d
                    cv.drawText(fit(e.title, title, right - tx - reserve), tx, cy + 10 * d, title)
                    if (e.count > 1) {
                        small.textAlign = Paint.Align.RIGHT
                        cv.drawText("Day ${e.idx}/${e.count}", right - 24 * d, cy + 8 * d, small)
                        small.textAlign = Paint.Align.LEFT
                    }
                }
                y += ph + 10 * d
            }
            y += 35 * d
        }
    }
}
