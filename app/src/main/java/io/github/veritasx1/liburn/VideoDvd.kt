package io.github.veritasx1.liburn

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.veritasx1.liburn.kern.Abgebrochen
import io.github.veritasx1.liburn.kern.Datei
import io.github.veritasx1.liburn.kern.Ordner
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Card 98cd85a0 (B4): camcorder clips as a video DVD that plays in every DVD player – MPEG-2 PAL 720×576 with AC-3,
 * one chapter per clip (and every 5 minutes if wanted), UDF/ISO. The phone has no MPEG-2 encoder, so FFmpeg (LGPL parts)
 * converts in software and dvdauthor (GPL) builds VIDEO_TS – both are in the app as native programs (jniLibs).
 */
class Clip(val uri: Uri, val name: String, val datum: Long) {
    var info by mutableStateOf<ClipInfo?>(null)
    var fehler by mutableStateOf<String?>(null)
}

/** What FFmpeg says about a clip: length, picture, fields, sound. */
data class ClipInfo(val sekunden: Double, val breite: Int, val hoehe: Int, val sar: Double, val fps: Double,
                    val halbbilder: String?, val ton: Boolean) {
    /** Displayed aspect (with non-square pixels). */
    val seitenverhaeltnis get() = if (hoehe > 0) breite * sar / hoehe else 16.0 / 9
    /** 1080i/576i at 25 frames: kept interlaced (both fields), else made progressive at 25 frames. */
    val pal50i get() = halbbilder != null && fps in 24.5..25.5
}

/** Card point 3: a simple menu – a still from the first clip as the title picture, the title, the chapters – light or
 *  dark, or none (the DVD plays at once). */
enum class Menue { KEINS, HELL, DUNKEL }

/** Quality steps: video kbit/s (with 192 kbit/s AC-3 sound). „Passend“ chooses the highest that fits. */
enum class Qualitaet(val kbit: Int?) { PASSEND(null), BESTE(8000), STANDARD(5000), LANG(3000) }

class VideoProjekt {
    val clips = mutableStateListOf<Clip>()
    var titel by mutableStateOf("")
    var qualitaet by mutableStateOf(Qualitaet.PASSEND)
    var kapitelFuenfMin by mutableStateOf(false)
    var menue by mutableStateOf(Menue.DUNKEL)
    /** card B8: a video DVD (DVD players) or an AVCHD disc (full HD, Blu-ray players) */
    var art by mutableStateOf(DiscArt.VIDEO_DVD)
    var hdFormat by mutableStateOf(HdFormat.FULL_HD)
    var liest by mutableStateOf(0)

    val sekunden get() = clips.sumOf { it.info?.sekunden ?: 0.0 }

    fun verschieben(c: Clip, richtung: Int) {
        val i = clips.indexOf(c); val j = i + richtung
        if (i < 0 || j !in clips.indices) return
        clips.removeAt(i); clips.add(j, c)
    }
}

object VideoDvd {
    const val AUDIO_KBIT = 192
    /** What a DVD-5 holds for the video (bytes), with ~4 % for the structure, the NAV packs and the multiplex. */
    fun nutzbar(bloecke: Long) = (bloecke * 2048 * 0.96).toLong()

    /** The highest video rate that fits [sekunden] into [bytes], between 1500 and 8000 kbit/s; null when not even 1500 fits. */
    fun passendeRate(sekunden: Double, bytes: Long): Int? {
        if (sekunden <= 0) return 8000
        val k = (bytes * 8 / sekunden / 1000 - AUDIO_KBIT - 16).toInt()
        return if (k < 1500) null else minOf(k, 8000)
    }

    /** Minutes that fit at [kbit]. */
    fun minuten(kbit: Int, bytes: Long) = bytes * 8 / ((kbit + AUDIO_KBIT + 16) * 1000.0) / 60

    /** Clips to DVDs in their order, each DVD within [bytes] at [kbit] (a clip longer than a DVD gets its own). */
    fun verteilen(clips: List<Clip>, kbit: Int, bytes: Long): List<List<Clip>> {
        val grenze = bytes * 8 / ((kbit + AUDIO_KBIT + 16) * 1000.0)
        val aus = mutableListOf<MutableList<Clip>>(mutableListOf())
        var zeit = 0.0
        for (c in clips) {
            val s = c.info?.sekunden ?: 0.0
            if (aus.last().isNotEmpty() && zeit + s > grenze) { aus += mutableListOf<Clip>(); zeit = 0.0 }
            aus.last() += c; zeit += s
        }
        return aus
    }

    fun programm(c: Context, name: String) = File(c.applicationInfo.nativeLibraryDir, "lib$name.so")

    /**
     * Michelle 18.11.: a share's descriptor cannot be opened again by path – not as /proc/<pid>/fd/<n> from FFmpeg, not even
     * as /proc/self/fd/<n> in the app (EACCES: the file belongs to the storage provider). So:
     * - adding a clip asks Android's own MediaExtractor/MediaMetadataRetriever, which work on the descriptor itself – nothing
     *   is copied;
     * - converting copies one clip at a time into the app's cache (FFmpeg can seek in it, an MP4 with its index at the end
     *   works), reads the fields and pixel shape there, converts, and deletes the copy at once.
     */
    fun pruefen(c: Context, uri: Uri): ClipInfo {
        android.util.Log.i("LiBurn", "Analyse $uri")
        val ex = android.media.MediaExtractor()
        try {
            ex.setDataSource(c, uri, null)
            val formate = (0 until ex.trackCount).map { ex.getTrackFormat(it) }
            val v = formate.firstOrNull { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?: throw java.io.IOException(tr("Keine Videospur in der Datei."))
            val ton = formate.any { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            fun zahl(f: android.media.MediaFormat, k: String) = if (f.containsKey(k)) runCatching { f.getInteger(k) }.getOrNull() else null
            val r = android.media.MediaMetadataRetriever()
            val (drehung, dauerMs, fps) = try {
                r.setDataSource(c, uri)
                Triple(r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0,
                    r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull(),
                    r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toDoubleOrNull())
            } finally { r.release() }
            val sekunden = (dauerMs ?: (if (v.containsKey(android.media.MediaFormat.KEY_DURATION)) v.getLong(android.media.MediaFormat.KEY_DURATION) / 1000 else 0)) / 1000.0
            val b = zahl(v, android.media.MediaFormat.KEY_WIDTH) ?: 1920
            val h = zahl(v, android.media.MediaFormat.KEY_HEIGHT) ?: 1080
            val bildrate = zahl(v, android.media.MediaFormat.KEY_FRAME_RATE)?.toDouble() ?: fps?.takeIf { sekunden > 0 }?.div(sekunden) ?: 25.0
            val (bb, hh) = if (kotlin.math.abs(drehung) % 180 == 90) h to b else b to h
            // fields and pixel shape are only known once FFmpeg reads the copy (umwandeln) – until then: square pixels, frames
            return ClipInfo(sekunden, bb, hh, 1.0, bildrate, null, ton).also { android.util.Log.i("LiBurn", "Analyse fertig: $it") }
        } finally {
            ex.release()
        }
    }

    /** The clip in the app's cache for FFmpeg (deleted by the caller). */
    fun kopie(c: Context, uri: Uri, ordner: File, abbruch: AtomicBoolean): File {
        val ziel = File(ordner, "eingang.tmp")
        c.contentResolver.openInputStream(uri)?.use { ein ->
            ziel.outputStream().use { aus ->
                val puffer = ByteArray(1 shl 20)
                while (true) {
                    if (abbruch.get()) throw Abgebrochen()
                    val n = ein.read(puffer); if (n < 0) break
                    aus.write(puffer, 0, n)
                }
            }
        } ?: throw java.io.IOException(tr("Das Video lässt sich nicht öffnen."))
        return ziel
    }

    /** `ffmpeg -i` on a file: FFmpeg prints what it found (and ends with „no output“). */
    fun genau(c: Context, datei: File): ClipInfo {
        val pr = ProcessBuilder(programm(c, "ffmpeg").path, "-hide_banner", "-nostdin", "-i", datei.path).redirectErrorStream(true).start()
        val text = pr.inputStream.bufferedReader().readText()
        pr.waitFor()
        return runCatching { lesen(text) }.onFailure { android.util.Log.w("LiBurn", "ffmpeg -i: $text", it) }.getOrThrow()
    }

    fun lesen(text: String): ClipInfo {
        val dauer = Regex("""Duration: (\d+):(\d+):(\d+(?:\.\d+)?)""").find(text)?.destructured?.let { (h, m, s) -> h.toInt() * 3600 + m.toInt() * 60 + s.toDouble() } ?: 0.0
        val video = text.lines().firstOrNull { it.contains("Stream #") && it.contains("Video:") } ?: throw java.io.IOException(tr("Keine Videospur in der Datei."))
        val (b, h) = Regex("""(\d{2,5})x(\d{2,5})""").find(video)?.destructured?.let { (x, y) -> x.toInt() to y.toInt() } ?: (1920 to 1080)
        val sar = Regex("""SAR (\d+):(\d+)""").find(video)?.destructured?.let { (x, y) -> if (y.toInt() > 0 && x.toInt() > 0) x.toDouble() / y.toInt() else 1.0 } ?: 1.0
        val fps = Regex("""([\d.]+) fps""").find(video)?.groupValues?.get(1)?.toDoubleOrNull()
            ?: Regex("""([\d.]+) tbr""").find(video)?.groupValues?.get(1)?.toDoubleOrNull() ?: 25.0
        val felder = when { video.contains("top first") -> "tt"; video.contains("bottom first") -> "bb"; else -> null }
        val ton = text.lines().any { it.contains("Stream #") && it.contains("Audio:") }
        // a rotated phone video (portrait): FFmpeg turns it upright itself, so width and height swap
        val drehung = Regex("""rotation of (-?\d+)""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val (bb, hh) = if (kotlin.math.abs(drehung) % 180 == 90) h to b else b to h
        return ClipInfo(dauer, bb, hh, sar, fps, felder, ton)
    }

    /** The filters for one clip: upright pixels, fitted into the DVD's picture (16:9 → 1024×576 shown, 4:3 → 768×576)
     *  with black bars where the shape differs, then 720×576; 50i kept as fields, everything else 25 progressive frames. */
    fun filter(i: ClipInfo, breitbild: Boolean): String {
        val w = if (breitbild) 1024 else 768
        val sar = if (breitbild) "64/45" else "16/15"
        return if (i.pal50i)
            "scale=iw*sar:ih:interl=1,setsar=1,scale=$w:576:force_original_aspect_ratio=decrease:interl=1,pad=$w:576:(ow-iw)/2:(oh-ih)/2:black," +
                "scale=720:576:interl=1,setsar=$sar,setfield=${if (i.halbbilder == "tt") "tff" else "bff"}"
        else
            (if (i.halbbilder != null) "bwdif=mode=send_frame," else "") +
                "scale=iw*sar:ih,setsar=1,scale=$w:576:force_original_aspect_ratio=decrease,pad=$w:576:(ow-iw)/2:(oh-ih)/2:black," +
                "scale=720:576,setsar=$sar,fps=25"
    }

    /** Converts one clip to a DVD MPEG program stream (with NAV packs: -target pal-dvd); [fortschritt] gets seconds done.
     *  The clip is copied into [ordner] first (see [pruefen]) and the copy deleted afterwards. */
    fun umwandeln(c: Context, clip: Clip, ziel: File, kbit: Int, breitbild: Boolean, abbruch: AtomicBoolean, ordner: File,
                  fortschritt: (Double) -> Unit) {
        val kopie = kopie(c, clip.uri, ordner, abbruch)
        try {
            // now FFmpeg tells the fields (1080i) and the pixel shape (1440×1080 AVCHD) – the filters need them
            val i = runCatching { genau(c, kopie) }.getOrElse { clip.info ?: throw it }
            android.util.Log.i("LiBurn", "Umwandeln ${clip.name}: $i")
            val args = mutableListOf(programm(c, "ffmpeg").path, "-hide_banner", "-nostdin", "-y", "-i", kopie.path)
            // no sound: silence from a source filter (the app's FFmpeg has no lavfi input device)
            if (!i.ton) args += listOf("-filter_complex", "anullsrc=r=48000:cl=stereo[stille]")
            args += listOf("-map", "0:v:0", "-map", if (i.ton) "0:a:0" else "[stille]", "-shortest",
                "-vf", filter(i, breitbild), "-target", "pal-dvd", "-aspect", if (breitbild) "16:9" else "4:3",
                "-b:v", "${kbit}k", "-maxrate", "9000k", "-bufsize", "1835k", "-g", "12",
                "-c:a", "ac3", "-b:a", "${AUDIO_KBIT}k", "-ar", "48000", "-ac", "2")
            if (i.pal50i) args += listOf("-flags", "+ilme+ildct", "-top", if (i.halbbilder == "tt") "1" else "0")
            args += listOf("-progress", "pipe:1", "-nostats", "-loglevel", "error", ziel.path)
            val pr = ProcessBuilder(args).start()
            val fehler = StringBuilder()
            val leser = Thread { pr.errorStream.bufferedReader().forEachLine { fehler.appendLine(it) } }.apply { start() }
            try {
                pr.inputStream.bufferedReader().forEachLine { z ->
                    if (abbruch.get()) { pr.destroy(); throw Abgebrochen() }
                    if (z.startsWith("out_time_us=")) z.substringAfter('=').toLongOrNull()?.let { fortschritt(it / 1e6) }
                }
                if (pr.waitFor() != 0) android.util.Log.w("LiBurn", "ffmpeg: $fehler")
                if (pr.exitValue() != 0) throw java.io.IOException(tr("Umwandeln ging nicht: {grund}", "grund" to fehler.toString().trim().lines().lastOrNull().orEmpty()))
            } finally {
                pr.destroy(); leser.join(1000)
            }
        } finally {
            kopie.delete()
        }
    }

    /** The chapter number (1…) where each clip starts – with the 5-minute chapters in between. */
    fun clipKapitel(dauern: List<Double>, fuenfMin: Boolean): List<Int> {
        var n = 1
        return dauern.map { d ->
            val hier = n
            n += 1 + if (fuenfMin) { var k = 0; var t = 300.0; while (t < d - 30) { k++; t += 300.0 }; k } else 0
            hier
        }
    }

    /** One menu button: where (720×576 picture) and where it leads (0 = the whole title, else that chapter). */
    data class Knopf(val x0: Int, val y0: Int, val x1: Int, val y1: Int, val kapitel: Int)

    /**
     * The menu (card point 3): drawn by LiBurn itself – the title picture (a still of the first clip), the title and date,
     * „Alles abspielen“ and up to 10 chapters (clip name, time); then FFmpeg makes a short still video of it and spumux puts
     * the button highlights over it. Returns the menu VOB and its buttons.
     */
    fun menueBauen(c: Context, ordner: File, titel: String, datum: String, clips: List<Clip>, kapitel: List<Int>, breitbild: Boolean,
                   art: Menue): Pair<File, List<Knopf>> {
        val dunkel = art == Menue.DUNKEL
        val bw = if (breitbild) 1024 else 768
        val bild = android.graphics.Bitmap.createBitmap(bw, 576, android.graphics.Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(bild)
        cv.drawColor(if (dunkel) 0xFF101012.toInt() else 0xFFF2F2F7.toInt())
        // the title picture: a still a little into the first clip, filling the picture, softened behind the text
        runCatching {
            val r = android.media.MediaMetadataRetriever()
            try {
                r.setDataSource(c, clips.first().uri)
                val ms = ((clips.first().info?.sekunden ?: 10.0) * 0.1 * 1_000_000).toLong()
                r.getFrameAtTime(ms, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } finally { r.release() }
        }.getOrNull()?.let { f ->
            val s = maxOf(bw / f.width.toFloat(), 576f / f.height)
            val w = f.width * s; val h = f.height * s
            cv.drawBitmap(f, null, android.graphics.RectF((bw - w) / 2, (576 - h) / 2, (bw + w) / 2, (576 + h) / 2),
                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            cv.drawColor(if (dunkel) 0xB3000000.toInt() else 0xB3FFFFFF.toInt())
        }
        val schrift = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD)
        val text = if (dunkel) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        val grau = if (dunkel) 0xB3EBEBF5.toInt() else 0x993C3C43.toInt()
        val rand = (bw * 0.1f)                                   // TV overscan: keep 10 % free
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.color = text; p.typeface = schrift; p.textSize = 46f
        cv.drawText(titel.ifBlank { tr("Video-DVD") }, rand, 110f, p)
        p.typeface = android.graphics.Typeface.SANS_SERIF; p.textSize = 24f; p.color = grau
        // Michelle 18.11.: when the title is the date already, it is not said twice
        if (datum.isNotBlank() && datum != titel.trim()) cv.drawText(datum, rand, 148f, p)
        // buttons in the drawn picture's coordinates, then to 720 wide
        val knoepfe = mutableListOf<Knopf>()
        val eintraege = listOf(tr("Alles abspielen") to 0) + clips.take(10).mapIndexed { i, k ->
            "${i + 1}  ${k.name.substringBeforeLast('.').take(28)}  ${zeit(k.info?.sekunden ?: 0.0)}" to kapitel[i] }
        val spalten = if (eintraege.size > 6) 2 else 1
        val spaltenBreite = (bw - 2 * rand) / spalten
        val zeilenHoehe = 36
        eintraege.forEachIndexed { i, (t, kap) ->
            val sp = if (spalten == 2 && i > 0) (i - 1) % 2 else 0
            val zeile = if (i == 0) 0 else if (spalten == 2) 1 + (i - 1) / 2 else i
            val x = rand + sp * spaltenBreite
            val y = 200 + zeile * zeilenHoehe + (if (i > 0) 14 else 0)
            p.color = text; p.textSize = if (i == 0) 28f else 22f
            p.typeface = if (i == 0) schrift else android.graphics.Typeface.SANS_SERIF
            cv.drawText(t, x + 12, y + 26f, p)
            val sx = 720f / bw
            knoepfe += Knopf(((x) * sx).toInt() and 1.inv(), (y.toInt()) and 1.inv(), ((x + spaltenBreite - 16) * sx).toInt() and 1.inv(),
                (y + 34).toInt() and 1.inv(), kap)
        }
        val png = File(ordner, "menue.png")
        val gestaucht = android.graphics.Bitmap.createScaledBitmap(bild, 720, 576, true)
        png.outputStream().use { gestaucht.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        // the highlight pictures: only the buttons' frames, transparent elsewhere, few exact colours (no smoothing)
        fun rahmen(datei: String, farbe: Int) {
            val b = android.graphics.Bitmap.createBitmap(720, 576, android.graphics.Bitmap.Config.ARGB_8888)
            val q = android.graphics.Canvas(b)
            val f = android.graphics.Paint().apply { color = farbe; isAntiAlias = false; style = android.graphics.Paint.Style.STROKE; strokeWidth = 4f }
            for (k in knoepfe) q.drawRect(k.x0 + 2f, k.y0 + 2f, k.x1 - 2f, k.y1 - 2f, f)
            File(ordner, datei).outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        rahmen("markiert.png", if (dunkel) 0xFF0A84FF.toInt() else 0xFF007AFF.toInt())
        rahmen("gewaehlt.png", if (dunkel) 0xFF30D158.toInt() else 0xFF34C759.toInt())
        // a 1-second still video with silence; dvdauthor holds its last picture (pause="inf")
        val mpg = File(ordner, "menue.mpg")
        lauf(listOf(programm(c, "ffmpeg").path, "-hide_banner", "-nostdin", "-y", "-loop", "1", "-framerate", "25", "-i", png.path,
            "-filter_complex", "anullsrc=r=48000:cl=stereo[stille]", "-map", "0:v", "-map", "[stille]", "-t", "1", "-vf", "scale=720:576,setsar=${if (breitbild) "64/45" else "16/15"}",
            "-target", "pal-dvd", "-aspect", if (breitbild) "16:9" else "4:3", "-b:v", "6000k", "-c:a", "ac3", "-b:a", "192k",
            "-loglevel", "error", mpg.path), tr("Menü ging nicht: {grund}"))
        val xml = File(ordner, "menue.xml")
        xml.writeText(buildString {
            append("<subpictures format=\"PAL\"><stream><spu force=\"yes\" start=\"00:00:00.00\" ")
            append("highlight=\"${File(ordner, "markiert.png").path}\" select=\"${File(ordner, "gewaehlt.png").path}\">\n")
            knoepfe.forEachIndexed { i, k ->
                val hoch = if (i > 0) "b${i}" else "b${knoepfe.size}"
                val runter = if (i < knoepfe.size - 1) "b${i + 2}" else "b1"
                append("<button name=\"b${i + 1}\" x0=\"${k.x0}\" y0=\"${k.y0}\" x1=\"${k.x1}\" y1=\"${k.y1}\" up=\"$hoch\" down=\"$runter\"/>\n")
            }
            append("</spu></stream></subpictures>\n")
        })
        val mitKnoepfen = File(ordner, "menue-knoepfe.mpg")
        val pr = ProcessBuilder(programm(c, "spumux").path, "-s", "0", xml.path).redirectInput(mpg).redirectOutput(mitKnoepfen)
            .redirectError(ProcessBuilder.Redirect.PIPE).apply { environment()["VIDEO_FORMAT"] = "PAL" }.start()
        val fehler = pr.errorStream.bufferedReader().readText()
        if (pr.waitFor() != 0 || mitKnoepfen.length() == 0L) android.util.Log.w("LiBurn", "spumux: $fehler")
        if (pr.exitValue() != 0 || mitKnoepfen.length() == 0L)
            throw java.io.IOException(tr("Menü ging nicht: {grund}", "grund" to fehler.trim().lines().lastOrNull().orEmpty()))
        return mitKnoepfen to knoepfe
    }

    private fun zeit(s: Double) = "%d:%02d".format((s / 60).toInt(), (s % 60).toInt())

    private fun lauf(args: List<String>, fehlerText: String) {
        val pr = ProcessBuilder(args).redirectErrorStream(true).start()
        val text = pr.inputStream.bufferedReader().readText()
        if (pr.waitFor() != 0) android.util.Log.w("LiBurn", "${args.firstOrNull()?.substringAfterLast('/')}: $text")
        if (pr.exitValue() != 0) throw java.io.IOException(tr(fehlerText, "grund" to text.trim().lines().lastOrNull().orEmpty()))
    }

    /** dvdauthor's control file: chapters at each clip and every 5 minutes if wanted; with a menu (it comes first, its
     *  buttons jump to the whole title or a chapter, the title's end goes back to it) or without (the title plays at once). */
    fun steuerdatei(ziel: File, vobs: List<Pair<File, Double>>, breitbild: Boolean, fuenfMin: Boolean,
                    menue: Pair<File, List<Knopf>>? = null): String {
        fun zeit(s: Double) = "%d:%02d:%02d".format((s / 3600).toInt(), (s / 60 % 60).toInt(), (s % 60).toInt())
        val sb = StringBuilder()
        val ws = if (breitbild) " widescreen=\"nopanscan\"" else ""
        sb.append("<dvdauthor dest=\"${ziel.path}\">\n")
        // Michelle 18.11.: jumping to a chapter is not allowed from the VMGM – the menu is the title set's own (VTSM), the
        // disc's start jumps there, its buttons to the title or a chapter, the title's end calls it again
        if (menue == null) sb.append(" <vmgm><fpc>jump title 1;</fpc></vmgm>\n <titleset>\n")
        else {
            sb.append(" <vmgm><fpc>jump titleset 1 menu;</fpc></vmgm>\n <titleset>\n")
            sb.append("  <menus>\n   <video format=\"pal\" aspect=\"${if (breitbild) "16:9" else "4:3"}\"$ws/>\n")
            sb.append("   <pgc entry=\"root\">\n    <vob file=\"${menue.first.path}\" pause=\"inf\"/>\n")
            menue.second.forEachIndexed { i, k ->
                sb.append("    <button name=\"b${i + 1}\">jump title 1${if (k.kapitel > 1) " chapter ${k.kapitel}" else ""};</button>\n")
            }
            sb.append("   </pgc>\n  </menus>\n")
        }
        sb.append("  <titles>\n")
        sb.append("   <video format=\"pal\" aspect=\"${if (breitbild) "16:9" else "4:3"}\"$ws/>\n")
        sb.append("   <audio format=\"ac3\" lang=\"de\"/>\n   <pgc>\n")
        for ((f, dauer) in vobs) {
            val kap = mutableListOf(0.0)
            if (fuenfMin) { var t = 300.0; while (t < dauer - 30) { kap += t; t += 300.0 } }
            sb.append("    <vob file=\"${f.path}\" chapters=\"${kap.joinToString(",") { zeit(it) }}\"/>\n")
        }
        sb.append(if (menue != null) "    <post>call menu;</post>\n" else "    <post>exit;</post>\n")
        sb.append("   </pgc>\n  </titles>\n </titleset>\n</dvdauthor>\n")
        return sb.toString()
    }

    fun autorisieren(c: Context, steuer: File) {
        val pr = ProcessBuilder(programm(c, "dvdauthor").path, "-x", steuer.path).redirectErrorStream(true)
            .apply { environment()["VIDEO_FORMAT"] = "PAL" }.start()
        val text = pr.inputStream.bufferedReader().readText()
        if (pr.waitFor() != 0) android.util.Log.w("LiBurn", "dvdauthor: $text")
        if (pr.exitValue() != 0) throw java.io.IOException(tr("DVD-Struktur ging nicht: {grund}", "grund" to text.trim().lines().lastOrNull().orEmpty()))
    }

    /** VIDEO_TS (and an empty AUDIO_TS) in the DVD's order: the video manager (IFO, VOB, BUP), then each title set. */
    fun baum(dvd: File): Ordner {
        val vts = File(dvd, "VIDEO_TS")
        fun rang(n: String): String {
            val gruppe = if (n.startsWith("VIDEO_TS")) "00" else n.substring(4, 6)
            val art = when { n.endsWith(".IFO") -> "0"; n.endsWith(".BUP") -> "9"; else -> "5" + n.substring(7, 8) }
            return gruppe + art
        }
        val t = System.currentTimeMillis()
        val dateien = (vts.listFiles() ?: emptyArray()).map { it.name }.sortedBy(::rang)
            .map { n -> val f = File(vts, n); Datei(n, f.length(), t, { f.inputStream() }) as io.github.veritasx1.liburn.kern.Eintrag }
        return Ordner("", t, mutableListOf(Ordner("VIDEO_TS", t, dateien.toMutableList()), Ordner("AUDIO_TS", t)))
    }
}
