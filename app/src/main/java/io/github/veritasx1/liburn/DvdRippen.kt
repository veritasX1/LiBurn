package io.github.veritasx1.liburn

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import io.github.veritasx1.liburn.kern.Abgebrochen
import io.github.veritasx1.liburn.kern.DvdTitel
import io.github.veritasx1.liburn.kern.Mmc
import io.github.veritasx1.liburn.kern.ScsiFehler
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Card d54b6123 (B7, Olaf: „ich will aber auch die dvds, die ich zuvor mit dem camcorder gebrannt habe rippen können“): a
 * title of the own video DVD onto the phone. The disc's sectors go straight into FFmpeg (no copy of the DVD first):
 * - verlustfrei: the MPEG-2 and its sound as they are, in MKV, with the chapters – fast;
 * - handytauglich: MP4 with H.264 (the phone's own encoder) and AAC, fields woven together, the shape kept, chapters.
 * Scratched places are skipped and said (where in the film), never the whole run stopped. A protected disc is not read.
 */
enum class RippFormat { VERLUSTFREI, HANDY }

class RippErgebnis(val uri: Uri, val fehlstellen: List<Double>)

object DvdRippen {
    /** Nothing of the title could be read. */
    class Unlesbar : Exception()

    /** One title → Filme/LiBurn/<DVD name>/<date> Titel n.(mkv|mp4). [fortschritt] gets 0…1. */
    fun rippen(c: Context, mmc: Mmc, t: DvdTitel, dvdName: String, format: RippFormat, abbruch: AtomicBoolean, fortschritt: (Float) -> Unit): RippErgebnis {
        val ordner = File(c.externalCacheDir ?: c.cacheDir, "rippen").apply { mkdirs() }
        val endung = if (format == RippFormat.VERLUSTFREI) "mkv" else "mp4"
        val tmp = File(ordner, "titel.$endung").apply { delete() }
        val meta = File(ordner, "kapitel.txt")
        meta.writeText(buildString {
            append(";FFMETADATA1\n")
            val starts = t.kapitel.ifEmpty { listOf(0.0) }
            starts.forEachIndexed { i, s ->
                val ende = starts.getOrNull(i + 1) ?: t.sekunden.takeIf { it > s } ?: (s + 1)
                append("[CHAPTER]\nTIMEBASE=1/1000\nSTART=${(s * 1000).toLong()}\nEND=${(ende * 1000).toLong()}\ntitle=${tr("Kapitel {n}", "n" to (i + 1))}\n")
            }
        })
        val args = mutableListOf(VideoDvd.programm(c, "ffmpeg").path, "-hide_banner", "-y", "-fflags", "+genpts",
            "-probesize", "20M", "-analyzeduration", "20M", "-f", t.format, "-i", "pipe:0", "-f", "ffmetadata", "-i", meta.path,
            "-map", "0:v:0", "-map", "0:a?", "-map_chapters", "1")
        // AVCHD: the camera's date subtitles (PGS) stay in the MKV (MP4 cannot hold them)
        if (format == RippFormat.VERLUSTFREI && t.format == "mpegts") args += listOf("-map", "0:s?")
        args += if (format == RippFormat.VERLUSTFREI) listOf("-c", "copy", "-f", "matroska")
        else listOf("-vf", "bwdif=mode=send_frame:deint=interlaced", "-c:v", "h264_mediacodec", "-b:v", "6M",
            "-c:a", "aac", "-b:a", "192k", "-ac", "2", "-movflags", "+faststart", "-f", "mp4")
        args += listOf("-loglevel", "error", tmp.path)
        android.util.Log.i("LiBurn", "Rippen Titel ${t.nummer} (${t.sektoren} Sektoren) als $format")
        val pr = ProcessBuilder(args).start()
        val fehler = StringBuilder()
        val leser = Thread { pr.errorStream.bufferedReader().forEachLine { fehler.appendLine(it) } }.apply { start() }
        val fehlstellen = mutableListOf<Double>()
        try {
            var gelesen = 0L
            pr.outputStream.buffered(1 shl 20).use { aus ->
                // Michelle 18.11.: damaged stretches skipped, the good blocks behind them searched back (kern Retter)
                var vorher = 0L
                fun zeitBei(index: Long) = if (t.sekunden > 0) t.sekunden * index / t.sektoren else -1.0
                val retter = io.github.veritasx1.liburn.kern.Retter(mmc, abbruch)
                for ((start, n) in t.bereiche) {
                    val basis = vorher
                    retter.lesen(start, n, { d -> runCatching { aus.write(d) }.onFailure { if (abbruch.get()) throw Abgebrochen(); throw it }; gelesen += d.size / 2048 },
                        { von, anzahl ->
                            fehlstellen += zeitBei(basis + von)
                            android.util.Log.w("LiBurn", "Lesefehler Titel ${t.nummer}: Sektor ${start + von}, $anzahl Sektoren fehlen")
                        }) { f -> fortschritt((basis + f).toFloat() / t.sektoren) }
                    vorher += n
                }
            }
            if (gelesen == 0L) throw Unlesbar()
            val code = pr.waitFor()
            if (code != 0 || tmp.length() == 0L) {
                android.util.Log.w("LiBurn", "ffmpeg Rippen: $fehler")
                throw java.io.IOException(tr("Umwandeln ging nicht: {grund}", "grund" to fehler.toString().trim().lines().lastOrNull().orEmpty()))
            }
        } finally {
            pr.destroy(); leser.join(1000)
        }
        // into the phone's films: Filme/LiBurn/<DVD name>/
        val datum = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date(t.datum.takeIf { it > 631_152_000_000L } ?: System.currentTimeMillis()))
        val sauber = { s: String -> s.replace(Regex("""[\\/:*?"<>|]+"""), "_").trim().take(60) }
        val werte = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$datum ${sauber(t.name.substringBeforeLast('.').ifBlank { tr("Titel {n}", "n" to t.nummer) })}.$endung")
            put(MediaStore.Video.Media.MIME_TYPE, if (endung == "mkv") "video/x-matroska" else "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/LiBurn/" + sauber(dvdName.ifBlank { "DVD" }))
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = c.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, werte) ?: throw java.io.IOException(tr("Die Datei lässt sich nicht anlegen."))
        try {
            c.contentResolver.openOutputStream(uri)?.use { o -> tmp.inputStream().use { it.copyTo(o, 1 shl 20) } }
            c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            c.contentResolver.delete(uri, null, null); throw e
        } finally {
            tmp.delete(); meta.delete()
        }
        return RippErgebnis(uri, fehlstellen)
    }

    /** A still for the list: the first picture of the title's first sectors (a few MB are enough). */
    fun vorschau(c: Context, mmc: Mmc, t: DvdTitel): android.graphics.Bitmap? = runCatching {
        val ziel = File(c.externalCacheDir ?: c.cacheDir, "vorschau-${t.nummer}.png").apply { delete() }
        val pr = ProcessBuilder(VideoDvd.programm(c, "ffmpeg").path, "-hide_banner", "-y", "-f", t.format, "-i", "pipe:0",
            "-frames:v", "1", "-vf", "scale=320:-2", "-loglevel", "error", ziel.path).start()
        runCatching {
            pr.outputStream.use { aus ->
                var rest = 2048L                                      // 4 MB
                for ((start, n) in t.bereiche) {
                    var s = 0L
                    while (s < n && rest > 0) {
                        val k = minOf(32L, n - s, rest).toInt()
                        aus.write(mmc.lesen(start + s, k)); s += k; rest -= k
                    }
                    if (rest <= 0) break
                }
            }
        }
        pr.waitFor()
        android.graphics.BitmapFactory.decodeFile(ziel.path).also { ziel.delete() }
    }.getOrNull()
}
