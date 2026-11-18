package io.github.veritasx1.liburn

import android.content.Context
import io.github.veritasx1.liburn.kern.Abgebrochen
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Card 989fc8a1 (B8, Olaf: „kann ich eigentlich meine clips, die ich mit dem handy aufnehme als avchd disc brennen?“ –
 * „ja, avchd möglichkeit jetzt bauen“): phone clips as an AVCHD disc on a DVD – full HD, plays in Blu-ray players and on
 * computers, not in DVD players. Every clip is turned into H.264 + AC-3 (the phone's own encoder), then tsMuxeR builds
 * BDMV (index, movie object, playlist, clip infos with their entry points, m2ts) and writes it as an ISO with UDF 2.50.
 * Each clip is a chapter.
 */
enum class DiscArt { VIDEO_DVD, AVCHD }

/** The picture on the disc. The phone's encoder makes progressive pictures only: 1080 at 25 frames (Full HD – most
 *  Blu-ray players play it) or 720 at 50 frames (exactly to the AVCHD standard, smooth movement). */
enum class HdFormat(val breite: Int, val hoehe: Int, val fps: Int, val videoKbit: Int) {
    FULL_HD(1920, 1080, 25, 13_000), HD_720(1280, 720, 50, 10_000)
}

object AvchdDisc {
    const val AUDIO_KBIT = 256
    /** What a DVD holds for the streams, with ~6 % for BDMV, the m2ts packets and UDF. */
    fun nutzbar(bloecke: Long) = (bloecke * 2048 * 0.94).toLong()
    fun minuten(f: HdFormat, bytes: Long) = bytes * 8 / ((f.videoKbit + AUDIO_KBIT) * 1000.0) / 60

    /** Upright, fitted into the frame with black bars (portrait clips too), square pixels, the frame rate, 4:2:0. */
    fun filter(i: ClipInfo, f: HdFormat): String =
        (if (i.halbbilder != null) "bwdif=mode=send_frame," else "") +
            "scale=iw*sar:ih,setsar=1,scale=${f.breite}:${f.hoehe}:force_original_aspect_ratio=decrease," +
            "pad=${f.breite}:${f.hoehe}:(ow-iw)/2:(oh-ih)/2:black,setsar=1,fps=${f.fps},format=yuv420p"

    /** One clip → MKV with H.264 (High, GOP ≤ 1 s as AVCHD wants) and AC-3 2.0 48 kHz. [fortschritt] gets seconds done. */
    fun umwandeln(c: Context, clip: Clip, ziel: File, f: HdFormat, abbruch: AtomicBoolean, ordner: File, fortschritt: (Double) -> Unit) {
        val kopie = VideoDvd.kopie(c, clip.uri, ordner, abbruch)
        try {
            val i = runCatching { VideoDvd.genau(c, kopie) }.getOrElse { clip.info ?: throw it }
            android.util.Log.i("LiBurn", "AVCHD ${clip.name}: $i → $f")
            val args = mutableListOf(VideoDvd.programm(c, "ffmpeg").path, "-hide_banner", "-nostdin", "-y", "-i", kopie.path)
            if (!i.ton) args += listOf("-filter_complex", "anullsrc=r=48000:cl=stereo[stille]")
            args += listOf("-map", "0:v:0", "-map", if (i.ton) "0:a:0" else "[stille]", "-shortest",
                "-vf", filter(i, f), "-c:v", "h264_mediacodec", "-b:v", "${f.videoKbit}k", "-g", "${f.fps}", "-profile:v", "high",
                "-c:a", "ac3", "-b:a", "${AUDIO_KBIT}k", "-ar", "48000", "-ac", "2",
                "-map_metadata", "-1", "-f", "matroska", "-progress", "pipe:1", "-nostats", "-loglevel", "error", ziel.path)
            lauf(args, abbruch, fortschritt)
        } finally {
            kopie.delete()
        }
    }

    private fun lauf(args: List<String>, abbruch: AtomicBoolean, fortschritt: (Double) -> Unit = {}) {
        val pr = ProcessBuilder(args).start()
        val fehler = StringBuilder()
        val leser = Thread { pr.errorStream.bufferedReader().forEachLine { fehler.appendLine(it) } }.apply { start() }
        try {
            pr.inputStream.bufferedReader().forEachLine { z ->
                if (abbruch.get()) { pr.destroy(); throw Abgebrochen() }
                if (z.startsWith("out_time_us=")) z.substringAfter('=').toLongOrNull()?.let { fortschritt(it / 1e6) }
                else if (z.isNotBlank() && !z.contains('=')) fehler.appendLine(z)   // tsMuxeR writes to stdout
            }
            val code = pr.waitFor()
            if (code != 0) {
                android.util.Log.w("LiBurn", "${File(args[0]).name}: $fehler")
                throw java.io.IOException(tr("Umwandeln ging nicht: {grund}", "grund" to fehler.toString().trim().lines().lastOrNull { it.isNotBlank() }.orEmpty()))
            }
        } finally {
            pr.destroy(); leser.join(1000)
        }
    }

    fun zeit(s: Double): String {
        val ms = (s * 1000).toLong()
        return "%02d:%02d:%02d.%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
    }

    /** tsMuxeR's control file: AVCHD, the clips joined into one playlist, a chapter where each clip starts, the label. */
    fun steuerdatei(teile: List<Pair<File, Double>>, f: HdFormat, name: String): String {
        val starts = teile.runningFold(0.0) { a, t -> a + t.second }.dropLast(1)
        val dateien = teile.joinToString("+") { "\"${it.first.path}\"" }
        val label = name.replace(Regex("""[^A-Za-z0-9 _.-]"""), "_").trim().take(32).ifBlank { "AVCHD" }
        return buildString {
            append("MUXOPT --no-pcr-on-video-pid --new-audio-pes --avchd --vbr --vbv-len=500 ")
            append("--custom-chapters=${starts.joinToString(";") { zeit(it) }} --label=\"$label\"\n")
            append("V_MPEG4/ISO/AVC, $dateien, fps=${f.fps}, insertSEI, contSPS, track=1\n")
            append("A_AC3, $dateien, track=2\n")
        }
    }

    /** Runs tsMuxeR: the control file → an ISO (UDF 2.50) with the AVCHD structure. */
    fun iso(c: Context, steuer: File, iso: File, abbruch: AtomicBoolean) {
        iso.delete()
        lauf(listOf(VideoDvd.programm(c, "tsmuxer").path, steuer.path, iso.path), abbruch)
        if (!iso.exists() || iso.length() < 1_000_000) throw java.io.IOException(tr("Die HD-Disc ließ sich nicht zusammenstellen."))
    }
}
