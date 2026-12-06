package com.lockcal.agenda

import android.Manifest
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
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.FileOutputStream

class MainActivity : Activity() {
    private lateinit var prefs: Prefs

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
        btn("1. Allow calendar access") { requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), 1) }
        btn("2. Choose backdrop image") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "image/*"
            }, 2)
        }
        btn("Remove backdrop image (plain black)") { prefs.bgFile.delete(); prefs.bumpBg(); toast("Removed") }
        btn("3. Choose calendars to show") { pickCalendars() }
        slider("Agenda starts at (% of screen height)", 15, 80, { prefs.top }, { prefs.top = it })
        slider("Backdrop dimming (%)", 0, 80, { prefs.dim }, { prefs.dim = it })
        slider("Days ahead", 7, 365, { prefs.days }, { prefs.days = it })
        label("")
        btn("4. Set as live wallpaper") { setLive() }
        btn("Fallback: set static lock screen image now") { setStatic() }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun pickCalendars() {
        val cals = CalRepo.calendars(this)
        if (cals.isEmpty()) { toast("Allow calendar access first (or no calendars found)"); return }
        val sel = prefs.cals
        val checked = BooleanArray(cals.size) { sel.isEmpty() || sel.contains(cals[it].id.toString()) }
        AlertDialog.Builder(this)
            .setTitle("Calendars to show")
            .setMultiChoiceItems(cals.map { "${it.name} (${it.account})" }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("Save") { _, _ ->
                prefs.cals = if (checked.all { it }) emptySet()
                else cals.filterIndexed { i, _ -> checked[i] }.map { it.id.toString() }.toSet()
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
                val bmp = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
                Renderer.draw(Canvas(bmp), bmp.width, bmp.height, Renderer.loadBg(prefs),
                    CalRepo.load(this, prefs.days, prefs.cals), prefs)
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
                val rot = contentResolver.openInputStream(uri)!!.use {
                    when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                        6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f
                    }
                }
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
