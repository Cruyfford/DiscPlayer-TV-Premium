package com.cruyfford.discplayer

import java.io.BufferedOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Tiny local HTTP server: serves each title's decrypted VOB set as one seekable
 * MPEG-PS stream, so VLC can play it with full seeking support.
 */
class DiscServer : Thread("DiscServer") {
    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort

    init { isDaemon = true }

    fun urlFor(t: DiscTitle) = "http://127.0.0.1:$port/t/${t.id}.vob"

    override fun run() {
        while (!socket.isClosed) {
            val c = try { socket.accept() } catch (_: Exception) { break }
            thread(isDaemon = true, name = "DiscClient") { runCatching { handle(c) }; runCatching { c.close() } }
        }
    }

    fun shutdown() = runCatching { socket.close() }

    private fun handle(c: Socket) {
        c.soTimeout = 30000
        val input = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val request = input.readLine() ?: return
        var range: String? = null
        while (true) {
            val line = input.readLine() ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Range:", true)) range = line.substringAfter(':').trim()
        }
        val parts = request.split(' ')
        val method = parts.getOrNull(0) ?: return
        val path = parts.getOrNull(1) ?: return
        val out = BufferedOutputStream(c.getOutputStream(), 256 * 1024)

        val id = Regex("/t/(\\d+)\\.vob").find(path)?.groupValues?.get(1)?.toIntOrNull()
        val title = DiscSession.titles.firstOrNull { it.id == id }
        if (title == null) {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush(); return
        }

        val size = title.sizeBytes
        var start = 0L
        var end = size - 1
        if (range != null && range.startsWith("bytes=")) {
            val spec = range.removePrefix("bytes=").substringBefore(',')
            val a = spec.substringBefore('-').trim()
            val b = spec.substringAfter('-').trim()
            if (a.isNotEmpty()) {
                start = a.toLong()
                if (b.isNotEmpty()) end = minOf(b.toLong(), size - 1)
            } else if (b.isNotEmpty()) {
                start = maxOf(0, size - b.toLong())
            }
        }
        if (start >= size) {
            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush(); return
        }
        val header = StringBuilder()
        header.append(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        header.append("Content-Type: video/mpeg\r\nAccept-Ranges: bytes\r\nConnection: close\r\n")
        header.append("Content-Length: ${end - start + 1}\r\n")
        if (range != null) header.append("Content-Range: bytes $start-$end/$size\r\n")
        header.append("\r\n")
        out.write(header.toString().toByteArray())
        if (method.equals("HEAD", true)) { out.flush(); return }

        DLog.add("serve #${title.id} (VTS ${title.vts} PGC ${title.pgc}): bytes $start-$end")
        val buf = ByteArray(32 * 2048)
        var pos = start
        while (pos <= end) {
            val sector = pos / 2048
            val within = (pos % 2048).toInt()
            val (lba, leftInExtent) = locate(title, sector) ?: break
            val needed = (end - sector * 2048) / 2048 + 1
            val n = minOf(32L, leftInExtent, needed).toInt()
            val t0 = System.currentTimeMillis()
            val got = DiscSession.read(lba, n, buf, title.keyStart)
            DLog.lastReadMs = System.currentTimeMillis() - t0
            if (DLog.lastReadMs > 3000) DLog.add("slow read at $lba: ${DLog.lastReadMs} ms")
            if (got <= 0) { DLog.add("read failed at $lba: ${DvdNative.nativeError()}"); break }
            val bytes = minOf(got * 2048L - within, end + 1 - pos).toInt()
            if ((DiscSession.scsi?.consecutiveSkips ?: 0) >= 1 && DLog.bytesServed < 16L * 1024 * 1024) {
                DLog.add("drive refuses protected sectors at $lba, stopping")
                DiscSession.playError = DiscSession.refusalReason()
                break
            }
            out.write(buf, within, bytes)
            DLog.bytesServed += bytes
            pos += bytes
        }
        out.flush()
    }

    /** Maps a sector index inside the title to (disc LBA, sectors left in that extent). */
    private fun locate(t: DiscTitle, sector: Long): Pair<Long, Long>? {
        var s = sector
        for (e in t.extents) {
            if (s < e.sectors) return (e.lba + s) to (e.sectors - s)
            s -= e.sectors
        }
        return null
    }
}
