package com.lockcal.agenda

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import java.time.LocalDate
import java.util.concurrent.Executors

class AgendaWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = AgendaEngine()

    inner class AgendaEngine : Engine() {
        private val ui = Handler(Looper.getMainLooper())
        private val worker = Executors.newSingleThreadExecutor()
        private lateinit var prefs: Prefs
        @Volatile private var days: Map<LocalDate, List<Ev>> = emptyMap()
        @Volatile private var bg: Bitmap? = null

        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { reload(false, false) }
        }
        private val spListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                "status" -> {}
                "bgver" -> reload(false, true)
                "cals", "days" -> reload(true, false)
                else -> reload(false, false)
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            prefs = Prefs(applicationContext)
            val f = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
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

        /** Draws from the cache immediately, then re-syncs with Google if forced or the cache is stale. */
        private fun reload(force: Boolean, withBg: Boolean) {
            if (!::prefs.isInitialized) return
            worker.execute {
                try {
                    val ctx = applicationContext
                    if (withBg || bg == null) bg = Renderer.loadBg(prefs)
                    days = GCal.expand(GCal.loadCache(ctx), prefs.days)
                    ui.post { draw() }
                    if (force || GCal.cacheAgeMs(ctx) > GCal.STALE_MS) {
                        try {
                            GCal.refresh(ctx, prefs)
                            days = GCal.expand(GCal.loadCache(ctx), prefs.days)
                            ui.post { draw() }
                        } catch (e: Exception) {
                            prefs.status = "Error: ${e.message}"
                        }
                    }
                } catch (e: Exception) { }
            }
        }

        private fun draw() {
            val h = surfaceHolder
            var c: Canvas? = null
            try {
                c = h.lockCanvas() ?: return
                val fr = h.surfaceFrame
                Renderer.draw(c, fr.width(), fr.height(), bg, days, prefs)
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
            super.onDestroy()
        }
    }
}
