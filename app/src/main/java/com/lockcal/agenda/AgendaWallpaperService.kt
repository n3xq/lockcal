package com.lockcal.agenda

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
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
            override fun onReceive(c: Context?, i: Intent?) { reload(false) }
        }
        private val observer = object : ContentObserver(ui) {
            override fun onChange(selfChange: Boolean) { reload(false) }
        }
        private val spListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            reload(key == "bgver")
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
            try {
                contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer)
            } catch (e: Exception) { }
            prefs.sp.registerOnSharedPreferenceChangeListener(spListener)
            reload(true)
        }

        private fun reload(withBg: Boolean) {
            if (!::prefs.isInitialized) return
            worker.execute {
                try {
                    if (withBg || bg == null) bg = Renderer.loadBg(prefs)
                    days = CalRepo.load(applicationContext, prefs.days, prefs.cals)
                } catch (e: Exception) { }
                ui.post { draw() }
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

        override fun onVisibilityChanged(visible: Boolean) { if (visible) reload(false) }
        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { draw() }
        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) { draw() }

        override fun onDestroy() {
            try { unregisterReceiver(receiver) } catch (e: Exception) { }
            try { contentResolver.unregisterContentObserver(observer) } catch (e: Exception) { }
            prefs.sp.unregisterOnSharedPreferenceChangeListener(spListener)
            worker.shutdown()
            super.onDestroy()
        }
    }
}
