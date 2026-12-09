# DiscPlayer-TV Premium

Independent Android TV APK (`com.cruyfford.discplayer.premium`). Original repository unchanged.

- Inherited DVD-Video engine (USB SCSI + libdvdcss, VLC playback).
- Experimental ISO 9660/Joliet media-file discs: MP4, MKV, AVI, MPEG, MP3, FLAC and more; compatible CD/DVD/BD hardware required.
- Experimental audio CD TOC and PCM streaming; hardware testing and audio byte-order verification required.

## Premium pack

| Feature | How it works |
|---|---|
| Real DVD menus | Settings → «قائمة القرص الأصلية» or the «قائمة القرص» button. The disc is exposed as a decrypted image through `StorageManager.openProxyFileDescriptor` (Android 8+) and played by VLC's dvdnav; the remote moves between menu buttons. |
| Chapters | Read from the IFO program map (time + exact byte offset). «الفصول» tab; Channel ▲▼ / Page / Skip keys jump between chapters. |
| Online subtitles | OpenSubtitles inside the app (Arabic/English). Works without a key through the public REST API; an optional OpenSubtitles.com API key (Settings) adds the new API. Files are converted to UTF-8 (Windows-1256 aware) and remembered per title. |
| Subtitle style | Size, colour, dark background box, bold — for text subtitles (DVD bitmap subtitles cannot be restyled). |
| «شوهد مؤخراً» library | Every disc played is listed on the home screen with poster, date and progress. |
| Night mode | VLC compressor: quieter explosions, clearer dialogue. |
| Speed and sleep timer | 0.75×–2×; stop after 15–120 min or at the end of the title. |
| Next episode / skip intro | 10-second countdown card before the end of an episode; «تخطي المقدمة» jumps to chapter 2, a saved time, or a guess it learns from your correction. |
| Copy the disc | Whole DVD as a decrypted ISO (menus kept), titles as MPG (all tracks kept), Audio CD as WAV, data-disc files as is — to a USB stick/hard disk, internal storage or a picked folder. FAT32 sticks cannot hold files over 4 GB. |
| Audio CD names | MusicBrainz disc ID → album, artist, track names; cover from the Cover Art Archive. |
| Screensaver | After 3 minutes idle (home) or paused (player): slowly drifting artwork with the clock. |

Not implemented: UDF-only discs, Blu-ray menus and playlists, protected Blu-ray/UHD, raw Mode 2 VCD/SVCD, ISO image playback. No physical drive testing performed.

### USB HD menu (experimental)
Open USB & Files and choose USB_MENU created by USB Menu Studio PRO. Supports original video files using VLC, rendered menus, D-pad navigation, motion backgrounds (platform video decoding/GIF), optional music and Play All. USB auto-launch and device-specific playback need separate validation. All-files access may be required. Focus effects are limited to an animated outline, not full button animation.

### TMDB artwork
Set this repository's Actions secret `TMDB_API_TOKEN` (read access token or v3 API key). The APK builds with the credential in BuildConfig, uses it for movie artwork and verifies it against TMDB in CI. Settings can override it; clearing the override restores the built-in credential. No Cloudflare required. Built-in keys can be extracted from APKs; use a dedicated revocable credential and distribute accordingly.

USB HD menus are recognized from the versioned menu.json manifest regardless of folder name. Multiple named menus can coexist on a USB drive. The USB browser displays the bundled cover image (or the first rendered menu) beside each folder name, without internet. Keep the manifest and all relative media paths together when renaming.

USB HD Library: dedicated home-screen and USB browser section. Scans mounted removable volumes (up to four nested levels, 1500 directories and 120 menus), displays bundled covers, and selecting a card opens its interactive menu directly. Subtitle sync supports relative 0.1 s, 1 s and 10 s changes up to ±600 s, reset and persistent offset. Burned-in subtitles cannot be retimed.
