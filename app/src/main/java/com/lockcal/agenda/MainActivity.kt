package com.lockcal.agenda

import android.app.Activity
import android.app.AlertDialog
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.auth.api.identity.Identity
import java.io.FileOutputStream

class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var statusTv: TextView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }
        setContentView(ScrollView(this).apply { addView(root) })

        fun label(t: String): TextView = TextView(this).apply { text = t; setPadding(0, 32, 0, 0) }.also { root.addView(it) }
        fun btn(t: String, f: () -> Unit) {
            root.addView(Button(this).apply { text = t; isAllCaps = false; setOnClickListener { f() } })
        }
        fun slider(name: String, lo: Int, hi: Int, get: () -> Int, set: (Int) -> Unit) {
            val tv = label("$name: ${get()}")
            root.addView(SeekBar(this).apply {
                max = hi - lo
                progress = get() - lo
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                        tv.text = "$name: ${p + lo}"
                        if (fromUser) set(p + lo)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })
        }

        label("LockCal: Google Calendar agenda as your lock screen wallpaper").textSize = 18f
        btn("1. Connect Google Calendar") { connect() }
        btn("2. Choose backdrop from gallery") {
            startActivityForResult(Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI), 2)
        }
        btn("Remove backdrop (plain black)") { prefs.bgFile.delete(); prefs.bumpBg(); toast("Removed") }
        btn("3. Choose calendars to show") { pickCalendars() }
        slider("Agenda starts at (% of screen height)", 15, 80, { prefs.top }, { prefs.top = it })
        slider("Backdrop dimming (%)", 0, 80, { prefs.dim }, { prefs.dim = it })
        slider("Days ahead", 7, 365, { prefs.days }, { prefs.days = it })
        label("")
        btn("Sync now") { syncNow() }
        statusTv = label(prefs.status)
        label("")
        btn("4. Set as live wallpaper") { setLive() }
        btn("Fallback: set static lock screen image now") { setStatic() }
    }

    override fun onResume() {
        super.onResume()
        statusTv.text = prefs.status
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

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
                prefs.bumpRefresh()
                "Synced $n events"
            } catch (e: Exception) {
                prefs.status = "Error: ${e.message}"
                "Error: ${e.message}"
            }
            runOnUiThread { statusTv.text = prefs.status; toast(msg) }
        }.start()
    }

    private fun pickCalendars() {
        Thread {
            try {
                val cals = GCal.calendarList(GCal.token(this))
                runOnUiThread { showCalendarDialog(cals) }
            } catch (e: Exception) {
                runOnUiThread { toast("Error: ${e.message}") }
            }
        }.start()
    }

    private fun showCalendarDialog(cals: List<GCalInfo>) {
        val sel = prefs.cals
        val checked = BooleanArray(cals.size) { if (sel.isEmpty()) cals[it].selected else sel.contains(cals[it].id) }
        AlertDialog.Builder(this)
            .setTitle("Calendars to show")
            .setMultiChoiceItems(cals.map { it.name }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("Save") { _, _ ->
                prefs.cals = cals.filterIndexed { i, _ -> checked[i] }.map { it.id }.toSet()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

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
                    GCal.expand(GCal.loadCache(this), prefs.days), prefs)
                WallpaperManager.getInstance(this).setBitmap(bmp, null, true, WallpaperManager.FLAG_LOCK)
                runOnUiThread { toast("Lock screen updated") }
            } catch (e: Exception) {
                runOnUiThread { toast("Failed: ${e.message}") }
            }
        }.start()
    }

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
        if (req != 2 || res != RESULT_OK || uri == null) return
        Thread {
            try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }
                var s = 1
                while (maxOf(o.outWidth, o.outHeight) / s > 2400) s *= 2
                var bmp = contentResolver.openInputStream(uri)!!.use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s })
                }!!
                val rot = try {
                    contentResolver.openInputStream(uri)!!.use {
                        when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                            6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f
                        }
                    }
                } catch (e: Exception) { 0f }
                if (rot != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true)
                FileOutputStream(prefs.bgFile).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                prefs.bumpBg()
                runOnUiThread { toast("Backdrop saved") }
            } catch (e: Exception) {
                runOnUiThread { toast("Could not load image: ${e.message}") }
            }
        }.start()
    }
}
