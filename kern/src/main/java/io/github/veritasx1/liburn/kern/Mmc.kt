package io.github.veritasx1.liburn.kern

/** The drive's name from INQUIRY. [typ] 5 = CD/DVD device (MMC). */
data class Laufwerk(val hersteller: String, val modell: String, val revision: String, val typ: Int) {
    val name get() = listOf(hersteller, modell).filter { it.isNotBlank() }.joinToString(" ")
    val istBrenner get() = typ == 5
}

/** What the drive can write – from GET CONFIGURATION's features (MMC-6 §5.3). The CD-Text bit is only a hint: the VW-BN1
 *  says „R-W no“ and writes CD-Text all the same (LiDio 7a5f8454) – the real answer comes from reading it back. */
data class Faehigkeiten(
    val cdR: Boolean = false,
    val cdRw: Boolean = false,
    val dvdMinusR: Boolean = false,
    val dvdMinusRw: Boolean = false,
    val dvdPlusR: Boolean = false,
    val dvdPlusRw: Boolean = false,
    val dvdMinusRDl: Boolean = false,
    val dvdPlusRDl: Boolean = false,
    val tao: Boolean = false,
    val sao: Boolean = false,
    val cdTextHinweis: Boolean = false,
    val testSchreiben: Boolean = false,
    val bufe: Boolean = false,
    val liestDvd: Boolean = false,
    val profile: Set<Int> = emptySet(),
) {
    val dvd get() = dvdMinusR || dvdPlusR
    val doppelschicht get() = dvdMinusRDl || dvdPlusRDl
}

enum class Zustand { LEER, ANGEFANGEN, ABGESCHLOSSEN, ANDERS }

/** The disc in the drive. Blocks are 2048 bytes for data; a CD holds 75 blocks a second of audio. */
data class Medium(
    val profil: Int,
    val zustand: Zustand,
    val loeschbar: Boolean,
    val freieBloecke: Long,
    val belegteBloecke: Long,
    val sitzungen: Int = 0,
    val spuren: Int = 0,
    /** From the TOC (Michelle 18.11.: a closed audio CD-R showed „CD-ROM, 9,4 MB“): audio and data tracks, audio length. */
    val audioSpuren: Int = 0,
    val datenSpuren: Int = 0,
    val audioSekunden: Long = 0,
    /** A closed CD reports profile CD-ROM; its ATIP says whether it is really a CD-R (false) or CD-RW (true). */
    val atipRw: Boolean? = null,
) {
    val istAudioCd get() = istCd && audioSpuren > 0 && datenSpuren == 0
    val art get() = Profile.name(profil)
    val istCd get() = profil in 0x08..0x0A
    /** What it is, as one says it: CD-R also when closed (ATIP), CD-ROM only for a pressed one. */
    val artGenau get() = when {
        profil == 0x08 && atipRw == false -> "CD-R"
        profil == 0x08 && atipRw == true -> "CD-RW"
        else -> Profile.name(profil)
    }
    val istDvd get() = profil in 0x10..0x2B
    val freiBytes get() = freieBloecke * 2048
    val belegtBytes get() = belegteBloecke * 2048
    /** Audio minutes still free on a CD (75 blocks a second). */
    val freiSekundenAudio get() = if (istCd) freieBloecke / 75 else 0
    /** BLANK works on CD-RW and DVD-RW; DVD+RW is simply written over (it needs no erasing). */
    val kannLoeschen get() = loeschbar && profil in setOf(0x0A, 0x13, 0x14)
}

data class TocSpur(val nummer: Int, val start: Long, val audio: Boolean)

class Toc(val spuren: List<TocSpur>, val ende: Long) {
    fun laenge(s: TocSpur): Long {
        val naechste = spuren.firstOrNull { it.nummer == s.nummer + 1 }?.start ?: ende
        return (naechste - s.start).coerceAtLeast(0)
    }
}

object Profile {
    fun name(p: Int) = when (p) {
        0x08 -> "CD-ROM"; 0x09 -> "CD-R"; 0x0A -> "CD-RW"
        0x10 -> "DVD-ROM"; 0x11 -> "DVD-R"; 0x12 -> "DVD-RAM"; 0x13, 0x14 -> "DVD-RW"
        0x15, 0x16 -> "DVD-R DL"; 0x1A -> "DVD+RW"; 0x1B -> "DVD+R"; 0x2A -> "DVD+RW DL"; 0x2B -> "DVD+R DL"
        0x40 -> "BD-ROM"; 0x41, 0x42 -> "BD-R"; 0x43 -> "BD-RE"
        else -> "?"
    }
}

/** GET CONFIGURATION: the current profile, the drive's profiles and its feature descriptors by code. */
class Konfiguration(val aktuellesProfil: Int, val profile: List<Pair<Int, Boolean>>, val features: Map<Int, ByteArray>) {
    /** The feature's data bytes (after the 4-byte header), or null. */
    fun daten(code: Int): ByteArray? = features[code]?.let { if (it.size > 4) it.copyOfRange(4, it.size) else ByteArray(0) }

    companion object {
        fun aus(d: ByteArray): Konfiguration {
            if (d.size < 8) return Konfiguration(0, emptyList(), emptyMap())
            val laenge = minOf(d.size, (u32(d, 0) + 4).toInt())
            val aktuell = u16(d, 6)
            val features = linkedMapOf<Int, ByteArray>()
            var i = 8
            while (i + 4 <= laenge) {
                val code = u16(d, i)
                val n = d[i + 3].toInt() and 0xFF
                val ende = minOf(laenge, i + 4 + n)
                features[code] = d.copyOfRange(i, ende)
                i += 4 + n
            }
            val profile = mutableListOf<Pair<Int, Boolean>>()
            features[0x0000]?.let { f ->
                var j = 4
                while (j + 4 <= f.size) {
                    profile += u16(f, j) to ((f[j + 2].toInt() and 1) != 0)
                    j += 4
                }
            }
            return Konfiguration(aktuell, profile, features)
        }
    }
}

/** READ DISC INFORMATION (MMC-6 §6.22). */
data class DiscInfo(val loeschbar: Boolean, val status: Int, val letzteSitzung: Int, val ersteSpurLetzteSitzung: Int,
                    val letzteSpurLetzteSitzung: Int, val sitzungen: Int,
                    /** bytes 20–23: the last possible lead-out start (the disc's size) as an LBA, 0 when not given */
                    val leadOutMax: Long = 0) {
    val zustand get() = when (status) { 0 -> Zustand.LEER; 1 -> Zustand.ANGEFANGEN; 2 -> Zustand.ABGESCHLOSSEN; else -> Zustand.ANDERS }

    companion object {
        fun aus(d: ByteArray): DiscInfo? {
            if (d.size < 12) return null
            return DiscInfo(
                loeschbar = (d[2].toInt() and 0x10) != 0,
                status = d[2].toInt() and 0x03,
                letzteSitzung = (d[2].toInt() shr 2) and 0x03,
                ersteSpurLetzteSitzung = ((d[10].toInt() and 0xFF) shl 8) or (d[5].toInt() and 0xFF),
                letzteSpurLetzteSitzung = ((d[11].toInt() and 0xFF) shl 8) or (d[6].toInt() and 0xFF),
                sitzungen = ((d[9].toInt() and 0xFF) shl 8) or (d[4].toInt() and 0xFF),
                leadOutMax = if (d.size >= 24 && (d[21].toInt() and 0xFF) in 1..99 && (d[21].toInt() and 0xFF) != 0xFF)
                    ((d[21].toInt() and 0xFF) * 60L + (d[22].toInt() and 0xFF)) * 75 + (d[23].toInt() and 0xFF) - 150 else 0,
            )
        }
    }
}

/** READ TRACK INFORMATION (MMC-6 §6.27). */
data class SpurInfo(val spur: Int, val leer: Boolean, val naechsteAdresse: Long?, val freieBloecke: Long, val groesse: Long,
                    val start: Long = 0) {
    companion object {
        fun aus(d: ByteArray): SpurInfo? {
            if (d.size < 28) return null
            val nwaGueltig = (d[7].toInt() and 0x01) != 0
            return SpurInfo(
                spur = (if (d.size > 32) (d[32].toInt() and 0xFF) shl 8 else 0) or (d[2].toInt() and 0xFF),
                leer = (d[6].toInt() and 0x40) != 0,
                naechsteAdresse = if (nwaGueltig) u32(d, 12) else null,
                freieBloecke = u32(d, 16),
                groesse = u32(d, 24),
                start = u32(d, 8),
            )
        }
    }
}

internal fun u16(d: ByteArray, i: Int) = ((d[i].toInt() and 0xFF) shl 8) or (d[i + 1].toInt() and 0xFF)
internal fun u32(d: ByteArray, i: Int): Long =
    ((d[i].toLong() and 0xFF) shl 24) or ((d[i + 1].toLong() and 0xFF) shl 16) or ((d[i + 2].toLong() and 0xFF) shl 8) or (d[i + 3].toLong() and 0xFF)

/** The SCSI-MMC commands LiBurn needs for B1: who the drive is, what it can, what is inserted, eject, erase. */
class Mmc(private val t: Transport) {

    /** TEST UNIT READY: null when ready, else what the drive says (no disc, becoming ready …). */
    fun bereit(): Sense? = try {
        t.befehl(byteArrayOf(0x00, 0, 0, 0, 0, 0))
        null
    } catch (e: ScsiFehler) {
        e.sense ?: Sense(2, 0, 0)
    }

    fun inquiry(): Laufwerk {
        val d = t.befehl(byteArrayOf(0x12, 0, 0, 0, 36, 0), Richtung.LESEN, 36)
        fun text(a: Int, b: Int) = if (d.size >= b) String(d.copyOfRange(a, b), Charsets.US_ASCII).trim() else ""
        return Laufwerk(text(8, 16), text(16, 32), text(32, 36), if (d.isNotEmpty()) d[0].toInt() and 0x1F else -1)
    }

    fun konfiguration(): Konfiguration {
        fun holen(n: Int) = t.befehl(byteArrayOf(0x46, 0, 0, 0, 0, 0, 0, (n shr 8).toByte(), n.toByte(), 0), Richtung.LESEN, n)
        var d = holen(2048)
        if (d.size >= 4) {
            val ganz = (u32(d, 0) + 4).toInt()
            if (ganz > d.size && ganz <= 65532) d = holen(ganz)
        }
        return Konfiguration.aus(d)
    }

    fun faehigkeiten(k: Konfiguration = konfiguration()): Faehigkeiten {
        val tao = k.daten(0x002D)
        val sao = k.daten(0x002E)
        val dvdR = k.daten(0x002F)
        fun bit(d: ByteArray?, b: Int) = d != null && d.isNotEmpty() && (d[0].toInt() shr b and 1) != 0
        val profile = k.profile.map { it.first }.toSet()
        val cd = tao != null || sao != null
        return Faehigkeiten(
            cdR = cd,
            cdRw = cd && (bit(tao, 1) || bit(sao, 1) || 0x0A in profile && k.features.containsKey(0x0037)),
            dvdMinusR = dvdR != null,
            dvdMinusRw = bit(dvdR, 1),
            dvdPlusR = bit(k.daten(0x002B), 0),
            dvdPlusRw = bit(k.daten(0x002A), 0),
            dvdMinusRDl = bit(dvdR, 3),
            dvdPlusRDl = bit(k.daten(0x003B), 0),
            tao = tao != null,
            sao = bit(sao, 5),
            cdTextHinweis = bit(sao, 0) || bit(tao, 0),
            testSchreiben = bit(tao, 2) || bit(sao, 2) || bit(dvdR, 2),
            bufe = bit(tao, 6) || bit(sao, 6) || bit(dvdR, 6),
            liestDvd = k.features.containsKey(0x001F) || profile.any { it in 0x10..0x2B },
            profile = profile,
        )
    }

    fun discInfo(): DiscInfo? = DiscInfo.aus(t.befehl(byteArrayOf(0x51, 0, 0, 0, 0, 0, 0, 0, 34, 0), Richtung.LESEN, 34))

    fun spurInfo(spur: Int): SpurInfo? = SpurInfo.aus(
        t.befehl(byteArrayOf(0x52, 0x01, (spur shr 24).toByte(), (spur shr 16).toByte(), (spur shr 8).toByte(), spur.toByte(), 0, 0, 40, 0),
            Richtung.LESEN, 40))

    /** READ CAPACITY: the number of readable blocks. */
    fun kapazitaet(): Long {
        val d = t.befehl(byteArrayOf(0x25, 0, 0, 0, 0, 0, 0, 0, 0, 0), Richtung.LESEN, 8)
        return if (d.size >= 4) u32(d, 0) + 1 else 0
    }

    /** The inserted disc, or null when there is none (or the drive is not ready yet). */
    fun medium(): Medium? {
        var s = bereit()
        // Michelle 18.11. (tablet): after a reset the drive spins up – „becoming ready“ (2/04/01) is not „no disc“
        val bis = System.currentTimeMillis() + 30_000
        while (s != null && s.key == 2 && s.asc == 0x04 && s.ascq == 0x01 && System.currentTimeMillis() < bis) { Thread.sleep(500); s = bereit() }
        if (s != null) return null
        val k = konfiguration()
        val di = discInfo() ?: return Medium(k.aktuellesProfil, Zustand.ANDERS, false, 0, 0)
        val spur = runCatching { spurInfo(di.letzteSpurLetzteSitzung) }.getOrNull()
        val frei = if (di.zustand == Zustand.ABGESCHLOSSEN) 0 else spur?.freieBloecke ?: 0
        // Michelle 18.11.: „Belegt“ jumped (1,5 → 24,3 MB) – READ CAPACITY counts only to a session's end. On a write-once
        // disc with a known size: everything not free is used (honestly with the sessions' lead-in/out)
        val belegt = when {
            di.zustand == Zustand.LEER -> 0L
            di.leadOutMax > 0 && k.aktuellesProfil !in setOf(0x1A, 0x13, 0x12) && di.zustand == Zustand.ANGEFANGEN -> (di.leadOutMax - frei).coerceAtLeast(0)
            else -> runCatching { kapazitaet() }.getOrDefault(0L)
        }
        // a TOC exists only once a session is closed (on an open first session READ TOC answers 5/24 – no error)
        val hatToc = di.zustand == Zustand.ABGESCHLOSSEN || di.sitzungen > 1 || di.zustand == Zustand.ANGEFANGEN && di.letzteSitzung == 0
        val toc = if (hatToc) runCatching { inhaltsverzeichnis() }.getOrNull() else null
        val atip = if (k.aktuellesProfil == 0x08) atipRw() else null
        val audio = toc?.spuren?.filter { it.audio }.orEmpty()
        return Medium(k.aktuellesProfil, di.zustand, di.loeschbar, frei, belegt, di.sitzungen, di.letzteSpurLetzteSitzung,
            audioSpuren = audio.size, datenSpuren = toc?.spuren?.count { !it.audio } ?: 0,
            audioSekunden = toc?.let { tc -> audio.sumOf { tc.laenge(it) } / 75 } ?: 0, atipRw = atip)
    }

    /** READ TOC format 0: the tracks with their start and kind (control bit 2 = data). */
    fun inhaltsverzeichnis(): Toc {
        val d = t.befehl(byteArrayOf(0x43, 0, 0, 0, 0, 0, 0, 0x03, 0x24, 0), Richtung.LESEN, 804)
        val n = minOf(d.size, u16(d, 0) + 2)
        val spuren = mutableListOf<TocSpur>()
        var ende = 0L
        var i = 4
        while (i + 8 <= n) {
            val nr = d[i + 2].toInt() and 0xFF
            val lba = u32(d, i + 4)
            if (nr == 0xAA) ende = lba else spuren += TocSpur(nr, lba, (d[i + 1].toInt() and 0x04) == 0)
            i += 8
        }
        return Toc(spuren, ende)
    }

    /** READ TOC format 4 (ATIP): only recordable CDs have one; byte 6 bit 6 = rewritable. Null: none (pressed CD). */
    fun atipRw(): Boolean? = runCatching {
        val d = t.befehl(byteArrayOf(0x43, 0, 0x04, 0, 0, 0, 0, 0, 28, 0), Richtung.LESEN, 28)
        if (d.size >= 8 && u16(d, 0) >= 6) (d[6].toInt() and 0x40) != 0 else null
    }.getOrNull()

    /** Mode page 2Ah, loading mechanism (bits 7–5 of byte 6): 0 caddy, 1 tray, 2 pop-up (slim drives: pushed in by hand),
     *  4/5 changer. Only a tray pulls itself in (Michelle 18.11.: „Einziehen“ on the VW-BN1 failed with 5/24/00). */
    fun ladeArt(): Int? = runCatching {
        val d = modusLesen(0x2A)
        val s = 8 + u16(d, 6)
        if (d.size > s + 6) (d[s + 6].toInt() and 0xFF) shr 5 else null
    }.getOrNull()

    /** Opens the tray (the slim drives push the tray out a little). */
    fun auswerfen() {
        runCatching { t.befehl(byteArrayOf(0x1E, 0, 0, 0, 0, 0)) }          // ALLOW MEDIUM REMOVAL
        t.befehl(byteArrayOf(0x1B, 0x01, 0, 0, 0x02, 0), zeitMs = 30_000)  // START STOP UNIT: LoEj, Immed
    }

    /** Pulls the tray in (drives with a motor tray; a slim drive is pushed in by hand). */
    fun einziehen() {
        t.befehl(byteArrayOf(0x1B, 0x01, 0, 0, 0x03, 0), zeitMs = 30_000)
    }

    /** BLANK: [schnell] erases only the table of contents (minutes), else the whole disc (CD-RW ~ disc time). Returns at once
     *  (Immed); [fortschritt] tells how far it is. */
    fun loeschen(schnell: Boolean) {
        t.befehl(byteArrayOf(0xA1.toByte(), (0x10 or if (schnell) 1 else 0).toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0), zeitMs = 60_000)
    }

    /** During a long command (erasing): 0…1, or -1 when the drive works without saying how far, or null when it is done.
     *  TEST UNIT READY answers „not ready, operation in progress“ with the progress in the sense data (MMC-6 §4.1.6). */
    fun fortschritt(): Float? {
        val s = bereit() ?: return null
        return if (s.beschaeftigt) s.fortschritt ?: -1f else null
    }

    // ---------- B2: writing ----------

    /** The next writable address of the incomplete track (blank disc: 0; appendable: the new session's start). */
    fun naechsteAdresse(): Long? {
        val di = discInfo() ?: return null
        return spurInfo(di.letzteSpurLetzteSitzung)?.naechsteAdresse
    }

    /** MODE SENSE(10) of a page: the whole answer with its 8-byte header. */
    fun modusLesen(seite: Int): ByteArray {
        val d = t.befehl(byteArrayOf(0x5A, 0, seite.toByte(), 0, 0, 0, 0, 0x01, 0, 0), Richtung.LESEN, 256)
        val n = minOf(d.size, u16(d, 0) + 2)
        return d.copyOf(n)
    }

    fun modusSetzen(daten: ByteArray) {
        val d = daten.copyOf()
        d[0] = 0; d[1] = 0                                     // mode data length is reserved for MODE SELECT
        t.befehl(byteArrayOf(0x55, 0x10, 0, 0, 0, 0, 0, (d.size shr 8).toByte(), d.size.toByte(), 0), Richtung.SCHREIBEN, daten = d)
    }

    /** Write Parameters page (05h, MMC-6 §7.5.4): write type 0 incremental, 1 TAO, 2 DAO/SAO; multi-session open or closed;
     *  track mode 4 (CD data) / 5 (DVD); data block type 8 = Mode 1, 2048 bytes; BUFE on. [festesPaket]: DVD-R incremental
     *  with fixed packets of 16 blocks (one ECC block). */
    fun schreibParameter(schreibart: Int, offenLassen: Boolean, dvd: Boolean, festesPaket: Boolean = false, test: Boolean = false) {
        val d = modusLesen(0x05)
        val kopf = 8 + u16(d, 6)                               // block descriptor length
        val s = kopf
        d[s] = (d[s].toInt() and 0x3F).toByte()                 // PS bit off for MODE SELECT
        d[s + 2] = (0x40 or (if (test) 0x10 else 0) or schreibart).toByte()   // BUFE, test write, write type
        d[s + 3] = ((if (offenLassen) 0xC0 else 0) or (if (festesPaket) 0x20 else 0) or (if (dvd) 5 else 4)).toByte()
        d[s + 4] = 8
        d[s + 8] = 0
        if (festesPaket) { d[s + 10] = 0; d[s + 11] = 0; d[s + 12] = 0; d[s + 13] = 16 }
        modusSetzen(d)
    }

    /** WRITE(10). While the drive's buffer is full it answers „long write in progress“ – then the same again shortly. */
    fun schreiben(lba: Long, daten: ByteArray, blockGroesse: Int = 2048) {
        val n = daten.size / blockGroesse
        val cdb = byteArrayOf(0x2A, 0, (lba shr 24).toByte(), (lba shr 16).toByte(), (lba shr 8).toByte(), lba.toByte(), 0,
            (n shr 8).toByte(), n.toByte(), 0)
        var versuche = 0
        while (true) {
            try {
                t.befehl(cdb, Richtung.SCHREIBEN, daten = daten, zeitMs = 60_000)
                return
            } catch (e: ScsiFehler) {
                if (e.sense?.beschaeftigt == true && versuche++ < 2000) { Thread.sleep(20); continue }
                throw e
            }
        }
    }

    /** READ(10) of [n] blocks. Michelle 18.11. (a rip 26 KB short at a cell change, without any error): a drive may hand
     *  fewer bytes than asked with a good status – the missing blocks are asked for again until all are there. */
    fun lesen(lba: Long, n: Int, zeitMs: Int = 30_000): ByteArray {
        fun einmal(von: Long, k: Int) = t.befehl(byteArrayOf(0x28, 0, (von shr 24).toByte(), (von shr 16).toByte(), (von shr 8).toByte(),
            von.toByte(), 0, (k shr 8).toByte(), k.toByte(), 0), Richtung.LESEN, k * 2048, zeitMs = zeitMs)
        val erst = einmal(lba, n)
        if (erst.size == n * 2048) return erst
        val aus = java.io.ByteArrayOutputStream(n * 2048)
        var ganz = erst.size / 2048
        aus.write(erst, 0, ganz * 2048)
        Protokoll.melden("READ(10) $lba×$n gab nur ${erst.size} Bytes – Rest wird nachgeholt")
        var versuche = 0
        while (ganz < n) {
            val d = einmal(lba + ganz, n - ganz)
            val k = d.size / 2048
            if (k == 0) { if (++versuche > 3) throw UsbFehler("Das Laufwerk liefert Block ${lba + ganz} nicht"); continue }
            aus.write(d, 0, k * 2048); ganz += k
        }
        return aus.toByteArray()
    }

    /** Waits until the drive is ready again after an Immed command; [fortschritt] gets 0…1 or -1. */
    fun warten(fortschritt: (Float) -> Unit = {}, maxMs: Long = 30 * 60_000L) {
        val bis = System.currentTimeMillis() + maxMs
        while (System.currentTimeMillis() < bis) {
            val s = bereit() ?: return
            if (!s.beschaeftigt && !s.mediumGewechselt && !s.zuruecksetzung) throw ScsiFehler(s, "Laufwerk meldet $s")
            fortschritt(s.fortschritt ?: -1f)
            Thread.sleep(500)
        }
        throw UsbFehler("Das Laufwerk wird nicht fertig")
    }

    /** Immed first (the drive answers at once, we ask until it is ready); a drive that does not take Immed there answers
     *  5/24/00 – then the same without (Michelle 18.11.: the VW-BN1 refused at „Abschließen“ this way). */
    private fun mitOderOhneImmed(mit: ByteArray, ohne: ByteArray, fortschritt: (Float) -> Unit = {}) {
        try {
            t.befehl(mit, zeitMs = 600_000)
        } catch (e: ScsiFehler) {
            when {
                e.sense?.beschaeftigt == true -> Unit
                e.sense?.key == 5 && e.sense.asc == 0x24 -> {
                    Protokoll.melden("ohne Immed: %02X".format(ohne[0].toInt() and 0xFF))
                    t.befehl(ohne, zeitMs = 30 * 60_000)
                }
                else -> throw e
            }
        }
        warten(fortschritt)
    }

    fun synchronisieren(fortschritt: (Float) -> Unit = {}) =
        mitOderOhneImmed(byteArrayOf(0x35, 0x02, 0, 0, 0, 0, 0, 0, 0, 0), byteArrayOf(0x35, 0, 0, 0, 0, 0, 0, 0, 0, 0), fortschritt)

    /** CLOSE TRACK/SESSION: [funktion] 1 track, 2 session (CD: finalises when the write page says no next session),
     *  6 finalise a DVD+R. */
    fun schliessen(funktion: Int, spur: Int = 0, fortschritt: (Float) -> Unit = {}) = mitOderOhneImmed(
        byteArrayOf(0x5B, 0x01, funktion.toByte(), 0, (spur shr 8).toByte(), spur.toByte(), 0, 0, 0, 0),
        byteArrayOf(0x5B, 0x00, funktion.toByte(), 0, (spur shr 8).toByte(), spur.toByte(), 0, 0, 0, 0), fortschritt)

    /** RESERVE TRACK for disc-at-once on DVD-R: the track's exact size. */
    fun spurReservieren(bloecke: Long) {
        t.befehl(byteArrayOf(0x53, 0, 0, 0, 0, (bloecke shr 24).toByte(), (bloecke shr 16).toByte(), (bloecke shr 8).toByte(), bloecke.toByte(), 0),
            zeitMs = 60_000)
    }

    /** DVD+RW the first time: FORMAT UNIT, format type 26h with the full size from READ FORMAT CAPACITIES; in the background
     *  (the drive carries on while writing, MMC-6 §6.5). */
    fun dvdPlusRwFormatieren() {
        val k = t.befehl(byteArrayOf(0x23, 0, 0, 0, 0, 0, 0, 0x02, 0x00, 0), Richtung.LESEN, 512)
        var bloecke = 0L
        var i = 12
        while (i + 8 <= k.size && i < 4 + (k[3].toInt() and 0xFF)) {
            if ((k[i + 4].toInt() and 0xFF) shr 2 == 0x26) { bloecke = u32(k, i); break }
            i += 8
        }
        if (bloecke == 0L && k.size >= 12) bloecke = u32(k, 4)
        val p = ByteArray(12)
        p[1] = 0x02                                          // Immed
        p[3] = 8
        p[4] = (bloecke shr 24).toByte(); p[5] = (bloecke shr 16).toByte(); p[6] = (bloecke shr 8).toByte(); p[7] = bloecke.toByte()
        p[8] = (0x26 shl 2).toByte()
        t.befehl(byteArrayOf(0x04, 0x11, 0, 0, 0, 0), Richtung.SCHREIBEN, daten = p, zeitMs = 60_000)
        warten()
    }

    /** Write speeds the drive offers for the disc (GET PERFORMANCE type 03h), kB/s, fastest first. */
    fun schreibTempi(): List<Int> = runCatching {
        val d = t.befehl(byteArrayOf(0xAC.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 16, 0x03, 0), Richtung.LESEN, 8 + 16 * 16)
        (8 until d.size - 15 step 16).map { u32(d, it + 12).toInt() }.filter { it > 0 }.distinct().sortedDescending()
    }.getOrDefault(emptyList())

    /** SET CD SPEED (also understood by DVD drives); [kBs] null = as fast as possible. */
    fun tempoSetzen(kBs: Int?) {
        val w = kBs ?: 0xFFFF
        runCatching { t.befehl(byteArrayOf(0xBB.toByte(), 0, 0xFF.toByte(), 0xFF.toByte(), (w shr 8).toByte(), w.toByte(), 0, 0, 0, 0, 0, 0)) }
    }

    /** READ TOC format 1: the start of the last complete session's first track (its volume descriptors are 16 later). */
    fun letzteSitzungStart(): Long? = runCatching {
        // Michelle 18.11.: on a disc whose first session broke off there is no session to ask for – READ TOC format 1
        // is refused there (on the tablet with a stall). Only asked when a closed session exists.
        val di = discInfo()
        if (di != null && di.zustand == Zustand.ANGEFANGEN && (if (di.letzteSitzung == 3) di.sitzungen else di.sitzungen - 1) < 1) return null
        val d = t.befehl(byteArrayOf(0x43, 0, 0x01, 0, 0, 0, 0, 0, 12, 0), Richtung.LESEN, 12)
        if (d.size >= 12) u32(d, 8) else null
    }.getOrNull()

    // ---------- B3: audio CD ----------

    /** Write page for an audio CD at once: SAO (2), no next session, track mode 0 (audio), data block type 0 (2352 raw). */
    fun audioParameter(test: Boolean = false) {
        val d = modusLesen(0x05)
        val s = 8 + u16(d, 6)
        d[s] = (d[s].toInt() and 0x3F).toByte()
        d[s + 2] = (0x40 or (if (test) 0x10 else 0) or 2).toByte()
        d[s + 3] = 0
        d[s + 4] = 0
        d[s + 8] = 0
        modusSetzen(d)
    }

    fun cueSheetSenden(cue: ByteArray) {
        t.befehl(byteArrayOf(0x5D, 0, 0, 0, 0, 0, (cue.size shr 16).toByte(), (cue.size shr 8).toByte(), cue.size.toByte(), 0),
            Richtung.SCHREIBEN, daten = cue, zeitMs = 60_000)
    }

    /** READ DISC INFORMATION as it is (the lead-in start for CD-Text). */
    fun discInfoRoh(): ByteArray? = runCatching { t.befehl(byteArrayOf(0x51, 0, 0, 0, 0, 0, 0, 0, 34, 0), Richtung.LESEN, 34) }.getOrNull()

    /** READ TOC format 5: the CD-Text packs read back, as text per type and track; null when there is none. */
    fun cdTextLesen(): Map<Int, Map<Int, String>>? = runCatching {
        val d = t.befehl(byteArrayOf(0x43, 0, 0x05, 0, 0, 0, 0, 0x20, 0, 0), Richtung.LESEN, 0x2000)
        val n = minOf(d.size, u16(d, 0) + 2)
        val packs = (4 until n - 17 step 18).map { d.copyOfRange(it, it + 18) }.filter { CdText.crcStimmt(it) || true }
        if (packs.isEmpty()) null else CdText.lesen(packs)
    }.getOrNull()

    // ---------- LiDio 3ea010a2: playing and ripping an audio CD ----------

    /** READ CD (BEh): [n] audio blocks (CD-DA, 2352 bytes each, 16-bit stereo little endian) from [lba]. A read error is
     *  tried again a few times, slower each time; what stays unreadable comes back as silence (and is counted). */
    fun audioLesen(lba: Long, n: Int, fehler: (Long) -> Unit = {}): ByteArray {
        fun lesen(von: Long, k: Int) = t.befehl(byteArrayOf(0xBE.toByte(), 0x04, (von shr 24).toByte(), (von shr 16).toByte(),
            (von shr 8).toByte(), von.toByte(), (k shr 16).toByte(), (k shr 8).toByte(), k.toByte(), 0x10, 0, 0),
            Richtung.LESEN, k * 2352, zeitMs = 30_000)
        repeat(3) { versuch ->
            try {
                val d = lesen(lba, n)
                if (d.size == n * 2352) return d
            } catch (e: ScsiFehler) {
                if (e.sense?.key != 3 && e.sense?.key != 2 && e.sense?.key != 6) throw e
                Thread.sleep(200L * (versuch + 1))
            }
        }
        // block by block: keep what can be read, silence for the rest
        val aus = ByteArray(n * 2352)
        for (i in 0 until n) {
            val d = runCatching { lesen(lba + i, 1) }.getOrNull()
            if (d != null && d.size == 2352) d.copyInto(aus, i * 2352) else fehler(lba + i)
        }
        return aus
    }

    // ---------- B7: reading own video DVDs ----------

    /** READ DISC STRUCTURE format 01h: the disc's copy protection (0 = none, 1 = CSS …). Card B7: a protected disc is not
     *  read – own recordings have none. Null when the drive does not say (a CD, no disc). */
    fun kopierschutz(): Int? = runCatching {
        val d = t.befehl(byteArrayOf(0xAD.toByte(), 0, 0, 0, 0, 0, 0, 0x01, 0, 8, 0, 0), Richtung.LESEN, 8)
        if (d.size >= 5) d[4].toInt() and 0xFF else null
    }.getOrNull()
}
