package com.cruyfford.discplayer

import android.content.Context

/** Remembers where each title of each disc was stopped. */
object Resume {
    private fun key(t: DiscTitle) = "${DiscSession.label}#${t.vts}.${t.pgc}.${t.extents.first().lba}"

    fun get(c: Context, t: DiscTitle): Long = c.getSharedPreferences("resume", 0).getLong(key(t), 0)

    fun save(c: Context, t: DiscTitle, posMs: Long, lenMs: Long) {
        val p = c.getSharedPreferences("resume", 0).edit()
        if (posMs > 60_000 && (lenMs <= 0 || posMs < lenMs - 120_000)) p.putLong(key(t), posMs) else p.remove(key(t))
        p.apply()
    }
}
