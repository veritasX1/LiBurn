package io.github.veritasx1.liburn.kern

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A DVD burner on the bulk pipes, built after MMC-6: it reads the command block, answers with data and a status – like
 * the VW-BN1 (slim DVD±RW, says „R-W no“). For the tests of Bulk-Only and the MMC commands, no phone needed.
 */
class FalschesLaufwerk : Rohr {
    /** The disc: profile (0 = none), disc status, erasable, free blocks, capacity. */
    var profil = 0x09
    var discStatus = 0
    var loeschbar = false
    var frei = 359_847L
    var kapazitaet = 0L
    /** Erasing: steps of progress still to report (each TEST UNIT READY one step). */
    var loeschSchritte = 0
    var stallBeiDaten = false

    val befehle = mutableListOf<Int>()
    var zurueckgesetzt = 0
    var halt = 0
    private var tag = 0
    private var antwort = ByteArray(0)
    private var status = 0
    private var sense = byteArrayOf()
    private var phase = 0     // 0 waits for the command, 1 data in, 2 data out, 3 status
    private var stallOffen = false

    override fun senden(daten: ByteArray, laenge: Int, zeitMs: Int): Int {
        if (phase == 2) { phase = 3; return laenge }
        val b = ByteBuffer.wrap(daten, 0, 31).order(ByteOrder.LITTLE_ENDIAN)
        check(b.getInt(0) == BulkOnly.SIGNATUR_CBW) { "keine CBW" }
        tag = b.getInt(4)
        val n = b.getInt(8)
        val ein = (daten[12].toInt() and 0x80) != 0
        val cdb = daten.copyOfRange(15, 15 + daten[14])
        ausfuehren(cdb)
        antwort = if (ein) antwort.copyOf(minOf(antwort.size, n)) else ByteArray(0)
        phase = if (ein && n > 0) 1 else if (!ein && n > 0) 2 else 3
        if (phase == 1 && stallBeiDaten) { stallOffen = true }
        return laenge
    }

    override fun empfangen(puffer: ByteArray, versatz: Int, laenge: Int, zeitMs: Int): Int {
        if (phase == 1) {
            if (stallOffen) return -1
            val n = minOf(laenge, antwort.size)
            antwort.copyInto(puffer, versatz, 0, n)
            antwort = antwort.copyOfRange(n, antwort.size)
            if (antwort.isEmpty()) phase = 3
            return n
        }
        check(phase == 3)
        if (stallOffen) return -1
        val csw = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
        csw.putInt(BulkOnly.SIGNATUR_CSW).putInt(tag).putInt(0).put(status.toByte())
        csw.array().copyInto(puffer, versatz)
        phase = 0
        return 13
    }

    override fun haltLoesen(eingang: Boolean) {
        halt++
        if (stallOffen) { stallOffen = false; phase = 3 }
    }

    override fun zuruecksetzen() { zurueckgesetzt++; phase = 0 }

    private fun fehler(key: Int, asc: Int, ascq: Int, fort: Int? = null) {
        status = 1
        antwort = ByteArray(0)
        sense = ByteArray(18).also {
            it[0] = 0x70; it[2] = key.toByte(); it[7] = 10; it[12] = asc.toByte(); it[13] = ascq.toByte()
            if (fort != null) { it[15] = 0x80.toByte(); it[16] = (fort shr 8).toByte(); it[17] = fort.toByte() }
        }
    }

    private fun ausfuehren(cdb: ByteArray) {
        val op = cdb[0].toInt() and 0xFF
        befehle += op
        status = 0
        antwort = ByteArray(0)
        when (op) {
            0x00 -> when {
                loeschSchritte > 0 -> { loeschSchritte--; fehler(2, 0x04, 0x07, if (loeschSchritte == 0) 0xFFFF else 0x8000) }
                profil == 0 -> fehler(2, 0x3A, 0x00)
            }
            0x03 -> { antwort = if (sense.isNotEmpty()) sense else ByteArray(18).also { it[0] = 0x70 }; sense = byteArrayOf() }
            0x12 -> antwort = ByteArray(36).also {
                it[0] = 0x05; it[4] = 31
                "HL-DT-ST".toByteArray().copyInto(it, 8)
                "DVDRAM GP65NB60 ".toByteArray().copyInto(it, 16)
                "PF00".toByteArray().copyInto(it, 32)
            }
            0x46 -> antwort = konfiguration()
            0x51 -> if (profil == 0) fehler(2, 0x3A, 0) else antwort = ByteArray(34).also {
                it[1] = 32
                it[2] = ((if (loeschbar) 0x10 else 0) or discStatus).toByte()
                it[3] = 1; it[4] = 1; it[5] = 1; it[6] = 1
            }
            0x52 -> antwort = ByteArray(36).also {
                it[2] = 1
                it[6] = if (discStatus == 0) 0x40 else 0
                it[7] = 1
                ByteBuffer.wrap(it).putInt(16, frei.toInt()).putInt(24, frei.toInt())
            }
            0x25 -> antwort = ByteBuffer.allocate(8).putInt((kapazitaet - 1).toInt()).putInt(2048).array()
            0x1E, 0x1B -> Unit
            0xA1 -> if (!loeschbar) fehler(5, 0x30, 0x05) else loeschSchritte = 3
            else -> fehler(5, 0x20, 0)
        }
    }

    /** GET CONFIGURATION of a slim DVD±RW burner: profile list, CD TAO/SAO (no R-W bit), DVD-R/-RW, DVD+R/+RW, DVD+R DL. */
    private fun konfiguration(): ByteArray {
        val features = mutableListOf<ByteArray>()
        val profile = listOf(0x12, 0x11, 0x13, 0x14, 0x15, 0x1A, 0x1B, 0x2B, 0x10, 0x09, 0x0A, 0x08)
        features += byteArrayOf(0, 0, 0x03, (profile.size * 4).toByte()) +
            profile.flatMap { p -> listOf<Byte>(0, p.toByte(), (if (p == profil) 1 else 0).toByte(), 0) }.toByteArray()
        features += byteArrayOf(0, 0x1F, 0x0B, 4, 0, 0, 0, 0)                               // DVD Read
        features += byteArrayOf(0, 0x2A, 0x05, 4, 0x01, 0, 0, 0)                            // DVD+RW, Write
        features += byteArrayOf(0, 0x2B, 0x01, 4, 0x01, 0, 0, 0)                            // DVD+R, Write
        features += byteArrayOf(0, 0x2D, 0x09, 4, 0x46.toByte(), 0, 0, 0)                   // CD TAO: BUF, Test Write, CD-RW
        features += byteArrayOf(0, 0x2E, 0x09, 4, 0x66.toByte(), 0, 0, 0)                   // CD Mastering: BUF, SAO, Test Write, CD-RW, R-W 0
        features += byteArrayOf(0, 0x2F, 0x09, 4, 0x4E.toByte(), 0, 0, 0)                   // DVD-R/-RW: BUF, RDL, Test Write, DVD-RW
        features += byteArrayOf(0, 0x3B, 0x01, 4, 0x01, 0, 0, 0)                            // DVD+R DL, Write
        val koerper = features.reduce { a, b -> a + b }
        val kopf = ByteBuffer.allocate(8).putInt(koerper.size + 4).putShort(0).putShort(profil.toShort()).array()
        return kopf + koerper
    }
}
