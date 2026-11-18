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
) {
    val art get() = Profile.name(profil)
    val istCd get() = profil in 0x08..0x0A
    val istDvd get() = profil in 0x10..0x2B
    val freiBytes get() = freieBloecke * 2048
    val belegtBytes get() = belegteBloecke * 2048
    /** Audio minutes still free on a CD (75 blocks a second). */
    val freiSekundenAudio get() = if (istCd) freieBloecke / 75 else 0
    /** BLANK works on CD-RW and DVD-RW; DVD+RW is simply written over (it needs no erasing). */
    val kannLoeschen get() = loeschbar && profil in setOf(0x0A, 0x13, 0x14)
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
                    val letzteSpurLetzteSitzung: Int, val sitzungen: Int) {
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
            )
        }
    }
}

/** READ TRACK INFORMATION (MMC-6 §6.27). */
data class SpurInfo(val spur: Int, val leer: Boolean, val naechsteAdresse: Long?, val freieBloecke: Long, val groesse: Long) {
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
        val s = bereit()
        if (s != null) return null
        val k = konfiguration()
        val di = discInfo() ?: return Medium(k.aktuellesProfil, Zustand.ANDERS, false, 0, 0)
        val spur = runCatching { spurInfo(di.letzteSpurLetzteSitzung) }.getOrNull()
        val frei = if (di.zustand == Zustand.ABGESCHLOSSEN) 0 else spur?.freieBloecke ?: 0
        val belegt = when (di.zustand) {
            Zustand.LEER -> 0L
            else -> runCatching { kapazitaet() }.getOrDefault(0L)
        }
        return Medium(k.aktuellesProfil, di.zustand, di.loeschbar, frei, belegt, di.sitzungen, di.letzteSpurLetzteSitzung)
    }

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
}
