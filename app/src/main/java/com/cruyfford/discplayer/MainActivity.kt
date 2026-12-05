package com.cruyfford.discplayer

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class MainActivity : Activity() {

    companion object {
        private const val ACTION_PERMISSION = "com.cruyfford.discplayer.premium.USB_PERMISSION"
        private const val TAG = "DiscPlayer"
    }

    private lateinit var usb: UsbManager
    private val worker = Executors.newSingleThreadExecutor()
    private val net = Executors.newSingleThreadExecutor()
    @Volatile private var destroyed = false
    @Volatile private var generation = 0
    private var lookupGen = 0
    private val pending = ArrayDeque<UsbDevice>()

    private lateinit var bgImage: ImageView
    private lateinit var clock: TextView
    private var posterBmp: Bitmap? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val clockTick = object : Runnable {
        override fun run() {
            clock.text = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())
            handler.postDelayed(this, 15_000)
        }
    }
    private lateinit var driveChip: TextView
    private lateinit var regionChip: TextView

    private lateinit var statusPanel: LinearLayout
    private lateinit var statusIcon: TextView
    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var statusEject: TextView

    private lateinit var heroPanel: LinearLayout
    private lateinit var poster: ImageView
    private lateinit var posterHolder: TextView
    private lateinit var discBadge: TextView
    private lateinit var movieTitle: TextView
    private lateinit var arTitle: TextView
    private lateinit var metaRow: LinearLayout
    private lateinit var plot: TextView
    private lateinit var warning: TextView
    private lateinit var playButton: TextView
    private lateinit var regionButton: TextView
    private lateinit var extrasHeader: TextView
    private lateinit var extrasRow: LinearLayout

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device: UsbDevice? = if (Build.VERSION.SDK_INT >= 33)
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            when (intent.action) {
                ACTION_PERMISSION -> {
                    if (device != null && intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) probe(device)
                    else nextDevice()
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> if (DiscSession.scsi == null) connect()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> if (DiscSession.scsi != null && device != null) {
                    if (usb.deviceList.values.none { UsbScsi.hasMassStorage(it) }) {
                        generation++
                        worker.execute { DiscSession.reset() }
                        showNoDrive()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usb = getSystemService(Context.USB_SERVICE) as UsbManager
        Ui.fullscreen(window)
        buildUi()
        val filter = IntentFilter().apply {
            addAction(ACTION_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        if (intent.getBooleanExtra("demo", false)) { loadDemo(); return }
        if (DiscSession.ready) showTitles() else connect()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) Ui.fullscreen(window)
    }

    override fun onResume() {
        super.onResume()
        clockTick.run()
        if (heroPanel.visibility == View.VISIBLE) refreshCards()
    }

    override fun onPause() {
        handler.removeCallbacks(clockTick)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (DiscSession.scsi == null) connect()
    }

    override fun onDestroy() {
        destroyed = true
        generation++
        runCatching { unregisterReceiver(receiver) }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ UI

    private fun dp(v: Int) = Ui.dp(this, v)

    /** kind: 0 = main (white), 1 = glass, 2 = accent */
    private fun pill(label: String, kind: Int, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(28), dp(11), dp(28), dp(11))
        setTextColor(Ui.TEXT)
        val normal = when (kind) { 0 -> 0xFF1761C7.toInt(); 2 -> Ui.ACCENT_DARK; else -> 0x33FFFFFF }
        val focused = when (kind) { 0 -> 0xFF368CFF.toInt(); 2 -> Ui.ACCENT; else -> 0x66FFFFFF }
        Ui.focusStyle(this, normal, focused, 14)
        setOnClickListener { onClick() }
    }

    private fun chip(label: String, color: Int = 0x26FFFFFF, textColor: Int = Ui.TEXT) = TextView(this).apply {
        text = label
        textSize = 14f
        setTextColor(textColor)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(14), dp(6), dp(14), dp(6))
        background = Ui.rounded(this@MainActivity, color, 20)
    }

    private fun buildUi() {
        val c = this
        val root = FrameLayout(c).apply {
            setBackgroundColor(Ui.BG_TOP)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }

        bgImage = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        root.addView(bgImage, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(View(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.RIGHT_LEFT,
                intArrayOf(0x77080B15, 0xCC080B15.toInt(), 0xEE080B15.toInt()))
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(View(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xFF0A0E1A.toInt(), 0x000A0E1A))
        }, FrameLayout.LayoutParams(MATCH_PARENT, dp(260), Gravity.BOTTOM))

        val col = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(27), dp(48), dp(20))
        }
        root.addView(col, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // Top bar
        val top = Ui.row(c).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
        top.addView(ImageView(c).apply { setImageResource(R.mipmap.ic_launcher) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        top.addView(Ui.text(c, "DiscPlayer-TV Premium", 20f, bold = true).apply { setPadding(dp(12), 0, dp(16), 0) })
        driveChip = chip("لا يوجد قارئ", 0x1FFFFFFF, Ui.SUB)
        top.addView(driveChip)
        regionChip = chip("", 0x1FFFFFFF, Ui.SUB).apply { visibility = View.GONE }
        top.addView(regionChip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10) })
        top.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
        clock = Ui.text(c, "", 22f, bold = true).apply { setPaddingRelative(0, 0, dp(18), 0) }
        top.addView(clock)
        top.addView(pill("🛠", 1) { startActivity(Intent(this, DiagActivity::class.java)) }.apply {
            textSize = 16f; setPadding(dp(16), dp(8), dp(16), dp(8))
        })
        col.addView(top)

        // Status panel (no drive / no disc / working)
        statusPanel = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        statusIcon = Ui.text(c, "🔌", 76f).apply { gravity = Gravity.CENTER }
        statusTitle = Ui.text(c, "", 32f, bold = true).apply { gravity = Gravity.CENTER }
        statusDetail = Ui.text(c, "", 18f, Ui.SUB).apply { gravity = Gravity.CENTER; maxWidth = dp(760) }
        spinner = ProgressBar(c).apply { isIndeterminate = true; visibility = View.GONE }
        statusPanel.addView(statusIcon)
        statusPanel.addView(statusTitle, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        statusPanel.addView(statusDetail, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        statusPanel.addView(spinner, LinearLayout.LayoutParams(dp(44), dp(44)).apply { topMargin = dp(20) })
        val sb = Ui.row(c).apply { gravity = Gravity.CENTER }
        sb.addView(pill("↻  إعادة الفحص", 1) { rescan() })
        statusEject = pill("⏏  إخراج القرص", 1) { eject() }
        sb.addView(statusEject, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(16) })
        statusPanel.addView(sb, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(28) })
        col.addView(statusPanel, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        // Movie panel
        heroPanel = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val hero = Ui.row(c).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
        val posterFrame = FrameLayout(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF223566.toInt(), 0xFF141B30.toInt())).apply {
                cornerRadius = dp(22).toFloat()
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            elevation = dp(16).toFloat()
        }
        posterHolder = Ui.text(c, "💿", 80f).apply { gravity = Gravity.CENTER }
        posterFrame.addView(posterHolder, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        poster = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        posterFrame.addView(poster, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val ph = (resources.displayMetrics.heightPixels * 0.48).toInt()
        hero.addView(posterFrame, LinearLayout.LayoutParams(ph * 2 / 3, ph))

        val info = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL; setPadding(dp(32), 0, 0, 0) }
        discBadge = chip("", 0x33D4AF37, Ui.GOLD)
        info.addView(discBadge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        movieTitle = Ui.text(c, "", 40f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        info.addView(movieTitle, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        arTitle = Ui.text(c, "", 26f, Ui.TEXT, true).apply { visibility = View.GONE; maxLines = 1 }
        info.addView(arTitle, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        metaRow = Ui.row(c)
        info.addView(metaRow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        warning = Ui.text(c, "", 16f, Ui.GOLD, true).apply { visibility = View.GONE }
        info.addView(warning, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        val buttons = Ui.row(c)
        val gap = { LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(14) } }
        playButton = pill("▶   تشغيل", 0) { mainTitle()?.let(::play) }
        regionButton = pill("🌍  ضبط المنطقة", 2) { askRegion() }
        buttons.addView(playButton, gap())
        buttons.addView(regionButton, gap())
        buttons.addView(pill("✎  اسم الفيلم", 1) { askName() }, gap())
        buttons.addView(pill("⏏", 1) { eject() }, gap())
        buttons.addView(pill("↻", 1) { rescan() }, gap())
        info.addView(buttons, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(16) })
        plot = Ui.text(c, "", 16f, 0xFFC9D1E3.toInt()).apply {
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setLineSpacing(0f, 1.15f)
        }
        info.addView(plot, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) })
        hero.addView(info, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        heroPanel.addView(hero, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(20) })

        extrasHeader = Ui.text(c, "عناوين أخرى في القرص", 17f, Ui.SUB, true)
        heroPanel.addView(extrasHeader, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        val hs = HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false }
        extrasRow = Ui.row(c).apply { setPadding(dp(6), dp(10), dp(6), dp(6)) }
        hs.addView(extrasRow)
        heroPanel.addView(hs, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(heroPanel, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        setContentView(root)
    }

    private fun setStatus(icon: String, title: String, detail: String, busy: Boolean) = runOnUiThread {
        heroPanel.visibility = View.GONE
        statusPanel.visibility = View.VISIBLE
        bgImage.animate().alpha(0f).setDuration(300).start()
        statusIcon.text = icon
        statusTitle.text = title
        statusDetail.text = detail
        spinner.visibility = if (busy) View.VISIBLE else View.GONE
        statusEject.visibility = if (DiscSession.scsi != null) View.VISIBLE else View.GONE
        updateDriveChip()
    }

    private fun updateDriveChip() {
        val s = DiscSession.scsi
        driveChip.text = if (s != null) "●  ${s.vendor} ${s.product}".trim() else "لا يوجد قارئ"
        driveChip.setTextColor(if (s != null) 0xFF7BE0A0.toInt() else Ui.SUB)
        val r = DiscSession.rpc
        if (s != null && r != null && r.rpc2) {
            val disc = DiscSession.discRegions.let { if (it.isEmpty() || it.size >= 8) "كل المناطق" else it.joinToString("، ") }
            regionChip.text = "🌍  منطقة القارئ: ${if (r.unset) "غير مضبوطة" else r.region}  ·  القرص: $disc"
            regionChip.setTextColor(if (DiscSession.regionProblem) Ui.GOLD else Ui.SUB)
            regionChip.visibility = View.VISIBLE
        } else regionChip.visibility = View.GONE
    }

    private fun showNoDrive() =
        setStatus("🔌", "وصّل قارئ الأقراص", "وصّل القارئ بمنفذ USB في التلفاز. إذا كان الكيبل برأسين وصّل الاثنين.", false)

    private fun showTitles() = runOnUiThread {
        val main = mainTitle() ?: return@runOnUiThread
        statusPanel.visibility = View.GONE
        heroPanel.visibility = View.VISIBLE
        updateDriveChip()

        val label = DiscSession.label
        val name = if (main.isFile) null else MovieLookup.savedName(this, label) ?: MovieLookup.cleanLabel(label)
        val eps = DiscSession.titles.count { it.episode > 0 }
        discBadge.text = listOfNotNull(
            if (DiscSession.encrypted) "📀  DVD أصلي · تم فك الحماية" else "📀  ${DiscSession.mediaKind} · تم العثور على القرص",
            if (eps > 0) "$eps حلقات" else null,
        ).joinToString("  ·  ")
        playButton.text = if (eps > 0) "▶   الحلقة 1" else "▶   تشغيل"
        movieTitle.text = if (main.isFile) main.displayName else (name ?: label.replace('_', ' ')).ifBlank { "فيلم DVD" }.titleCase()
        plot.text = ""
        arTitle.visibility = View.GONE
        poster.setImageDrawable(null)
        poster.alpha = 0f
        posterBmp = null
        posterHolder.visibility = View.VISIBLE
        bgImage.alpha = 0f
        fillMeta(main, null)

        if (DiscSession.regionProblem) {
            val r = DiscSession.rpc
            warning.text = "⚠  منطقة القارئ ${if (r?.unset == true) "غير مضبوطة" else "${r?.region}"} والقرص للمنطقة " +
                "${DiscSession.discRegions.joinToString("، ")}. اضبطها وإلا الفيلم ما يشتغل."
            warning.visibility = View.VISIBLE
            regionButton.visibility = View.VISIBLE
        } else {
            warning.visibility = View.GONE
            regionButton.visibility = View.GONE
        }

        extrasHeader.text = if (eps > 0) "الحلقات" else "عناوين أخرى في القرص"
        refreshCards()

        (if (DiscSession.regionProblem) regionButton else playButton).requestFocus()
        if (name != null) lookup(name)
    }

    private fun fillMeta(t: DiscTitle, m: MovieInfo?) {
        metaRow.removeAllViews()
        val items = mutableListOf<String>()
        m?.year?.takeIf { it.isNotBlank() }?.let { items += it }
        if (t.durationMs > 0) items += "⏱ ${Ui.formatTime(t.durationMs)}"
        m?.genre?.takeIf { it.isNotBlank() }?.let { items += it }
        if (t.audio.any { "5.1" in it }) items += "5.1"
        if (t.audio.isNotEmpty()) items += "🔊 " + t.audio.map { it.substringBefore(" ·") }.distinct().joinToString("، ")
        if (t.subs.isNotEmpty()) items += "💬 " + t.subs.distinct().take(4).joinToString("، ")
        items.forEach {
            metaRow.addView(chip(it), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(10) })
        }
    }

    private fun lookup(name: String) {
        val gen = ++lookupGen
        net.execute {
            val m = runCatching { MovieLookup.search(name) }.getOrNull()
            val bmp = m?.let { runCatching { MovieLookup.poster(this, it.posterUrl) }.getOrNull() }
            val blur = bmp?.let { Bitmap.createScaledBitmap(it, 480, 720, true) }
            DLog.add("poster lookup '$name' -> ${m?.title ?: "not found"}")
            runOnUiThread {
                if (gen != lookupGen || destroyed) return@runOnUiThread
                val main = mainTitle() ?: return@runOnUiThread
                if (m != null) {
                    movieTitle.text = m.title
                    arTitle.text = m.arabicTitle
                    arTitle.visibility = if (m.arabicTitle.isBlank()) View.GONE else View.VISIBLE
                    plot.text = m.plot
                    fillMeta(main, m)
                }
                if (bmp != null) {
                    posterBmp = bmp
                    refreshCards()
                    poster.scaleType = if (bmp.width > bmp.height) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                    posterHolder.visibility = View.GONE
                    poster.setImageBitmap(bmp)
                    poster.animate().alpha(1f).setDuration(500).start()
                    bgImage.setImageBitmap(blur)
                    bgImage.animate().alpha(0.85f).setDuration(800).start()
                }
            }
        }
    }

    private fun blurred(b: Bitmap): Bitmap {
        val small = Bitmap.createScaledBitmap(b, 16, 24, true)
        val mid = Bitmap.createScaledBitmap(small, 64, 96, true)
        return Bitmap.createScaledBitmap(mid, 320, 480, true)
    }

    private fun mainTitle(): DiscTitle? =
        DiscSession.titles.firstOrNull { it.isMain } ?: DiscSession.titles.firstOrNull { it.episode == 1 } ?: DiscSession.titles.firstOrNull()

    private fun String.titleCase() = split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

    private fun refreshCards() {
        val main = mainTitle() ?: return
        val r = Resume.get(this, main)
        playButton.text = when {
            r > 0 -> "▶   متابعة من ${Ui.formatTime(r)}"
            main.episode > 0 -> "▶   الحلقة 1"
            else -> "▶   تشغيل"
        }
        val hadFocus = extrasRow.findFocus()?.let { extrasRow.indexOfChild(it) } ?: -1
        extrasRow.removeAllViews()
        val others = DiscSession.titles.filter { it !== main || it.episode > 0 }
        extrasHeader.visibility = if (others.isEmpty()) View.GONE else View.VISIBLE
        others.forEach { extrasRow.addView(extraCard(it)) }
        if (hadFocus >= 0 && hadFocus < extrasRow.childCount) extrasRow.getChildAt(hadFocus).requestFocus()
    }

    /** Wide card with the poster as artwork, title, duration and how far it was watched. */
    private fun extraCard(t: DiscTitle): View {
        val w = dp(260)
        val h = dp(118)
        val card = FrameLayout(this).apply {
            Ui.focusStyle(this, 0xFF1A2238.toInt(), 0xFF243156.toInt(), 18)
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            setOnClickListener { play(t) }
        }
        posterBmp?.let { b ->
            card.addView(ImageView(this).apply {
                setImageBitmap(b)
                scaleType = ImageView.ScaleType.CENTER_CROP
                alpha = 0.45f
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        card.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xF00A0E1A.toInt(), 0x400A0E1A))
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(dp(18), dp(12), dp(18), dp(14))
        }
        texts.addView(Ui.text(this, "▶  ${t.displayName}", 19f, bold = true))
        texts.addView(Ui.text(this, "⏱ ${Ui.formatTime(t.durationMs)}", 14f, 0xFFC9D1E3.toInt()))
        card.addView(texts, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val r = Resume.get(this, t)
        if (r > 0 && t.durationMs > 0) {
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = (r * 1000 / t.durationMs).toInt().coerceIn(0, 1000)
                progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT)
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            card.addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, dp(6), Gravity.BOTTOM))
        }
        card.layoutParams = LinearLayout.LayoutParams(w, h).apply { marginEnd = dp(18) }
        return card
    }

    private fun askName() {
        val input = EditText(this).apply {
            setText(movieTitle.text)
            inputType = InputType.TYPE_CLASS_TEXT
            setSelectAllOnFocus(true)
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("اكتب اسم الفيلم (بالإنجليزي) لجلب صورته")
            .setView(input)
            .setPositiveButton("بحث") { _, _ ->
                val n = input.text.toString().trim()
                if (n.isNotEmpty()) {
                    MovieLookup.saveName(this, DiscSession.label, n)
                    movieTitle.text = n
                    lookup(n)
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun play(t: DiscTitle) {
        if (DiscSession.server == null) return
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_VTS, t.id))
    }

    /** Sample disc used only for screenshots (adb: --ez demo true). */
    private fun loadDemo() {
        DiscSession.label = intent.getStringExtra("label") ?: "NIGHT_OF_THE_LIVING_DEAD"
        DiscSession.encrypted = true
        DiscSession.titles = listOf(
            DiscTitle(1, listOf(Extent(0, 2_400_000)), 5_760_000,
                listOf("الإنجليزية · AC3 · 5.1", "العربية · AC3 · ستيريو"), listOf("العربية", "الإنجليزية", "الفرنسية")).apply { isMain = true },
            DiscTitle(3, listOf(Extent(0, 210_000)), 725_000, listOf("الإنجليزية · AC3 · ستيريو"), emptyList()),
            DiscTitle(4, listOf(Extent(0, 40_000)), 154_000, listOf("الإنجليزية · AC3 · ستيريو"), emptyList()),
            DiscTitle(5, listOf(Extent(0, 90_000)), 312_000, listOf("الإنجليزية · AC3 · ستيريو"), emptyList()),
        )
        DiscSession.titles.forEachIndexed { i, t -> t.id = i + 1 }
        showTitles()
        intent.getStringExtra("play_url")?.let { url ->
            startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_VTS, 1).putExtra("url", url))
        }
    }

    // ----------------------------------------------------------- USB flow

    private fun connect() {
        if (DiscSession.scsi != null) { waitAndLoad(); return }
        pending.clear()
        pending.addAll(usb.deviceList.values.filter { UsbScsi.hasMassStorage(it) })
        if (pending.isEmpty()) { showNoDrive(); return }
        setStatus("🔍", "جاري البحث عن القارئ…", "", true)
        nextDevice()
    }

    private fun nextDevice() {
        val d = pending.removeFirstOrNull()
        if (d == null) {
            if (DiscSession.scsi == null)
                setStatus("⚠️", "ما لقيت قارئ أقراص", "تأكد من توصيل القارئ ووافق على صلاحية USB، ثم اضغط إعادة الفحص.", false)
            return
        }
        if (usb.hasPermission(d)) { probe(d); return }
        setStatus("🔐", "اسمح للتطبيق باستخدام القارئ", "اضغط \"موافق\" في الرسالة اللي ظهرت.", true)
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(this, 0, Intent(ACTION_PERMISSION).setPackage(packageName), flags)
        usb.requestPermission(d, pi)
    }

    private fun probe(device: UsbDevice) {
        worker.execute {
            val s = runCatching { UsbScsi.open(usb, device) }.getOrNull()
            if (s == null) { runOnUiThread { nextDevice() }; return@execute }
            DiscSession.scsi = s
            pending.clear()
            waitAndLoadOnWorker(generation)
        }
    }

    private fun waitAndLoad() {
        val gen = ++generation
        worker.execute { waitAndLoadOnWorker(gen) }
    }

    /** Waits for a disc, unlocks it and lists its titles. Runs on [worker]. */
    private fun waitAndLoadOnWorker(gen: Int) {
        val s = DiscSession.scsi ?: return
        setStatus("⏳", "جاري تجهيز القارئ…", "", true)
        while (!destroyed && gen == generation) {
            when (s.testUnitReady()) {
                UsbScsi.Ready.READY -> break
                UsbScsi.Ready.NO_DISC -> setStatus("💿", "أدخل قرص الفيلم", "أدخل قرص فيديو أو صوت أو بيانات في القارئ.", false)
                UsbScsi.Ready.BUSY -> setStatus("⏳", "جاري قراءة القرص…", "القارئ يدوّر القرص، لحظات.", true)
                UsbScsi.Ready.GONE -> { DiscSession.reset(); showNoDrive(); return }
            }
            Thread.sleep(1000)
        }
        if (destroyed || gen != generation) return

        val scan = runCatching { MediaDisc.scan(s) }.getOrNull()
        if (scan != null && scan.kind != "DVD-Video" && scan.titles.isNotEmpty()) {
            if (destroyed || gen != generation) return
            DiscSession.loadFiles(scan.kind, scan.label, scan.titles)
            showTitles()
            return
        }
        if (scan == null || scan.kind != "DVD-Video") {
            val tracks = runCatching { s.audioTracks() }.getOrDefault(emptyList())
            if (tracks.isNotEmpty()) {
                if (destroyed || gen != generation) return
                DiscSession.loadFiles("Audio CD", "Audio CD", tracks.map { (n, extent) ->
                    DiscTitle(0, listOf(extent), extent.sectors * 1000 / 75, emptyList(), emptyList(),
                        fileName = "المقطع $n.wav", audioCd = true)
                })
                showTitles()
                return
            }
        }
        DiscSession.rpc = s.rpcState()
        DiscSession.discRegions = s.discRegions()
        DLog.add("drive: ${s.vendor} ${s.product}, ${DiscSession.rpc ?: "no RPC info"}")
        DLog.add("disc regions: ${DiscSession.discRegions}")

        s.limitSpeed()
        setStatus("🔓", "جاري فتح القرص…", "التعرف على القرص وفك حماية الأفلام الأصلية.", true)
        if (!DvdNative.nativeOpen(s)) {
            setStatus("⚠️", "تعذّر فتح القرص", DvdNative.nativeError(), false)
            return
        }
        try {
            DiscSession.loadDisc()
        } catch (e: Exception) {
            Log.e(TAG, "parse failed", e)
            DLog.add("parse failed: ${e.message}")
            DiscSession.closeDisc()
            setStatus("⚠️", "هذا ليس قرص أفلام DVD", "لم يتم العثور على وسائط مدعومة أو تعذرت القراءة. (${e.message})", false)
            return
        }
        if (DiscSession.titles.isEmpty()) {
            setStatus("⚠️", "ما فيه أفلام على القرص", "", false)
            return
        }
        DLog.add("disc '${DiscSession.label}' CSS=${DiscSession.encrypted}, ${DiscSession.titles.size} titles")
        showTitles()
    }

    private fun askRegion() {
        val s = DiscSession.scsi ?: return
        val r = DiscSession.rpc
        val regions = DiscSession.discRegions.ifEmpty { listOf(2) }
        val target = if (2 in regions) 2 else regions.first()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("ضبط منطقة القارئ على $target؟")
            .setMessage("قارئ DVD يشغّل أفلام منطقة وحدة فقط. هذا القرص للمنطقة ${regions.joinToString("، ")} (الخليج = 2).\n\n" +
                "تغيير المنطقة مسموح عدد محدود من المرات (المتبقي: ${r?.changesLeft ?: "?"}). بعد آخر مرة تثبت المنطقة نهائياً.")
            .setPositiveButton("اضبط") { _, _ ->
                worker.execute {
                    val ok = s.setRegion(target)
                    runOnUiThread {
                        Toast.makeText(this, if (ok) "تم ضبط المنطقة $target" else "فشل ضبط المنطقة: ${s.senseText()}", Toast.LENGTH_LONG).show()
                        rescan()
                    }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun rescan() {
        generation++
        worker.execute { DiscSession.closeDisc() }
        if (DiscSession.scsi == null) connect() else waitAndLoad()
    }

    private fun eject() {
        val s = DiscSession.scsi ?: return
        generation++
        setStatus("⏏", "جاري إخراج القرص…", "", true)
        worker.execute {
            DiscSession.closeDisc()
            s.loadOrEject(true)
            Thread.sleep(1500)
            runOnUiThread { waitAndLoad() }
        }
    }
}
