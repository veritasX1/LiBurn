package io.github.veritasx1.liburn.kern

import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Card 8338b35e (B2) points 3–4: burning a data image onto the inserted disc, the way each kind of disc wants it, then
 * reading it back and comparing.
 *
 * - CD-R/RW: track-at-once (write page 05h, mode 1), CLOSE TRACK, CLOSE SESSION – closed or open for a next session.
 * - DVD-R/-RW sequential: closed → disc-at-once with RESERVE TRACK (plays everywhere); open → incremental, fixed packets.
 * - DVD+R: write from the next address, CLOSE TRACK, then close the session or finalise the disc.
 * - DVD+RW / DVD-RW restricted overwrite: format once if blank, then write from block 0 (always the whole disc).
 */
enum class Phase { VORBEREITEN, FORMATIEREN, BRENNEN, ABSCHLIESSEN, PRUEFEN, FERTIG }

interface Beobachter {
    fun phase(p: Phase) {}
    /** [fertig] of [gesamt] blocks of the current phase. */
    fun fortschritt(fertig: Long, gesamt: Long) {}
}

class Abgebrochen : Exception("Abgebrochen")

/** What gets written: [bloecke] blocks, handed out by [schreiben] in order; it returns the SHA-256 of all of it. */
class Abbild(val bloecke: Long, val schreiben: ((ByteArray) -> Unit) -> ByteArray)

class Brennvorgang(private val mmc: Mmc, private val beobachter: Beobachter = object : Beobachter {},
                   private val abbruch: AtomicBoolean = AtomicBoolean(false)) {

    /** Where the image must start (for [IsoBild]'s startLba): the next writable address; overwritable discs 0 – or, to add
     *  to what is there ([anhaengen], card 3134a49e), behind the existing file system, in whole ECC blocks. */
    fun startAdresse(m: Medium, anhaengen: Boolean = false): Long = when (m.profil) {
        0x1A, 0x13, 0x12 -> if (anhaengen) volumenEnde(0)?.let { (it + 15) / 16 * 16 } ?: 0 else 0
        else -> mmc.naechsteAdresse() ?: 0
    }

    /** The end of the ISO 9660 volume starting at [start] (volume space size), or null when there is none. */
    fun volumenEnde(start: Long): Long? = runCatching {
        val d = mmc.lesen(start + 16, 1)
        if (String(d, 1, 5, Charsets.US_ASCII) != "CD001") null
        else (d[80].toLong() and 0xFF) or ((d[81].toLong() and 0xFF) shl 8) or ((d[82].toLong() and 0xFF) shl 16) or ((d[83].toLong() and 0xFF) shl 24)
    }.getOrNull()

    /** Card 3134a49e: close an open disc without writing anything – then every drive reads it. CD and DVD-R: the write
     *  page says „no next session“, CLOSE SESSION finalises; DVD+R: finalise (6). Overwritable discs need nothing. */
    fun abschliessen(m: Medium) {
        beobachter.phase(Phase.ABSCHLIESSEN)
        when (m.profil) {
            0x09, 0x0A -> { mmc.schreibParameter(1, offenLassen = false, dvd = false); mmc.schliessen(2) }
            0x11, 0x14, 0x15 -> { mmc.schreibParameter(0, offenLassen = false, dvd = true, festesPaket = true); mmc.schliessen(2) }
            0x1B, 0x2B -> mmc.schliessen(6)
        }
        // Michelle 18.11.: a drive may take the command and change nothing – only „complete“ counts
        if (mmc.discInfo()?.status != 2) throw IllegalStateException(NICHT_ABGESCHLOSSEN)
        beobachter.phase(Phase.FERTIG)
    }

    /** A burn that broke off before closing (Michelle 18.11.: 0,9 MB written, then refused) leaves a half-written open
     *  track. It is closed first – with the session left open – so the disc can take a new, complete session. */
    fun offeneSpurSchliessen(m: Medium): Boolean {
        if (m.profil !in setOf(0x09, 0x0A, 0x11, 0x14, 0x15, 0x1B, 0x2B)) return false
        val di = mmc.discInfo() ?: return false
        if (di.status != 1 || di.letzteSitzung != 1) return false            // last session incomplete?
        // the incomplete track: written in (not blank), still with a next writable address – the invisible one behind it
        // is blank (Michelle 18.11.: track 2 was the invisible one, track 1 the half-written)
        val s = (di.ersteSpurLetzteSitzung..di.letzteSpurLetzteSitzung).mapNotNull { runCatching { mmc.spurInfo(it) }.getOrNull() }
            .lastOrNull { !it.leer && it.naechsteAdresse != null && it.naechsteAdresse > it.start } ?: return false
        val nwa = s.naechsteAdresse!!
        Protokoll.melden("offene Spur ${s.spur} (Start ${s.start}, NWA $nwa) wird geschlossen")
        if (m.istCd) mmc.schreibParameter(1, offenLassen = true, dvd = false)
        else if (m.profil in setOf(0x11, 0x14, 0x15)) mmc.schreibParameter(0, offenLassen = true, dvd = true, festesPaket = true)
        mmc.schliessen(1, s.spur)
        mmc.schliessen(2)
        return true
    }

    /** Is the ISO 9660 volume from [start] complete on the disc – its last block readable? (A broken-off one is not
     *  taken over into the next session.) */
    fun abbildVollstaendig(start: Long): Boolean {
        val ende = volumenEnde(start) ?: return false
        return runCatching { mmc.lesen(ende - 1, 1).size == 2048 }.getOrDefault(false)
    }

    /** Burns [abbild] onto [m] from [start]; [abschliessen] closes the disc (else a further session stays possible).
     *  Returns the image's SHA-256 (for [pruefen]). */
    fun brennen(m: Medium, abbild: Abbild, start: Long, abschliessen: Boolean, tempoKBs: Int? = null): ByteArray {
        beobachter.phase(Phase.VORBEREITEN)
        if (m.zustand == Zustand.ABGESCHLOSSEN && m.profil !in setOf(0x1A, 0x13, 0x12))
            throw IllegalStateException("Die Scheibe ist abgeschlossen")
        if (m.freieBloecke in 1 until abbild.bloecke && m.profil !in setOf(0x1A, 0x13))
            throw IllegalStateException("Zu groß für die Scheibe")
        mmc.tempoSetzen(tempoKBs)
        val profil = m.profil
        offeneSpurSchliessen(m)
        val cd = m.istCd
        when (profil) {
            0x09, 0x0A -> mmc.schreibParameter(schreibart = 1, offenLassen = !abschliessen, dvd = false)
            0x11, 0x14, 0x15 -> if (abschliessen) {
                mmc.schreibParameter(schreibart = 2, offenLassen = false, dvd = true)
                mmc.spurReservieren((abbild.bloecke + 15) / 16 * 16)      // with the filling to whole ECC blocks
            } else mmc.schreibParameter(schreibart = 0, offenLassen = true, dvd = true, festesPaket = true)
            0x1A -> if (m.zustand == Zustand.LEER) {
                beobachter.phase(Phase.FORMATIEREN)
                mmc.dvdPlusRwFormatieren()
            }
        }

        // Michelle 18.11. (VW-BN1 log): the track written into is the invisible one *before* writing – once written, the drive
        // reports a new invisible track behind it, and CLOSE TRACK on that one is refused (5/24/00)
        val spur = runCatching { mmc.discInfo()?.letzteSpurLetzteSitzung ?: 1 }.getOrDefault(1)
        beobachter.phase(Phase.BRENNEN)
        // adding to an overwritable disc: the new descriptors (image blocks 16–18) are copied to 16–18 at the end
        val ueberschreibbar = profil in setOf(0x1A, 0x13, 0x12)
        val deskriptoren = if (ueberschreibbar && start > 0) java.io.ByteArrayOutputStream() else null
        var gezaehlt = 0L
        val puffer = ByteArray(SCHREIB_BLOECKE * 2048)
        var imPuffer = 0
        var lba = start
        var fertig = 0L
        fun leeren() {
            if (imPuffer == 0) return
            if (abbruch.get()) throw Abgebrochen()
            mmc.schreiben(lba, if (imPuffer == puffer.size) puffer else puffer.copyOf(imPuffer))
            val n = imPuffer / 2048
            lba += n; fertig += n; imPuffer = 0
            beobachter.fortschritt(fertig, abbild.bloecke)
        }
        val sha = abbild.schreiben { stueck ->
            if (deskriptoren != null && gezaehlt < 19 * 2048) {
                val von = maxOf(0L, 16 * 2048 - gezaehlt).toInt()
                val bis = minOf(stueck.size.toLong(), 19 * 2048 - gezaehlt).toInt()
                if (von < bis) deskriptoren.write(stueck, von, bis - von)
            }
            gezaehlt += stueck.size
            var pos = 0
            while (pos < stueck.size) {
                val n = minOf(puffer.size - imPuffer, stueck.size - pos)
                stueck.copyInto(puffer, imPuffer, pos, pos + n)
                imPuffer += n; pos += n
                if (imPuffer == puffer.size) leeren()
            }
        }
        if (imPuffer % 2048 != 0) imPuffer += 2048 - imPuffer % 2048
        // the end: a DVD in whole ECC blocks (16), a CD track at least 4 seconds – filled with zeros (not part of the check)
        val ziel = when {
            cd -> maxOf(fertig + imPuffer / 2048, CD_MINDESTSPUR)
            else -> (fertig + imPuffer / 2048 + 15) / 16 * 16
        }
        while (fertig + imPuffer / 2048 < ziel) {
            if (imPuffer == puffer.size) leeren()
            puffer.fill(0, imPuffer, imPuffer + 2048); imPuffer += 2048
        }
        leeren()

        beobachter.phase(Phase.ABSCHLIESSEN)
        // Michelle 18.11.: 7 minutes without a sign – the drive's own progress if it says it (sense data)
        val zeige: (Float) -> Unit = { f -> if (f >= 0) beobachter.fortschritt((f * 1000).toLong(), 1000) }
        mmc.synchronisieren(zeige)
        when (profil) {
            0x09, 0x0A -> { mmc.schliessen(1, spur, fortschritt = zeige); mmc.schliessen(2, fortschritt = zeige) }
            0x11, 0x14, 0x15 -> if (!abschliessen) { mmc.schliessen(1, spur, fortschritt = zeige); mmc.schliessen(2, fortschritt = zeige) }   // DAO closes by itself
            0x1B, 0x2B -> { mmc.schliessen(1, spur, fortschritt = zeige); mmc.schliessen(if (abschliessen) 6 else 2, fortschritt = zeige) }
            0x1A -> runCatching { mmc.schliessen(2, fortschritt = zeige) }                                              // stops background formatting
        }
        if (abschliessen && profil in setOf(0x09, 0x0A, 0x11, 0x14, 0x15, 0x1B, 0x2B) && mmc.discInfo()?.status != 2)
            throw IllegalStateException(NICHT_ABGESCHLOSSEN)
        if (deskriptoren != null) {
            // growisofs' way: the volume descriptors at 16 now point at the new tree – nothing of the old is lost
            mmc.schreiben(16, deskriptoren.toByteArray().copyOf(3 * 2048))
            mmc.synchronisieren()
        }
        return sha
    }

    /** Reads the written blocks back and compares their SHA-256 with what was written (card point 4). */
    fun pruefen(start: Long, bloecke: Long, erwartet: ByteArray): Boolean {
        beobachter.phase(Phase.PRUEFEN)
        val sha = MessageDigest.getInstance("SHA-256")
        var lba = start
        var fertig = 0L
        while (fertig < bloecke) {
            if (abbruch.get()) throw Abgebrochen()
            val n = minOf(LESE_BLOECKE.toLong(), bloecke - fertig).toInt()
            val d = lesenMitWiederholung(lba, n)
            sha.update(d)
            lba += n; fertig += n
            beobachter.fortschritt(fertig, bloecke)
        }
        beobachter.phase(Phase.FERTIG)
        return sha.digest().contentEquals(erwartet)
    }

    private fun lesenMitWiederholung(lba: Long, n: Int): ByteArray {
        var letzter: Exception? = null
        repeat(4) { versuch ->
            try {
                val d = mmc.lesen(lba, n)
                if (d.size == n * 2048) return d
                letzter = UsbFehler("Zu wenig gelesen bei Block $lba")
            } catch (e: ScsiFehler) {
                letzter = e
                // after closing some drives first report „medium changed“ or are still busy
                if (e.sense?.mediumGewechselt == true || e.sense?.beschaeftigt == true || e.sense?.zuruecksetzung == true) Thread.sleep(500L * (versuch + 1))
            }
        }
        throw letzter ?: UsbFehler("Lesefehler bei Block $lba")
    }

    /** The volume name of the ISO 9660 session from [start] (for a last, closing session with the same name). */
    fun volumenName(start: Long): String? = runCatching {
        val d = mmc.lesen(start + 16, 1)
        String(d, 40, 32, Charsets.US_ASCII).trim().ifEmpty { null }
    }.getOrNull()

    companion object {
        const val NICHT_ABGESCHLOSSEN = "Die Scheibe ist danach noch offen."
        /** 32 blocks (64 KiB) per WRITE(10) – a size every drive takes. */
        const val SCHREIB_BLOECKE = 32
        const val LESE_BLOECKE = 32
        /** A CD track is at least 4 seconds long (300 blocks). */
        const val CD_MINDESTSPUR = 300L
    }
}
