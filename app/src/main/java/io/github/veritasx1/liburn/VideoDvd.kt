package io.github.veritasx1.liburn

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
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

/** Quality steps: video kbit/s (with 192 kbit/s AC-3 sound). „Passend“ chooses the highest that fits. */
enum class Qualitaet(val kbit: Int?) { PASSEND(null), BESTE(8000), STANDARD(5000), LANG(3000) }

class VideoProjekt {
    val clips = mutableStateListOf<Clip>()
    var titel by mutableStateOf("")
    var qualitaet by mutableStateOf(Qualitaet.PASSEND)
    var kapitelFuenfMin by mutableStateOf(false)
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

    /** A content URI as a path the native program can open: the app's open descriptor seen from outside
     *  (/proc/<pid>/fd/<n>, the same user may read it). Keep the returned descriptor open while the program runs. */
    fun pfad(c: Context, uri: Uri): Pair<String, ParcelFileDescriptor> {
        val fd = c.contentResolver.openFileDescriptor(uri, "r") ?: throw java.io.IOException(tr("Das Video lässt sich nicht öffnen."))
        return "/proc/${Process.myPid()}/fd/${fd.fd}" to fd
    }

    /** `ffmpeg -i` without output: FFmpeg prints what it found (and ends with an error that there is no output). */
    fun pruefen(c: Context, uri: Uri): ClipInfo {
        val (p, fd) = pfad(c, uri)
        fd.use {
            val pr = ProcessBuilder(programm(c, "ffmpeg").path, "-hide_banner", "-nostdin", "-i", p).redirectErrorStream(true).start()
            val text = pr.inputStream.bufferedReader().readText()
            pr.waitFor()
            return lesen(text)
        }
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
                "scale=720:576:interl=1,setsar=$sar,setfield=${i.halbbilder}"
        else
            (if (i.halbbilder != null) "bwdif=mode=send_frame," else "") +
                "scale=iw*sar:ih,setsar=1,scale=$w:576:force_original_aspect_ratio=decrease,pad=$w:576:(ow-iw)/2:(oh-ih)/2:black," +
                "scale=720:576,setsar=$sar,fps=25"
    }

    /** Converts one clip to a DVD MPEG program stream (with NAV packs: -target pal-dvd); [fortschritt] gets seconds done. */
    fun umwandeln(c: Context, clip: Clip, ziel: File, kbit: Int, breitbild: Boolean, abbruch: AtomicBoolean, fortschritt: (Double) -> Unit) {
        val i = clip.info ?: throw IllegalStateException("ungeprüft")
        val (p, fd) = pfad(c, clip.uri)
        fd.use {
            val args = mutableListOf(programm(c, "ffmpeg").path, "-hide_banner", "-nostdin", "-y", "-i", p)
            if (!i.ton) args += listOf("-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo")
            args += listOf("-map", "0:v:0", "-map", if (i.ton) "0:a:0" else "1:a:0", "-shortest",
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
                if (pr.waitFor() != 0) throw java.io.IOException(tr("Umwandeln ging nicht: {grund}", "grund" to fehler.toString().trim().lines().lastOrNull().orEmpty()))
            } finally {
                pr.destroy(); leser.join(1000)
            }
        }
    }

    /** dvdauthor's control file: no menu, the title plays at once; chapters at each clip and every 5 minutes if wanted. */
    fun steuerdatei(ziel: File, vobs: List<Pair<File, Double>>, breitbild: Boolean, fuenfMin: Boolean): String {
        fun zeit(s: Double) = "%d:%02d:%02d".format((s / 3600).toInt(), (s / 60 % 60).toInt(), (s % 60).toInt())
        val sb = StringBuilder()
        sb.append("<dvdauthor dest=\"${ziel.path}\">\n <vmgm><fpc>jump title 1;</fpc></vmgm>\n <titleset>\n  <titles>\n")
        sb.append("   <video format=\"pal\" aspect=\"${if (breitbild) "16:9" else "4:3"}\"${if (breitbild) " widescreen=\"nopanscan\"" else ""}/>\n")
        sb.append("   <audio format=\"ac3\" lang=\"de\"/>\n   <pgc>\n")
        for ((f, dauer) in vobs) {
            val kap = mutableListOf(0.0)
            if (fuenfMin) { var t = 300.0; while (t < dauer - 30) { kap += t; t += 300.0 } }
            sb.append("    <vob file=\"${f.path}\" chapters=\"${kap.joinToString(",") { zeit(it) }}\"/>\n")
        }
        sb.append("    <post>exit;</post>\n   </pgc>\n  </titles>\n </titleset>\n</dvdauthor>\n")
        return sb.toString()
    }

    fun autorisieren(c: Context, steuer: File) {
        val pr = ProcessBuilder(programm(c, "dvdauthor").path, "-x", steuer.path).redirectErrorStream(true)
            .apply { environment()["VIDEO_FORMAT"] = "PAL" }.start()
        val text = pr.inputStream.bufferedReader().readText()
        if (pr.waitFor() != 0) throw java.io.IOException(tr("DVD-Struktur ging nicht: {grund}", "grund" to text.trim().lines().lastOrNull().orEmpty()))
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
