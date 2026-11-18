package io.github.veritasx1.liburn.kern

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Card 7094e5d1 (B1): talking to a USB burner without the kernel – the phone has no sr/iso9660/udf (finding 18.11. on the
 * g84: the VW-BN1 is seen as class 8/2/0x50, nothing more). LiBurn takes the interface itself and speaks USB Mass Storage
 * Bulk-Only (BOT) with SCSI-MMC commands inside.
 */

/** The raw USB pipes of a mass-storage interface – Android's UsbDeviceConnection in the app, a fake drive in the tests. */
interface Rohr {
    /** Writes [laenge] bytes of [daten]; the bytes written, or < 0 on an error. */
    fun senden(daten: ByteArray, laenge: Int, zeitMs: Int): Int

    /** Reads up to [laenge] bytes into [puffer] at [versatz]; the bytes read, or < 0 (a stall, a timeout). */
    fun empfangen(puffer: ByteArray, versatz: Int, laenge: Int, zeitMs: Int): Int

    /** CLEAR_FEATURE(ENDPOINT_HALT) on the bulk-in ([eingang]) or bulk-out endpoint. */
    fun haltLoesen(eingang: Boolean)

    /** Bulk-Only Mass Storage Reset and both halts cleared („reset recovery“, BOT 5.3.4). */
    fun zuruecksetzen()

    /** For the log: the command about to be sent. */
    fun notiz(text: String) {}

    /** The status got lost after a cleared halt (Michelle 18.11., MediaTek host): from now on halts are cleared in a way
     *  that also sets the host's data toggle back. */
    fun haltUnzuverlaessig() {}
}

enum class Richtung { KEINE, LESEN, SCHREIBEN }

/** SCSI sense data: what the drive says went wrong – or how far a long command (erasing) has come. */
data class Sense(val key: Int, val asc: Int, val ascq: Int, val fortschritt: Float? = null) {
    val keinMedium get() = key == 2 && asc == 0x3A
    /** „Not ready, becoming ready / operation in progress / long write in progress“. */
    val beschaeftigt get() = key == 2 && asc == 0x04 && ascq in setOf(0x01, 0x04, 0x07, 0x08)
    val mediumGewechselt get() = key == 6 && asc == 0x28
    val zuruecksetzung get() = key == 6 && asc == 0x29
    override fun toString() = "Sense %X/%02X/%02X".format(key, asc, ascq)

    /** In plain words for the screen (German, the app translates); unknown ones keep their numbers. */
    val klartext: String get() = when {
        keinMedium -> "Keine CD oder DVD eingelegt."
        beschaeftigt -> "Das Laufwerk ist noch beschäftigt."
        key == 5 && asc == 0x20 -> "Das Laufwerk kennt diesen Befehl nicht."
        key == 5 && asc == 0x24 -> "Das kann dieses Laufwerk nicht."
        key == 5 && asc == 0x30 && ascq == 0x05 -> "Diese Scheibe lässt sich nicht löschen."
        key == 5 && asc == 0x30 -> "Mit dieser Scheibe kann das Laufwerk das nicht."
        key == 5 && asc == 0x21 -> "Die Scheibe ist an dieser Stelle schon voll."
        key == 5 && asc == 0x64 -> "Die Scheibe hat eine falsche Spur."
        key == 3 && asc == 0x0C -> "Schreibfehler – die Scheibe ist vielleicht beschädigt."
        key == 3 && asc == 0x11 -> "Lesefehler – die Scheibe ist vielleicht beschädigt."
        key == 3 && asc == 0x73 -> "Fehler beim Brennen (Power-Calibration oder Lead-in)."
        key == 6 && asc == 0x28 -> "Die Scheibe wurde gewechselt."
        key == 4 -> "Das Laufwerk hat einen Hardware-Fehler gemeldet ($this)."
        else -> "Das Laufwerk meldet einen Fehler ($this)."
    }

    companion object {
        /** Fixed (0x70/0x71) or descriptor (0x72/0x73) format. */
        fun aus(d: ByteArray): Sense? {
            if (d.size < 4) return null
            return when (d[0].toInt() and 0x7F) {
                0x70, 0x71 -> {
                    if (d.size < 14) return null
                    val sksv = d.size >= 18 && (d[15].toInt() and 0x80) != 0
                    val fort = if (sksv) (((d[16].toInt() and 0xFF) shl 8) or (d[17].toInt() and 0xFF)) / 65536f else null
                    Sense(d[2].toInt() and 0x0F, d[12].toInt() and 0xFF, d[13].toInt() and 0xFF, fort)
                }
                0x72, 0x73 -> Sense(d[1].toInt() and 0x0F, d[2].toInt() and 0xFF, d[3].toInt() and 0xFF)
                else -> null
            }
        }
    }
}

/** Where the core writes what went wrong (Michelle 18.11.: nothing of LiBurn in logcat) – the app sets Android's log. */
object Protokoll {
    @Volatile var ausgabe: (String) -> Unit = {}
    fun melden(text: String) = runCatching { ausgabe(text) }
}

/** The drive refused a command (CHECK CONDITION); [sense] says why. */
class ScsiFehler(val sense: Sense?, nachricht: String) : Exception(nachricht)

/** The USB conversation broke (no status, wrong signature, phase error, unplugged). */
class UsbFehler(nachricht: String) : Exception(nachricht)

/** One SCSI command with its data phase. */
interface Transport {
    /** Sends [cdb]; [laenge] bytes are read ([Richtung.LESEN]) or [daten] written. The data read (possibly shorter). */
    fun befehl(cdb: ByteArray, richtung: Richtung = Richtung.KEINE, laenge: Int = 0, daten: ByteArray? = null,
               zeitMs: Int = 10_000): ByteArray
}

/** USB Mass Storage Bulk-Only Transport 1.0: command block wrapper (31 bytes), data, command status wrapper (13 bytes). */
class BulkOnly(private val rohr: Rohr, private val lun: Int = 0) : Transport {
    private var tag = 1

    @Synchronized
    override fun befehl(cdb: ByteArray, richtung: Richtung, laenge: Int, daten: ByteArray?, zeitMs: Int): ByteArray {
        var versuch = 0
        while (true) {
            val r = roh(cdb, richtung, genau(cdb, richtung, laenge, zeitMs), daten, zeitMs)
            if (r.status != 1) return r.daten
            val s = senseHolen()
            // Michelle 18.11. (tablet): after a reset the drive first says „power on / reset occurred“ (6/29) or „medium
            // may have changed“ (6/28) – unit attention: the command was not carried out and is simply sent again
            if (s?.key == 6 && versuch++ < 4) { rohr.notiz("Unit Attention ${s} – Befehl wird wiederholt"); continue }
            // „becoming ready“ (after a reset, a disc pulled in): wait, up to 30 s
            if (s != null && s.key == 2 && s.asc == 0x04 && s.ascq == 0x01 && cdb[0].toInt() != 0x00 && versuch++ < 60) { Thread.sleep(500); continue }
            fehlerAus(cdb, s)
        }
    }

    private fun fehlerAus(cdb: ByteArray, s: Sense?): Nothing {
        if (cdb[0].toInt() != 0x00) Protokoll.melden("SCSI %s → %s".format(cdb.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }, s ?: "ohne Sense"))
        throw ScsiFehler(s, s?.klartext ?: "Das Laufwerk meldet einen Fehler (Befehl %02X).".format(cdb[0].toInt() and 0xFF))
    }

    /**
     * Michelle 18.11. (Lenovo TB330FU, MediaTek xHCI): a drive that has less to give than asked stalls bulk-in (BOT allows
     * it), and after CLEAR_FEATURE that host lost the status and every transfer after it (data toggle). So nothing is asked
     * for that the drive cannot fill: commands with a length in their answer first fetch the header, then exactly the
     * length the drive gave (as libaums does). The [cdb] is changed in place to that length.
     */
    private fun genau(cdb: ByteArray, richtung: Richtung, laenge: Int, zeitMs: Int): Int {
        if (richtung != Richtung.LESEN) return laenge
        val op = cdb[0].toInt() and 0xFF
        // opcode → (header bytes, where the allocation length sits in the CDB, how the answer's length is told)
        val (kopf, feld) = when (op) {
            0x46 -> 8 to 7             // GET CONFIGURATION: data length (4 bytes) + 4
            0x43, 0x51, 0x52, 0x5A, 0x4A -> 4 to 7   // READ TOC, DISC/TRACK INFORMATION, MODE SENSE(10), GET EVENT: 2 bytes + 2
            0xAD -> 4 to 8             // READ DISC STRUCTURE
            else -> return laenge
        }
        if (laenge <= kopf) return laenge
        fun setzen(n: Int) { cdb[feld] = (n shr 8).toByte(); cdb[feld + 1] = n.toByte() }
        setzen(kopf)
        val k = runCatching { roh(cdb, richtung, kopf, null, zeitMs) }.getOrNull()
        val d = k?.daten
        val gesamt = if (k == null || k.status != 0 || d == null || d.size < 2) laenge
            else if (op == 0x46) (if (d.size >= 4) ((d[0].toLong() and 0xFF shl 24) or (d[1].toLong() and 0xFF shl 16) or
                (d[2].toLong() and 0xFF shl 8) or (d[3].toLong() and 0xFF)).toInt() + 4 else laenge)
            else (((d[0].toInt() and 0xFF) shl 8) or (d[1].toInt() and 0xFF)) + 2
        // a drive that tells no sensible length: ask as before
        val n = if (gesamt <= kopf) laenge else gesamt.coerceAtMost(laenge)
        setzen(n)
        return n
    }

    private fun senseHolen(): Sense? = try {
        Sense.aus(roh(byteArrayOf(0x03, 0, 0, 0, 18, 0), Richtung.LESEN, 18, null, 5_000).daten)
    } catch (_: UsbFehler) {
        null
    }

    private class Ergebnis(val daten: ByteArray, val status: Int)

    private fun roh(cdb: ByteArray, richtung: Richtung, laenge: Int, daten: ByteArray?, zeitMs: Int): Ergebnis {
        require(cdb.size in 1..16)
        val n = when (richtung) {
            Richtung.LESEN -> laenge
            Richtung.SCHREIBEN -> requireNotNull(daten).size
            Richtung.KEINE -> 0
        }
        val t = tag++
        val cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN)
        cbw.putInt(SIGNATUR_CBW).putInt(t).putInt(n)
        cbw.put(if (richtung == Richtung.LESEN) 0x80.toByte() else 0)
        cbw.put(lun.toByte()).put(cdb.size.toByte()).put(cdb)
        rohr.notiz("CBW ${cdb.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }} · $n Bytes ${richtung.name.lowercase()}")
        if (rohr.senden(cbw.array(), 31, 5_000) != 31) {
            rohr.zuruecksetzen()
            throw UsbFehler("Befehl ließ sich nicht senden")
        }
        var gelesen = ByteArray(0)
        var gestallt = false
        when (richtung) {
            Richtung.LESEN -> {
                val puffer = ByteArray(n)
                var pos = 0
                while (pos < n) {
                    val bitte = min(STUECK, n - pos)
                    val r = rohr.empfangen(puffer, pos, bitte, zeitMs)
                    if (r < 0) {            // stalled: the drive has less to give – the status follows after the halt is cleared
                        rohr.haltLoesen(true)
                        gestallt = true
                        break
                    }
                    // Michelle 18.11.: a drive that skips the data phase sends its status right away – a 13-byte packet
                    // „USBS“ with our tag is the CSW, not data
                    if (pos == 0 && r == 13 && ByteBuffer.wrap(puffer, 0, 13).order(ByteOrder.LITTLE_ENDIAN).let { it.getInt(0) == SIGNATUR_CSW && it.getInt(4) == t }) {
                        val status = puffer[12].toInt() and 0xFF
                        if (status >= 2) { rohr.zuruecksetzen(); throw UsbFehler("Phasenfehler") }
                        return Ergebnis(ByteArray(0), status)
                    }
                    pos += r
                    if (r < bitte) break    // a short packet ends the data
                }
                gelesen = puffer.copyOf(pos)
            }
            Richtung.SCHREIBEN -> {
                val d = requireNotNull(daten)
                var pos = 0
                while (pos < n) {
                    val stueck = min(STUECK, n - pos)
                    val r = rohr.senden(if (pos == 0 && stueck == n) d else d.copyOfRange(pos, pos + stueck), stueck, zeitMs)
                    if (r <= 0) {
                        rohr.haltLoesen(false)
                        gestallt = true
                        break
                    }
                    pos += r
                }
            }
            Richtung.KEINE -> Unit
        }
        val csw = ByteArray(13)
        var r = rohr.empfangen(csw, 0, 13, if (gestallt) minOf(zeitMs, 2_000) else zeitMs)
        if (r < 0) {                         // a stall instead of the status: clear it and try once more (BOT 6.7.2)
            rohr.haltLoesen(true)
            gestallt = true
            r = rohr.empfangen(csw, 0, 13, 2_000)
        }
        if (r != 13 && gestallt) {
            // Michelle 18.11. (tablet): after CLEAR_FEATURE the status never came – the host's toggle is off. From now on
            // halts are cleared with SET_INTERFACE; the status is read once more after it (no reset: that would make the
            // drive spin up anew and answer 6/29). Only if it still does not come: reset recovery. A stall without data
            // is the drive's „check condition“ – status 1, the caller asks for the sense.
            rohr.haltUnzuverlaessig()
            rohr.haltLoesen(true)
            r = rohr.empfangen(csw, 0, 13, 2_000)
            if (r != 13) { rohr.zuruecksetzen(); return Ergebnis(gelesen, 1) }
        }
        if (r != 13) {
            // reset recovery – with SET_INTERFACE, which sets both sides' data toggles back (see [genau])
            rohr.zuruecksetzen()
            throw UsbFehler("Keine Antwort vom Brenner")
        }
        val b = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) != SIGNATUR_CSW || b.getInt(4) != t) {
            rohr.zuruecksetzen()
            throw UsbFehler("Antwort passt nicht zum Befehl")
        }
        val status = csw[12].toInt() and 0xFF
        if (status >= 2) {
            rohr.zuruecksetzen()
            throw UsbFehler("Phasenfehler")
        }
        return Ergebnis(gelesen, status)
    }

    companion object {
        const val SIGNATUR_CBW = 0x43425355
        const val SIGNATUR_CSW = 0x53425355
        /** Android hands at most 16 KiB per bulk transfer on older versions – larger reads go in pieces. */
        const val STUECK = 16384
    }
}
