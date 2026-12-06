package com.cruyfford.discplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

/**
 * Finds and downloads subtitles from OpenSubtitles inside the app, converts them to UTF-8
 * (Arabic files are often Windows-1256) and remembers them per disc title.
 */
object OnlineSubs {
    class Result(val name: String, val language: String, val downloads: Int, val format: String, val fetch: () -> ByteArray?)

    private const val LEGACY_UA = "VLSub 0.10.2"

    /** The key typed in Settings wins; otherwise the one built into the app. */
    fun apiKey(c: Context): String =
        c.getSharedPreferences("artwork", 0).getString("opensubtitles", "")?.takeIf { it.isNotBlank() } ?: BuildConfig.OPENSUBTITLES_KEY

    /** lang: "ar" or "en". */
    fun search(c: Context, query: String, lang: String): List<Result> {
        val key = apiKey(c)
        val out = ArrayList<Result>()
        if (key.isNotBlank()) runCatching { out += searchCom(query, lang, key) }.onFailure { DLog.add("opensubtitles.com: $it") }
        if (out.isEmpty()) runCatching { out += searchLegacy(query, lang) }.onFailure { DLog.add("opensubtitles.org: $it") }
        return out.sortedByDescending { it.downloads }.take(30)
    }

    private fun searchCom(query: String, lang: String, key: String): List<Result> {
        val h = mapOf("Api-Key" to key, "User-Agent" to "DiscPlayerTV v1.1", "Accept" to "application/json")
        val q = URLEncoder.encode(query, "UTF-8")
        val js = Net.json("https://api.opensubtitles.com/api/v1/subtitles?languages=$lang&order_by=download_count&query=${q.lowercase()}", h) ?: return emptyList()
        val data = js.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<Result>()
        for (i in 0 until data.length()) {
            val a = data.optJSONObject(i)?.optJSONObject("attributes") ?: continue
            val file = a.optJSONArray("files")?.optJSONObject(0) ?: continue
            val fileId = file.optLong("file_id", 0)
            if (fileId == 0L) continue
            val name = a.optString("release").ifBlank { file.optString("file_name") }
            out += Result(name, a.optString("language", lang), a.optInt("download_count"), "srt") {
                val link = Net.post("https://api.opensubtitles.com/api/v1/download", JSONObject().put("file_id", fileId).toString(), h)
                    ?.let { runCatching { JSONObject(String(it, Charsets.UTF_8)).optString("link") }.getOrNull() }
                link?.takeIf { it.isNotBlank() }?.let { Net.get(it) }
            }
        }
        return out
    }

    private fun searchLegacy(query: String, lang: String): List<Result> {
        val code = if (lang == "ar") "ara" else "eng"
        val q = URLEncoder.encode(query.lowercase(), "UTF-8").replace("+", "%20")
        val h = mapOf("X-User-Agent" to LEGACY_UA, "User-Agent" to LEGACY_UA)
        val arr = Net.jsonArray("https://rest.opensubtitles.org/search/query-$q/sublanguageid-$code", h) ?: return emptyList()
        val out = ArrayList<Result>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val link = o.optString("SubDownloadLink")
            if (link.isBlank()) continue
            val fmt = o.optString("SubFormat", "srt").lowercase()
            if (fmt !in setOf("srt", "ass", "ssa", "sub", "vtt")) continue
            val name = o.optString("MovieReleaseName").ifBlank { o.optString("SubFileName") }
            out += Result(name, o.optString("LanguageName", lang), o.optString("SubDownloadsCnt").toIntOrNull() ?: 0, fmt) {
                Net.get(link, h)?.let { gz -> runCatching { GZIPInputStream(gz.inputStream()).use { it.readBytes() } }.getOrDefault(gz) }
            }
        }
        return out
    }

    /** Converts to UTF-8 (with BOM) and stores the file; returns it. */
    fun store(c: Context, bytes: ByteArray, format: String, lang: String): File {
        val text = decode(bytes, lang)
        val dir = File(c.filesDir, "subs").apply { mkdirs() }
        val f = File(dir, "sub_${System.currentTimeMillis()}.${format.ifBlank { "srt" }}")
        f.writeText("﻿" + text.removePrefix("﻿"), Charsets.UTF_8)
        return f
    }

    private fun decode(b: ByteArray, lang: String): String {
        val utf8 = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            utf8.decode(ByteBuffer.wrap(b)).toString()
        } catch (_: CharacterCodingException) {
            val cs = if (lang == "ar") "windows-1256" else "windows-1252"
            String(b, runCatching { Charset.forName(cs) }.getOrDefault(Charsets.ISO_8859_1))
        }
    }

    private fun prefKey(t: DiscTitle) = Resume.key(t)

    fun saved(c: Context, t: DiscTitle): File? =
        c.getSharedPreferences("subs", 0).getString(prefKey(t), null)?.let { File(it) }?.takeIf { it.exists() }

    fun remember(c: Context, t: DiscTitle, f: File) =
        c.getSharedPreferences("subs", 0).edit().putString(prefKey(t), f.absolutePath).apply()

    fun forget(c: Context, t: DiscTitle) =
        c.getSharedPreferences("subs", 0).edit().remove(prefKey(t)).apply()

    /** Search → pick → download → store, all with TV-friendly dialogs. [done] runs on the UI thread. */
    fun pick(a: Activity, query: String, lang: String, t: DiscTitle, done: (File) -> Unit) {
        val q = query.trim()
        if (q.isEmpty()) { Toast.makeText(a, L.s("اكتب اسم الفيلم أولاً من الإعدادات", "Type the movie name in Settings first"), Toast.LENGTH_LONG).show(); return }
        val waiting = AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(if (L.en) "Searching for ${if (lang == "ar") "Arabic" else "English"} subtitles…" else "جاري البحث عن ترجمة ${if (lang == "ar") "عربية" else "إنجليزية"}…")
            .setMessage(q).setNegativeButton(L.s("إلغاء", "Cancel"), null).show()
        thread(name = "SubsSearch") {
            val results = runCatching { search(a, q, lang) }.getOrDefault(emptyList())
            a.runOnUiThread {
                if (a.isFinishing || !waiting.isShowing) return@runOnUiThread
                waiting.dismiss()
                if (results.isEmpty()) {
                    AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(L.s("ما لقيت ترجمة", "No subtitles found"))
                        .setMessage(L.s("جرّب تكتب اسم الفيلم بالإنجليزي بالضبط من الإعدادات ← اسم الفيلم.\n\n", "Try typing the exact English movie name in Settings → Movie name.\n\n") +
                            L.s("ولنتائج أكثر أضف مفتاح OpenSubtitles.com المجاني من الإعدادات.", "For more results, add a free OpenSubtitles.com key in Settings."))
                        .setPositiveButton(L.s("حسناً", "OK"), null).show()
                    return@runOnUiThread
                }
                val labels = results.map { r -> "${r.name}\n⇩ ${r.downloads}  ·  ${r.format.uppercase()}" }.toTypedArray()
                AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(L.s("اختر الترجمة (${results.size})", "Choose subtitles (${results.size})"))
                    .setItems(labels) { _, i -> download(a, results[i], lang, t, done) }
                    .setNegativeButton(L.s("إلغاء", "Cancel"), null).show()
            }
        }
    }

    private fun download(a: Activity, r: Result, lang: String, t: DiscTitle, done: (File) -> Unit) {
        Toast.makeText(a, L.s("جاري تحميل الترجمة…", "Downloading subtitles…"), Toast.LENGTH_SHORT).show()
        thread(name = "SubsDownload") {
            val f = runCatching { r.fetch()?.takeIf { it.size > 20 }?.let { store(a, it, r.format, lang) } }.getOrNull()
            a.runOnUiThread {
                if (f == null) { Toast.makeText(a, L.s("تعذّر تحميل الترجمة، جرّب غيرها", "Couldn't download the subtitles, try another one"), Toast.LENGTH_LONG).show(); return@runOnUiThread }
                remember(a, t, f)
                done(f)
            }
        }
    }
}
