package io.github.veritasx1.liburn

import io.github.veritasx1.liburn.kern.Abgebrochen
import io.github.veritasx1.liburn.kern.AudioSpur
import io.github.veritasx1.liburn.kern.CdText
import io.github.veritasx1.liburn.kern.Mmc
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Olaf 18.11.: „es ist mir erstmal wichtig, dass ich die sachen ggf. sichern kann oder auch selber neu brennen kann“ –
 * a whole disc as a file (data/video: ISO; audio CD: BIN + CUE with its CD-Text), and a copy onto a new blank with the one
 * drive (read into the phone, blank in, burn). Unreadable places are skipped – zeros keep the image's layout – and counted.
 * Protected discs are not read (card B7).
 */
object Sichern {
    /** Sectors 0 … [bloecke] of a data disc into [aus]; returns the sectors that could not be read (zeros instead). */
    fun daten(mmc: Mmc, bloecke: Long, aus: OutputStream, abbruch: AtomicBoolean, fortschritt: (Long, Long) -> Unit,
              auslauf: Long = 0): Long {
        var fehler = 0L
        // zeros for what is unreadable: every file keeps its place in the image; the CD run-out is never readable
        io.github.veritasx1.liburn.kern.Retter(mmc, abbruch).lesen(0, bloecke, { aus.write(it) }, { ab, n ->
            fehler += io.github.veritasx1.liburn.kern.Volumen.zaehlen(ab, n, bloecke, auslauf)
            repeat(n.toInt()) { aus.write(NULL) }
        }) { fortschritt(it, bloecke) }
        return fehler
    }

    private val NULL = ByteArray(2048)

    /** An audio CD: all audio from block 0 to the lead-out into [aus] (2352 bytes a block, as on the disc); returns the
     *  blocks that could not be read (silence instead). */
    fun audio(mmc: Mmc, ende: Long, aus: OutputStream, abbruch: AtomicBoolean, fortschritt: (Long, Long) -> Unit): Long {
        var fehler = 0L
        var s = 0L
        while (s < ende) {
            if (abbruch.get()) throw Abgebrochen()
            val k = minOf(27L, ende - s).toInt()
            aus.write(mmc.audioLesen(s, k) { fehler++ })
            s += k
            fortschritt(s, ende)
        }
        return fehler
    }

    fun msf(lba: Long) = "%02d:%02d:%02d".format(lba / 4500, lba / 75 % 60, lba % 75)

    /** The CUE sheet of a BIN (audio CD): CD-Text title/performer, each track's start. */
    fun cue(bin: String, album: String, interpret: String, spuren: List<Triple<Long, String, String>>): String = buildString {
        fun q(s: String) = s.replace('"', '\'')
        if (interpret.isNotBlank()) append("PERFORMER \"${q(interpret)}\"\n")
        if (album.isNotBlank()) append("TITLE \"${q(album)}\"\n")
        append("FILE \"${q(bin)}\" BINARY\n")
        spuren.forEachIndexed { i, (start, titel, wer) ->
            append("  TRACK %02d AUDIO\n".format(i + 1))
            if (titel.isNotBlank()) append("    TITLE \"${q(titel)}\"\n")
            if (wer.isNotBlank()) append("    PERFORMER \"${q(wer)}\"\n")
            append("    INDEX 01 ${msf(start)}\n")
        }
    }

    /** A CUE sheet read back: tracks' starts (blocks), CD-Text. */
    class Cue(val album: String, val interpret: String, val spuren: List<Triple<Long, String, String>>)

    fun cueLesen(text: String): Cue {
        var album = ""; var interpret = ""
        val spuren = mutableListOf<Triple<Long, String, String>>()
        var titel = ""; var wer = ""; var inSpur = false
        fun wert(z: String) = z.substringAfter(' ').trim().trim('"')
        for (zeile in text.lines().map { it.trim() }) {
            when {
                zeile.startsWith("TRACK ") -> { inSpur = true; titel = ""; wer = "" }
                zeile.startsWith("TITLE ") -> if (inSpur) titel = wert(zeile) else album = wert(zeile)
                zeile.startsWith("PERFORMER ") -> if (inSpur) wer = wert(zeile) else interpret = wert(zeile)
                zeile.startsWith("INDEX 01 ") -> {
                    val (m, s, f) = zeile.removePrefix("INDEX 01 ").trim().split(':').map { it.toLong() }
                    spuren += Triple((m * 60 + s) * 75 + f, titel, wer)
                }
            }
        }
        // a TITLE after INDEX belongs to the same track
        return Cue(album, interpret, spuren)
    }

    /** Tracks for the burner from the starts and the audio's length (the gaps stay inside the tracks, as read). */
    fun spuren(c: Cue, gesamtBloecke: Long): List<AudioSpur> = c.spuren.mapIndexed { i, (start, titel, wer) ->
        val ende = c.spuren.getOrNull(i + 1)?.first ?: gesamtBloecke
        AudioSpur(titel, wer, ende - start, if (i == 0) 150 else 0)
    }

    fun cdText(c: Cue) = if (c.album.isBlank() && c.spuren.all { it.second.isBlank() }) null
        else CdText(c.album, c.interpret, c.spuren.map { it.second }, c.spuren.map { it.third.ifBlank { c.interpret } })
}
