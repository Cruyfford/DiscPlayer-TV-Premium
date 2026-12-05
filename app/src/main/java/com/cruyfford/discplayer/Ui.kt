package com.cruyfford.discplayer

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Formats with Western digits whatever the device language is. */
fun String.f(vararg a: Any?): String = String.format(java.util.Locale.US, this, *a)

object Ui {
    const val BG_TOP = 0xFF080B15.toInt()
    const val BG_BOTTOM = 0xFF111827.toInt()
    const val ACCENT = 0xFF459AFF.toInt()
    const val ACCENT_DARK = 0xFF2F5FD0.toInt()
    const val CARD = 0xFF161E33.toInt()
    const val CARD_FOCUS = 0xFF223566.toInt()
    const val TEXT = 0xFFFFFFFF.toInt()
    const val SUB = 0xFF9AA6C2.toInt()
    const val GOLD = 0xFFE9C66A.toInt()

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun rounded(c: Context, color: Int, radiusDp: Int, strokeColor: Int = 0, strokeDp: Int = 0) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(c, radiusDp).toFloat()
            if (strokeDp > 0) setStroke(dp(c, strokeDp), strokeColor)
        }

    /** Background that lights up and grows a little when focused with the remote. */
    fun focusStyle(v: View, normal: Int, focused: Int, radiusDp: Int = 18) {
        val c = v.context
        v.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), rounded(c, focused, radiusDp, ACCENT, 3))
            addState(intArrayOf(android.R.attr.state_pressed), rounded(c, focused, radiusDp, ACCENT, 3))
            addState(intArrayOf(), rounded(c, normal, radiusDp))
        }
        v.isFocusable = true
        v.isClickable = true
        v.setOnFocusChangeListener { view, has ->
            view.animate().scaleX(if (has) 1.04f else 1f).scaleY(if (has) 1.04f else 1f).setDuration(140).start()
        }
    }

    fun text(c: Context, s: String, sizeSp: Float, color: Int = TEXT, bold: Boolean = false) =
        TextView(c).apply {
            text = s
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            textDirection = View.TEXT_DIRECTION_RTL
        }

    fun button(c: Context, label: String, primary: Boolean, onClick: () -> Unit) =
        TextView(c).apply {
            text = label
            textSize = 18f
            setTextColor(TEXT)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(c, 28), dp(c, 14), dp(c, 28), dp(c, 14))
            focusStyle(this, if (primary) ACCENT_DARK else CARD, if (primary) ACCENT else CARD_FOCUS, 30)
            setOnClickListener { onClick() }
        }

    fun formatTime(ms: Long): String {
        if (ms <= 0) return "--:--"
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".f(h, m, sec) else "%02d:%02d".f(m, sec)
    }

    /** Edge-to-edge: hide the status and navigation bars. */
    @Suppress("DEPRECATION")
    fun fullscreen(w: android.view.Window) {
        w.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
        w.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
    }

    fun row(c: Context) = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
}
