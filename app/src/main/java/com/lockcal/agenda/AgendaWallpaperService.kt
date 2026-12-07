package com.lockcal.agenda

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class AgendaWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = AgendaEngine()

    inner class AgendaEngine : Engine() {
        private val ui = Handler(Looper.getMainLooper())
        private val worker = Executors.newSingleThreadExecutor() // reads cache + draws
        private val net = Executors.newSingleThreadExecutor()    // talks to Google
        private val queued = AtomicBoolean(false)
        private val syncing = AtomicBoolean(false)
        private lateinit var prefs: Prefs
        @Volatile private var days: Map<LocalDate, List<Ev>> = emptyMap()
        @Volatile private var bg: Bitmap? = null

        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                reload(false, false)
                if (i?.action == Intent.ACTION_SCREEN_ON) {
                    try {
                        net.execute {
                            try { Widgets.updateAll(applicationContext, false) } catch (e: Exception) { }
                        }
                    } catch (e: Exception) { }
                }
            }
        }
        private val spListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                "status" -> {}
                "bgver" -> reload(false, true)
                "cals", "wCals", "days" -> reload(true, false)
                else -> reload(false, false)
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            surfaceHolder.setFormat(PixelFormat.RGBA_8888)
            prefs = Prefs(applicationContext)
            val f = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, Context.RECEIVER_EXPORTED)
            else registerReceiver(receiver, f)
            prefs.sp.registerOnSharedPreferenceChangeListener(spListener)
            reload(false, true)
        }

        /**
         * Always redraws from the cached events first (instant), then syncs with Google
         * if forced or if the cache is older than the chosen sync interval.
         */
        private fun reload(force: Boolean, withBg: Boolean) {
            if (!::prefs.isInitialized) return
            val plain = !force && !withBg
            if (plain && !queued.compareAndSet(false, true)) return
            try {
                worker.execute {
                    if (plain) queued.set(false)
                    try {
                        if (withBg || bg == null) bg = Renderer.loadBg(prefs)
                        rebuild()
                        val stale = GCal.cacheAgeMs(applicationContext) >= prefs.int("syncMin") * 60_000L
                        if (force || stale) sync()
                    } catch (e: Exception) { }
                }
            } catch (e: Exception) { }
        }

        private fun rebuild() {
            days = GCal.expand(GCal.filterFor(GCal.loadCache(applicationContext), prefs, false), prefs.int("days"), prefs)
            ui.post { draw() }
        }

        private fun sync() {
            if (!syncing.compareAndSet(false, true)) return
            try {
                net.execute {
                    try {
                        GCal.refresh(applicationContext, prefs)
                        worker.execute { rebuild() }
                    } catch (e: Exception) {
                        prefs.status = "Error: ${e.message}"
                    } finally {
                        syncing.set(false)
                    }
                }
            } catch (e: Exception) {
                syncing.set(false)
            }
        }

        private fun draw() {
            val h = surfaceHolder
            var c: Canvas? = null
            try {
                c = h.lockCanvas() ?: return
                val fr = h.surfaceFrame
                Renderer.draw(c, fr.width(), fr.height(), bg, days, prefs)
                Stats.lastDraw = System.currentTimeMillis()
            } catch (e: Exception) {
            } finally {
                if (c != null) try { h.unlockCanvasAndPost(c) } catch (e: Exception) { }
            }
        }

        override fun onVisibilityChanged(visible: Boolean) { if (visible) reload(false, false) }
        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { draw() }
        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) { draw() }

        override fun onDestroy() {
            try { unregisterReceiver(receiver) } catch (e: Exception) { }
            prefs.sp.unregisterOnSharedPreferenceChangeListener(spListener)
            worker.shutdown()
            net.shutdown()
            super.onDestroy()
        }
    }
}
