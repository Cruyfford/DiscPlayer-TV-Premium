package com.cruyfford.discplayer

import java.nio.charset.Charset

data class Extent(val lba: Long, val sectors: Long)

/**
 * One playable program: the cells of a PGC, in play order, as disc sector ranges.
 * Following the cells (like a real DVD player) skips dummy/unreadable areas of the VOB files.
 */
data class DiscTitle(
    val vts: Int,
    val extents: List<Extent>,
    val durationMs: Long,
    val audio: List<String>,
    val subs: List<String>,
    /** First sector of the VTS title VOBs: where the CSS title key is fetched. */
    val keyLba: Long = extents.first().lba,
    val pgc: Int = 0,
    val fileName: String = "",
    val exactBytes: Long = -1,
    val audioCd: Boolean = false,
) {
    val totalSectors: Long get() = extents.sumOf { it.sectors }
    val sectorBytes: Int get() = if (audioCd) 2352 else 2048
    val sizeBytes: Long get() = if (audioCd) totalSectors * 2352 + 44 else if (exactBytes >= 0) exactBytes else totalSectors * 2048
    val isFile: Boolean get() = fileName.isNotEmpty()
    val extension: String get() = if (audioCd) "wav" else if (isFile) fileName.substringAfterLast('.', "bin").lowercase() else "vob"
    val keyStart: Int get() = keyLba.toInt()
    var id = 0
    var isMain = false
    var playAll = false
    /** Episode number on a series disc, 0 otherwise. */
    var episode = 0
    val displayName: String get() = when {
        isFile -> fileName.substringAfterLast('/').substringBeforeLast('.')
        episode > 0 -> "الحلقة $episode"
        playAll -> "تشغيل الكل"
        isMain -> "الفيلم الرئيسي"
        else -> "عنوان $id"
    }
}

/** Everything about the drive and the disc currently inserted. Shared by all screens. */
object DiscSession {
    @Volatile var scsi: UsbScsi? = null
    @Volatile var titles: List<DiscTitle> = emptyList()
    @Volatile var label: String = ""
    @Volatile var server: DiscServer? = null
    @Volatile var encrypted = false
    @Volatile var mediaKind = "DVD-Video"
    @Volatile var series = false
    @Volatile var rpc: UsbScsi.Rpc? = null
    @Volatile var discRegions: List<Int> = emptyList()

    /** Drive region missing or not matching the disc: the drive will refuse protected sectors. */
    val regionProblem: Boolean get() {
        val r = rpc ?: return false
        if (!r.rpc2) return false
        if (r.unset) return true
        return discRegions.isNotEmpty() && discRegions.size < 8 && r.region !in discRegions
    }
    private val lock = Any()

    /** Set by the server when the drive keeps refusing the film's sectors. */
    @Volatile var playError: String? = null

    fun refusalReason(): String {
        val r = rpc
        val disc = discRegions.joinToString("، ").ifBlank { "؟" }
        return if (regionProblem)
            "منطقة القارئ (${if (r?.unset == true) "غير مضبوطة" else r?.region}) ما تطابق منطقة القرص ($disc).\n\n" +
                "قارئات DVD ترفض تقرأ الأفلام المحمية من منطقة ثانية. الحل: ارجع واضغط \"ضبط المنطقة\" على منطقة القرص " +
                "(تغيير المنطقة محدود: باقي ${r?.changesLeft ?: "?"} مرات)."
        else
            "القارئ ما قدر يقرأ أجزاء الفيلم المحمية (منطقة القارئ: ${when { r == null -> "؟"; !r.rpc2 -> "بدون قفل"; r.unset -> "غير مضبوطة"; else -> r.region }}، القرص: $disc).\n\n" +
                "جرّب: كهرباء أقوى للقارئ (وصّل الرأس الثاني أو هب فيه شاحن)، ونظّف القرص، ثم أعد المحاولة."
    }

    val ready get() = scsi != null && titles.isNotEmpty() && server != null

    fun read(lba: Long, count: Int, out: ByteArray, keyStart: Int = -1): Int =
        synchronized(lock) { DvdNative.nativeRead(lba, count, out, keyStart) }

    fun readBytes(lba: Long, sectors: Int): ByteArray {
        val out = ByteArray(sectors * 2048)
        var done = 0
        while (done < sectors) {
            val n = minOf(32, sectors - done)
            val tmp = ByteArray(n * 2048)
            val got = read(lba + done, n, tmp)
            if (got <= 0) throw java.io.IOException("read failed at ${lba + done}")
            System.arraycopy(tmp, 0, out, done * 2048, got * 2048)
            done += got
        }
        return out
    }

    /** Called after DvdNative.nativeOpen succeeded. */
    fun loadDisc() {
        mediaKind = "DVD-Video"
        encrypted = DvdNative.nativeIsScrambled()
        val (lbl, list) = DiscParser.parse()
        label = lbl
        series = list.any { it.episode > 0 }
        titles = list
        if (server == null) server = DiscServer().also { it.start() }
    }

    fun loadFiles(kind: String, lbl: String, list: List<DiscTitle>) {
        mediaKind = kind; label = lbl; encrypted = false; series = false; rpc = null; discRegions = emptyList()
        titles = list.onEachIndexed { i, t -> t.id = i + 1; t.isMain = i == 0 }
        if (server == null) server = DiscServer().also { it.start() }
    }

    fun closeDisc() {
        titles = emptyList()
        label = ""
        synchronized(lock) { DvdNative.nativeClose() }
    }

    fun reset() {
        closeDisc()
        scsi?.close()
        scsi = null
    }
}

/** ISO 9660 (UDF bridge) + IFO parsing to find the movie titles on a DVD-Video disc. */
object DiscParser {
    private class Entry(val name: String, val lba: Long, val size: Long, val dir: Boolean)

    fun parse(): Pair<String, List<DiscTitle>> {
        val pvd = DiscSession.readBytes(16, 1)
        if (String(pvd, 1, 5, Charsets.US_ASCII) != "CD001") throw IllegalStateException("not ISO9660")
        val label = String(pvd, 40, 32, Charsets.US_ASCII).trim()
        val rootLba = u32le(pvd, 156 + 2)
        val rootSize = u32le(pvd, 156 + 10)
        val root = listDir(rootLba, rootSize)
        val videoTs = root.firstOrNull { it.dir && it.name.equals("VIDEO_TS", true) }
            ?: throw IllegalStateException("no VIDEO_TS")
        val files = listDir(videoTs.lba, videoTs.size)

        val vobRe = Regex("VTS_(\\d\\d)_(\\d)\\.VOB", RegexOption.IGNORE_CASE)
        val groups = HashMap<Int, MutableList<Pair<Int, Entry>>>()
        for (f in files) {
            val m = vobRe.matchEntire(f.name) ?: continue
            val part = m.groupValues[2].toInt()
            if (part == 0) continue // menu VOB
            groups.getOrPut(m.groupValues[1].toInt()) { mutableListOf() }.add(part to f)
        }

        val candidates = ArrayList<DiscTitle>()
        for ((vts, parts) in groups.toSortedMap()) {
            val vobExtents = parts.sortedBy { it.first }
                .map { Extent(it.second.lba, (it.second.size + 2047) / 2048) }
                .filter { it.sectors > 0 }
            val ifo = files.firstOrNull { it.name.equals("VTS_%02d_0.IFO".f(vts), true) }
            val info = ifo?.let { e -> runCatching { parseIfo(e) }.onFailure { DLog.add("IFO $vts: $it") }.getOrNull() }
            if (info != null && info.pgcs.isNotEmpty()) {
                val vtsStart = if (info.vobOffset > 0) ifo!!.lba + info.vobOffset else vobExtents.firstOrNull()?.lba ?: continue
                for (p in info.pgcs) {
                    val ext = mergeExtents(p.cells.map { Extent(vtsStart + it.first, it.second) })
                    if (ext.isEmpty() || p.durationMs < 60_000) continue
                    candidates += DiscTitle(vts, ext, p.durationMs, info.audio, info.subs, vtsStart, p.number)
                }
            } else if (vobExtents.isNotEmpty()) {
                DLog.add("VTS $vts: no usable PGC, playing VOB files")
                candidates += DiscTitle(vts, vobExtents, info?.durationMs ?: 0, info?.audio ?: emptyList(), info?.subs ?: emptyList())
            }
        }
        // Same cells reachable from several PGCs: keep one.
        val unique = candidates.distinctBy { it.extents }
        DLog.add("titles: " + unique.joinToString { "v${it.vts}p${it.pgc}:${Ui.formatTime(it.durationMs)}" })

        // "Play all" PGCs: contain two or more of the other PGCs of the same VTS.
        for (t in unique) {
            val inside = unique.filter { o -> o !== t && o.vts == t.vts && o.durationMs < t.durationMs * 0.7 &&
                o.extents.all { e -> t.extents.any { e.lba >= it.lba && e.lba + e.sectors <= it.lba + it.sectors } } }
            if (inside.size >= 2) t.playAll = true
        }
        val pool = unique.filter { !it.playAll }
        val playAll = unique.filter { it.playAll }

        val result: List<DiscTitle>
        val maxDur = pool.maxOfOrNull { it.durationMs } ?: 0
        val episodes = pool.filter { maxDur > 0 && it.durationMs >= maxDur * 0.6 && it.durationMs >= 8 * 60_000 }
            .sortedWith(compareBy({ it.vts }, { it.extents.first().lba }))
        if (episodes.size >= 3 || (episodes.size >= 2 && maxDur <= 60 * 60_000)) {
            episodes.forEachIndexed { i, t -> t.episode = i + 1 }
            result = episodes + playAll + pool.filter { it.episode == 0 }.sortedByDescending { it.durationMs }
        } else {
            val main = pool.maxWithOrNull(compareBy<DiscTitle> { it.durationMs }.thenBy { it.sizeBytes }) ?: playAll.firstOrNull()
            main?.isMain = true
            result = listOfNotNull(main) + (pool + playAll).filter { it !== main }.sortedByDescending { it.durationMs }
        }
        result.forEachIndexed { i, t -> t.id = i + 1 }
        return label to result
    }

    private fun mergeExtents(list: List<Extent>): List<Extent> {
        val out = ArrayList<Extent>()
        for (e in list) {
            if (e.sectors <= 0) continue
            val last = out.lastOrNull()
            if (last != null && last.lba + last.sectors == e.lba) out[out.size - 1] = Extent(last.lba, last.sectors + e.sectors)
            else out += e
        }
        return out
    }

    private fun listDir(lba: Long, size: Long): List<Entry> {
        val sectors = ((size + 2047) / 2048).toInt().coerceIn(1, 64)
        val data = DiscSession.readBytes(lba, sectors)
        val out = ArrayList<Entry>()
        for (s in 0 until sectors) {
            var p = s * 2048
            val end = p + 2048
            while (p < end) {
                val len = data[p].toInt() and 0xFF
                if (len == 0 || p + len > end) break
                val nameLen = data[p + 32].toInt() and 0xFF
                if (nameLen > 0 && p + 33 + nameLen <= end) {
                    var name = String(data, p + 33, nameLen, Charset.forName("ISO-8859-1"))
                    if (!(nameLen == 1 && (data[p + 33].toInt() == 0 || data[p + 33].toInt() == 1))) {
                        name = name.substringBefore(';').trimEnd('.')
                        val dir = (data[p + 25].toInt() and 0x02) != 0
                        out.add(Entry(name, u32le(data, p + 2), u32le(data, p + 10), dir))
                    }
                }
                p += len
            }
        }
        return out
    }

    private class Pgc(val number: Int, val durationMs: Long, val cells: List<Pair<Long, Long>>)
    private class IfoInfo(val durationMs: Long, val audio: List<String>, val subs: List<String>, val vobOffset: Long, val pgcs: List<Pgc>)

    private fun parseIfo(e: Entry): IfoInfo {
        val sectors = ((e.size + 2047) / 2048).toInt().coerceIn(1, 512)
        val d = DiscSession.readBytes(e.lba, sectors)
        if (String(d, 0, 12, Charsets.US_ASCII) != "DVDVIDEO-VTS") throw IllegalStateException("bad IFO")

        val audio = ArrayList<String>()
        val nAudio = u16be(d, 0x202).coerceAtMost(8)
        for (i in 0 until nAudio) {
            val b = 0x204 + i * 8
            val coding = (d[b].toInt() ushr 5) and 7
            val hasLang = ((d[b].toInt() ushr 2) and 3) == 1
            val ch = (d[b + 1].toInt() and 7) + 1
            val lang = if (hasLang) Lang.name(d[b + 2], d[b + 3]) else "صوت ${i + 1}"
            val codec = when (coding) { 0 -> "AC3"; 2, 3 -> "MPEG"; 4 -> "LPCM"; 6 -> "DTS"; else -> "" }
            val chs = when (ch) { 6 -> "5.1"; 2 -> "ستيريو"; 1 -> "أحادي"; else -> "$ch ch" }
            audio.add(listOf(lang, codec, chs).filter { it.isNotEmpty() }.joinToString(" · "))
        }

        val subs = ArrayList<String>()
        val nSubs = u16be(d, 0x254).coerceAtMost(32)
        for (i in 0 until nSubs) {
            val b = 0x256 + i * 6
            val hasLang = (d[b].toInt() and 3) == 1
            subs.add(if (hasLang) Lang.name(d[b + 2], d[b + 3]) else "ترجمة ${i + 1}")
        }

        var best = 0L
        val pgcs = ArrayList<Pgc>()
        val pgcit = u32be(d, 0xCC).toInt() * 2048
        if (pgcit > 0 && pgcit + 8 < d.size) {
            val n = u16be(d, pgcit)
            for (i in 0 until n.coerceAtMost(99)) {
                val srp = pgcit + 8 + i * 8
                if (srp + 8 > d.size) break
                val pgc = pgcit + u32be(d, srp + 4).toInt()
                if (pgc + 0xEC > d.size) continue
                val dur = bcdTime(d, pgc + 4)
                best = maxOf(best, dur)
                val nCells = d[pgc + 3].toInt() and 0xFF
                val cellOff = u16be(d, pgc + 0xE8)
                val cells = ArrayList<Pair<Long, Long>>()
                if (cellOff > 0) {
                    for (c in 0 until nCells) {
                        val b = pgc + cellOff + c * 24
                        if (b + 24 > d.size) break
                        val cat = d[b].toInt() and 0xFF
                        val blockMode = (cat ushr 6) and 3
                        val blockType = (cat ushr 4) and 3
                        if (blockType == 1 && blockMode >= 2) continue // other camera angles
                        val first = u32be(d, b + 8)
                        val last = u32be(d, b + 20)
                        if (last >= first) cells += first to (last - first + 1)
                    }
                }
                if (cells.isNotEmpty()) pgcs += Pgc(i + 1, dur, cells)
            }
        }
        return IfoInfo(best, audio, subs, u32be(d, 0xC4), pgcs)
    }

    private fun bcd(b: Byte): Int { val v = b.toInt() and 0xFF; return (v ushr 4) * 10 + (v and 0x0F) }
    private fun bcdTime(d: ByteArray, o: Int): Long =
        bcd(d[o]) * 3_600_000L + bcd(d[o + 1]) * 60_000L + bcd(d[o + 2]) * 1000L

    private fun u16be(d: ByteArray, o: Int) = ((d[o].toInt() and 0xFF) shl 8) or (d[o + 1].toInt() and 0xFF)
    private fun u32be(d: ByteArray, o: Int): Long =
        ((d[o].toLong() and 0xFF) shl 24) or ((d[o + 1].toLong() and 0xFF) shl 16) or
            ((d[o + 2].toLong() and 0xFF) shl 8) or (d[o + 3].toLong() and 0xFF)
    private fun u32le(d: ByteArray, o: Int): Long =
        (d[o].toLong() and 0xFF) or ((d[o + 1].toLong() and 0xFF) shl 8) or
            ((d[o + 2].toLong() and 0xFF) shl 16) or ((d[o + 3].toLong() and 0xFF) shl 24)
}

object Lang {
    private val names = mapOf(
        "ar" to "العربية", "en" to "الإنجليزية", "fr" to "الفرنسية", "es" to "الإسبانية",
        "de" to "الألمانية", "it" to "الإيطالية", "ja" to "اليابانية", "zh" to "الصينية",
        "ko" to "الكورية", "ru" to "الروسية", "pt" to "البرتغالية", "tr" to "التركية",
        "hi" to "الهندية", "nl" to "الهولندية", "sv" to "السويدية", "da" to "الدنماركية",
        "no" to "النرويجية", "fi" to "الفنلندية", "pl" to "البولندية", "cs" to "التشيكية",
        "hu" to "المجرية", "el" to "اليونانية", "he" to "العبرية", "iw" to "العبرية",
        "th" to "التايلاندية", "id" to "الإندونيسية", "ms" to "الماليزية", "fa" to "الفارسية",
        "ur" to "الأردية", "uk" to "الأوكرانية", "ro" to "الرومانية", "bg" to "البلغارية",
        "hr" to "الكرواتية", "is" to "الآيسلندية", "ca" to "الكتالونية", "vi" to "الفيتنامية",
    )

    fun name(a: Byte, b: Byte): String {
        if (a.toInt() == 0 || b.toInt() == 0) return "غير محدد"
        val code = "${a.toInt().toChar()}${b.toInt().toChar()}".lowercase()
        return names[code] ?: code.uppercase()
    }
}
