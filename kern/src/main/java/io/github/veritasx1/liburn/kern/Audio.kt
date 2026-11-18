package io.github.veritasx1.liburn.kern

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Card 8be6bcca (B3): an audio CD in one go (session-at-once), like LiDio Ubuntu's (7a5f8454): cue sheet, CD-Text in the
 * lead-in, the pregap, the tracks with their pauses, the drive writes the lead-out by itself. One block = 1/75 s =
 * 588 stereo samples of 16 bits = 2352 bytes.
 */
class AudioSpur(val titel: String, val interpret: String, val bloecke: Long, val pauseVorher: Long = 150)

/** Hands out the PCM of track [spur] (44.1 kHz, 16 bit, stereo, little endian) – exactly [AudioSpur.bloecke] × 2352 bytes. */
fun interface PcmQuelle {
    fun schreiben(spur: Int, senke: (ByteArray) -> Unit)
}

object CueSheet {
    /** The cue sheet (MMC-6 §6.33): lead-in (with CD-Text from the host: data form 0x41), track 1's pregap from 00:00:00,
     *  every track's index 0 (pause) and 1, the lead-out. Times count from the program area's start as 00:00:00 = LBA −150. */
    fun bauen(spuren: List<AudioSpur>, mitCdText: Boolean): ByteArray {
        val e = mutableListOf<ByteArray>()
        fun eintrag(ctlAdr: Int, tno: Int, index: Int, form: Int, lba: Long) {
            val f = lba + 150
            e += byteArrayOf(ctlAdr.toByte(), tno.toByte(), index.toByte(), form.toByte(), 0,
                (f / 4500).toByte(), (f / 75 % 60).toByte(), (f % 75).toByte())
        }
        eintrag(0x01, 0, 0, if (mitCdText) 0x41 else 0x01, -150)
        var lba = 0L
        spuren.forEachIndexed { i, s ->
            val nr = i + 1
            if (i == 0) eintrag(0x01, nr, 0, 0x00, -150)
            else if (s.pauseVorher > 0) { eintrag(0x01, nr, 0, 0x00, lba); lba += s.pauseVorher }
            eintrag(0x01, nr, 1, 0x00, lba)
            lba += s.bloecke
        }
        eintrag(0x01, 0xAA, 1, 0x01, lba)
        return e.reduce { a, b -> a + b }
    }

    /** Blocks of the program area (pauses after track 1 and the tracks). */
    fun programm(spuren: List<AudioSpur>) = spuren.drop(1).sumOf { it.pauseVorher } + spuren.sumOf { it.bloecke }
}

class AudioBrennvorgang(private val mmc: Mmc, private val beobachter: Beobachter = object : Beobachter {},
                        private val abbruch: AtomicBoolean = AtomicBoolean(false)) {

    /** Burns the tracks closed (an audio CD is always closed – every player reads it). [cdText] null: without. */
    fun brennen(m: Medium, spuren: List<AudioSpur>, cdText: CdText?, pcm: PcmQuelle, tempoKBs: Int? = null) {
        beobachter.phase(Phase.VORBEREITEN)
        if (!m.istCd || m.zustand != Zustand.LEER) throw IllegalStateException("Für eine Audio-CD braucht es eine leere CD-R oder CD-RW")
        val gesamt = CueSheet.programm(spuren)
        if (m.freieBloecke in 1 until gesamt) throw IllegalStateException("Zu lang für die CD")
        mmc.tempoSetzen(tempoKBs)
        mmc.audioParameter()
        mmc.cueSheetSenden(CueSheet.bauen(spuren, cdText != null))

        beobachter.phase(Phase.BRENNEN)
        var fertig = 0L
        val alles = gesamt + 150
        // CD-Text: the whole lead-in, from its start (ATIP) to the pregap, 96 bytes a block
        if (cdText != null) {
            val start = mmc.discInfoRoh()?.let { leadInStart(it) } ?: -11634L
            var lba = start
            val n = (-150 - start).toInt()
            val daten = cdText.leadIn(n)
            while (lba < -150) {
                val k = minOf(LEADIN_BLOECKE.toLong(), -150 - lba).toInt()
                val von = ((lba - start) * 96).toInt()
                mmc.schreiben(lba, daten.copyOfRange(von, von + k * 96), 96)
                lba += k
                if (abbruch.get()) throw Abgebrochen()
            }
        }
        val schreiber = Bloecke(mmc, -150, abbruch) { fertig += it; beobachter.fortschritt(fertig, alles) }
        schreiber.stille(150)                                   // track 1's pregap
        spuren.forEachIndexed { i, s ->
            if (i > 0) schreiber.stille(s.pauseVorher)
            var geschrieben = 0L
            val soll = s.bloecke * 2352
            pcm.schreiben(i) { d ->
                val rest = soll - geschrieben
                if (rest <= 0) return@schreiben
                val teil = if (d.size > rest) d.copyOf(rest.toInt()) else d
                schreiber.dazu(teil); geschrieben += teil.size
            }
            // a source that ends early is filled with silence – the cue sheet fixed the length
            if (geschrieben < soll) schreiber.dazu(ByteArray((soll - geschrieben).toInt()))
        }
        schreiber.ende()
        beobachter.phase(Phase.ABSCHLIESSEN)
        mmc.synchronisieren()                                   // SAO: the drive writes the lead-out
        beobachter.phase(Phase.FERTIG)
    }

    /** Collects audio into whole WRITE(10)s of 2352-byte blocks. */
    private class Bloecke(val mmc: Mmc, var lba: Long, val abbruch: AtomicBoolean, val gemeldet: (Long) -> Unit) {
        private val puffer = ByteArray(AUDIO_BLOECKE * 2352)
        private var n = 0
        fun dazu(d: ByteArray) {
            var pos = 0
            while (pos < d.size) {
                val k = minOf(puffer.size - n, d.size - pos)
                d.copyInto(puffer, n, pos, pos + k); n += k; pos += k
                if (n == puffer.size) leeren()
            }
        }
        fun stille(bloecke: Long) { var r = bloecke * 2352; while (r > 0) { val k = minOf(r, 65536L).toInt(); dazu(ByteArray(k)); r -= k } }
        fun leeren() {
            if (n == 0) return
            if (abbruch.get()) throw Abgebrochen()
            if (n % 2352 != 0) { puffer.fill(0, n, n + 2352 - n % 2352); n += 2352 - n % 2352 }
            mmc.schreiben(lba, if (n == puffer.size) puffer else puffer.copyOf(n), 2352)
            val b = n / 2352
            lba += b; n = 0
            gemeldet(b.toLong())
        }
        fun ende() = leeren()
    }

    /** Reads the CD-Text back and compares the titles (LiDio's check: the CD-Text really arrived). */
    fun cdTextPruefen(erwartet: CdText): Boolean {
        beobachter.phase(Phase.PRUEFEN)
        val gelesen = mmc.cdTextLesen() ?: return false
        val titel = gelesen[0x80] ?: return false
        val ok = erwartet.titel.withIndex().all { (i, t) -> titel[i + 1] == String(CdText.latin1(t), Charsets.ISO_8859_1) }
        beobachter.phase(Phase.FERTIG)
        return ok
    }

    companion object {
        /** 27 audio blocks = 63 504 bytes – under 64 KiB per WRITE(10). */
        const val AUDIO_BLOECKE = 27
        const val LEADIN_BLOECKE = 600

        /** READ DISC INFORMATION bytes 16–19: the last possible lead-in start (ATIP) as MSF, as an LBA (negative). */
        fun leadInStart(d: ByteArray): Long? {
            if (d.size < 20) return null
            val mm = d[17].toInt() and 0xFF; val ss = d[18].toInt() and 0xFF; val ff = d[19].toInt() and 0xFF
            if (mm == 0xFF || mm == 0 && ss == 0 && ff == 0) return null
            val f = (mm * 60L + ss) * 75 + ff
            return if (mm >= 90) f - 450_150 else f - 150
        }
    }
}

/** Card 8be6bcca: sources at 48 kHz (or anything else) to the CD's 44.1 kHz – windowed sinc, good enough not to be heard,
 *  stateful so a track can come in pieces. Mono becomes stereo. */
class Resampler(private val vonHz: Int, private val kanaele: Int) {
    private val faktor = vonHz / 44_100.0
    private val breite = 16
    private val links = ArrayDeque<Float>(); private val rechts = ArrayDeque<Float>()
    private var pos = 0.0          // position in the input of the next output sample, relative to the queue's start
    private var weg = 0L

    /** Takes interleaved 16-bit PCM, returns interleaved 16-bit stereo at 44.1 kHz. */
    fun umsetzen(pcm: ShortArray, ende: Boolean = false): ShortArray {
        for (i in pcm.indices step kanaele) {
            links.addLast(pcm[i].toFloat())
            rechts.addLast(if (kanaele > 1) pcm[i + 1].toFloat() else pcm[i].toFloat())
        }
        if (vonHz == 44_100) {
            val out = ShortArray(links.size * 2)
            for (i in links.indices) { out[2 * i] = links[i].toInt().toShort(); out[2 * i + 1] = rechts[i].toInt().toShort() }
            links.clear(); rechts.clear()
            return out
        }
        val aus = ArrayList<Short>()
        val grenze = if (ende) links.size.toDouble() else links.size - breite.toDouble()
        val fc = minOf(1.0, 1.0 / faktor)                  // low pass when going down
        while (pos < grenze) {
            val mitte = floor(pos).toInt()
            var l = 0.0; var r = 0.0; var w = 0.0
            for (k in mitte - breite + 1..mitte + breite) {
                if (k < 0 || k >= links.size) continue
                val x = pos - k
                val s = if (x == 0.0) fc else sin(PI * x * fc) / (PI * x)
                val fenster = 0.5 + 0.5 * kotlin.math.cos(PI * x / breite)
                val g = s * fenster
                l += links[k] * g; r += rechts[k] * g; w += g
            }
            if (w != 0.0) { l /= w; r /= w }
            aus += l.coerceIn(-32768.0, 32767.0).toInt().toShort(); aus += r.coerceIn(-32768.0, 32767.0).toInt().toShort()
            pos += faktor
        }
        // drop what is no longer needed (keep [breite] samples of history)
        val frei = (floor(pos).toInt() - breite).coerceAtLeast(0).coerceAtMost(links.size)
        repeat(frei) { links.removeFirst(); rechts.removeFirst() }
        pos -= frei; weg += frei
        return aus.toShortArray()
    }
}

/** „Lautstärke anpassen“: the loudness of a track (RMS over 50-ms windows, the loud part, a little like ReplayGain) and
 *  its peak – the gain brings every track to the same level without clipping. */
class Pegel {
    private val fenster = 2205 * 2
    private var summe = 0.0; private var n = 0
    private val werte = ArrayList<Double>()
    var spitze = 0
        private set

    fun messen(pcm: ShortArray) {
        for (s in pcm) {
            val a = abs(s.toInt()); if (a > spitze) spitze = a
            summe += s.toDouble() * s; n++
            if (n == fenster) { werte += sqrt(summe / n); summe = 0.0; n = 0 }
        }
    }

    /** The level of the loud part (95th percentile of the windows). */
    fun laut(): Double {
        if (werte.isEmpty()) return 0.0
        val s = werte.sorted()
        return s[(s.size * 0.95).toInt().coerceAtMost(s.size - 1)]
    }

    companion object {
        /** About −14 dB below full scale for the loud parts. */
        const val ZIEL = 6500.0

        /** The gain for a track: to [ZIEL], never above the peak (no clipping), at most +12 dB. */
        fun verstaerkung(p: Pegel): Double {
            val l = p.laut()
            if (l < 1) return 1.0
            val g = (ZIEL / l).coerceAtMost(4.0)
            return if (p.spitze > 0) minOf(g, 32767.0 / p.spitze) else g
        }

        fun anwenden(pcm: ShortArray, g: Double) {
            if (g == 1.0) return
            for (i in pcm.indices) pcm[i] = (pcm[i] * g).coerceIn(-32768.0, 32767.0).toInt().toShort()
        }
    }
}
