package com.cruyfford.discplayer

import android.net.Uri
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia

/** Temporary: checks the libvlc APIs used by the new features compile. */
@Suppress("unused")
internal object ApiProbe {
    fun probe(p: MediaPlayer, u: Uri) {
        p.navigate(MediaPlayer.Navigate.Activate)
        p.navigate(MediaPlayer.Navigate.Up)
        val ts: Array<MediaPlayer.Title>? = p.titles
        val m: Boolean = ts?.firstOrNull()?.isMenu ?: false
        val cs: Array<MediaPlayer.Chapter>? = p.getChapters(-1)
        val off: Long = cs?.firstOrNull()?.timeOffset ?: 0L
        val name: String? = cs?.firstOrNull()?.name
        p.chapter = p.chapter + 1
        p.title = p.title
        p.rate = 1.5f
        p.addSlave(IMedia.Slave.Type.Subtitle, u, true)
        if (m && off > 0 && name != null) p.nextChapter()
    }
}
