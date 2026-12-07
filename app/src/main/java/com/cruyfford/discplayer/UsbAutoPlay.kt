package com.cruyfford.discplayer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.Settings
import java.io.File

/**
 * Plays a DVD menu as soon as a USB stick is plugged in, like inserting a disc:
 * a VIDEO_TS folder (at the root or one folder down, e.g. made by USB Menu Studio PRO)
 * or a single DVD .iso at the root.
 */
object UsbAutoPlay {
    private const val PREF = "usb_autoplay"
    private var lastPath = ""
    private var lastTime = 0L
    private val main = Handler(Looper.getMainLooper())

    fun enabled(c: Context) = c.getSharedPreferences("player", 0).getBoolean(PREF, true)
    fun setEnabled(c: Context, on: Boolean) = c.getSharedPreferences("player", 0).edit().putBoolean(PREF, on).apply()

    /** Android 10+ only lets an app open a screen from the background with "display over other apps". */
    fun canStartFromBackground(c: Context) = Build.VERSION.SDK_INT < 29 || Settings.canDrawOverlays(c)

    private fun ifo(dir: File) = dir.listFiles()?.any { it.name.equals("VIDEO_TS.IFO", true) } == true ||
        File(dir, "VIDEO_TS.IFO").exists()

    private fun videoTs(dir: File): File? =
        (dir.listFiles()?.firstOrNull { it.isDirectory && it.name.equals("VIDEO_TS", true) } ?: File(dir, "VIDEO_TS"))
            .takeIf { it.isDirectory && ifo(it) }

    /** What to play from a stick's root: the folder holding VIDEO_TS, or a DVD image. */
    fun findDvd(root: File): File? {
        videoTs(root)?.let { return root }
        val subs = root.listFiles()?.filter { it.isDirectory && !it.isHidden && !it.name.startsWith(".") }
            ?.sortedWith(compareByDescending<File> { File(it, "USBMenuStudio.project.json").exists() }.thenBy { it.name.lowercase() })
            .orEmpty()
        subs.firstOrNull { videoTs(it) != null }?.let { return it }
        val isos = root.listFiles()?.filter { it.isFile && it.name.endsWith(".iso", true) && it.length() > 1_000_000 }.orEmpty()
        return isos.singleOrNull()
    }

    /** Roots of mounted removable volumes (USB sticks, SD cards). */
    fun removableRoots(c: Context): List<File> {
        val out = ArrayList<File>()
        if (Build.VERSION.SDK_INT >= 24) runCatching {
            for (v in c.getSystemService(StorageManager::class.java).storageVolumes) {
                if (!v.isRemovable) continue
                if (v.state != Environment.MEDIA_MOUNTED && v.state != Environment.MEDIA_MOUNTED_READ_ONLY) continue
                val dir = if (Build.VERSION.SDK_INT >= 30) v.directory
                    else runCatching { v.javaClass.getMethod("getPathFile").invoke(v) as File }.getOrNull()
                if (dir != null) out += dir
            }
        }
        File("/storage").listFiles()?.filter { it.isDirectory && it.name != "self" && it.name != "emulated" && it.canRead() }
            ?.forEach { d -> if (out.none { it.absolutePath == d.absolutePath }) out += d }
        return out
    }

    /**
     * Looks for a DVD on [hint] (the volume that was just mounted) or on any stick, retrying while
     * Android finishes mounting, then opens the player with the disc menu.
     */
    fun check(c: Context, hint: File? = null, tries: Int = 12, done: (() -> Unit)? = null) {
        if (!enabled(c)) { done?.invoke(); return }
        val app = c.applicationContext
        Thread {
            var target: File? = null
            for (i in 0 until tries) {
                target = (listOfNotNull(hint) + removableRoots(app)).distinctBy { it.absolutePath }
                    .firstNotNullOfOrNull { runCatching { findDvd(it) }.getOrNull() }
                if (target != null) break
                SystemClock.sleep(1000)
            }
            val t = target
            main.post { if (t != null) launch(app, t); done?.invoke() }
        }.start()
    }

    private fun launch(c: Context, target: File) {
        val now = SystemClock.elapsedRealtime()
        if (target.absolutePath == lastPath && now - lastTime < 20_000) return   // same stick, several broadcasts
        lastPath = target.absolutePath; lastTime = now
        DLog.add("usb autoplay: ${target.absolutePath}")
        runCatching {
            c.startActivity(Intent(c, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_PATH, target.absolutePath)
                .putExtra("usb_autoplay", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }.onFailure { DLog.add("usb autoplay blocked: ${it.message}") }
    }
}

/** Android sends this when a USB stick finishes mounting, even when the app is closed. */
class UsbMountReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MEDIA_MOUNTED || !UsbAutoPlay.enabled(c)) return
        val root = intent.data?.path?.let { File(it) }
        val pending = goAsync()   // keep the process alive while the stick is scanned (< 10 s)
        UsbAutoPlay.check(c, root, tries = 7) { pending.finish() }
    }
}
