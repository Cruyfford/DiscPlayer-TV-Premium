package com.cruyfford.discplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

/** Netflix-style player: big centre controls, seek bar, side panel for audio, subtitles and picture. */
class PlayerActivity : Activity() {

    companion object { const val EXTRA_VTS = "vts" }

    private lateinit var libVlc: LibVLC
    private lateinit var player: MediaPlayer
    private lateinit var title: DiscTitle
    private lateinit var prefs: android.content.SharedPreferences

    private lateinit var overlay: FrameLayout
    private lateinit var playBtn: TextView
    private lateinit var seek: ProgressBar
    private lateinit var timeNow: TextView
    private lateinit var timeLeft: TextView
    private lateinit var nextBtn: TextView
    private lateinit var panel: LinearLayout
    private lateinit var panelTabs: LinearLayout
    private lateinit var panelBody: LinearLayout
    private var panelTab = 0
    private lateinit var loading: LinearLayout
    private lateinit var loadingStats: TextView
    private lateinit var loadingLog: TextView
    private val startedAt = System.currentTimeMillis()

    private val handler = Handler(Looper.getMainLooper())
    private val hideOverlay = Runnable {
        if (panel.visibility == View.VISIBLE || !player.isPlaying) return@Runnable
        overlay.animate().alpha(0f).setDuration(250).withEndAction { overlay.visibility = View.GONE }.start()
    }
    private val ticker = object : Runnable {
        override fun run() {
            DiscSession.playError?.let { msg ->
                DiscSession.playError = null
                if (::player.isInitialized) player.stop()
                AlertDialog.Builder(this@PlayerActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("القارئ رفض قراءة الفيلم")
                    .setMessage(msg)
                    .setCancelable(false)
                    .setPositiveButton("رجوع") { _, _ -> finish() }
                    .show()
                return
            }
            updateProgress(); updateLoading(); handler.postDelayed(this, 500)
        }
    }
    private var autoSubsDone = false
    private var resumeAt = 0L
    private var ended = false
    /** Screenshots only: play this URL instead of the disc. */
    private var demoUrl: String? = null

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val id = intent.getIntExtra(EXTRA_VTS, -1)
        val t = DiscSession.titles.firstOrNull { it.id == id }
        demoUrl = intent.getStringExtra("url")
        if (t == null || (DiscSession.server == null && demoUrl == null)) { finish(); return }
        title = t
        prefs = getSharedPreferences("player", 0)
        resumeAt = if (intent.getBooleanExtra("restart", false)) 0L else Resume.get(this, t)
        Ui.fullscreen(window)

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()); layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val videoLayout = VLCVideoLayout(this)
        root.addView(videoLayout, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        buildLoading(root)
        buildOverlay(root)
        buildPanel(root)
        setContentView(root)

        DLog.bytesServed = 0
        DLog.readErrors = 0
        DiscSession.playError = null
        DiscSession.scsi?.consecutiveSkips = 0
        DLog.add("player: #${t.id} VTS ${t.vts} PGC ${t.pgc}, ${t.extents.size} ranges, ${t.totalSectors} sectors, key @${t.keyStart}")

        libVlc = LibVLC(this, arrayListOf("--network-caching=3000", "--http-reconnect", "--audio-time-stretch"))
        player = MediaPlayer(libVlc)
        player.attachViews(videoLayout, null, true, false)
        player.setEventListener { e ->
            when (e.type) {
                MediaPlayer.Event.Playing -> {
                    loading.visibility = View.GONE
                    playBtn.text = "❚❚"
                    applyLiveSettings()
                    if (resumeAt > 0) {
                        val at = resumeAt; resumeAt = 0
                        if (player.length > 0) player.setTime(at)
                        else if (title.durationMs > 0) player.position = at.toFloat() / title.durationMs
                    }
                    if (!autoSubsDone) { autoSubsDone = true; handler.postDelayed({ autoSelectArabic() }, 2500) }
                    scheduleHide()
                }
                MediaPlayer.Event.Paused -> { playBtn.text = "▶"; showOverlay(false) }
                MediaPlayer.Event.Buffering -> loading.visibility = if (e.buffering < 100f) View.VISIBLE else View.GONE
                MediaPlayer.Event.EndReached -> {
                    ended = true
                    Resume.save(this, title, 0, 0)
                    nextTitle()?.let { openTitle(it) } ?: finish()
                }
                MediaPlayer.Event.EncounteredError -> {
                    DLog.add("VLC: EncounteredError")
                    Toast.makeText(this, "تعذّر تشغيل الفيلم", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
        startMedia()
        showOverlay(true)
        handler.post(ticker)
    }

    // ------------------------------------------------------------- media

    private fun filtersOn() = prefs.getInt("sharp", 0) > 0 || prefs.getBoolean("color", false) || prefs.getInt("deint", 0) != 0

    /** (Re)opens the stream with the picture options that need a restart. */
    private fun startMedia() {
        val url = demoUrl ?: DiscSession.server?.urlFor(title) ?: return
        val media = Media(libVlc, Uri.parse(url)).apply {
            if (demoUrl == null && !title.isFile) addOption(":demux=ps")
            when (prefs.getInt("deint", 0)) {
                1 -> addOption(":deinterlace=0")
                2 -> { addOption(":deinterlace=1"); addOption(":deinterlace-mode=yadif2x") }
                else -> addOption(":deinterlace=-1")
            }
            val filters = mutableListOf<String>()
            val sharp = prefs.getInt("sharp", 0)
            if (sharp > 0) { filters += "sharpen"; addOption(":sharpen-sigma=${if (sharp == 1) "0.03" else "0.08"}") }
            if (prefs.getBoolean("color", false)) {
                filters += "adjust"
                addOption(":contrast=1.08"); addOption(":saturation=1.25"); addOption(":brightness=1.02")
            }
            if (filters.isNotEmpty()) addOption(":video-filter=" + filters.joinToString(":"))
            // Filters and software deinterlacing need decoded frames: use the CPU decoder (cheap for DVD).
            setHWDecoderEnabled(!filtersOn(), false)
        }
        player.media = media
        media.release()
        player.play()
    }

    private fun restartMedia() {
        resumeAt = currentMs()
        loading.visibility = View.VISIBLE
        player.stop()
        startMedia()
    }

    /** Settings that apply instantly. */
    private fun applyLiveSettings() {
        player.videoScale = when (prefs.getInt("aspect", 0)) {
            1 -> MediaPlayer.ScaleType.SURFACE_FILL
            2 -> MediaPlayer.ScaleType.SURFACE_16_9
            3 -> MediaPlayer.ScaleType.SURFACE_4_3
            else -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
        }
        player.setVolume(prefs.getInt("volume", 100))
        player.setAudioDelay(prefs.getLong("adelay", 0) * 1000)
        player.setSpuDelay(prefs.getLong("sdelay", 0) * 1000)
    }

    // ---------------------------------------------------------------- UI

    private fun buildLoading(root: FrameLayout) {
        val c = this
        loadingStats = Ui.text(c, "", 15f, Ui.SUB).apply { gravity = Gravity.CENTER }
        loadingLog = Ui.text(c, "", 12f, Ui.SUB).apply {
            typeface = Typeface.MONOSPACE
            textDirection = View.TEXT_DIRECTION_LTR
            gravity = Gravity.START
        }
        loading = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(40), 0, dp(40), 0)
            addView(ProgressBar(c).apply {
                isIndeterminate = true
                indeterminateTintList = ColorStateList.valueOf(0xFFE50914.toInt())
            }, LinearLayout.LayoutParams(dp(64), dp(64)))
            addView(Ui.text(c, "جاري تحميل الفيلم…", 20f, Ui.TEXT, true).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(6)) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(loadingStats, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(loadingLog, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })
        }
        root.addView(loading, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
    }

    /** Round or pill button that turns white when focused. */
    private fun ctrl(label: String, sizeSp: Float, round: Int, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = sizeSp
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Ui.TEXT)
        isFocusable = true
        isClickable = true
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), Ui.rounded(context, 0xFFFFFFFF.toInt(), round))
            addState(intArrayOf(), Ui.rounded(context, 0x33FFFFFF, round))
        }
        setOnFocusChangeListener { v, has ->
            (v as TextView).setTextColor(if (has) 0xFF000000.toInt() else Ui.TEXT)
            v.animate().scaleX(if (has) 1.12f else 1f).scaleY(if (has) 1.12f else 1f).setDuration(120).start()
        }
        setOnClickListener { onClick(); scheduleHide() }
    }

    private fun buildOverlay(root: FrameLayout) {
        val c = this
        overlay = FrameLayout(c)
        overlay.addView(View(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xCC000000.toInt(), 0x00000000))
        }, FrameLayout.LayoutParams(MATCH_PARENT, dp(160), Gravity.TOP))
        overlay.addView(View(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xEE000000.toInt(), 0x00000000))
        }, FrameLayout.LayoutParams(MATCH_PARENT, dp(260), Gravity.BOTTOM))

        val top = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(48), dp(28), dp(48), 0) }
        val label = DiscSession.label.replace('_', ' ')
        top.addView(Ui.text(c, title.displayName, 26f, bold = true))
        if (label.isNotBlank()) top.addView(Ui.text(c, label, 16f, Ui.SUB))
        overlay.addView(top, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))

        val centre = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val back10 = ctrl("↺\n10", 20f, 50) { seekBy(-10_000) }
        playBtn = ctrl("▶", 44f, 70) { togglePause() }
        val fwd10 = ctrl("↻\n10", 20f, 50) { seekBy(10_000) }
        centre.addView(back10, LinearLayout.LayoutParams(dp(96), dp(96)))
        centre.addView(playBtn, LinearLayout.LayoutParams(dp(136), dp(136)).apply { marginStart = dp(56); marginEnd = dp(56) })
        centre.addView(fwd10, LinearLayout.LayoutParams(dp(96), dp(96)))
        overlay.addView(centre, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))

        val bottom = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(48), 0, dp(48), dp(30)) }
        val seekRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        timeNow = Ui.text(c, "0:00", 17f, bold = true)
        seek = ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(0xFFE50914.toInt())
            progressBackgroundTintList = ColorStateList.valueOf(0x55FFFFFF)
            isFocusable = true
            setOnFocusChangeListener { v, has -> v.scaleY = if (has) 1.8f else 1f }
            setOnKeyListener { _, code, ev ->
                if (ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(if (ev.repeatCount > 3) -60_000 else -10_000); true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(if (ev.repeatCount > 3) 60_000 else 10_000); true }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { togglePause(); true }
                    else -> false
                }
            }
        }
        timeLeft = Ui.text(c, "", 17f, Ui.SUB, true)
        seekRow.addView(timeNow)
        seekRow.addView(seek, LinearLayout.LayoutParams(0, dp(8), 1f).apply { marginStart = dp(18); marginEnd = dp(18) })
        seekRow.addView(timeLeft)
        bottom.addView(seekRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val actions = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun action(text: String, onClick: () -> Unit) = ctrl(text, 17f, 30, onClick).apply {
            setPadding(dp(26), dp(12), dp(26), dp(12))
        }.also { actions.addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(16) }) }
        action("💬  الصوت والترجمة") { openPanel(0) }
        action("✨  جودة الصورة") { openPanel(2) }
        if (DiscSession.titles.count { it.episode > 0 } > 1) action("☰  الحلقات") { openPanel(3) }
        nextBtn = action("⏭  التالي") { nextTitle()?.let { openTitle(it) } }
        nextBtn.visibility = if (nextTitle() != null) View.VISIBLE else View.GONE
        bottom.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(18) })
        overlay.addView(bottom, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))

        root.addView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun buildPanel(root: FrameLayout) {
        val c = this
        panel = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF2101010.toInt())
            setPadding(dp(32), dp(36), dp(32), dp(24))
            visibility = View.GONE
            elevation = dp(20).toFloat()
        }
        panelTabs = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        panel.addView(panelTabs, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val scroll = ScrollView(c).apply { isFillViewport = true }
        panelBody = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(18), 0, dp(18)) }
        scroll.addView(panelBody)
        panel.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        panel.addView(Ui.text(c, "رجوع: إغلاق", 13f, Ui.SUB), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(panel, FrameLayout.LayoutParams(dp(460), MATCH_PARENT, Gravity.START))
    }

    // ------------------------------------------------------------- panel

    private fun openPanel(tab: Int) {
        panelTab = tab
        handler.removeCallbacks(hideOverlay)
        panel.visibility = View.VISIBLE
        panel.translationX = dp(460).toFloat()
        panel.animate().translationX(0f).setDuration(220).start()
        renderPanel()
    }

    private fun closePanel() {
        panel.animate().translationX(dp(460).toFloat()).setDuration(180).withEndAction { panel.visibility = View.GONE }.start()
        playBtn.requestFocus()
        scheduleHide()
    }

    private fun renderPanel(focusFirst: Boolean = true) {
        panelTabs.removeAllViews()
        val tabs = mutableListOf("الصوت", "الترجمة", "الصورة")
        if (DiscSession.titles.count { it.episode > 0 } > 1) tabs += "الحلقات"
        tabs.forEachIndexed { i, name ->
            panelTabs.addView(TextView(this).apply {
                text = name
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (i == panelTab) Ui.TEXT else Ui.SUB)
                setPadding(dp(14), dp(8), dp(14), dp(10))
                isFocusable = true
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), Ui.rounded(context, 0x33FFFFFF, 10))
                    addState(intArrayOf(), Ui.rounded(context, if (i == panelTab) 0x1AFFFFFF else 0, 10))
                }
                setOnClickListener { panelTab = i; renderPanel(false); panelTabs.getChildAt(i)?.requestFocus() }
            })
        }
        panelBody.removeAllViews()
        when (panelTab) {
            0 -> audioTab()
            1 -> subsTab()
            2 -> pictureTab()
            3 -> episodesTab()
        }
        if (focusFirst) panelBody.post { firstFocusable(panelBody)?.requestFocus() }
    }

    private fun firstFocusable(g: LinearLayout): View? {
        for (i in 0 until g.childCount) {
            val v = g.getChildAt(i)
            if (v.isFocusable && v.tag == "sel") return v
        }
        for (i in 0 until g.childCount) if (g.getChildAt(i).isFocusable) return g.getChildAt(i)
        return null
    }

    private fun section(name: String) {
        panelBody.addView(Ui.text(this, name, 14f, Ui.SUB, true).apply { setPadding(dp(8), dp(16), 0, dp(6)) })
    }

    private fun item(label: String, selected: Boolean, onClick: () -> Unit) {
        val normalColor = if (selected) Ui.TEXT else 0xFFC8C8C8.toInt()
        val v = TextView(this).apply {
            text = (if (selected) "✓   " else "      ") + label
            textSize = 19f
            setTextColor(normalColor)
            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setPadding(dp(14), dp(11), dp(14), dp(11))
            isFocusable = true
            isClickable = true
            tag = if (selected) "sel" else null
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), Ui.rounded(context, 0xFFFFFFFF.toInt(), 10))
                addState(intArrayOf(), Ui.rounded(context, 0, 10))
            }
            setOnFocusChangeListener { tv, has -> (tv as TextView).setTextColor(if (has) 0xFF000000.toInt() else normalColor) }
        }
        v.setOnClickListener {
            onClick()
            val idx = panelBody.indexOfChild(v)
            renderPanel(false)
            panelBody.getChildAt(idx)?.requestFocus()
        }
        panelBody.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun delayItems(key: String) {
        val cur = prefs.getLong(key, 0)
        for (ms in listOf(-500L, -250L, 0L, 250L, 500L)) {
            val name = if (ms == 0L) "بدون تأخير" else "${if (ms > 0) "+" else ""}$ms ms"
            item(name, cur == ms) { prefs.edit().putLong(key, ms).apply(); applyLiveSettings() }
        }
    }

    private fun audioTab() {
        section("لغة الصوت")
        val cur = player.audioTrack
        val choices = audioChoices()
        if (choices.isEmpty()) panelBody.addView(Ui.text(this, "      لحظات… يتعرّف على المسارات", 16f, Ui.SUB))
        choices.forEach { (id, name) -> item(name, id == cur) { player.setAudioTrack(id) } }
        section("مستوى الصوت")
        val vol = prefs.getInt("volume", 100)
        listOf(100 to "عادي", 150 to "تعزيز", 200 to "أقصى تعزيز").forEach { (v, n) ->
            item(n, vol == v) { prefs.edit().putInt("volume", v).apply(); applyLiveSettings() }
        }
        section("مزامنة الصوت مع الصورة")
        delayItems("adelay")
    }

    private fun subsTab() {
        section("الترجمة")
        val cur = player.spuTrack
        subChoices().forEach { (id, name) -> item(name, id == cur) { player.setSpuTrack(id) } }
        section("مزامنة الترجمة")
        delayItems("sdelay")
    }

    private fun pictureTab() {
        section("أبعاد الصورة")
        val asp = prefs.getInt("aspect", 0)
        listOf("تلقائي", "ملء الشاشة", "16:9", "4:3").forEachIndexed { i, n ->
            item(n, asp == i) { prefs.edit().putInt("aspect", i).apply(); applyLiveSettings() }
        }
        section("إزالة الخطوط المتعرجة (Deinterlace)")
        val de = prefs.getInt("deint", 0)
        listOf("تلقائي", "إيقاف", "جودة عالية (أنعم حركة)").forEachIndexed { i, n ->
            item(n, de == i) { if (de != i) { prefs.edit().putInt("deint", i).apply(); restartMedia() } }
        }
        section("حدة الصورة")
        val sh = prefs.getInt("sharp", 0)
        listOf("إيقاف", "خفيفة", "قوية").forEachIndexed { i, n ->
            item(n, sh == i) { if (sh != i) { prefs.edit().putInt("sharp", i).apply(); restartMedia() } }
        }
        section("تحسين الألوان")
        val col = prefs.getBoolean("color", false)
        item("إيقاف", !col) { if (col) { prefs.edit().putBoolean("color", false).apply(); restartMedia() } }
        item("ألوان أقوى", col) { if (!col) { prefs.edit().putBoolean("color", true).apply(); restartMedia() } }
    }

    private fun episodesTab() {
        section(DiscSession.label.replace('_', ' '))
        DiscSession.titles.filter { it.episode > 0 }.forEach { t ->
            item("${t.displayName}   ·   ${Ui.formatTime(t.durationMs)}", t.id == title.id) { if (t.id != title.id) openTitle(t) }
        }
    }

    // ---------------------------------------------------------- overlay

    private fun showOverlay(focusPlay: Boolean) {
        handler.removeCallbacks(hideOverlay)
        overlay.animate().cancel()
        overlay.alpha = 1f
        overlay.visibility = View.VISIBLE
        updateProgress()
        if (focusPlay) playBtn.requestFocus()
        scheduleHide()
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideOverlay)
        handler.postDelayed(hideOverlay, 5000)
    }

    private fun updateLoading() {
        if (loading.visibility != View.VISIBLE) return
        val secs = (System.currentTimeMillis() - startedAt) / 1000
        loadingStats.text = "مقروء: %.1f MB  ·  أخطاء قراءة: %d  ·  آخر قراءة: %d ms  ·  %d ث".f(
            DLog.bytesServed / 1048576.0, DLog.readErrors, DLog.lastReadMs, secs)
        loadingLog.text = DLog.tail(8).joinToString("\n")
    }

    private fun lengthMs(): Long = player.length.takeIf { it > 0 } ?: title.durationMs

    private fun currentMs(): Long {
        val t = player.time
        return if (player.length > 0 || t > 0) t else (player.position * title.durationMs).toLong()
    }

    private fun updateProgress() {
        if (!::player.isInitialized) return
        val len = lengthMs()
        val now = currentMs()
        seek.progress = if (len > 0) (now * 1000 / len).toInt().coerceIn(0, 1000) else (player.position * 1000).toInt()
        timeNow.text = Ui.formatTime(now)
        timeLeft.text = if (len > 0) "-" + Ui.formatTime(maxOf(0, len - now)) else ""
    }

    private fun seekBy(deltaMs: Long) {
        val len = player.length
        if (len > 0) {
            player.setTime((player.time + deltaMs).coerceIn(0, len - 1000))
        } else if (title.durationMs > 0) {
            player.position = (player.position + deltaMs.toFloat() / title.durationMs).coerceIn(0f, 0.999f)
        }
        if (overlay.visibility != View.VISIBLE) showOverlay(false)
        updateProgress()
        scheduleHide()
    }

    private fun togglePause() {
        if (player.isPlaying) player.pause() else player.play()
        showOverlay(false)
    }

    private fun nextTitle(): DiscTitle? {
        if (title.episode <= 0) return null
        return DiscSession.titles.firstOrNull { it.episode == title.episode + 1 }
    }

    private fun openTitle(t: DiscTitle) {
        if (!ended) Resume.save(this, title, currentMs(), lengthMs())
        ended = true
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(EXTRA_VTS, t.id))
        finish()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN || !::player.isInitialized) return super.dispatchKeyEvent(e)
        when (e.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePause(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { player.play(); showOverlay(false); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { player.pause(); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-60_000); return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(60_000); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { nextTitle()?.let { openTitle(it) }; return true }
            KeyEvent.KEYCODE_MEDIA_STOP -> { finish(); return true }
        }
        if (panel.visibility == View.VISIBLE) {
            if (e.keyCode == KeyEvent.KEYCODE_BACK) { closePanel(); return true }
            return super.dispatchKeyEvent(e)
        }
        if (overlay.visibility == View.VISIBLE && overlay.alpha > 0.5f) {
            if (e.keyCode == KeyEvent.KEYCODE_BACK) {
                handler.removeCallbacks(hideOverlay)
                overlay.visibility = View.GONE
                return true
            }
            scheduleHide()
            return super.dispatchKeyEvent(e)
        }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE -> {
                togglePause(); playBtn.requestFocus(); return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(-10_000); seek.requestFocus(); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(10_000); seek.requestFocus(); return true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_INFO -> { showOverlay(true); return true }
            KeyEvent.KEYCODE_MENU -> { showOverlay(false); openPanel(0); return true }
        }
        return super.dispatchKeyEvent(e)
    }

    // ------------------------------------------------------- audio / subs

    private fun audioChoices(): List<Pair<Int, String>> {
        val tracks = player.audioTracks?.filter { it.id >= 0 } ?: return emptyList()
        val names = if (title.audio.size == tracks.size) title.audio else tracks.map { it.name }
        return tracks.mapIndexed { i, tr -> tr.id to names[i] }
    }

    private fun subChoices(): List<Pair<Int, String>> {
        val tracks = player.spuTracks?.filter { it.id >= 0 } ?: emptyList()
        val names = if (title.subs.size == tracks.size) title.subs else tracks.map { it.name }
        return listOf(-1 to "بدون ترجمة") + tracks.mapIndexed { i, tr -> tr.id to names[i] }
    }

    private fun autoSelectArabic() {
        if (isFinishing) return
        val wanted = intent.getStringExtra("subtitle_language") ?: "العربية"
        if (wanted == "إيقاف") player.setSpuTrack(-1)
        else subChoices().firstOrNull { it.second.startsWith(wanted) }?.let { player.setSpuTrack(it.first) }
        audioChoices().firstOrNull { it.second.startsWith("العربية") }?.let { player.setAudioTrack(it.first) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) Ui.fullscreen(window)
    }

    override fun onStop() {
        super.onStop()
        if (::player.isInitialized && !ended && loading.visibility != View.VISIBLE) Resume.save(this, title, currentMs(), lengthMs())
        if (::player.isInitialized && player.isPlaying) player.pause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::player.isInitialized) {
            player.setEventListener(null)
            player.stop()
            player.detachViews()
            player.release()
            libVlc.release()
        }
        super.onDestroy()
    }
}
