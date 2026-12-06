package com.cruyfford.discplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** Full-screen settings for the whole app, made for the TV remote. */
class SettingsActivity : Activity() {

    private lateinit var list: LinearLayout
    private val player by lazy { getSharedPreferences("player", 0) }
    private val artwork by lazy { getSharedPreferences("artwork", 0) }

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.fullscreen(window)
        val c = this
        val root = FrameLayout(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Ui.BG_TOP, Ui.BG_BOTTOM))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val column = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        val head = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(Ui.text(c, "⚙", 34f))
        head.addView(Ui.text(c, "إعدادات البرنامج", 32f, bold = true).apply { setPaddingRelative(dp(16), 0, 0, 0) })
        column.addView(head, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
        column.addView(Ui.text(c, "اختر أي خيار بزر OK في الريموت. رجوع: إغلاق", 15f, Ui.SUB),
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
        val scroll = ScrollView(c).apply { isVerticalScrollBarEnabled = false; clipChildren = false; clipToPadding = false; isFillViewport = true }
        list = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false; clipToPadding = false
            setPadding(dp(14), dp(8), dp(14), dp(40))
        }
        scroll.addView(list)
        column.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(dp(980).coerceAtMost(resources.displayMetrics.widthPixels - dp(80)), MATCH_PARENT, Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(36)
        })
        setContentView(root)
        render()
        list.post { firstRow()?.requestFocus() }
        Snap.schedule(this)
    }

    override fun onResume() {
        super.onResume()
        if (::list.isInitialized) render(keepFocus = true)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) Ui.fullscreen(window)
    }

    private fun firstRow(): View? = (0 until list.childCount).map { list.getChildAt(it) }.firstOrNull { it.isFocusable }

    // ---------------------------------------------------------------- rows

    private fun section(name: String) {
        list.addView(Ui.text(this, name, 16f, Ui.ACCENT, true).apply { setPadding(dp(10), dp(22), dp(10), dp(8)) },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun row(label: String, value: String, hint: String? = null, onClick: () -> Unit) {
        val c = this
        val r = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(14))
            isFocusable = true
            isClickable = true
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), Ui.rounded(c, 0xFF1F6FD6.toInt(), 14, 0xFF7FC4FF.toInt(), 2))
                addState(intArrayOf(), Ui.rounded(c, 0x22FFFFFF, 14))
            }
            setOnFocusChangeListener { v, has ->
                v.animate().scaleX(if (has) 1.02f else 1f).scaleY(if (has) 1.02f else 1f).setDuration(120).start()
                v.elevation = if (has) dp(8).toFloat() else 0f
            }
            setOnClickListener { onClick() }
        }
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(Ui.text(c, label, 20f, Ui.TEXT, true))
        if (hint != null) texts.addView(Ui.text(c, hint, 14f, Ui.SUB))
        r.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        r.addView(Ui.text(c, value, 18f, 0xFFBFD4F2.toInt(), true).apply { setPadding(dp(16), 0, dp(10), 0) })
        r.addView(Ui.text(c, "‹", 24f, Ui.SUB))
        list.addView(r, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
    }

    private fun choice(label: String, options: List<String>, current: Int, hint: String? = null, set: (Int) -> Unit) {
        row(label, options.getOrElse(current) { options.first() }, hint) {
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(label)
                .setSingleChoiceItems(options.toTypedArray(), current) { d, i -> set(i); d.dismiss(); render(keepFocus = true) }
                .setNegativeButton("إلغاء", null).show()
        }
    }

    private fun toggle(label: String, on: Boolean, hint: String? = null, set: (Boolean) -> Unit) =
        row(label, if (on) "تشغيل ✓" else "إيقاف", hint) { set(!on); render(keepFocus = true) }

    private fun render(keepFocus: Boolean = false) {
        val focused = if (keepFocus) list.findFocus()?.let { f -> (0 until list.childCount).firstOrNull { list.getChildAt(it) === f } } else null
        list.removeAllViews()

        section("التشغيل")
        val subs = listOf("العربية", "الإنجليزية", "إيقاف")
        choice("لغة الترجمة الافتراضية", subs, subs.indexOf(AppPrefs.defaultSubs(this)).coerceAtLeast(0)) {
            player.edit().putString("def_sub", subs[it]).apply()
        }
        val audio = listOf("العربية", "الأصلية")
        choice("لغة الصوت المفضّلة", listOf("العربية إذا موجودة", "الصوت الأصلي للفيلم"), audio.indexOf(AppPrefs.defaultAudio(this)).coerceAtLeast(0)) {
            player.edit().putString("def_audio", audio[it]).apply()
        }
        choice("عند الضغط على «تشغيل»", listOf("يكمّل من وين وقفت", "يبدأ من الأول"), if (AppPrefs.autoResume(this)) 0 else 1) {
            player.edit().putBoolean("auto_resume", it == 0).apply()
        }
        toggle("تشغيل الحلقة التالية تلقائياً", AppPrefs.autoNext(this), "عدّ تنازلي 10 ثواني قبل نهاية الحلقة") {
            player.edit().putBoolean("auto_next", it).apply()
        }
        toggle("زر «تخطي المقدمة»", AppPrefs.skipIntro(this)) { player.edit().putBoolean("skip_intro", it).apply() }
        val steps = listOf(5, 10, 15, 30)
        choice("قفزة زر يمين / يسار", steps.map { "$it ثواني" }, steps.indexOf(AppPrefs.seekStep(this)).coerceAtLeast(1)) {
            player.edit().putInt("seek_step", steps[it]).apply()
        }

        section("الصوت")
        toggle("الوضع الليلي", player.getBoolean("night", false), "يخفض الانفجارات ويوضّح الحوار") { player.edit().putBoolean("night", it).apply() }
        val vols = listOf(100, 150, 200)
        choice("مستوى الصوت", listOf("عادي", "تعزيز", "أقصى تعزيز"), vols.indexOf(player.getInt("volume", 100)).coerceAtLeast(0)) {
            player.edit().putInt("volume", vols[it]).apply()
        }

        section("الصورة")
        choice("أبعاد الصورة", listOf("تلقائي", "ملء الشاشة", "16:9", "4:3"), player.getInt("aspect", 0)) { player.edit().putInt("aspect", it).apply() }
        choice("إزالة الخطوط المتعرجة", listOf("تلقائي", "إيقاف", "جودة عالية"), player.getInt("deint", 0)) { player.edit().putInt("deint", it).apply() }
        choice("حدة الصورة", listOf("إيقاف", "خفيفة", "قوية"), player.getInt("sharp", 0)) { player.edit().putInt("sharp", it).apply() }
        toggle("ألوان أقوى", player.getBoolean("color", false)) { player.edit().putBoolean("color", it).apply() }

        section("شكل الترجمة")
        choice("الحجم", listOf("صغير", "عادي", "كبير", "كبير جداً"), player.getInt("sub_size", 1), "للترجمات النصية (المحمّلة أو من الفلاشة)") {
            player.edit().putInt("sub_size", it).apply()
        }
        choice("اللون", listOf("أبيض", "أصفر", "سماوي"), player.getInt("sub_color", 0)) { player.edit().putInt("sub_color", it).apply() }
        choice("الخلفية", listOf("حدود سوداء", "شريط داكن خلف الكلام"), if (player.getBoolean("sub_bg", false)) 1 else 0) {
            player.edit().putBoolean("sub_bg", it == 1).apply()
        }
        toggle("خط عريض", player.getBoolean("sub_bold", true)) { player.edit().putBoolean("sub_bold", it).apply() }

        section("الواجهة")
        val savers = listOf(0, 3, 5, 10, 15)
        choice("شاشة التوقف", savers.map { if (it == 0) "إيقاف" else "بعد $it دقائق" }, savers.indexOf(AppPrefs.saverMinutes(this)).coerceAtLeast(1)) {
            player.edit().putInt("saver_min", savers[it]).apply()
        }

        section("الفلاشة وملفات الجهاز")
        row("تصفّح الفلاشة وشغّل الأفلام", "📁", "كل الصيغ: MKV، MP4، AVI، ISO، VIDEO_TS، MP3، FLAC…") {
            startActivity(Intent(this, FileBrowserActivity::class.java))
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val all = Environment.isExternalStorageManager()
            row("الوصول لكل الملفات", if (all) "مسموح ✓" else "غير مسموح", "مطلوب لملفات ISO والترجمات وكل الصيغ") { FileBrowserActivity.askAllFiles(this) }
        }

        section("الإنترنت")
        val osKey = artwork.getString("opensubtitles", "").orEmpty()
        row("مفتاح OpenSubtitles.com", when {
            osKey.isNotBlank() -> "مضاف ✓"
            BuildConfig.OPENSUBTITLES_KEY.isNotBlank() -> "مدمج ✓"
            else -> "غير مضاف"
        }, "لتحميل الترجمات من داخل البرنامج") { editKey("opensubtitles", "مفتاح OpenSubtitles.com (اتركه فاضي للمفتاح المدمج)") }
        row("مفتاح صور TMDB", if (artwork.getString("tmdb", "").isNullOrBlank()) "غير مضاف" else "مضاف ✓", "اختياري: صور وخلفيات أدق") {
            editKey("tmdb", "مفتاح TMDB API v3 (اختياري)")
        }

        section("التخزين والسجل")
        val cacheMb = (cacheDir.listFiles()?.filter { it.name.startsWith("poster_") }?.sumOf { it.length() } ?: 0) / 1e6
        row("مسح صور الأفلام المؤقتة", "%.1f MB".f(cacheMb)) {
            cacheDir.listFiles()?.filter { it.name.startsWith("poster_") }?.forEach { it.delete() }; toast("تم المسح"); render(true)
        }
        val subFiles = File(filesDir, "subs").listFiles()?.size ?: 0
        row("مسح الترجمات المحمّلة", "$subFiles ملف") {
            File(filesDir, "subs").deleteRecursively(); getSharedPreferences("subs", 0).edit().clear().apply(); toast("تم المسح"); render(true)
        }
        row("مسح نقاط المتابعة", "${getSharedPreferences("resume", 0).all.size}") {
            getSharedPreferences("resume", 0).edit().clear().apply(); toast("تم المسح"); render(true)
        }
        row("مسح سجل «شوهد مؤخراً»", "${Library.list(this).size}") {
            Library.list(this).forEach { Library.remove(this, it.label) }; toast("تم المسح"); render(true)
        }

        section("القارئ")
        row("تشخيص القارئ", "🩺", "اختبار القراءة والكهرباء والمنطقة") { startActivity(Intent(this, DiagActivity::class.java)) }

        section("حول البرنامج")
        row("DiscPlayer-TV Premium", "الإصدار ${BuildConfig.VERSION_NAME}", "github.com/Cruyfford/DiscPlayer-TV-Premium") {}

        if (focused != null) list.getChildAt(focused)?.requestFocus()
    }

    private fun editKey(pref: String, title: String) {
        val input = EditText(this).apply {
            setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setText(artwork.getString(pref, ""))
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(title).setView(input)
            .setPositiveButton("حفظ") { _, _ -> artwork.edit().putString(pref, input.text.toString().trim()).apply(); render(true) }
            .setNegativeButton("إلغاء", null).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
