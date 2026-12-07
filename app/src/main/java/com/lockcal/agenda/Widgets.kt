package com.lockcal.agenda

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Bundle
import android.widget.RemoteViews
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale

open class BaseWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        run(context, true)
    }

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        run(context, false)
    }

    override fun onEnabled(context: Context) { Widgets.schedule(context) }
    override fun onDisabled(context: Context) { Widgets.cancel(context) }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            Widgets.ACTION_REFRESH, Intent.ACTION_DATE_CHANGED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> run(context, true)
            Intent.ACTION_BOOT_COMPLETED -> { Widgets.schedule(context); run(context, true) }
        }
    }

    private fun run(context: Context, sync: Boolean) {
        val pending = goAsync()
        val app = context.applicationContext
        Thread {
            try { Widgets.updateAll(app, sync) } catch (e: Exception) { } finally { pending.finish() }
        }.start()
    }
}

class DailyWidget : BaseWidget()
class WeeklyWidget : BaseWidget()

object Widgets {
    const val ACTION_REFRESH = "com.lockcal.agenda.REFRESH"

    private fun alarmIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 7, Intent(ctx, DailyWidget::class.java).setAction(ACTION_REFRESH),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** Refresh roughly every 15 minutes while the phone is awake. */
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.setInexactRepeating(AlarmManager.RTC, System.currentTimeMillis() + 15 * 60_000L, 15 * 60_000L, alarmIntent(ctx))
    }

    fun cancel(ctx: Context) {
        (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(alarmIntent(ctx))
    }

    /** Redraws every placed widget from the cached events, then syncs with Google if the cache is stale. */
    fun updateAll(ctx: Context, sync: Boolean) {
        val mgr = AppWidgetManager.getInstance(ctx)
        val daily = mgr.getAppWidgetIds(ComponentName(ctx, DailyWidget::class.java))
        val weekly = mgr.getAppWidgetIds(ComponentName(ctx, WeeklyWidget::class.java))
        if (daily.isEmpty() && weekly.isEmpty()) return
        val p = Prefs(ctx)
        schedule(ctx)
        val list = GCal.loadCache(ctx)
        for (id in daily) push(ctx, mgr, id, false, p, list)
        for (id in weekly) push(ctx, mgr, id, true, p, list)
        if (sync && GCal.cacheAgeMs(ctx) >= p.int("syncMin") * 60_000L) {
            try { GCal.refresh(ctx, p) } catch (e: Exception) { p.status = "Error: ${e.message}" }
        }
    }

    private fun openIntent(ctx: Context): PendingIntent {
        val launch = ctx.packageManager.getLaunchIntentForPackage("com.google.android.calendar")
            ?: Intent(ctx, MainActivity::class.java)
        return PendingIntent.getActivity(ctx, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun push(ctx: Context, mgr: AppWidgetManager, id: Int, weekly: Boolean, p: Prefs, list: List<Base>) {
        val dm = ctx.resources.displayMetrics
        val opt = mgr.getAppWidgetOptions(id)
        val landscape = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        var wDp = opt.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
        var hDp = opt.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
        if (wDp <= 0) wDp = 250
        if (hDp <= 0) hDp = 250
        val origW = maxOf((wDp * dm.density).toInt(), 60)
        var w = origW
        var h = maxOf((hDp * dm.density).toInt(), 60)
        // RemoteViews bitmaps may not be bigger than ~1.5 screens
        val maxPx = dm.widthPixels.toDouble() * dm.heightPixels * 1.1
        val area = w.toDouble() * h
        if (area > maxPx) {
            val s = Math.sqrt(maxPx / area)
            w = (w * s).toInt()
            h = (h * s).toInt()
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        WidgetRenderer.draw(Canvas(bmp), w, h, weekly, list, p, dm.density * w / origW)
        val rv = RemoteViews(ctx.packageName, R.layout.widget)
        rv.setImageViewBitmap(R.id.img, bmp)
        rv.setOnClickPendingIntent(R.id.img, openIntent(ctx))
        mgr.updateAppWidget(id, rv)
    }
}

object WidgetRenderer {
    fun draw(cv: Canvas, w: Int, h: Int, weekly: Boolean, listAll: List<Base>, p: Prefs, density: Float) {
        val list = GCal.filterFor(listAll, p, true)
        val radius = p.int("wRadius") * density
        val clip = Path().apply { addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radius, radius, Path.Direction.CW) }
        cv.save()
        cv.clipPath(clip)
        when (p.int("wBg")) {
            1 -> cv.drawColor(Color.argb(p.int("wOpacity") * 255 / 100, 18, 18, 28))
            2 -> {
                cv.drawColor(Color.BLACK)
                val bg = Renderer.loadBg(p, w, h, if (p.widgetBgFile.exists()) p.widgetBgFile else p.bgFile)
                if (bg != null) Renderer.drawCover(cv, bg, w, h, p, "w")
                cv.drawColor(Color.argb(p.int("wDim") * 255 / 100, 0, 0, 0))
            }
        }
        val d = density / 2.75f * (p.int("wText") / 100f)
        val pad = 8 * density
        val iw = (w - 2 * pad).toInt()
        val ih = (h - 2 * pad).toInt()
        cv.translate(pad, pad)
        if (weekly) {
            drawWeek(cv, iw, ih, list, p, d)
        } else {
            val today = LocalDate.now()
            val all = GCal.expand(list, p.int("days"), p)
            val days = if (p.bool("dailyMore")) all else all.filterKeys { it == today }
            Renderer.draw(cv, iw, ih, null, days, p, background = false, topPct = 0, bottomPct = 100, dOverride = d, emptyText = "No events today", pillOverride = p.int("wPillA"),
                textOverride = if (p.int("wTextMode") == 1) p.int("wTextColor") else 0,
                headOverride = if (p.int("wDateMode") == 1) p.int("wDateColor") else 0,
                todayMode = p.bool("dailyToday"))
        }
        cv.restore()
    }

    /** Readable text colour on top of the given colour (for the "today" circle). */
    private fun contrast(c: Int): Int =
        if (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c) > 150f) Color.rgb(20, 20, 30) else Color.WHITE

    private fun wrapTitle(e: Ev, paint: Paint, maxW: Float, timeF: DateTimeFormatter): List<String> {
        val icon = if (e.icon.isNotEmpty() && !e.icon.startsWith("o:")) e.icon + " " else ""
        val time = if (!e.allDay && e.count == 1)
            Instant.ofEpochMilli(e.startMs).atZone(ZoneId.systemDefault()).format(timeF).lowercase() + " "
        else ""
        val t = icon + time + e.title
        if (paint.measureText(t) <= maxW) return listOf(t)
        var n = paint.breakText(t, true, maxW, null)
        if (n < 1) n = 1
        val sp = t.lastIndexOf(' ', n - 1)
        if (sp > n / 3) n = sp
        val first = t.substring(0, n).trim()
        val rest = t.substring(n).trim()
        return listOf(first, Renderer.fit(rest, paint, maxW))
    }

    private fun drawWeek(cv: Canvas, w: Int, h: Int, list: List<Base>, p: Prefs, d: Float) {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val start = when (p.int("wkStart")) {
            1 -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            2 -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
            3 -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY))
            else -> today
        }
        val past = ChronoUnit.DAYS.between(start, today).toInt().coerceAtLeast(0)
        val days = GCal.expand(list, 8, p, past)
        val now = System.currentTimeMillis()
        val hideEnded = p.bool("hideEnded")
        val nowStyle = p.int("nowStyle")
        val hColor = if (p.int("wDateMode") == 1) p.int("wDateColor") else p.int("hColor")
        val hFace = Fonts.get(p, "h")
        val eFace = Fonts.get(p, "e")
        val nameSize = p.int("dSize") * d * 0.95f
        val numSize = p.int("hSize") * d * 0.95f
        val cs = p.int("dSize") * d
        val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = nameSize; typeface = hFace; color = Renderer.alpha(hColor, 180); textAlign = Paint.Align.CENTER
        }
        val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = numSize; typeface = hFace; color = hColor; textAlign = Paint.Align.CENTER
        }
        val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = cs; typeface = eFace }
        val morePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = cs * 0.9f; typeface = eFace; color = Renderer.alpha(hColor, 170) }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val gap = 6 * d
        val colW = (w - gap * 6) / 7f
        val timeF = DateTimeFormatter.ofPattern(if (p.bool("h24")) "HH:mm" else "h:mma", Locale.getDefault())
        val nameF = DateTimeFormatter.ofPattern("EEE", Locale.getDefault())
        val maxPer = p.int("wkMax")
        val pillA = p.int("wPillA") * 255 / 100
        val corner = p.int("corner") / 100f
        val whiteText = p.bool("whiteText")
        val bottom = h.toFloat()
        val padIn = 6 * d

        for (i in 0 until 7) {
            val date = start.plusDays(i.toLong())
            val x0 = i * (colW + gap)
            val cx = x0 + colW / 2
            val isPast = date.isBefore(today)
            val isToday = date == today

            var y = 0f
            cv.drawText(date.format(nameF), cx, y + nameSize, namePaint)
            y += nameSize * 1.35f
            if (isToday) {
                fill.style = Paint.Style.FILL
                fill.color = hColor
                cv.drawCircle(cx, y + numSize * 0.49f, numSize * 0.8f, fill)
                numPaint.color = contrast(hColor)
            } else {
                numPaint.color = if (isPast) Renderer.alpha(hColor, 140) else hColor
            }
            cv.drawText(date.dayOfMonth.toString(), cx, y + numSize * 0.85f, numPaint)
            y += numSize * 1.5f + gap

            var evs = days[date] ?: emptyList()
            if (hideEnded && isToday) evs = evs.filter { it.allDay || it.endMs > now }
            var drawn = 0
            for (e in evs) {
                if (maxPer > 0 && drawn >= maxPer) break
                val lines = wrapTitle(e, chipPaint, colW - 18 * d, timeF)
                val ch = padIn * 2 + lines.size * cs * 1.2f
                val reserve = if (evs.size - drawn > 1) cs * 1.3f else 0f
                if (y + ch + reserve > bottom) break

                val rr = 7 * d * corner
                val isNow = isToday && !e.allDay && e.startMs <= now && now < e.endMs
                val a = if (isNow && nowStyle == 1) maxOf(pillA, 140) else pillA
                fill.style = Paint.Style.FILL
                fill.color = Renderer.alpha(e.color, if (isPast) a / 2 else a)
                cv.drawRoundRect(RectF(x0, y, x0 + colW, y + ch), rr, rr, fill)
                if (isNow && nowStyle == 2) {
                    fill.style = Paint.Style.STROKE
                    fill.strokeWidth = 2 * d
                    fill.color = e.color
                    cv.drawRoundRect(RectF(x0 + d, y + d, x0 + colW - d, y + ch - d), rr, rr, fill)
                    fill.style = Paint.Style.FILL
                }
                fill.color = Renderer.alpha(e.color, if (isPast) 120 else 255)
                cv.drawRoundRect(RectF(x0 + 4 * d, y + padIn, x0 + 7 * d, y + ch - padIn), 1.5f * d, 1.5f * d, fill)

                val tc = if (p.int("wTextMode") == 1) p.int("wTextColor") else if (whiteText) Color.WHITE else Renderer.lighten(e.color, 0.45f)
                chipPaint.color = if (isPast) Renderer.alpha(tc, 150) else tc
                for ((li, line) in lines.withIndex()) {
                    cv.drawText(line, x0 + 12 * d, y + padIn + cs * 0.95f + li * cs * 1.2f, chipPaint)
                }
                y += ch + 4 * d
                drawn++
            }
            if (drawn < evs.size) {
                cv.drawText("+" + (evs.size - drawn), x0 + 12 * d, minOf(y + cs, bottom - 2 * d), morePaint)
            }
        }
    }
}
